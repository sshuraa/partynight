package dev.partynight.protocol.lobby

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.PROTOCOL_VERSION
import dev.partynight.protocol.Platform
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalPayload
import dev.partynight.protocol.mqtt.KtorMqttWireFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The lobby over a real MQTT broker and real WebSockets (same Ktor/OkHttp stack as the app).
 * Runs only when MQTT_IT_URL is set, e.g. against a local broker:
 *   MQTT_IT_URL=ws://127.0.0.1:18080/mqtt ./gradlew :netplay-protocol:test --tests '*MqttBrokerIT*'
 * or against a public one: MQTT_IT_URL=wss://broker.emqx.io:8084/mqtt
 */
class MqttBrokerIT {
    @Test
    fun hostAndJoinerHandshakeOverARealBroker() = runBlocking<Unit> {
        val url = System.getenv("MQTT_IT_URL") ?: return@runBlocking println("MQTT_IT_URL not set; skipping")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(OkHttp) { install(WebSockets) }
        try {
            val brokers = listOf(KtorMqttWireFactory(http, url))
            val game = GameFingerprint(Platform.N64, "NLXP", 0, "ABCDEF0123456789", "Mario Party")

            val host = MqttLobbyChannel(brokers, scope)
            val hostInbox = inbox(scope, host)
            host.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", game))
            val created = assertIs<ServerMessage.RoomCreated>(hostInbox.next())

            val joiner = MqttLobbyChannel(brokers, scope)
            val joinerInbox = inbox(scope, joiner)
            joiner.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, created.code, "Sam"))
            val joined = assertIs<ServerMessage.RoomJoined>(joinerInbox.next())
            assertEquals(2, joined.you.slot)
            assertIs<ServerMessage.PlayerJoined>(hostInbox.next())

            host.send(ClientMessage.Relay(joined.you.id, SignalPayload.Offer("offer-sdp")))
            assertEquals(SignalPayload.Offer("offer-sdp"), assertIs<ServerMessage.Relayed>(joinerInbox.next()).payload)
            joiner.send(ClientMessage.Relay(created.you.id, SignalPayload.Ice("0", 0, "candidate:1 1 udp 1 1.2.3.4 5 typ host")))
            assertIs<SignalPayload.Ice>(assertIs<ServerMessage.Relayed>(hostInbox.next()).payload)

            joiner.close()
            assertEquals(2, assertIs<ServerMessage.PlayerLeft>(hostInbox.next()).slot)
            host.close()
            println("Real-broker lobby handshake OK via $url (room ${created.code})")
        } finally {
            http.close()
            scope.cancel()
        }
    }

    private class Inbox(val channel: Channel<ServerMessage>) {
        suspend fun next(): ServerMessage = withTimeout(10_000) { channel.receive() }
    }

    private fun inbox(scope: CoroutineScope, source: SignalingChannel): Inbox {
        val channel = Channel<ServerMessage>(Channel.UNLIMITED)
        scope.launch { source.messages().collect { channel.send(it) } }
        return Inbox(channel)
    }
}
