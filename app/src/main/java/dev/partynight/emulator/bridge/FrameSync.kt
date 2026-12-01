package dev.partynight.emulator.bridge

/**
 * Called by the native emulation thread before every frame while a netplay session is active
 * (see FrameSync in emulator_runtime.h). Implementations must be quick and never block for long:
 * return [WAIT] and the emulator will ask again a moment later.
 *
 * Method names and signatures are looked up from C++ via JNI; keep them in sync (and kept by R8).
 */
interface FrameSync {
    /**
     * @param frame the frame about to run (0, 1, 2, ...).
     * @param ramHash non-zero every 120 frames: fingerprint of emulated RAM at this frame boundary.
     * @param pads out: packed PadState for controller ports 1..4, read when returning [CONTINUE].
     */
    fun onFrame(frame: Long, ramHash: Long, pads: LongArray): Int

    /** Answer to [CAPTURE_STATE]: the full save state at the start of [frame]. */
    fun onStateCaptured(frame: Long, state: ByteArray)

    companion object {
        const val CONTINUE = 0
        const val WAIT = 1
        const val CAPTURE_STATE = 2
    }
}
