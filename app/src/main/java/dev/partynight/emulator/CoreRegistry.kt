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
        defaultOptions = emptyMap(), // experimental on Android; tune once it boots on real hardware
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
