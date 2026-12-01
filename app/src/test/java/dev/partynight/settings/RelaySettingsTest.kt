package dev.partynight.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelaySettingsTest {
    @Test
    fun pasteDebrisIsStripped() {
        assertEquals("abc123def", RelaySettings.cleanSecret("\"abc123def\","))
        assertEquals("abc123def", RelaySettings.cleanSecret("<abc123def>"))
        assertEquals("Xyz789Q", RelaySettings.cleanSecret("  “Xyz789Q”; "))
        assertEquals("plain123", RelaySettings.cleanSecret("plain123"))
    }

    @Test
    fun appNameAcceptsFullAddresses() {
        assertEquals("partynight", RelaySettings.cleanAppName("partynight"))
        assertEquals("partynight", RelaySettings.cleanAppName("partynight.metered.live"))
        assertEquals("partynight", RelaySettings.cleanAppName("https://partynight.metered.live/api/v1/turn/credentials"))
    }

    @Test
    fun completenessFollowsTheChosenMode() {
        val both = RelaySettings(RelayMode.OFF, "user", "pass", "app", "key")
        assertFalse(both.isComplete)
        assertTrue(both.copy(mode = RelayMode.LOGIN).isComplete)
        assertTrue(both.copy(mode = RelayMode.API_KEY).isComplete)
        assertFalse(RelaySettings(RelayMode.LOGIN, username = "user").isComplete)
        assertFalse(RelaySettings(RelayMode.LOGIN, "\"\",", "\"\"").cleaned().isComplete)
    }

    @Test
    fun serverAcceptsHostOrWholeUrl() {
        assertEquals("standard.relay.metered.ca", RelaySettings.cleanHost("standard.relay.metered.ca"))
        assertEquals("standard.relay.metered.ca", RelaySettings.cleanHost("turn:standard.relay.metered.ca:80?transport=tcp"))
        assertEquals("standard.relay.metered.ca", RelaySettings.cleanHost("\"turns:Standard.Relay.Metered.ca:443\","))
        assertEquals(RelaySettings.DEFAULT_SERVER, RelaySettings(server = "  ").cleaned().server)
    }
}
