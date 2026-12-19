package dev.partynight.settings

import dev.partynight.emulator.CoreId

/** Which graphics API renders GameCube games. */
enum class VideoBackend(val label: String, val description: String) {
    VULKAN("Vulkan", "Recommended on Snapdragon/Adreno. Falls back to OpenGL ES if the phone has no Vulkan driver."),
    OPENGL_ES("OpenGL ES", "Try this if a game shows glitches with Vulkan."),
}

/** Dolphin's shader compilation modes (values from the core's option table). */
enum class ShaderCompilation(val optionValue: String, val label: String, val description: String) {
    // Adreno 7xx/8xx drivers miscompile Dolphin's per-effect shaders and textures get wrong colours
    // (eyes, faces). Dolphin fixed it upstream in 2609b; the libretro core doesn't have the fix yet.
    // Ubershaders alone never hit it.
    UBERSHADERS("1", "Ubershaders only", "Fixes wrong colours on newer Snapdragon GPUs. No stutter. Heaviest on the GPU."),
    SMOOTH("2", "Smooth (hybrid ubershaders)", "No stutter. Can show wrong colours on Snapdragon 8 Gen 2 and newer."),
    SYNC("0", "Wait for shaders", "Lightest on the GPU, but stutters the first time an effect appears."),
    SKIP("3", "Skip while compiling", "No stutter; effects can be missing for a moment."),
}

/**
 * The player's emulator settings (Library ⋮ → Emulator settings). They only change how games look
 * and how fast they run; the options online play depends on (CoreId.netplayOptions) always win.
 */
data class EmulatorSettings(
    val gameCubeBackend: VideoBackend = VideoBackend.VULKAN,
    /** Internal resolution multiplier, 1 = native 640x528. */
    val gameCubeResolution: Int = 2,
    val gameCubeShaders: ShaderCompilation = ShaderCompilation.UBERSHADERS,
    val gameCubeWidescreenHack: Boolean = false,
    /** Dolphin's dual-core mode. Faster, but not deterministic, so online games always turn it off. */
    val gameCubeDualCore: Boolean = true,
    /** N64 internal resolution multiplier, 1 = native 320x240. */
    val n64Resolution: Int = 2,
    val showPerformance: Boolean = true,
) {
    fun normalized() = copy(
        gameCubeResolution = gameCubeResolution.coerceIn(1, MAX_RESOLUTION),
        n64Resolution = n64Resolution.coerceIn(1, MAX_RESOLUTION),
    )

    /** Core options these settings stand for (keys and values checked against each core's table). */
    fun coreOptions(core: CoreId): Map<String, String> {
        val s = normalized()
        return when (core) {
            CoreId.DOLPHIN -> mapOf(
                "dolphin_efb_scale" to s.gameCubeResolution.toString(),
                "dolphin_shader_compilation_mode" to s.gameCubeShaders.optionValue,
                "dolphin_widescreen_hack" to if (s.gameCubeWidescreenHack) "enabled" else "disabled",
                "dolphin_main_cpu_thread" to if (s.gameCubeDualCore) "enabled" else "disabled",
            )
            CoreId.MUPEN64PLUS_NEXT -> mapOf(
                "mupen64plus-43screensize" to "${320 * s.n64Resolution}x${240 * s.n64Resolution}",
            )
            CoreId.TEST_CORE -> emptyMap()
        }
    }

    /** Offer Vulkan to the core (only Dolphin can use it; Mupen64Plus-Next's GLideN64 is GLES-only). */
    fun preferVulkan(core: CoreId): Boolean = core == CoreId.DOLPHIN && gameCubeBackend == VideoBackend.VULKAN

    companion object {
        const val MAX_RESOLUTION = 4

        /** Everything a core is loaded with: our defaults, then the player's settings, then online rules. */
        fun optionsFor(core: CoreId, settings: EmulatorSettings, online: Boolean): Map<String, String> =
            core.defaultOptions + settings.coreOptions(core) + (if (online) core.netplayOptions else emptyMap())

        fun gameCubeResolutionLabel(scale: Int) = when (scale) {
            1 -> "1x native (480p)"
            2 -> "2x (720p)"
            3 -> "3x (1080p)"
            else -> "${scale}x (1440p)"
        }

        fun n64ResolutionLabel(scale: Int) = "${scale}x (${320 * scale}x${240 * scale})"
    }
}
