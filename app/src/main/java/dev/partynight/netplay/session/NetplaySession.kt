package dev.partynight.netplay.session

import dev.partynight.emulator.EmulatorControl
import dev.partynight.emulator.bridge.FrameSync
import dev.partynight.netplay.lobby.GameChannelListener
import dev.partynight.netplay.lobby.NetplayTransport
import dev.partynight.protocol.BlobCodec
import dev.partynight.protocol.ControlMessage
import dev.partynight.protocol.HOST_SLOT
import dev.partynight.protocol.MAX_PLAYERS
import dev.partynight.protocol.NetPacket
import dev.partynight.protocol.NetPacketCodec
import dev.partynight.protocol.PadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The netplay engine: delay-based lockstep with the host as the authority.
 *
 * Every peer runs the same emulator, from the same start state, with the same inputs on the same
 * frame, so every screen shows the same game. Per frame:
 *
 *   1. A peer samples its local pad at frame f and schedules it for frame f + D (input delay).
 *   2. Joiners send their scheduled inputs to the host (unreliable channel, last ~32 frames
 *      repeated in every packet so a lost packet costs nothing).
 *   3. The host "confirms" frame f once it has every active player's input for f, and streams the
 *      confirmed rows (4 pads per frame) to all joiners the same way.
 *   4. Each emulator runs frame f only when f is confirmed, otherwise it waits (the UI shows who).
 *
 * D must cover a full round trip (joiner -> host -> joiner), see NetcodeSettings.recommendedDelay.
 *
 * Start: the host sends its battery save to every joiner (so all games boot identically); frame 0
 * is confirmed only after every joiner has applied it.
 * Pause: the host stops confirming frames past the last one it already sent, so every peer runs
 * up to exactly that frame and waits there; resuming just lets confirmations flow again.
 * Desync: every 120 frames peers compare a RAM hash. On a mismatch the host freezes the timeline,
 * captures a save state, ships it to joiners, and everyone continues from that frame. If that keeps
 * happening (some games write GPU output into RAM, which can differ slightly between GPUs without the
 * game itself drifting), automatic checks pause after [MAX_AUTO_RESYNCS] and the host can still
 * re-sync by hand ([resyncNow]).
 * Boot files: for GameCube the host sends its memory card and clock *before* anyone boots
 * ([sendBootFiles] / [awaitBootFiles]); battery saves (N64) still go over SAVE_RAM after boot.
 *
 * Threads: [onFrame]/[onStateCaptured] run on the emulation thread; network callbacks on WebRTC
 * threads; blob transfers in coroutines. Shared state is guarded by [lock].
 */
class NetplaySession(
    private val transport: NetplayTransport,
    val localSlot: Int,
    val isHost: Boolean,
    activeSlots: Set<Int>,
    val inputDelay: Int,
    private val scope: CoroutineScope,
) : FrameSync, GameChannelListener {

    sealed interface Phase {
        data object SyncingSave : Phase
        data object Running : Phase
        data object Resyncing : Phase
        data class Ended(val reason: String) : Phase
    }

    data class Status(
        val phase: Phase,
        /** Host only: players whose input is holding everyone up (empty when not stalled). */
        val waitingFor: Set<Int> = emptySet(),
        val stalled: Boolean = false,
        val resyncs: Int = 0,
        val leftPlayers: Set<Int> = emptySet(),
        /** The host paused the game for everyone. */
        val paused: Boolean = false,
        /** Host only: automatic desync checks stopped after repeated re-syncs (manual re-sync still works). */
        val syncChecksPaused: Boolean = false,
    )

    private val _status = MutableStateFlow(Status(Phase.SyncingSave))
    val status: StateFlow<Status> = _status.asStateFlow()

    private val lock = ReentrantLock()
    private val confirmedChanged = lock.newCondition()

    // ---- Everything below is guarded by [lock] ----
    private val active = activeSlots.toMutableSet()
    private val left = mutableSetOf<Int>()

    /** The confirmed timeline (identical on every peer): 4 packed pads per frame. */
    private val confirmedPads = LongArray(RING * MAX_PLAYERS)
    private val confirmedTag = LongArray(RING) { -1 }
    /** Highest frame such that every frame up to it is confirmed (and known locally). */
    private var confirmedUpTo = -1L

    /** Host: every player's scheduled inputs. Joiner: only its own (slot = localSlot). */
    private val slotPads = Array(MAX_PLAYERS + 1) { LongArray(RING) }
    private val slotTag = Array(MAX_PLAYERS + 1) { LongArray(RING) { -1 } }
    private var lastScheduled = -1L

    /** Host: highest contiguous confirmed frame each joiner has acknowledged. */
    private val joinerAck = LongArray(MAX_PLAYERS + 1) { -1 }

    private var lastSampledFrame = -1L
    private var nextFrameToRun = 0L
    private var started = false        // host: start barrier passed
    private var resyncing = false
    private var pendingCapture = -1L   // host: frame at which to capture a state
    private var confirmLimit = Long.MAX_VALUE
    private var ended = false
    private var stallSinceNanos = 0L
    private var resyncCount = 0
    private var lastAppliedStateFrame = -1L // joiner: newest resync state applied
    private var paused = false              // host: paused for everyone; joiner: what the host announced
    private var pauseLimit = Long.MAX_VALUE // host: no confirmations past this frame while paused
    private val autoResyncTimes = ArrayDeque<Long>() // host: when recent automatic re-syncs started
    private var syncChecksPaused = false

    private val localHashes = HashMap<Long, Long>()                  // frame -> our hash
    private val remoteHashes = HashMap<Long, MutableMap<Int, Long>>() // host: frame -> slot -> hash

    // ---- Not guarded by [lock] ----
    @Volatile private var localPad = 0L
    private val emulator = CompletableDeferred<EmulatorControl>()
    private val nextBlobId = AtomicInteger(1)
    private val pendingAcks = mutableMapOf<Int, CompletableDeferred<Unit>>() // blobId -> ack (guarded by itself)
    private val blobReceiver = BlobCodec.Receiver(::onBlobReceived) { end("Transfer from the host failed: $it") }
    private val bootFiles = CompletableDeferred<ByteArray>()          // joiner: what the host sent before boot
    @Volatile private var bootFilesSending: kotlinx.coroutines.Job? = null // host: transfer in flight

    init {
        // Before the first frame runs, frames < D have no inputs scheduled: they're neutral for all.
        transport.setGameListener(this)
        transport.setInputListener(::onInputPacket)
    }

    // ============================================================================ public API

    /** Called once the emulator exists. Host: kicks off the save-data barrier. */
    fun attachEmulator(control: EmulatorControl) {
        emulator.complete(control)
        if (!isHost) return
        scope.launch(Dispatchers.IO) {
            if (!control.awaitLoaded()) return@launch end("The game failed to start")
            // One transfer at a time per joiner: the boot files (if any) finish before the save goes.
            bootFilesSending?.join()
            val save = control.readSaveRam() ?: ByteArray(0)
            val joiners = lock.withLock { active - localSlot }
            val ok = joiners.all { sendBlobAndAwaitAck(it, BlobCodec.Kind.SAVE_RAM, save, 0) }
            if (!ok) return@launch end("A player didn't finish loading")
            val outgoing = lock.withLock {
                started = true
                tryAdvanceLocked()
                collectHostSendsLocked()
            }
            outgoing.forEach { it() }
            setPhase(Phase.Running)
        }
    }

    /**
     * Host only: pause or resume the game for everyone. Frames already confirmed (and possibly
     * already sent) still run everywhere, so all peers stop on the same frame.
     */
    fun setPausedForEveryone(pause: Boolean) {
        if (!isHost) return
        val outgoing = lock.withLock {
            if (ended || paused == pause) return
            paused = pause
            val sends = (active - localSlot).map { slot -> { transport.sendControlTo(slot, ControlMessage.Pause(pause)) } }
            if (pause) {
                pauseLimit = confirmedUpTo
                sends
            } else {
                pauseLimit = Long.MAX_VALUE
                tryAdvanceLocked()
                confirmedChanged.signalAll()
                sends + collectHostSendsLocked()
            }
        }
        outgoing.forEach { it() }
        _status.value = _status.value.copy(paused = pause, stalled = false, waitingFor = emptySet())
    }

    /**
     * Host only: files every joiner needs before booting (see BlobCodec.Kind.BOOT_FILES). Call before
     * [attachEmulator]; it doesn't wait for the transfer, the save-data barrier after boot does.
     */
    fun sendBootFiles(data: ByteArray) {
        if (!isHost) return
        bootFilesSending = scope.launch(Dispatchers.IO) {
            val joiners = lock.withLock { active - localSlot }
            val ok = joiners.all { sendBlobAndAwaitAck(it, BlobCodec.Kind.BOOT_FILES, data, 0) }
            if (!ok) end("A player didn't receive the memory card")
        }
    }

    /** Joiner only: waits for the host's boot files. Null on timeout or if the session ended. */
    suspend fun awaitBootFiles(timeoutMs: Long = BOOT_FILES_TIMEOUT_MS): ByteArray? =
        if (isHost) null else withTimeoutOrNull(timeoutMs) { runCatching { bootFiles.await() }.getOrNull() }

    /** Host only: re-sync everyone to the host's state now (the "Re-sync" menu button). */
    fun resyncNow() {
        if (!isHost) return
        val outgoing = lock.withLock { startResyncLocked() }
        outgoing.forEach { it() }
    }

    fun setLocalPad(pad: PadState) {
        localPad = pad.pack()
    }

    fun end(reason: String) {
        lock.withLock {
            if (ended) return
            ended = true
            confirmedChanged.signalAll()
        }
        synchronized(pendingAcks) { pendingAcks.values.forEach { it.cancel() } }
        bootFiles.cancel()
        transport.setInputListener(null)
        transport.setGameListener(null)
        _status.value = _status.value.copy(phase = Phase.Ended(reason), stalled = false, waitingFor = emptySet())
    }

    // ================================================================== FrameSync (emu thread)

    override fun onFrame(frame: Long, ramHash: Long, pads: LongArray): Int {
        val outgoing: List<() -> Unit>
        var result: Int
        lock.lock()
        try {
            if (ended) return FrameSync.WAIT
            val sends = ArrayList<() -> Unit>()
            if (frame > lastSampledFrame) { // first call for this frame: sample input exactly once
                lastSampledFrame = frame
                scheduleLocalLocked(frame + inputDelay, localPad)
                if (ramHash != 0L) onLocalHashLocked(frame, ramHash, sends)
            }
            if (isHost && pendingCapture == frame) {
                pendingCapture = -1
                result = FrameSync.CAPTURE_STATE
            } else {
                result = waitAndReadLocked(frame, pads)
                sends += if (isHost) collectHostSendsLocked() else collectJoinerSendsLocked()
            }
            outgoing = sends
        } finally {
            lock.unlock()
        }
        outgoing.forEach { it() }
        publishStatus()
        return result
    }

    /** Waits briefly for [frame]'s confirmed inputs; the emulator asks again on WAIT. */
    private fun waitAndReadLocked(frame: Long, pads: LongArray): Int {
        if (isHost) tryAdvanceLocked()
        var remaining = TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
        while (!canRunLocked(frame) && remaining > 0 && !ended) remaining = confirmedChanged.awaitNanos(remaining)
        return if (canRunLocked(frame)) {
            val base = (frame % RING).toInt() * MAX_PLAYERS
            for (i in 0 until MAX_PLAYERS) pads[i] = confirmedPads[base + i]
            nextFrameToRun = frame + 1
            stallSinceNanos = 0
            FrameSync.CONTINUE
        } else {
            if (stallSinceNanos == 0L) stallSinceNanos = System.nanoTime()
            FrameSync.WAIT
        }
    }

    override fun onStateCaptured(frame: Long, state: ByteArray) {
        // Host, during a resync: ship the state to every joiner, then unfreeze the timeline.
        scope.launch(Dispatchers.IO) {
            val joiners = lock.withLock { active - localSlot }
            val ok = joiners.all { sendBlobAndAwaitAck(it, BlobCodec.Kind.SAVE_STATE, state, frame) }
            if (!ok) return@launch end("Re-sync failed: a player didn't receive the game state")
            val outgoing = lock.withLock {
                resyncing = false
                confirmLimit = Long.MAX_VALUE
                localHashes.clear()
                remoteHashes.clear()
                resyncCount++
                tryAdvanceLocked()
                confirmedChanged.signalAll()
                collectHostSendsLocked()
            }
            outgoing.forEach { it() }
            setPhase(Phase.Running)
        }
    }

    // =========================================================================== network in

    fun onInputPacket(fromSlot: Int, bytes: ByteArray) {
        val packet = NetPacketCodec.decode(bytes) ?: return
        val outgoing: List<() -> Unit> = lock.withLock {
            if (ended) return
            when (packet) {
                is NetPacket.LocalInputs -> {
                    if (!isHost || fromSlot !in active || packet.slot != fromSlot) return
                    joinerAck[fromSlot] = maxOf(joinerAck[fromSlot], packet.ackFrame.toLong())
                    packet.inputs.forEachIndexed { i, pad ->
                        val f = packet.startFrame.toLong() + i
                        if (f > confirmedUpTo && f < confirmedUpTo + RING) {
                            slotPads[fromSlot][(f % RING).toInt()] = pad.pack()
                            slotTag[fromSlot][(f % RING).toInt()] = f
                        }
                    }
                    tryAdvanceLocked()
                    listOfNotNull(confirmedPacketLocked(fromSlot))
                }
                is NetPacket.ConfirmedInputs -> {
                    if (isHost || fromSlot != HOST_SLOT || packet.playerCount != MAX_PLAYERS) return
                    packet.frames.forEachIndexed { i, row ->
                        val f = packet.startFrame.toLong() + i
                        if (f > confirmedUpTo - RING / 2 && f < confirmedUpTo + RING / 2) storeConfirmedLocked(f, row)
                    }
                    while (confirmedTag[((confirmedUpTo + 1) % RING).toInt()] == confirmedUpTo + 1) confirmedUpTo++
                    confirmedChanged.signalAll()
                    emptyList()
                }
                else -> emptyList()
            }
        }
        outgoing.forEach { it() }
    }

    override fun onControl(fromSlot: Int, message: ControlMessage) {
        when (message) {
            is ControlMessage.BlobAck -> if (isHost) synchronized(pendingAcks) { pendingAcks.remove(message.blobId) }?.complete(Unit)
            is ControlMessage.DesyncCheck -> if (isHost) {
                val outgoing = lock.withLock {
                    if (message.epoch != resyncCount || resyncing) return
                    remoteHashes.getOrPut(message.frame) { mutableMapOf() }[fromSlot] = message.hash
                    compareHashesLocked(message.frame)
                }
                outgoing.forEach { it() }
            }
            is ControlMessage.Pause -> if (!isHost && fromSlot == HOST_SLOT) {
                lock.withLock { if (ended) return; paused = message.paused }
                _status.value = _status.value.copy(paused = message.paused, stalled = false, waitingFor = emptySet())
            }
            is ControlMessage.ResyncBegin -> if (!isHost) {
                // The state travels on another channel and may already have been applied.
                val stale = lock.withLock {
                    if (message.frame <= lastAppliedStateFrame) true else { resyncing = true; false }
                }
                if (!stale) setPhase(Phase.Resyncing)
            }
            else -> Unit
        }
    }

    override fun onBulk(fromSlot: Int, message: ByteArray) {
        if (isHost || fromSlot != HOST_SLOT) return
        synchronized(blobReceiver) { blobReceiver.feed(message) }
    }

    override fun onPeerLeft(slot: Int) {
        if (slot == HOST_SLOT && !isHost) return end("The host left the game")
        val outgoing = lock.withLock {
            if (!active.remove(slot)) return
            left += slot
            // Their input is neutral from now on; the host decides this, so every peer agrees.
            tryAdvanceLocked()
            confirmedChanged.signalAll()
            collectHostSendsLocked()
        }
        outgoing.forEach { it() }
        _status.value = _status.value.copy(leftPlayers = lock.withLock { left.toSet() })
    }

    override fun onSessionEnded(reason: String) = end(reason)

    // ============================================================================ internals

    private fun canRunLocked(frame: Long): Boolean =
        !resyncing && confirmedTag[(frame % RING).toInt()] == frame

    private fun scheduleLocalLocked(target: Long, pad: Long) {
        val idx = (target % RING).toInt()
        slotPads[localSlot][idx] = pad
        slotTag[localSlot][idx] = target
        lastScheduled = maxOf(lastScheduled, target)
    }

    private fun storeConfirmedLocked(frame: Long, row: List<PadState>) {
        val base = (frame % RING).toInt() * MAX_PLAYERS
        for (i in 0 until MAX_PLAYERS) confirmedPads[base + i] = row[i].pack()
        confirmedTag[(frame % RING).toInt()] = frame
    }

    /** Host: confirm as many consecutive frames as every active player has provided input for. */
    private fun tryAdvanceLocked() {
        if (!isHost || !started) return
        var advanced = false
        while (true) {
            val f = confirmedUpTo + 1
            if (f > confirmLimit || f > pauseLimit) break
            val idx = (f % RING).toInt()
            var complete = true
            for (slot in 1..MAX_PLAYERS) {
                if (slot in active && f >= inputDelay && slotTag[slot][idx] != f) { complete = false; break }
            }
            if (!complete) break
            val base = idx * MAX_PLAYERS
            for (slot in 1..MAX_PLAYERS) {
                confirmedPads[base + slot - 1] = if (slot in active && f >= inputDelay) slotPads[slot][idx] else 0L
            }
            confirmedTag[idx] = f
            confirmedUpTo = f
            advanced = true
        }
        if (advanced) confirmedChanged.signalAll()
    }

    /** Host: one confirmed-inputs packet per active joiner (resends whatever they haven't acked). */
    private fun collectHostSendsLocked(): List<() -> Unit> =
        (active - localSlot).mapNotNull { confirmedPacketLocked(it) }

    private fun confirmedPacketLocked(slot: Int): (() -> Unit)? {
        val from = maxOf(joinerAck[slot] + 1, confirmedUpTo - RING / 2)
        val to = minOf(confirmedUpTo, from + NetPacketCodec.MAX_FRAMES_PER_PACKET - 1)
        if (from > to || from < 0) return null
        val frames = (from..to).map { f ->
            val base = (f % RING).toInt() * MAX_PLAYERS
            List(MAX_PLAYERS) { PadState.unpack(confirmedPads[base + it]) }
        }
        val bytes = NetPacketCodec.encode(NetPacket.ConfirmedInputs(from.toInt(), MAX_PLAYERS, frames))
        return { transport.sendToSlot(slot, bytes) }
    }

    /** Joiner: our scheduled inputs the host hasn't confirmed yet (oldest first), plus our ack. */
    private fun collectJoinerSendsLocked(): List<() -> Unit> {
        val from = maxOf(confirmedUpTo + 1, inputDelay.toLong())
        val to = minOf(lastScheduled, from + NetPacketCodec.MAX_FRAMES_PER_PACKET - 1)
        if (from > to) return emptyList()
        val inputs = (from..to).map { f ->
            val idx = (f % RING).toInt()
            PadState.unpack(if (slotTag[localSlot][idx] == f) slotPads[localSlot][idx] else 0L)
        }
        val bytes = NetPacketCodec.encode(
            NetPacket.LocalInputs(localSlot, confirmedUpTo.toInt(), from.toInt(), inputs),
        )
        return listOf { transport.sendToHost(bytes) }
    }

    private fun onLocalHashLocked(frame: Long, hash: Long, sends: MutableList<() -> Unit>) {
        if (resyncing) return
        if (!isHost) {
            val epoch = resyncCount
            sends += { transport.sendControlTo(HOST_SLOT, ControlMessage.DesyncCheck(frame, hash, epoch)) }
            return
        }
        localHashes[frame] = hash
        sends += compareHashesLocked(frame)
        // Forget old entries.
        localHashes.keys.removeAll { it < frame - 10 * HASH_KEEP_FRAMES }
        remoteHashes.keys.removeAll { it < frame - 10 * HASH_KEEP_FRAMES }
    }

    /** Host: compare our RAM hash for [frame] with every joiner's that has arrived. */
    private fun compareHashesLocked(frame: Long): List<() -> Unit> {
        if (syncChecksPaused) return emptyList()
        val ours = localHashes[frame] ?: return emptyList()
        val theirs = remoteHashes[frame] ?: return emptyList()
        if (theirs.values.all { it == ours }) return emptyList()
        val now = System.nanoTime()
        while (autoResyncTimes.isNotEmpty() && now - autoResyncTimes.first() > AUTO_RESYNC_WINDOW_NANOS) autoResyncTimes.removeFirst()
        if (autoResyncTimes.size >= MAX_AUTO_RESYNCS) {
            // Mismatches keep coming right after repairs: most likely harmless GPU output in RAM that
            // differs between GPUs, not the game drifting. Stop interrupting play; manual re-sync stays.
            syncChecksPaused = true
            _status.value = _status.value.copy(syncChecksPaused = true)
            return emptyList()
        }
        val wasResyncing = resyncing
        val sends = startResyncLocked()
        if (!wasResyncing && resyncing) autoResyncTimes.addLast(now)
        return sends
    }

    private fun startResyncLocked(): List<() -> Unit> {
        if (resyncing || !started || ended) return emptyList()
        resyncing = true
        val frame = nextFrameToRun
        pendingCapture = frame
        confirmLimit = confirmedUpTo // freeze: nobody runs past what's already confirmed
        val joiners = active - localSlot
        _status.value = _status.value.copy(phase = Phase.Resyncing)
        return joiners.map { slot -> { transport.sendControlTo(slot, ControlMessage.ResyncBegin(frame)) } }
    }

    /** Joiner: the host's save data or a resync state arrived. */
    private fun onBlobReceived(header: BlobCodec.Header, data: ByteArray) {
        if (header.kind == BlobCodec.Kind.BOOT_FILES) {
            // Arrives before our emulator exists: hand it over and confirm right away.
            bootFiles.complete(data)
            transport.sendControlTo(HOST_SLOT, ControlMessage.BlobAck(header.id))
            return
        }
        scope.launch(Dispatchers.IO) {
            val control = emulator.await()
            if (!control.awaitLoaded()) return@launch end("The game failed to start")
            val ok = when (header.kind) {
                BlobCodec.Kind.SAVE_RAM -> control.writeSaveRam(data).also { if (it) setPhase(Phase.Running) }
                BlobCodec.Kind.SAVE_STATE -> control.loadStateAt(data, header.frame).also { applied ->
                    if (applied) {
                        lock.withLock {
                            resyncing = false
                            lastAppliedStateFrame = header.frame
                            localHashes.clear()
                            resyncCount++
                            confirmedChanged.signalAll()
                        }
                        setPhase(Phase.Running)
                    }
                }
                BlobCodec.Kind.BOOT_FILES -> true // handled above
            }
            if (ok) transport.sendControlTo(HOST_SLOT, ControlMessage.BlobAck(header.id))
            else end("Couldn't apply the game data from the host")
        }
    }

    /** Host: stream a blob to one joiner with flow control and wait for its acknowledgement. */
    private suspend fun sendBlobAndAwaitAck(slot: Int, kind: BlobCodec.Kind, data: ByteArray, frame: Long): Boolean {
        val id = nextBlobId.getAndIncrement()
        val ack = CompletableDeferred<Unit>()
        synchronized(pendingAcks) { pendingAcks[id] = ack }
        for (message in BlobCodec.encode(id, kind, frame, data)) {
            var attempts = 0
            while (transport.bulkBufferedBytes(slot) > BULK_HIGH_WATER || !transport.sendBulkTo(slot, message)) {
                if (lock.withLock { ended || slot !in active }) return slot !in active
                if (++attempts > 2_000) return false // ~10 s without progress
                delay(5)
            }
        }
        return withTimeoutOrNull(BLOB_ACK_TIMEOUT_MS) {
            // A player who leaves mid-transfer shouldn't block everyone else.
            while (!ack.isCompleted) {
                if (lock.withLock { slot !in active }) return@withTimeoutOrNull
                delay(20)
            }
        } != null || lock.withLock { slot !in active }
    }

    private fun setPhase(phase: Phase) {
        if (_status.value.phase is Phase.Ended) return
        _status.value = _status.value.copy(phase = phase)
    }

    private fun publishStatus() {
        val snapshot = lock.withLock {
            // Standing still because of a pause isn't a stall: nobody is "holding everyone up".
            val stalled = !paused && stallSinceNanos != 0L && System.nanoTime() - stallSinceNanos > STALL_NOTICE_NANOS
            val waiting = if (stalled && isHost && started && !resyncing) {
                val f = confirmedUpTo + 1
                active.filter { it != localSlot && f >= inputDelay && slotTag[it][(f % RING).toInt()] != f }.toSet()
            } else emptySet()
            Triple(stalled, waiting, resyncCount)
        }
        val current = _status.value
        if (current.phase is Phase.Ended) return
        val updated = current.copy(stalled = snapshot.first, waitingFor = snapshot.second, resyncs = snapshot.third)
        if (updated != current) _status.value = updated
    }

    internal companion object {
        /** Frames of history kept (~17 s). Peers can never drift further apart than D frames. */
        const val RING = 1024
        const val WAIT_MS = 12L
        const val HASH_KEEP_FRAMES = 120L
        const val BULK_HIGH_WATER = 1L shl 20 // 1 MB queued on the bulk channel
        const val BLOB_ACK_TIMEOUT_MS = 60_000L
        const val BOOT_FILES_TIMEOUT_MS = 60_000L
        const val MAX_AUTO_RESYNCS = 3
        val AUTO_RESYNC_WINDOW_NANOS = TimeUnit.MINUTES.toNanos(5)
        val STALL_NOTICE_NANOS = TimeUnit.MILLISECONDS.toNanos(300)
    }
}
