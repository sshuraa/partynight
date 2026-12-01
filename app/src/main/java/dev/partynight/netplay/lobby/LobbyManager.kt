package dev.partynight.netplay.lobby

import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.library.model.RomEntry
import dev.partynight.netplay.session.NetplaySession
import dev.partynight.netplay.ice.IceConfigProvider
import dev.partynight.netplay.ice.RelayDiagnostics
import dev.partynight.netplay.signaling.SignalingClient
import dev.partynight.protocol.lobby.MqttLobbyChannel
import dev.partynight.protocol.lobby.SignalingChannel
import dev.partynight.protocol.mqtt.KtorMqttWireFactory
import dev.partynight.settings.LobbyMode
import dev.partynight.netplay.webrtc.ConnectionRoute
import dev.partynight.netplay.webrtc.PeerLink
import dev.partynight.netplay.webrtc.PeerStatus
import dev.partynight.netplay.webrtc.WebRtcEngine
import dev.partynight.protocol.ChatRules
import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ControlMessage
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.HOST_SLOT
import dev.partynight.protocol.IceServerConfig
import dev.partynight.protocol.NetPacket
import dev.partynight.protocol.NetPacketCodec
import dev.partynight.protocol.NetcodeMode
import dev.partynight.protocol.NetcodeSettings
import dev.partynight.protocol.PROTOCOL_VERSION
import dev.partynight.protocol.PlayerInfo
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalJson
import dev.partynight.protocol.SignalPayload
import dev.partynight.settings.UserSettingsStore
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.IceCandidate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Lobby + connection manager. App-scoped, so the session survives navigating from the lobby
 * screen into the emulator.
 *
 * Topology is a star: the host (P1) holds one WebRTC link per joiner; joiners only talk to the host.
 * The host is the authority for netcode settings and, in-game, for the confirmed input timeline.
 *
 * Threading: all lobby state is confined to a single-threaded dispatcher, so no locks are needed.
 * The one exception is the input hot path ([PeerLink.Listener.onInputPacket]), which runs directly
 * on WebRTC's network thread and only reads @Volatile snapshots.
 */
class LobbyManager(
    private val http: HttpClient,
    private val rtc: WebRtcEngine,
    private val library: RomLibraryRepository,
    private val settings: UserSettingsStore,
    private val ice: IceConfigProvider,
    appScope: CoroutineScope,
) : NetplayTransport {

    private val scope = CoroutineScope(
        appScope.coroutineContext + SupervisorJob(appScope.coroutineContext[Job]) +
            Dispatchers.Default.limitedParallelism(1),
    )

    private val _state = MutableStateFlow<LobbyState>(LobbyState.Idle)
    val state: StateFlow<LobbyState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<LobbyEvent>(extraBufferCapacity = 8)

    /** The room's chat, newest last. Cleared when you leave the room. */
    private val _chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val chat: StateFlow<List<ChatLine>> = _chat.asStateFlow()
    private val chatIds = AtomicLong()
    private val chatLimiter = ChatRules.RateLimiter()
    val events: SharedFlow<LobbyEvent> = _events.asSharedFlow()

    // ---- Session state: only touched on [scope]'s single thread ----
    private var sessionJob: Job? = null
    private var pingJob: Job? = null
    private var signaling: SignalingChannel? = null
    private var localIceServers: List<IceServerConfig> = emptyList()
    private var relayOnly = false
    private val peerDetail = HashMap<String, String>()
    private var role = Role.HOST
    private var roomCode = ""
    private var me: PlayerInfo? = null
    private var hostId = ""
    private var game: GameFingerprint? = null
    private var localRom: RomEntry? = null
    private var iceServers: List<IceServerConfig> = emptyList()
    private val roster = LinkedHashMap<String, PlayerInfo>()
    private val peers = HashMap<String, PeerLink>()
    private val peerStatus = HashMap<String, PeerStatus>()
    private val pings = HashMap<Int, Int>() // slot -> smoothed RTT to host (ms)
    private val routes = HashMap<Int, ConnectionRoute>() // slot -> how its link to the host travels
    private var netcode = NetcodeSettings()
    private var phase = LobbyPhase.WAITING

    // ---- Snapshots readable from any thread (input hot path, NetplayTransport) ----
    @Volatile private var linkById: Map<String, PeerLink> = emptyMap()
    @Volatile private var slotById: Map<String, Int> = emptyMap()
    @Volatile private var linkBySlot: Map<Int, PeerLink> = emptyMap()
    @Volatile private var hostIdSnapshot = ""
    @Volatile private var localSlotSnapshot = 0
    @Volatile private var roleSnapshot = Role.HOST
    @Volatile private var inputListener: ((Int, ByteArray) -> Unit)? = null
    @Volatile private var gameListener: GameChannelListener? = null
    /** Game messages that arrive in the instant before the engine exists are held, not dropped. */
    private val earlyGameMessages = ConcurrentLinkedQueue<(GameChannelListener) -> Unit>()

    /** The engine of the game in progress (created when the host presses Start). */
    @Volatile var currentGame: NetplaySession? = null
        private set
    private val pingSeq = AtomicInteger()

    // =============================================================================== public API

    fun host(rom: RomEntry) = startSession(Role.HOST) { client, name ->
        localRom = rom
        game = rom.fingerprint
        client.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, name, rom.fingerprint))
    }

    fun join(code: String) = startSession(Role.JOINER) { client, name ->
        client.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, code, name))
    }

    fun leave() {
        scope.launch {
            teardown()
            _state.value = LobbyState.Idle
        }
    }

    /** Clears a stale error so the join form shows again. */
    fun dismissError() {
        scope.launch { if (_state.value is LobbyState.Failed) _state.value = LobbyState.Idle }
    }

    /** Host only. Rollback is silently downgraded to delay for cores that can't support it. */
    fun updateSettings(transform: (NetcodeSettings) -> NetcodeSettings) {
        scope.launch {
            if (role != Role.HOST || phase != LobbyPhase.WAITING) return@launch
            netcode = sanitize(transform(netcode))
            if (netcode.autoDelay) netcode = netcode.copy(inputDelayFrames = autoDelay())
            broadcastControl(snapshot())
            publish()
        }
    }

    fun startGame() {
        scope.launch {
            val current = _state.value as? LobbyState.InRoom ?: return@launch
            if (!current.canStart) return@launch
            val rom = localRom ?: return@launch
            signaling?.send(ClientMessage.LockRoom(true))
            if (netcode.autoDelay) netcode = netcode.copy(inputDelayFrames = autoDelay())
            createGameSession()
            broadcastControl(ControlMessage.StartGame(netcode))
            phase = LobbyPhase.IN_GAME
            publish()
            _events.tryEmit(LobbyEvent.GameStarted(rom, netcode, HOST_SLOT))
        }
    }

    /** Sends a chat message to the room (shown locally right away). */
    fun sendChat(raw: String) {
        scope.launch {
            val text = ChatRules.sanitize(raw) ?: return@launch
            val self = me ?: return@launch
            addChatLine(self.slot, self.name, text, isLocal = true)
            if (role == Role.HOST) {
                broadcastControl(ControlMessage.Chat(text, self.slot, self.name))
            } else {
                sendControlTo(HOST_SLOT, ControlMessage.Chat(text))
            }
        }
    }

    // ========================================================================= NetplayTransport

    override val localSlot: Int get() = localSlotSnapshot
    override val isHost: Boolean get() = roleSnapshot == Role.HOST

    override fun sendToHost(packet: ByteArray) {
        linkById[hostIdSnapshot]?.sendInput(packet)
    }

    override fun broadcast(packet: ByteArray) {
        linkById.values.forEach { it.sendInput(packet) }
    }

    override fun sendToSlot(slot: Int, packet: ByteArray) {
        linkBySlot[slot]?.sendInput(packet)
    }

    override fun setInputListener(listener: ((fromSlot: Int, packet: ByteArray) -> Unit)?) {
        inputListener = listener
    }

    override fun sendControlTo(slot: Int, message: ControlMessage) {
        val link = linkFor(slot) ?: return
        link.sendControl(encodeControl(message))
    }

    override fun sendBulkTo(slot: Int, message: ByteArray): Boolean = linkFor(slot)?.sendBulk(message) == true

    override fun bulkBufferedBytes(slot: Int): Long = linkFor(slot)?.bulkBufferedAmount() ?: 0

    override fun setGameListener(listener: GameChannelListener?) {
        gameListener = listener
        if (listener != null) while (true) earlyGameMessages.poll()?.invoke(listener) ?: break
    }

    private fun deliverGame(event: (GameChannelListener) -> Unit) {
        val listener = gameListener
        if (listener != null) event(listener)
        else if (earlyGameMessages.size < 4096) earlyGameMessages += event
    }

    /** Joiners reach the host as slot 1; the host reaches joiners by their slot. */
    private fun linkFor(slot: Int): PeerLink? =
        if (roleSnapshot == Role.HOST) linkBySlot[slot] else if (slot == HOST_SLOT) linkById[hostIdSnapshot] else null

    /** Everyone builds the engine with the same inputs: who's playing, which slot is ours, the delay. */
    private fun createGameSession(): NetplaySession {
        currentGame?.end("Replaced by a new game")
        val game = NetplaySession(
            transport = this,
            localSlot = me?.slot ?: HOST_SLOT,
            isHost = role == Role.HOST,
            activeSlots = roster.values.map { it.slot }.toSet(),
            inputDelay = netcode.inputDelayFrames.coerceAtLeast(1),
            scope = scope,
        )
        currentGame = game
        return game
    }

    // ========================================================================= session lifecycle

    private fun startSession(newRole: Role, opening: suspend (SignalingChannel, String) -> Unit) {
        scope.launch {
            teardown()
            role = newRole
            roleSnapshot = newRole
            _state.value = LobbyState.Connecting(newRole, "Connecting to lobby server…")

            relayOnly = settings.currentForceRelay()
            localIceServers = ice.iceServers()
            if (relayOnly && newRole == Role.HOST && !IceConfigProvider.hasRelay(localIceServers)) {
                fail(NO_RELAY_FOR_TEST)
                return@launch
            }

            val client = createSignalingChannel(newRole)
            val name = settings.currentPlayerName()
            signaling = client

            sessionJob = scope.launch {
                try {
                    client.connect()
                    _state.value = LobbyState.Connecting(
                        newRole, if (newRole == Role.HOST) "Creating room…" else "Joining room…",
                    )
                    opening(client, name)
                    client.messages().collect { handleServer(it) }
                    onSignalingLost()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val detail = e.message ?: e::class.simpleName
                    fail(
                        if (client is MqttLobbyChannel) {
                            "Can't reach the online lobby. Check your internet connection and try again. ($detail)"
                        } else {
                            "Can't reach the lobby server at ${client.description}. Make sure it's running and that " +
                                "the address in Library ⋮ → Lobby server is right. ($detail)"
                        },
                    )
                }
            }
        }
    }

    /**
     * Built-in online lobby by default; your own server if chosen in Library ⋮ → Lobby server.
     * A hosting phone shares its relay with joiners (encrypted with the room code), so friends
     * don't need relay accounts of their own.
     */
    private suspend fun createSignalingChannel(newRole: Role): SignalingChannel = when (settings.currentLobbyMode()) {
        LobbyMode.ONLINE -> MqttLobbyChannel(
            PUBLIC_BROKERS.map { KtorMqttWireFactory(http, it) },
            scope,
            sharedIceServers = if (newRole == Role.HOST) localIceServers.filter { IceConfigProvider.hasRelay(listOf(it)) } else emptyList(),
        )
        LobbyMode.SERVER -> SignalingClient(http, settings.currentSignalingUrl())
    }

    private suspend fun onSignalingLost() {
        signaling = null
        val anyPeerUp = peerStatus.values.any { it == PeerStatus.CONNECTED }
        if (phase == LobbyPhase.IN_GAME && anyPeerUp) return // P2P links carry the game; server no longer needed
        if (sessionJob != null) fail("Lost connection to the lobby server.")
    }

    private suspend fun fail(reason: String) {
        teardown(reason)
        _state.value = LobbyState.Failed(reason)
        _events.tryEmit(LobbyEvent.SessionEnded(reason))
    }

    /** Closes everything and resets to a blank slate. Does not touch [_state]. */
    private suspend fun teardown(reason: String = "You left the game") {
        pingJob?.cancel()
        pingJob = null
        gameListener?.onSessionEnded(reason)
        gameListener = null
        currentGame = null
        earlyGameMessages.clear()

        val bye = encodeControl(ControlMessage.Bye)
        peers.values.forEach { it.sendControl(bye); it.close() }
        peers.clear()
        peerStatus.clear()

        val client = signaling
        signaling = null
        if (client != null) {
            withContext(NonCancellable) {
                runCatching { client.send(ClientMessage.Leave) }
                runCatching { client.close() }
            }
        }

        roster.clear()
        pings.clear()
        routes.clear()
        _chat.value = emptyList()
        chatLimiter.forgetAll()
        me = null
        hostId = ""
        roomCode = ""
        game = null
        localRom = null
        iceServers = emptyList()
        netcode = NetcodeSettings()
        phase = LobbyPhase.WAITING
        refreshSnapshots()

        val job = sessionJob
        sessionJob = null
        job?.cancel() // may be the current coroutine; it stops at its next suspension point
    }

    // ===================================================================== signaling messages

    private suspend fun handleServer(message: ServerMessage) {
        when (message) {
            is ServerMessage.RoomCreated -> {
                roomCode = message.code
                me = message.you
                hostId = message.you.id
                iceServers = (localIceServers + message.iceServers).distinct()
                roster[message.you.id] = message.you
                onEnteredRoom()
            }

            is ServerMessage.RoomJoined -> {
                val rom = library.findByFingerprint(message.game)
                if (rom == null) {
                    fail(
                        "You need ${message.game.title} (${message.game.gameId}, rev ${message.game.revision}) " +
                            "in your library to join. Every player must use the same version of the game.",
                    )
                    return
                }
                localRom = rom
                game = message.game
                roomCode = message.code
                me = message.you
                hostId = message.hostId
                iceServers = (localIceServers + message.iceServers).distinct()
                if (relayOnly && !IceConfigProvider.hasRelay(iceServers)) {
                    fail(NO_RELAY_FOR_TEST)
                    return
                }
                message.players.forEach { roster[it.id] = it }
                onEnteredRoom()
                // Now we wait for the host's WebRTC offer.
            }

            is ServerMessage.PlayerJoined -> {
                roster[message.player.id] = message.player
                refreshSnapshots()
                publish()
                if (role == Role.HOST) connectTo(message.player)
            }

            is ServerMessage.PlayerLeft -> {
                if (phase == LobbyPhase.IN_GAME) gameListener?.onPeerLeft(message.slot)
                roster[message.playerId]?.let { addChatLine(slot = 0, name = "", text = "${it.name} left", isLocal = false) }
                chatLimiter.forget(message.slot)
                roster.remove(message.playerId)
                peers.remove(message.playerId)?.close()
                peerStatus.remove(message.playerId)
                pings.remove(message.slot)
                routes.remove(message.slot)
                refreshSnapshots()
                publish()
            }

            is ServerMessage.Relayed -> handleRelay(message.from, message.payload)
            is ServerMessage.RoomClosed -> fail(message.reason)
            is ServerMessage.Error -> fail(message.message)
        }
    }

    private fun onEnteredRoom() {
        refreshSnapshots()
        publish()
        startPingLoop()
    }

    /** Host: open a WebRTC link to a new joiner and send the offer through the server. */
    private suspend fun connectTo(player: PlayerInfo) {
        val link = newLink(player.id)
        try {
            val offer = link.createOffer()
            signaling?.send(ClientMessage.Relay(player.id, SignalPayload.Offer(offer)))
        } catch (e: Exception) {
            markStatus(link, PeerStatus.FAILED)
        }
    }

    private suspend fun handleRelay(from: String, payload: SignalPayload) {
        when (payload) {
            is SignalPayload.Offer -> {
                if (role != Role.JOINER || from != hostId) return
                peers.remove(from)?.close() // host retried: start fresh
                val link = newLink(from)
                try {
                    val answer = link.acceptOffer(payload.sdp)
                    signaling?.send(ClientMessage.Relay(from, SignalPayload.Answer(answer)))
                } catch (e: Exception) {
                    markStatus(link, PeerStatus.FAILED)
                }
            }

            is SignalPayload.Answer -> {
                if (role != Role.HOST) return
                val link = peers[from] ?: return
                try {
                    link.acceptAnswer(payload.sdp)
                } catch (e: Exception) {
                    markStatus(link, PeerStatus.FAILED)
                }
            }

            is SignalPayload.Ice ->
                peers[from]?.addRemoteIceCandidate(IceCandidate(payload.sdpMid, payload.sdpMLineIndex, payload.candidate))
        }
    }

    private fun newLink(remoteId: String): PeerLink {
        val link = rtc.createLink(remoteId, iceServers, linkListener, relayOnly)
        peers[remoteId] = link
        peerStatus[remoteId] = PeerStatus.CONNECTING
        peerDetail.remove(remoteId)
        // WebRTC can sit in "checking" forever when no route exists (e.g. no relay address at all),
        // so give up after a while and say why instead of showing "Connecting…" indefinitely.
        scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (peers[remoteId] === link && link.status == PeerStatus.CONNECTING) {
                markStatus(link, PeerStatus.FAILED)
            }
        }
        refreshSnapshots()
        publish()
        return link
    }

    // ======================================================================= peer link events

    private val linkListener = object : PeerLink.Listener {
        override fun onLocalIceCandidate(link: PeerLink, candidate: IceCandidate) {
            scope.launch {
                if (peers[link.remoteId] !== link) return@launch
                signaling?.send(
                    ClientMessage.Relay(link.remoteId, SignalPayload.Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)),
                )
            }
        }

        override fun onStatus(link: PeerLink, status: PeerStatus) {
            scope.launch { markStatus(link, status) }
        }

        override fun onControlMessage(link: PeerLink, text: String) {
            val message = runCatching { SignalJson.decodeFromString(ControlMessage.serializer(), text) }.getOrNull() ?: return
            when (message) {
                // In-game messages go straight to the engine (no hop through the lobby thread).
                is ControlMessage.BlobAck, is ControlMessage.DesyncCheck, is ControlMessage.ResyncBegin, is ControlMessage.Pause -> {
                    val slot = slotById[link.remoteId] ?: return
                    deliverGame { it.onControl(slot, message) }
                }
                is ControlMessage.Chat -> scope.launch { if (peers[link.remoteId] === link) onChatFromPeer(link.remoteId, message) }
                else -> scope.launch { if (peers[link.remoteId] === link) handleControl(message) }
            }
        }

        override fun onBulkMessage(link: PeerLink, message: ByteArray) {
            val slot = slotById[link.remoteId] ?: return
            deliverGame { it.onBulk(slot, message) }
        }

        /** Hot path, network thread. Pings are answered right here to keep RTT measurements honest. */
        override fun onInputPacket(link: PeerLink, packet: ByteArray) {
            when (NetPacketCodec.peekType(packet)) {
                NetPacketCodec.TYPE_PING -> {
                    val ping = NetPacketCodec.decode(packet) as? NetPacket.Ping ?: return
                    link.sendInput(NetPacketCodec.encode(NetPacket.Pong(ping.seq, ping.timestampNanos)))
                }

                NetPacketCodec.TYPE_PONG -> {
                    val pong = NetPacketCodec.decode(packet) as? NetPacket.Pong ?: return
                    val rttMs = ((System.nanoTime() - pong.timestampNanos) / 1_000_000).toInt()
                    scope.launch { onRtt(link, rttMs) }
                }

                else -> {
                    val slot = slotById[link.remoteId] ?: return
                    inputListener?.invoke(slot, packet)
                }
            }
        }
    }

    /** Best explanation for a failed link, from this device's point of view. */
    private fun diagnose(link: PeerLink): String {
        val relayProblem = RelayDiagnostics.explain(IceConfigProvider.hasRelay(iceServers), link.relayAddressSeen, link.iceServerErrors)
        return when {
            relayProblem != null && relayOnly -> "Relay test failed on this device: $relayProblem"
            relayProblem != null -> "No direct route, and no relay: $relayProblem"
            else -> "This device reached the relay, so the problem is on the other device or its network."
        }
    }

    private suspend fun markStatus(link: PeerLink, status: PeerStatus) {
        if (peers[link.remoteId] !== link) return
        peerStatus[link.remoteId] = status
        if (status == PeerStatus.FAILED) peerDetail[link.remoteId] = diagnose(link)
        if (status == PeerStatus.CONNECTED && role == Role.HOST) {
            link.sendControl(encodeControl(snapshot()))
        }
        if (status == PeerStatus.FAILED && role == Role.HOST && phase == LobbyPhase.IN_GAME) {
            roster[link.remoteId]?.slot?.let { gameListener?.onPeerLeft(it) }
        }
        if (status == PeerStatus.FAILED && role == Role.JOINER) {
            fail("Couldn't connect to the host. ${diagnose(link)}")
            return
        }
        publish()
    }

    /**
     * Host: a joiner's message. Stamp it with the name and slot the room knows them by (whatever
     * the message claims), apply the rules, and pass it on to everyone else.
     * Joiner: a message the host relayed (only the host's link can reach us).
     */
    private fun onChatFromPeer(peerId: String, message: ControlMessage.Chat) {
        val text = ChatRules.sanitize(message.text) ?: return
        if (role == Role.HOST) {
            val sender = roster[peerId] ?: return
            if (!chatLimiter.allow(sender.slot, System.currentTimeMillis())) return
            addChatLine(sender.slot, sender.name, text, isLocal = false)
            val relayed = encodeControl(ControlMessage.Chat(text, sender.slot, sender.name))
            peers.forEach { (id, link) -> if (id != peerId) link.sendControl(relayed) }
        } else {
            if (peerId != hostIdSnapshot || message.fromSlot !in 1..4) return
            addChatLine(message.fromSlot, message.name.take(MAX_NAME_IN_CHAT), text, isLocal = false)
        }
    }

    private fun addChatLine(slot: Int, name: String, text: String, isLocal: Boolean) {
        val line = ChatLine(chatIds.incrementAndGet(), slot, name, text, System.currentTimeMillis(), isLocal)
        _chat.update { (it + line).takeLast(CHAT_HISTORY) }
    }

    private fun handleControl(message: ControlMessage) {
        when (message) {
            is ControlMessage.LobbySnapshot -> if (role == Role.JOINER) {
                netcode = message.settings
                val mySlot = me?.slot
                message.pings.forEach { (slot, ms) -> if (slot != mySlot) pings[slot] = ms }
                message.routes.forEach { (slot, name) ->
                    if (slot != mySlot) runCatching { ConnectionRoute.valueOf(name) }.getOrNull()?.let { routes[slot] = it }
                }
                publish()
            }

            is ControlMessage.StartGame -> if (role == Role.JOINER && phase == LobbyPhase.WAITING) {
                val rom = localRom ?: return
                netcode = message.settings
                createGameSession()
                phase = LobbyPhase.IN_GAME
                publish()
                _events.tryEmit(LobbyEvent.GameStarted(rom, netcode, me?.slot ?: return))
            }

            ControlMessage.Bye -> Unit // the server's PlayerLeft / RoomClosed follows and does the cleanup
            else -> Unit // in-game messages are routed in onControlMessage
        }
    }

    // ============================================================================ ping / latency

    private fun startPingLoop() {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                val now = System.nanoTime()
                peers.values.forEach { link ->
                    link.sendInput(NetPacketCodec.encode(NetPacket.Ping(pingSeq.incrementAndGet() and 0xFFFF, now)))
                    if (peerStatus[link.remoteId] == PeerStatus.CONNECTED) {
                        link.queryRoute { route -> if (route != null) scope.launch { onRoute(link, route) } }
                    }
                }
                if (role == Role.HOST && phase == LobbyPhase.WAITING) broadcastControl(snapshot())
                delay(PING_INTERVAL_MS)
            }
        }
    }

    private fun onRtt(link: PeerLink, rttMs: Int) {
        if (peers[link.remoteId] !== link) return
        val slot = if (role == Role.HOST) roster[link.remoteId]?.slot ?: return else me?.slot ?: return
        val previous = pings[slot]
        // Exponential moving average: steady number, still reacts within a few seconds.
        pings[slot] = if (previous == null) rttMs else (previous * 0.7 + rttMs * 0.3).roundToInt()

        if (role == Role.HOST && netcode.autoDelay && phase == LobbyPhase.WAITING) {
            netcode = netcode.copy(inputDelayFrames = autoDelay())
        }
        publish()
    }

    private fun onRoute(link: PeerLink, route: ConnectionRoute) {
        if (peers[link.remoteId] !== link) return
        val slot = if (role == Role.HOST) roster[link.remoteId]?.slot ?: return else me?.slot ?: return
        if (routes.put(slot, route) != route) publish()
    }

    private fun autoDelay(): Int = NetcodeSettings.recommendedDelay(pings.values.maxOrNull() ?: 0)

    // ================================================================================== helpers

    private fun sanitize(s: NetcodeSettings): NetcodeSettings {
        val mode = if (s.mode == NetcodeMode.ROLLBACK && !rollbackAllowed()) NetcodeMode.DELAY else s.mode
        return s.copy(
            mode = mode,
            inputDelayFrames = s.inputDelayFrames.coerceIn(NetcodeSettings.MIN_DELAY, NetcodeSettings.MAX_DELAY),
            maxRollbackFrames = s.maxRollbackFrames.coerceIn(1, 10),
        )
    }

    // Rollback isn't implemented in the engine yet; the lobby offers it once it is (N64 only).
    @Suppress("FunctionOnlyReturningConstant")
    private fun rollbackAllowed(): Boolean = false

    private fun snapshot() = ControlMessage.LobbySnapshot(netcode, pings.toMap(), routes.mapValues { it.value.name })

    private fun encodeControl(message: ControlMessage) = SignalJson.encodeToString(ControlMessage.serializer(), message)

    private fun broadcastControl(message: ControlMessage) {
        val text = encodeControl(message)
        peers.values.forEach { it.sendControl(text) }
    }

    private fun refreshSnapshots() {
        linkById = peers.toMap()
        slotById = roster.mapValues { it.value.slot }
        linkBySlot = peers.mapNotNull { (id, link) -> roster[id]?.slot?.let { it to link } }.toMap()
        hostIdSnapshot = hostId
        localSlotSnapshot = me?.slot ?: 0
    }

    private fun publish() {
        val local = me ?: return
        val currentGame = game ?: return
        val players = roster.values.sortedBy { it.slot }.map { p ->
            val status = when {
                p.id == local.id -> PeerStatus.CONNECTED
                role == Role.HOST || p.id == hostId -> peerStatus[p.id] ?: PeerStatus.CONNECTING
                else -> PeerStatus.CONNECTED // joiners reach each other through the host
            }
            LobbyPlayer(
                id = p.id,
                name = p.name,
                slot = p.slot,
                isHost = p.id == hostId,
                isLocal = p.id == local.id,
                status = status,
                pingMs = if (p.id == hostId) null else pings[p.slot],
                route = if (p.id == hostId) null else routes[p.slot],
                detail = if (status == PeerStatus.FAILED) peerDetail[p.id] else null,
            )
        }
        val othersConnected = players.filterNot { it.isLocal }.all { it.status == PeerStatus.CONNECTED }
        _state.value = LobbyState.InRoom(
            role = role,
            roomCode = roomCode,
            localSlot = local.slot,
            game = currentGame,
            rom = localRom,
            players = players,
            settings = netcode,
            phase = phase,
            rollbackAllowed = rollbackAllowed(),
            canStart = role == Role.HOST && phase == LobbyPhase.WAITING && players.size >= 2 && othersConnected,
        )
    }

    private companion object {
        const val PING_INTERVAL_MS = 1_000L
        const val CONNECT_TIMEOUT_MS = 25_000L
        const val CHAT_HISTORY = 100
        const val MAX_NAME_IN_CHAT = 24
        const val NO_RELAY_FOR_TEST =
            "\"Always use relay\" is on, but no relay is set up. Enter a relay login in Library ⋮ → Lobby server, " +
                "or turn the option off."

        /**
         * Free public MQTT brokers (secure WebSockets) carrying the encrypted lobby handshake.
         * All are used at once; any one of them working is enough.
         */
        val PUBLIC_BROKERS = listOf(
            "wss://broker.emqx.io:8084/mqtt",
            "wss://broker.hivemq.com:8884/mqtt",
            "wss://test.mosquitto.org:8081/mqtt",
        )
    }
}
