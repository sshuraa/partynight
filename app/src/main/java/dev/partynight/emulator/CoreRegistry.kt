package dev.partynight.emulator

import android.content.Context
import dev.partynight.emulator.bridge.NativeBridge
import dev.partynight.protocol.Platform
import java.io.File

/**
 * The libretro cores the app knows how to run.
 *
 * Cores are GPL binaries we don't commit to the repo: `./gradlew :app:fetchLibretroCores` downloads
 * the arm64 builds from the libretro buildbot into app/src/main/jniLibs/arm64-v8a/ under the
 * [libraryName] used here. The test core is compiled from source with the app.
 */
enum class CoreId(
    val displayName: String,
    val libraryName: String,
    val platform: Platform?,
    val layout: Int,
    /** Directory name for this core's saves. */
    val saveDirName: String,
    /**
     * Option overrides applied at load. Keys verified against the Android build's option table;
     * values a core doesn't accept are ignored with a log warning (the core default is used).
     * In netplay, every peer must use identical options or the emulators desync.
     */
    val defaultOptions: Map<String, String>,
    /**
     * Extra overrides for online play, applied identically on every peer. Anything that lets the
     * GPU write back into emulated RAM is turned off: different phones' GPUs produce slightly
     * different pixels, which would make the emulators' RAM (and possibly game logic) diverge.
     */
    val netplayOptions: Map<String, String> = emptyMap(),
) {
    MUPEN64PLUS_NEXT(
        displayName = "Mupen64Plus-Next",
        libraryName = "libmupen64plus_next.so",
        platform = Platform.N64,
        layout = NativeBridge.LAYOUT_N64,
        saveDirName = "n64",
        defaultOptions = mapOf(
            "mupen64plus-rdp-plugin" to "gliden64",          // GLES renderer; fast on phones
            "mupen64plus-rsp-plugin" to "hle",               // high-level audio/graphics microcode
            "mupen64plus-cpucore" to "dynamic_recompiler",
            "mupen64plus-43screensize" to "640x480",         // 2x native: crisp but cheap
            "mupen64plus-pak1" to "memory",                  // Controller Pak, not rumble
            "mupen64plus-pak2" to "memory",
            "mupen64plus-pak3" to "memory",
            "mupen64plus-pak4" to "memory",
            "mupen64plus-astick-deadzone" to "0",            // the app applies its own deadzone
        ),
        netplayOptions = mapOf(
            "mupen64plus-EnableCopyColorToRDRAM" to "Off",
            "mupen64plus-EnableCopyDepthToRDRAM" to "Off",
        ),
    ),
    DOLPHIN(
        displayName = "Dolphin",
        libraryName = "libdolphin.so",
        platform = Platform.GAMECUBE,
        layout = NativeBridge.LAYOUT_GAMECUBE,
        saveDirName = "gamecube",
        // Keys and values checked against the core's option table (DolphinLibretro/Common/Options.cpp).
        defaultOptions = mapOf(
            "dolphin_renderer" to "Hardware",                // GLES on the app's EGL context
            "dolphin_efb_scale" to "2",                      // 2x internal resolution: sharp on 1080p handhelds
            "dolphin_shader_compilation_mode" to "1",        // ubershaders only: no stutter, and avoids an Adreno 7xx/8xx colour bug
            "dolphin_osd_enabled" to "disabled",             // the app shows its own status
            "dolphin_skip_gc_bios" to "enabled",
            "dolphin_enable_gamecube_mic" to "disabled",     // MP6/7 skip mic minigames without one
            "dolphin_cheats_enabled" to "disabled",
            "dolphin_fast_disc_speed" to "disabled",
        ),
        // Dolphin's own NetPlay rules: one CPU thread (dual core isn't deterministic), stock clock,
        // HLE audio, no CPU reads of GPU output. Per-game fixes come from Sys/GameSettings, identical
        // in every copy of the app. The clock and memory card are synced separately (DolphinFiles).
        netplayOptions = mapOf(
            "dolphin_main_cpu_thread" to "disabled",
            "dolphin_cpu_clock_rate" to "1.00",
            "dolphin_dsp_hle" to "enabled",
            "dolphin_efb_access_enable" to "disabled",
        ),
    ),
    TEST_CORE(
        displayName = "Bridge test core",
        libraryName = "libpartynight_testcore.so",
        platform = null,
        layout = NativeBridge.LAYOUT_GENERIC,
        saveDirName = "test",
        defaultOptions = emptyMap(),
    ),
    ;

    /** Packaged libraries are extracted to nativeLibraryDir (useLegacyPackaging = true). */
    fun libraryFile(context: Context): File = File(context.applicationInfo.nativeLibraryDir, libraryName)

    fun isInstalled(context: Context): Boolean = libraryFile(context).exists()

    companion object {
        fun forPlatform(platform: Platform): CoreId = when (platform) {
            Platform.N64 -> MUPEN64PLUS_NEXT
            Platform.GAMECUBE -> DOLPHIN
        }
    }
}
