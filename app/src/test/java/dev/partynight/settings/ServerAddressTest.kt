package dev.partynight.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAddressTest {
    @Test
    fun bareLanIpGetsSchemePortAndPath() {
        assertEquals("ws://192.168.0.10:8080/ws", ServerAddress.normalize("192.168.0.10"))
        assertEquals("ws://192.168.0.10:9000/ws", ServerAddress.normalize(" 192.168.0.10:9000 "))
    }

    @Test
    fun domainsDefaultToTls() {
        assertEquals("wss://lobby.example.com/ws", ServerAddress.normalize("lobby.example.com"))
        assertEquals("wss://lobby.example.com/ws", ServerAddress.normalize("https://lobby.example.com/ws"))
    }

    @Test
    fun explicitUrlsAreKept() {
        assertEquals("ws://10.0.2.2:8080/ws", ServerAddress.normalize("ws://10.0.2.2:8080/ws"))
        assertEquals("ws://my-pc.local:8080/lobby", ServerAddress.normalize("ws://my-pc.local:8080/lobby/"))
    }

    @Test
    fun rejectsGarbage() {
        assertNull(ServerAddress.normalize(""))
        assertNull(ServerAddress.normalize("192.168.0.10:99999"))
        assertNull(ServerAddress.normalize("two words"))
        assertNull(ServerAddress.normalize("ws://"))
    }
}
