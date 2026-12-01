package dev.partynight.netplay.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IceConfigProviderTest {
    @Test
    fun parsesMeteredCredentialsWithStringOrArrayUrls() {
        // Shape of Metered's /api/v1/turn/credentials response.
        val json = """
            [
              {"urls": "stun:stun.relay.metered.ca:80"},
              {"urls": "turn:standard.relay.metered.ca:80", "username": "u1", "credential": "p1"},
              {"urls": ["turn:standard.relay.metered.ca:443?transport=tcp", "turns:standard.relay.metered.ca:443"],
               "username": "u1", "credential": "p1"}
            ]
        """.trimIndent()
        val servers = IceConfigProvider.parse(json)
        assertEquals(3, servers.size)
        assertEquals(listOf("stun:stun.relay.metered.ca:80"), servers[0].urls)
        assertEquals("u1", servers[1].username)
        assertEquals("p1", servers[2].credential)
        assertEquals(2, servers[2].urls.size)
    }

    @Test
    fun stunDefaultsAreAlwaysPresent() {
        assertTrue(IceConfigProvider.STUN.flatMap { it.urls }.all { it.startsWith("stun:") })
        assertTrue(IceConfigProvider.STUN.isNotEmpty())
    }

    @Test
    fun staticLoginCoversEveryTransport() {
        val relay = IceConfigProvider.staticRelay("user", "pass")
        val urls = relay.flatMap { it.urls }
        assertTrue(relay.all { it.username == "user" && it.credential == "pass" })
        assertTrue(urls.contains("turn:global.relay.metered.ca:80"))
        assertTrue(urls.contains("turn:global.relay.metered.ca:80?transport=tcp"))
        assertTrue(urls.contains("turns:global.relay.metered.ca:443?transport=tcp"))
    }

    @Test
    fun staticLoginUsesTheChosenServer() {
        val urls = IceConfigProvider.staticRelay("user", "pass", "standard.relay.metered.ca").flatMap { it.urls }
        assertTrue(urls.all { it.contains("standard.relay.metered.ca") })
        assertEquals(4, urls.size)
    }
}
