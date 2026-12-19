package dev.partynight.emulator.bridge

import android.view.Surface

/**
 * JNI surface of libpartynight_bridge.so (see app/src/main/cpp/android/jni_bridge.cpp).
 * Use [dev.partynight.emulator.EmulatorSession] instead of calling this directly.
 *
 * A handle is a native EmulatorRuntime; only one can exist at a time (libretro cores are
 * process-global). [destroy] blocks while the emulation thread saves and shuts down, so call it
 * off the main thread.
 */
internal object NativeBridge {
    const val LAYOUT_GENERIC = 0
    const val LAYOUT_N64 = 1
    const val LAYOUT_GAMECUBE = 2

    const val STATS_SIZE = 10
    const val VIDEO_SOFTWARE = 0 // must match VideoOutput::Backend (0 also = software frames)
    const val VIDEO_GLES = 1
    const val VIDEO_VULKAN = 2

    init {
        System.loadLibrary("partynight_bridge")
    }

    @JvmStatic external fun create(
        corePath: String,
        romPath: String,
        /** Open descriptor for the ROM (kept open by the caller), or -1. */
        romFd: Int,
        systemDir: String,
        saveDir: String,
        saveRamPath: String,
        layout: Int,
        optionKeys: Array<String>,
        optionValues: Array<String>,
        preferVulkan: Boolean,
    ): Long

    @JvmStatic external fun start(handle: Long)
    @JvmStatic external fun setSurface(handle: Long, surface: Surface?)
    @JvmStatic external fun setPaused(handle: Long, paused: Boolean)
    @JvmStatic external fun setPad(handle: Long, port: Int, packed: Long)
    @JvmStatic external fun reset(handle: Long)
    @JvmStatic external fun saveState(handle: Long, path: String): Boolean
    @JvmStatic external fun loadState(handle: Long, path: String): Boolean

    // ---- netplay ----
    /** Must be called before [start]. */
    @JvmStatic external fun setFrameSync(handle: Long, sync: FrameSync): Boolean
    @JvmStatic external fun readSaveRam(handle: Long): ByteArray?
    @JvmStatic external fun writeSaveRam(handle: Long, data: ByteArray): Boolean
    @JvmStatic external fun loadStateAt(handle: Long, state: ByteArray, frame: Long): Boolean

    /**
     * Fills [out] with: state, fps*100, frames, width, height, sampleRate, video backend
     * ([VIDEO_SOFTWARE], [VIDEO_GLES], [VIDEO_VULKAN]), netFrame, stalled, target fps*100.
     */
    @JvmStatic external fun getStats(handle: Long, out: IntArray)
    @JvmStatic external fun takeMessage(handle: Long): String?
    @JvmStatic external fun coreInfo(handle: Long): String?
    @JvmStatic external fun destroy(handle: Long)
}
