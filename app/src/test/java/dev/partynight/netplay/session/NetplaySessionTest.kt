package dev.partynight.netplay.session

import dev.partynight.emulator.EmulatorControl
import dev.partynight.emulator.bridge.FrameSync
import dev.partynight.netplay.lobby.GameChannelListener
import dev.partynight.netplay.lobby.NetplayTransport
import dev.partynight.protocol.ControlMessage
import dev.partynight.protocol.HOST_SLOT
import dev.partynight.protocol.PadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * End-to-end simulation of the netplay engine: real NetplaySession instances, fake deterministic
 * "emulators" on their own threads, and a fake network with loss, jitter and reordering.
 * The core property: every peer computes the identical state on every frame.
 */
class NetplaySessionTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val net = FakeNetwork(lossRate = 0.15, minLatencyMs = 3, maxLatencyMs = 25, seed = 42)

    @After
    fun tearDown() {
        scope.cancel()
        net.shutdown()
    }

    @Test
    fun threePlayersStayInLockstepOverALossyNetwork() {
        val peers = createPeers(slots = listOf(1, 2, 3), delay = 3)
        runAll(peers, frames = 600)

        assertIdenticalHistories(peers, 0 until 600)
        // Every player's real input was used on every peer, D frames after it was pressed.
        val host = peers.first()
        for (frame in 3 until 600L) {
            for (p in peers) {
                assertEquals("slot ${p.slot} input at frame $frame", inputFor(p.slot, frame - 3), host.emu.appliedPads[frame]!![p.slot - 1])
            }
            assertEquals("empty slot 4 stays neutral", 0L, host.emu.appliedPads[frame]!![3])
        }
        peers.forEach { assertEquals(0, it.session.status.value.resyncs) }
    }

    @Test
    fun joinersBootWithTheHostsSaveData() {
        val peers = createPeers(slots = listOf(1, 2), delay = 2)
        runAll(peers, frames = 120)
        // Each fake emulator folds its save RAM into the state at frame 0; differing saves would desync.
        assertTrue(peers[1].emu.saveRam.contentEquals(peers[0].emu.saveRam))
        assertIdenticalHistories(peers, 0 until 120)
    }

    @Test
    fun desyncIsDetectedAndRepairedWithAStateTransfer() {
        val peers = createPeers(slots = listOf(1, 2, 3), delay = 3)
        peers[2].emu.corruptAtFrame = 250 // player 3's emulator silently drifts
        runAll(peers, frames = 900)

        peers.forEach { assertTrue("resync on slot ${it.slot}", it.session.status.value.resyncs >= 1) }
        // After the repair (hash check at frame 360 at the latest), everyone agrees again.
        assertIdenticalHistories(peers, 500 until 900)
    }

    @Test
    fun aPlayerLeavingDoesNotStallTheOthers() {
        val peers = createPeers(slots = listOf(1, 2, 3), delay = 3)
        peers[2].emu.stopAtFrame = 200
        peers[2].emu.onStopped = { peers.forEach { p -> if (p.slot != 3) p.session.onPeerLeft(3) } }
        runAll(peers.take(2), frames = 600, alsoStart = listOf(peers[2]))

        assertIdenticalHistories(peers.take(2), 0 until 600)
        assertEquals(0L, peers[0].emu.appliedPads[599]!![2]) // slot 3 neutral after leaving
        assertTrue(3 in peers[0].session.status.value.leftPlayers)
    }

    @Test
    fun hostPauseStopsEveryoneOnTheSameFrameAndResumingStaysInSync() {
        val peers = createPeers(slots = listOf(1, 2, 3), delay = 3)
        val host = peers.first()
        peers.forEach { it.session.attachEmulator(it.emu) }
        peers.forEach { it.emu.start(700) }

        waitUntil("everyone past frame 200") { peers.all { it.emu.frame >= 200 } }
        host.session.setPausedForEveryone(true)

        waitUntil("everyone stopped on one frame") {
            peers.map { it.emu.frame }.distinct().size == 1 && peers.drop(1).all { it.session.status.value.paused }
        }
        val stoppedAt = peers.map { it.emu.frame }
        Thread.sleep(600) // longer than the "stalled" notice: a pause must not look like a stall
        assertEquals("nobody advanced while paused", stoppedAt, peers.map { it.emu.frame })
        assertTrue("stopped mid-game, not at the end", stoppedAt.first() < 650)
        peers.forEach {
            assertTrue("slot ${it.slot} reports paused", it.session.status.value.paused)
            assertFalse("slot ${it.slot} doesn't call it a stall", it.session.status.value.stalled)
        }

        host.session.setPausedForEveryone(false)
        peers.forEach { assertTrue("slot ${it.slot} finished after resuming", it.emu.join(60_000)) }
        assertIdenticalHistories(peers, 0 until 700)
        peers.forEach { assertFalse(it.session.status.value.paused) }
    }

    @Test
    fun onlyTheHostCanPause() {
        val peers = createPeers(slots = listOf(1, 2), delay = 2)
        peers[1].session.setPausedForEveryone(true) // a joiner trying: ignored
        peers[0].session.onControl(2, ControlMessage.Pause(true)) // a joiner's message to the host: ignored
        runAll(peers, frames = 300)
        assertIdenticalHistories(peers, 0 until 300)
        peers.forEach { assertFalse(it.session.status.value.paused) }
    }

    @Test
    fun repeatedFalseAlarmsPauseAutomaticChecksButManualResyncStillRepairs() {
        val peers = createPeers(slots = listOf(1, 2), delay = 2)
        val host = peers.first()
        // Player 2's "GPU" keeps writing slightly different pixels into RAM: every repair is undone.
        peers[1].emu.corruptEvery = 130
        peers.forEach { it.session.attachEmulator(it.emu) }
        peers.forEach { it.emu.start(3_000) }

        waitUntil("automatic checks pause", timeoutMs = 60_000) { host.session.status.value.syncChecksPaused }
        val autoResyncs = host.session.status.value.resyncs
        assertEquals("stops after the limit", NetplaySession.MAX_AUTO_RESYNCS, autoResyncs)

        // The host can still repair by hand.
        peers[1].emu.corruptEvery = 0
        host.session.resyncNow()
        waitUntil("manual resync applied") { peers.all { it.session.status.value.resyncs == autoResyncs + 1 } }
        peers.forEach { assertTrue("slot ${it.slot} finished", it.emu.join(60_000)) }
        val from = peers.maxOf { it.emu.lastStateLoadFrame } + 1
        assertIdenticalHistories(peers, from until 3_000L)
        assertFalse("joiners never show the host-only notice", peers[1].session.status.value.syncChecksPaused)
    }

    @Test
    fun joinersReceiveBootFilesBeforeBooting() {
        val peers = createPeers(slots = listOf(1, 2, 3), delay = 2)
        val card = ByteArray(300_000) { (it * 31 % 251).toByte() } // ~a memory card folder, zipped
        peers[0].session.sendBootFiles(card)
        val received = peers.drop(1).map { p ->
            java.util.concurrent.CompletableFuture.supplyAsync { kotlinx.coroutines.runBlocking { p.session.awaitBootFiles(30_000) } }
        }.map { it.get(40, TimeUnit.SECONDS) }
        received.forEach { assertTrue("joiner got the exact bytes", it != null && it.contentEquals(card)) }
        // Booting afterwards works as usual (save-data barrier follows the boot files).
        runAll(peers, frames = 200)
        assertIdenticalHistories(peers, 0 until 200)
    }

    private fun waitUntil(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            assertTrue("timed out waiting: $what", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
    }

    // ------------------------------------------------------------------------------ harness

    private class Peer(val slot: Int, val session: NetplaySession, val emu: FakeEmulator)

    private fun createPeers(slots: List<Int>, delay: Int): List<Peer> = slots.map { slot ->
        val transport = net.transportFor(slot)
        val session = NetplaySession(transport, slot, slot == HOST_SLOT, slots.toSet(), delay, scope)
        val save = ByteArray(512) { if (slot == HOST_SLOT) (it * 7).toByte() else 0 } // only the host has a save
        Peer(slot, session, FakeEmulator(slot, session, save))
    }

    private fun runAll(peers: List<Peer>, frames: Long, alsoStart: List<Peer> = emptyList()) {
        (peers + alsoStart).forEach { it.session.attachEmulator(it.emu) }
        (peers + alsoStart).forEach { it.emu.start(frames) }
        peers.forEach { assertTrue("slot ${it.slot} reached frame $frames", it.emu.join(60_000)) }
        alsoStart.forEach { it.emu.join(5_000) }
    }

    private fun assertIdenticalHistories(peers: List<Peer>, frames: LongRange) {
        val reference = peers.first().emu.history
        for (frame in frames) {
            val expected = reference[frame]
            for (p in peers.drop(1)) assertEquals("state of slot ${p.slot} at frame $frame", expected, p.emu.history[frame])
        }
    }

    private fun assertIdenticalHistories(peers: List<Peer>, frames: IntRange) =
        assertIdenticalHistories(peers, frames.first.toLong()..frames.last.toLong())

    companion object {
        /** What player [slot] is pressing at [frame] (varied, so mistakes show up). */
        fun inputFor(slot: Int, frame: Long): Long =
            PadState(buttons = ((frame * 31 + slot * 977) and 0xFFFF).toInt(), stickX = ((frame + slot) % 200 - 100).toInt()).pack()
    }

    /**
     * Stand-in for the native emulator: runs frames on its own thread, asks the engine for inputs
     * exactly like emulator_runtime.cpp does, and evolves a 64-bit "game state" deterministically.
     */
    private class FakeEmulator(val slot: Int, val sync: FrameSync, var saveRam: ByteArray) : EmulatorControl {
        val history = ConcurrentHashMap<Long, Long>()        // frame -> state before running it
        val appliedPads = ConcurrentHashMap<Long, LongArray>()
        var corruptAtFrame = -1L
        @Volatile var corruptEvery = 0L
        @Volatile var lastStateLoadFrame = -1L
        var stopAtFrame = Long.MAX_VALUE
        var onStopped: () -> Unit = {}

        private val commands = ConcurrentLinkedQueue<() -> Unit>()
        private var thread: Thread? = null
        private var state = 0L
        @Volatile var frame = 0L
            private set
        private var hashedFrame = -1L
        @Volatile private var target = 0L

        fun start(frames: Long) {
            target = frames
            thread = Thread({ loop() }, "emu-$slot").apply { isDaemon = true; start() }
        }

        fun join(timeoutMs: Long): Boolean {
            thread?.join(timeoutMs)
            return thread?.isAlive == false && (frame >= target || frame >= stopAtFrame)
        }

        private fun loop() {
            val pads = LongArray(4)
            while (frame < target) {
                while (true) commands.poll()?.invoke() ?: break
                if (frame >= stopAtFrame) { onStopped(); return }
                (sync as NetplaySession).setLocalPad(PadState.unpack(inputFor(slot, frame)))
                val hash = if (frame > 0 && frame % 120 == 0L && hashedFrame != frame) { hashedFrame = frame; state or 1L } else 0L
                when (sync.onFrame(frame, hash, pads)) {
                    FrameSync.WAIT -> continue
                    FrameSync.CAPTURE_STATE -> { sync.onStateCaptured(frame, ByteBuffer.allocate(8).putLong(state).array()); continue }
                }
                if (frame == 0L) state = saveRam.fold(17L) { acc, b -> acc * 31 + b } // boot reads the save
                history[frame] = state
                appliedPads[frame] = pads.copyOf()
                for (p in pads) state = (state xor p) * -0x61c8864680b583ebL + frame
                if (frame == corruptAtFrame) state = state xor 0xBADL
                val every = corruptEvery
                if (every > 0 && frame > 0 && frame % every == 0L) state = state xor (0xBAD00L + frame)
                frame++
                Thread.sleep(1) // faster than real time, slow enough for the network to matter
            }
        }

        private fun <T> onEmuThread(block: () -> T): T {
            val result = CompletableFuture<T>()
            commands += { result.complete(block()) }
            return result.get(5, TimeUnit.SECONDS)
        }

        override suspend fun awaitLoaded() = true
        override fun readSaveRam(): ByteArray = saveRam.copyOf()
        override fun writeSaveRam(data: ByteArray) = onEmuThread { saveRam = data.copyOf(); true }
        override fun loadStateAt(state: ByteArray, frame: Long) = onEmuThread {
            this.state = ByteBuffer.wrap(state).long
            this.frame = frame
            hashedFrame = -1
            lastStateLoadFrame = frame
            true
        }
    }

    /**
     * Unreliable channel: random loss, jitter and reordering. Control and bulk channels: reliable
     * and ordered, but independent of each other (so control can overtake bulk, as in WebRTC).
     */
    private class FakeNetwork(val lossRate: Double, val minLatencyMs: Long, val maxLatencyMs: Long, seed: Int) {
        private val random = Random(seed)
        private val timers: ScheduledExecutorService = Executors.newScheduledThreadPool(4)
        private val ordered = ConcurrentHashMap<String, ScheduledExecutorService>()
        private val endpoints = ConcurrentHashMap<Int, FakeTransport>()

        fun transportFor(slot: Int) = FakeTransport(slot, this).also { endpoints[slot] = it }

        fun shutdown() {
            timers.shutdownNow()
            ordered.values.forEach { it.shutdownNow() }
        }

        fun sendUnreliable(from: Int, to: Int, bytes: ByteArray) {
            val drop = synchronized(random) { random.nextDouble() < lossRate }
            if (drop) return
            val latency = synchronized(random) { random.nextLong(minLatencyMs, maxLatencyMs + 1) }
            timers.schedule({ endpoints[to]?.input?.invoke(from, bytes) }, latency, TimeUnit.MILLISECONDS)
        }

        fun sendOrdered(channel: String, from: Int, to: Int, latencyMs: Long, deliver: (GameChannelListener) -> Unit) {
            val executor = ordered.getOrPut("$channel:$from>$to") { Executors.newSingleThreadScheduledExecutor() }
            executor.execute {
                Thread.sleep(latencyMs) // in order: each message waits behind the previous one
                endpoints[to]?.game?.let(deliver)
            }
        }
    }

    private class FakeTransport(override val localSlot: Int, val net: FakeNetwork) : NetplayTransport {
        @Volatile var input: ((Int, ByteArray) -> Unit)? = null
        @Volatile var game: GameChannelListener? = null
        override val isHost get() = localSlot == HOST_SLOT

        override fun sendToHost(packet: ByteArray) = net.sendUnreliable(localSlot, HOST_SLOT, packet)
        override fun broadcast(packet: ByteArray) = (2..4).forEach { net.sendUnreliable(localSlot, it, packet) }
        override fun sendToSlot(slot: Int, packet: ByteArray) = net.sendUnreliable(localSlot, slot, packet)
        override fun setInputListener(listener: ((fromSlot: Int, packet: ByteArray) -> Unit)?) { input = listener }
        override fun sendControlTo(slot: Int, message: ControlMessage) =
            net.sendOrdered("control", localSlot, slot, 15) { it.onControl(localSlot, message) }
        override fun sendBulkTo(slot: Int, message: ByteArray): Boolean {
            net.sendOrdered("bulk", localSlot, slot, 2) { it.onBulk(localSlot, message) }
            return true
        }
        override fun bulkBufferedBytes(slot: Int) = 0L
        override fun setGameListener(listener: GameChannelListener?) { game = listener }
    }
}
