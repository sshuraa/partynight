package dev.partynight.protocol.lobby

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ErrorCode
import dev.partynight.protocol.IceServerConfig
import dev.partynight.protocol.PROTOCOL_VERSION
import dev.partynight.protocol.RoomCode
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalJson
import dev.partynight.protocol.mqtt.MqttClient
import dev.partynight.protocol.mqtt.MqttCodec
import dev.partynight.protocol.mqtt.MqttMessage
import dev.partynight.protocol.mqtt.MqttWireFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The built-in online lobby: no server of our own. The hosting phone runs the room ([RoomRegistry])
 * and every lobby message travels encrypted through free public MQTT brokers, on topics derived
 * from the room code (see [RoomKeys]). Only the handshake goes this way (a few KB per player);
 * gameplay then flows directly between phones over WebRTC.
 *
 * Reliability: public brokers promise nothing, so we connect to several at once, publish to all,
 * and drop duplicates. Disconnects are detected with MQTT "last will" messages.
 */
class MqttLobbyChannel(
    private val brokers: List<MqttWireFactory>,
    parentScope: CoroutineScope,
    private val joinTimeoutMs: Long = 12_000,
    private val connectTimeoutMs: Long = 7_000,
    /**
     * Host only: relay (TURN) servers handed to every joiner in their RoomJoined message, so friends
     * without a relay account can still connect through the host's. Travels encrypted like every
     * other lobby message.
     */
    private val sharedIceServers: List<IceServerConfig> = emptyList(),
) : SignalingChannel {

    override val description = "the online lobby"

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.IO)
    private val incoming = Channel<ServerMessage>(Channel.UNLIMITED)
    private val clientId = randomHex(8)
    private val seq = AtomicLong(1)
    private val seen = object : LinkedHashMap<String, Unit>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 4096
    }

    @Volatile private var keys: RoomKeys? = null
    @Volatile private var clients: List<MqttClient> = emptyList()
    private var joinTimer: Job? = null

    // Host role
    @Volatile private var registry: RoomRegistry? = null
    @Volatile private var room: Room? = null
    @Volatile private var hostMember: Member? = null
    private val remoteMembers = ConcurrentHashMap<String, Member>() // joiner clientId -> member

    override suspend fun connect() = Unit // brokers are contacted once the room code is known

    override fun messages(): Flow<ServerMessage> = incoming.receiveAsFlow()

    override suspend fun send(message: ClientMessage) {
        when (message) {
            is ClientMessage.CreateRoom -> createRoom(message)
            is ClientMessage.JoinRoom -> joinRoom(message)
            else -> if (registry != null) handleHostLocal(message) else publishToHost(message)
        }
    }

    override suspend fun close() {
        val k = keys
        if (k != null) {
            if (registry != null) {
                room?.let { r -> hostMember?.let { registry?.leave(r, it) } }
                publish(k.roomTopic, Envelope(clientId, seq.getAndIncrement(), server = ServerMessage.RoomClosed("The host closed the room")))
            } else {
                publish(k.hostTopic, Envelope(clientId, seq.getAndIncrement(), client = ClientMessage.Leave))
            }
        }
        clients.forEach { runCatching { it.disconnect() } }
        incoming.close()
        scope.cancel()
    }

    // ===================================================================================== host

    private suspend fun createRoom(message: ClientMessage.CreateRoom) {
        val code = RoomCode.generate()
        val k = withContext(Dispatchers.Default) { RoomKeys.derive(code) }
        keys = k
        // If the host's app vanishes, the brokers tell everyone the room is gone.
        val will = MqttCodec.Will(k.roomTopic, seal(k, k.roomTopic, Envelope(clientId, 0, server = ServerMessage.RoomClosed("The host disconnected"))))
        connectBrokers(will)
        subscribeAll(k.hostTopic)
        startReceiving()

        val reg = RoomRegistry(iceServersFor = { sharedIceServers }, maxRooms = 1)
        registry = reg
        when (val result = reg.create(message.playerName, message.game, { incoming.send(it) }, code)) {
            is JoinResult.Ok -> { room = result.room; hostMember = result.member }
            is JoinResult.Rejected -> incoming.send(ServerMessage.Error(result.code, result.message))
        }
    }

    /** Messages from joiners, arriving on the host topic. */
    private suspend fun handleFromJoiner(from: String, message: ClientMessage) {
        val reg = registry ?: return
        val r = room ?: return
        when (message) {
            is ClientMessage.JoinRoom -> {
                if (remoteMembers.containsKey(from)) return
                val sink = remoteSink(from)
                if (message.protocolVersion != PROTOCOL_VERSION) {
                    sink.send(ServerMessage.Error(ErrorCode.VERSION_MISMATCH, "Everyone needs the same version of the app"))
                    return
                }
                when (val result = reg.join(message.code, message.playerName, sink)) {
                    is JoinResult.Ok -> remoteMembers[from] = result.member
                    is JoinResult.Rejected -> sink.send(ServerMessage.Error(result.code, result.message))
                }
            }
            is ClientMessage.Relay -> remoteMembers[from]?.let { reg.relay(r, it, message.to, message.payload) }
            ClientMessage.Leave -> remoteMembers.remove(from)?.let { reg.leave(r, it) }
            else -> Unit
        }
    }

    /** The host's own lobby actions. */
    private suspend fun handleHostLocal(message: ClientMessage) {
        val reg = registry ?: return
        val r = room ?: return
        val me = hostMember ?: return
        when (message) {
            is ClientMessage.Relay -> reg.relay(r, me, message.to, message.payload)
            is ClientMessage.LockRoom -> reg.setLocked(r, me, message.locked)
            ClientMessage.Leave -> close()
            else -> Unit
        }
    }

    private fun remoteSink(joinerId: String) = MessageSink { msg ->
        val k = keys ?: return@MessageSink
        publish(k.clientTopic(joinerId), Envelope(clientId, seq.getAndIncrement(), server = msg))
    }

    // =================================================================================== joiner

    private suspend fun joinRoom(message: ClientMessage.JoinRoom) {
        val code = RoomCode.normalize(message.code)
        if (code == null) {
            incoming.send(ServerMessage.Error(ErrorCode.ROOM_NOT_FOUND, "That room code isn't valid"))
            return
        }
        val k = withContext(Dispatchers.Default) { RoomKeys.derive(code) }
        keys = k
        val will = MqttCodec.Will(k.hostTopic, seal(k, k.hostTopic, Envelope(clientId, 0, client = ClientMessage.Leave)))
        connectBrokers(will)
        subscribeAll(k.clientTopic(clientId))
        subscribeAll(k.roomTopic)
        startReceiving()
        publishToHost(message.copy(code = code))
        joinTimer = scope.launch {
            delay(joinTimeoutMs)
            incoming.send(
                ServerMessage.Error(
                    ErrorCode.ROOM_NOT_FOUND,
                    "No room ${RoomCode.format(code)} found. Check the code, and that the host's app is open.",
                ),
            )
        }
    }

    private suspend fun publishToHost(message: ClientMessage) {
        val k = keys ?: return
        publish(k.hostTopic, Envelope(clientId, seq.getAndIncrement(), client = message))
    }

    // ================================================================================ plumbing

    @Serializable
    private data class Envelope(
        val from: String,
        val seq: Long,
        val client: ClientMessage? = null,
        val server: ServerMessage? = null,
    )

    private suspend fun connectBrokers(will: MqttCodec.Will) {
        val connected = brokers.map { factory ->
            scope.async {
                withTimeoutOrNull(connectTimeoutMs) {
                    runCatching {
                        val client = MqttClient(factory.open(), scope, factory.name)
                        client.connect("pn$clientId", will)
                        client
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        if (connected.isEmpty()) throw IOException("Couldn't reach any online lobby service")
        clients = connected
        // When every broker connection is gone, the lobby is offline: end the message stream.
        scope.launch {
            connected.forEach { it.closed.await() }
            incoming.close()
        }
    }

    private suspend fun subscribeAll(topic: String) {
        val ok = clients.map { c -> scope.async { runCatching { c.subscribe(topic) }.isSuccess } }.awaitAll()
        if (ok.none { it }) throw IOException("Couldn't join the online lobby channel")
    }

    private fun startReceiving() {
        clients.forEach { client -> scope.launch { client.messages.collect { onMqttMessage(it) } } }
    }

    private suspend fun onMqttMessage(m: MqttMessage) {
        val k = keys ?: return
        val plain = k.open(m.topic, m.payload) ?: return // not for us (or tampered with)
        val envelope = runCatching {
            SignalJson.decodeFromString(Envelope.serializer(), plain.toString(Charsets.UTF_8))
        }.getOrNull() ?: return
        if (envelope.from == clientId) return
        // The same message arrives once per broker; seq 0 is reserved for idempotent last-will messages.
        if (envelope.seq != 0L && synchronized(seen) { seen.put("${envelope.from}:${envelope.seq}", Unit) != null }) return

        if (registry != null) {
            if (m.topic == k.hostTopic) envelope.client?.let { handleFromJoiner(envelope.from, it) }
        } else {
            val msg = envelope.server ?: return
            if (msg is ServerMessage.RoomJoined || msg is ServerMessage.Error) joinTimer?.cancel()
            incoming.send(msg)
        }
    }

    private suspend fun publish(topic: String, envelope: Envelope) {
        val k = keys ?: return
        val payload = seal(k, topic, envelope)
        clients.forEach { runCatching { it.publish(topic, payload) } }
    }

    private fun seal(k: RoomKeys, topic: String, envelope: Envelope): ByteArray =
        k.seal(topic, SignalJson.encodeToString(Envelope.serializer(), envelope).toByteArray(Charsets.UTF_8))

    private companion object {
        private val random = SecureRandom()
        fun randomHex(bytes: Int) = ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
