package dev.partynight.settings

import dev.partynight.emulator.CoreId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulatorSettingsTest {

    @Test
    fun `defaults keep the previous core options`() {
        val options = EmulatorSettings.optionsFor(CoreId.DOLPHIN, EmulatorSettings(), online = false)
        assertEquals("2", options["dolphin_efb_scale"])
        assertEquals("1", options["dolphin_shader_compilation_mode"]) // ubershaders only (Adreno colour bug)
        assertEquals("enabled", options["dolphin_main_cpu_thread"])
        assertEquals("640x480", EmulatorSettings.optionsFor(CoreId.MUPEN64PLUS_NEXT, EmulatorSettings(), false)["mupen64plus-43screensize"])
    }

    @Test
    fun `online rules win over the player's settings`() {
        val settings = EmulatorSettings(gameCubeDualCore = true)
        val online = EmulatorSettings.optionsFor(CoreId.DOLPHIN, settings, online = true)
        assertEquals("disabled", online["dolphin_main_cpu_thread"])
        assertEquals("disabled", online["dolphin_efb_access_enable"])
        val offline = EmulatorSettings.optionsFor(CoreId.DOLPHIN, settings, online = false)
        assertEquals("enabled", offline["dolphin_main_cpu_thread"])
    }

    @Test
    fun `player's graphics settings apply`() {
        val s = EmulatorSettings(
            gameCubeResolution = 3,
            gameCubeShaders = ShaderCompilation.SKIP,
            gameCubeWidescreenHack = true,
            n64Resolution = 4,
        )
        val gc = EmulatorSettings.optionsFor(CoreId.DOLPHIN, s, online = true)
        assertEquals("3", gc["dolphin_efb_scale"])
        assertEquals("3", gc["dolphin_shader_compilation_mode"])
        assertEquals("enabled", gc["dolphin_widescreen_hack"])
        assertEquals("1280x960", EmulatorSettings.optionsFor(CoreId.MUPEN64PLUS_NEXT, s, false)["mupen64plus-43screensize"])
    }

    @Test
    fun `resolution is clamped to what the cores offer`() {
        val s = EmulatorSettings(gameCubeResolution = 9, n64Resolution = 0).normalized()
        assertEquals(EmulatorSettings.MAX_RESOLUTION, s.gameCubeResolution)
        assertEquals(1, s.n64Resolution)
    }

    @Test
    fun `only Dolphin is offered Vulkan`() {
        val vulkan = EmulatorSettings(gameCubeBackend = VideoBackend.VULKAN)
        assertTrue(vulkan.preferVulkan(CoreId.DOLPHIN))
        assertFalse(vulkan.preferVulkan(CoreId.MUPEN64PLUS_NEXT))
        assertFalse(EmulatorSettings(gameCubeBackend = VideoBackend.OPENGL_ES).preferVulkan(CoreId.DOLPHIN))
    }
}
