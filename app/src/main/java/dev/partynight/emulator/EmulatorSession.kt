package dev.partynight.emulator

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.view.Surface
import dev.partynight.emulator.bridge.FrameSync
import dev.partynight.emulator.bridge.NativeBridge
import dev.partynight.settings.EmulatorSettings
import dev.partynight.emulator.dolphin.DolphinFiles
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.PadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

enum class EmulatorState { IDLE, LOADING, RUNNING, PAUSED, WAITING_FOR_SURFACE, ERROR, STOPPED }

data class EmulatorStats(
    val state: EmulatorState,
    val fps: Float,
    val frames: Int,
    val width: Int,
    val height: Int,
    val sampleRate: Int,
    /** NativeBridge.VIDEO_*: software frames, OpenGL ES or Vulkan. */
    val videoBackend: Int = 0,
    /** Netplay: the frame the emulator is on (identical timeline on every peer). */
    val netFrame: Int = 0,
    /** Netplay: waiting for other players' inputs right now. */
    val stalled: Boolean = false,
    /** The game's own frame rate: about 60 for NTSC (US/Japan) releases, 50 for PAL (Europe). */
    val targetFps: Float = 0f,
) {
    val videoLabel: String
        get() = when (videoBackend) {
            NativeBridge.VIDEO_VULKAN -> "Vulkan"
            NativeBridge.VIDEO_GLES -> "GLES"
            else -> ""
        }

    /** PAL games run at 50 fps by design; that's full speed for them, not slowdown. */
    val isPal: Boolean get() = targetFps in 45f..55f
}

/** How an online game is launched. The [frameSync] engine then drives every frame. */
class NetplayLaunch(val isHost: Boolean, val frameSync: FrameSync)

/**
 * GameCube online games: boot from [saveDir] (a session folder holding the host's memory card)
 * with the clock fixed at [rtcSeconds], identical on every console.
 */
class DolphinNetplayBoot(val saveDir: File, val rtcSeconds: Long)

/** What the netplay engine needs from the emulator. All calls may block briefly; call off the main thread. */
interface EmulatorControl {
    /** Suspends until the core and game are loaded. False if loading failed. */
    suspend fun awaitLoaded(): Boolean
    fun readSaveRam(): ByteArray?
    fun writeSaveRam(data: ByteArray): Boolean
    fun loadStateAt(state: ByteArray, frame: Long): Boolean
}

class CoreNotInstalledException(val core: CoreId) : Exception("${core.displayName} core is not installed")

/**
 * Kotlin handle to one running game. Thread-safe; all heavy work happens on the native emulation
 * thread. Close it (off the main thread) to save and shut down.
 *
 * ROM access: the game stays wherever the user keeps it. We open a file descriptor through the
 * Storage Access Framework and give the core a symlink "cache/rom/<name>.z64 -> /proc/self/fd/N".
 * The core sees an ordinary path with the right extension and no copy of the ROM is ever made.
 * Cores that take the game in memory (Mupen64Plus-Next) are fed straight from the descriptor, since
 * some phones (e.g. Samsung with scoped storage) refuse to re-open a document through its path.
 */
class EmulatorSession private constructor(
    private val handle: Long,
    val core: CoreId,
    private val romDescriptor: ParcelFileDescriptor?,
    private val romLink: File?,
    private val statesDir: File,
) : Closeable, EmulatorControl {

    @Volatile private var closed = false
    private val statsBuffer = IntArray(NativeBridge.STATS_SIZE)

    fun start() = NativeBridge.start(handle)

    /** Pass the SurfaceView's surface when created, null when destroyed (blocks until released). */
    fun attachSurface(surface: Surface?) {
        if (!closed) NativeBridge.setSurface(handle, surface)
    }

    fun setPaused(paused: Boolean) {
        if (!closed) NativeBridge.setPaused(handle, paused)
    }

    /** port 0..3 = controller 1..4. Takes effect on the next frame. */
    fun setPad(port: Int, pad: PadState) {
        if (!closed) NativeBridge.setPad(handle, port, pad.pack())
    }

    fun reset() {
        if (!closed) NativeBridge.reset(handle)
    }

    suspend fun saveState(slot: Int): Boolean = withContext(Dispatchers.IO) {
        !closed && NativeBridge.saveState(handle, stateFile(slot).path)
    }

    suspend fun loadState(slot: Int): Boolean = withContext(Dispatchers.IO) {
        val file = stateFile(slot)
        !closed && file.exists() && NativeBridge.loadState(handle, file.path)
    }

    fun hasState(slot: Int): Boolean = stateFile(slot).exists()

    // ---- EmulatorControl (netplay) ----

    override suspend fun awaitLoaded(): Boolean {
        while (!closed) {
            when (stats().state) {
                EmulatorState.LOADING, EmulatorState.IDLE -> delay(50)
                EmulatorState.ERROR, EmulatorState.STOPPED -> return false
                else -> return true
            }
        }
        return false
    }

    override fun readSaveRam(): ByteArray? = if (closed) null else NativeBridge.readSaveRam(handle)
    override fun writeSaveRam(data: ByteArray): Boolean = !closed && NativeBridge.writeSaveRam(handle, data)
    override fun loadStateAt(state: ByteArray, frame: Long): Boolean = !closed && NativeBridge.loadStateAt(handle, state, frame)

    fun stats(): EmulatorStats {
        if (closed) return EmulatorStats(EmulatorState.STOPPED, 0f, 0, 0, 0, 0)
        synchronized(statsBuffer) {
            NativeBridge.getStats(handle, statsBuffer)
            return EmulatorStats(
                state = EmulatorState.entries.getOrElse(statsBuffer[0]) { EmulatorState.ERROR },
                fps = statsBuffer[1] / 100f,
                frames = statsBuffer[2],
                width = statsBuffer[3],
                height = statsBuffer[4],
                sampleRate = statsBuffer[5],
                videoBackend = statsBuffer[6],
                netFrame = statsBuffer[7],
                stalled = statsBuffer[8] == 1,
                targetFps = statsBuffer[9] / 100f,
            )
        }
    }

    /** Errors and on-screen messages from the core, consumed once. */
    fun takeMessage(): String? = if (closed) null else NativeBridge.takeMessage(handle)

    fun coreInfo(): String? = if (closed) null else NativeBridge.coreInfo(handle)

    /** Blocking: flushes the battery save, unloads the core, joins the emulation thread. */
    override fun close() {
        if (closed) return
        closed = true
        NativeBridge.destroy(handle)
        runCatching { romDescriptor?.close() }
        romLink?.delete()
    }

    private fun stateFile(slot: Int) = File(statesDir, "slot$slot.state")

    companion object {
        /**
         * [rom] null = run the built-in test core (no content).
         * [netplay] non-null = online game: inputs come from the engine, and joiners don't touch their
         * own battery save (everyone plays on the host's save; the host's file is the one updated).
         */
        fun create(
            context: Context,
            core: CoreId,
            rom: RomEntry?,
            netplay: NetplayLaunch? = null,
            dolphinBoot: DolphinNetplayBoot? = null,
            settings: EmulatorSettings = EmulatorSettings(),
        ): EmulatorSession {
            if (!core.isInstalled(context)) throw CoreNotInstalledException(core)

            val files = context.filesDir
            val systemDir = File(files, "system").apply { mkdirs() }
            val saveDir = (dolphinBoot?.saveDir ?: offlineSaveDir(context, core)).apply { mkdirs() }
            if (core == CoreId.DOLPHIN) {
                DolphinFiles.ensureSys(context, systemDir)
                DolphinFiles.writeConfig(File(saveDir, "User"), dolphinBoot?.rtcSeconds)
            }
            val gameKey = rom?.let { safeName("${it.fingerprint.gameId}-${it.title}") } ?: "testcore"
            val statesDir = File(files, "states/${core.saveDirName}/$gameKey").apply { mkdirs() }

            var descriptor: ParcelFileDescriptor? = null
            var link: File? = null
            if (rom != null) {
                descriptor = context.contentResolver.openFileDescriptor(Uri.parse(rom.uri), "r")
                    ?: throw IllegalStateException("Couldn't open ${rom.fileName}")
                link = File(context.cacheDir, "rom/${safeName(rom.fileName)}").apply {
                    parentFile?.mkdirs()
                    delete()
                }
                Os.symlink("/proc/self/fd/${descriptor.fd}", link.path)
            }

            val options = EmulatorSettings.optionsFor(core, settings, online = netplay != null)
            // Dolphin keeps memory cards itself (GCI folders under User/), it has no battery save.
            val saveRamPath = if ((netplay != null && !netplay.isHost) || core == CoreId.DOLPHIN) "" else File(saveDir, "$gameKey.srm").path
            val handle = NativeBridge.create(
                corePath = core.libraryFile(context).path,
                romPath = link?.path ?: "",
                romFd = descriptor?.fd ?: -1,
                systemDir = systemDir.path,
                saveDir = saveDir.path,
                saveRamPath = saveRamPath,
                layout = core.layout,
                optionKeys = options.keys.toTypedArray(),
                optionValues = options.values.toTypedArray(),
                preferVulkan = settings.preferVulkan(core),
            )
            if (netplay != null && !NativeBridge.setFrameSync(handle, netplay.frameSync)) {
                NativeBridge.destroy(handle)
                descriptor?.close()
                throw IllegalStateException("Couldn't attach the netplay engine")
            }
            return EmulatorSession(handle, core, descriptor, link, statesDir)
        }

        /** Where a core keeps saves outside online play (Dolphin: User/ with its memory cards). */
        fun offlineSaveDir(context: Context, core: CoreId) = File(context.filesDir, "saves/${core.saveDirName}")

        private fun safeName(name: String) = name.replace(Regex("""[^\w.\- ()\[\]]"""), "_").take(120)
    }
}
