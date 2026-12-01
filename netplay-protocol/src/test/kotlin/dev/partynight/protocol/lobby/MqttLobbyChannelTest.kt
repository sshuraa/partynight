package dev.partynight.protocol.lobby

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ErrorCode
import dev.partynight.protocol.IceServerConfig
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.PROTOCOL_VERSION
import dev.partynight.protocol.Platform
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalPayload
import dev.partynight.protocol.mqtt.MqttCodec
import dev.partynight.protocol.mqtt.MqttWire
import dev.partynight.protocol.mqtt.MqttWireFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MqttLobbyChannelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val game = GameFingerprint(Platform.N64, "NLXP", 0, "ABCDEF0123456789", "Mario Party")

    @AfterTest
    fun tearDown() = scope.cancel()

    // ------------------------------------------------------------------ codec and crypto

    @Test
    fun codecHandlesSplitAndCoalescedFrames() {
        val payload = Random(1).nextBytes(70_000) // needs a 3-byte remaining length
        val stream = MqttCodec.connect("pnabc", 30, MqttCodec.Will("w/t", byteArrayOf(1, 2))) +
            MqttCodec.subscribe(7, "a/b") + MqttCodec.publish("a/b", payload) + MqttCodec.pingReq()
        val parser = MqttCodec.Parser()
        val packets = stream.toList().chunked(997).flatMap { parser.feed(it.toByteArray()) }
        assertEquals(4, packets.size)
        val connect = assertIs<MqttCodec.Packet.Connect>(packets[0])
        assertEquals("pnabc", connect.clientId)
        assertEquals("w/t", connect.will!!.topic)
        assertEquals(listOf("a/b"), assertIs<MqttCodec.Packet.Subscribe>(packets[1]).topics)
        assertTrue(payload.contentEquals(assertIs<MqttCodec.Packet.Publish>(packets[2]).payload))
        assertEquals(MqttCodec.Packet.PingReq, packets[3])
    }

    @Test
    fun roomKeysEncryptAndAuthenticate() {
        val a = RoomKeys.derive("K7PQ2M")
        val same = RoomKeys.derive("K7PQ2M")
        val other = RoomKeys.derive("K7PQ2N")
        assertEquals(a.topicId, same.topicId)
        assertTrue(a.topicId != other.topicId)

        val sealed = a.seal(a.hostTopic, "hello".toByteArray())
        assertEquals("hello", same.open(a.hostTopic, sealed)!!.toString(Charsets.UTF_8))
        assertNull(other.open(a.hostTopic, sealed), "wrong room code can't read it")
        assertNull(same.open(a.roomTopic, sealed), "can't be replayed on another topic")
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertNull(same.open(a.hostTopic, sealed), "tampering is detected")
    }

    // ------------------------------------------------------------------------ the lobby

    @Test
    fun hostAndTwoJoinersMeetAndRelayThroughEncryptedBrokers() = runBlocking<Unit> {
        val brokers = listOf(InMemoryBroker("a"), InMemoryBroker("b"), InMemoryBroker("down", reachable = false))
        val eavesdropper = brokers[0].spyOnEverything()

        val host = MqttLobbyChannel(brokers, scope)
        val hostInbox = host.collectInto()
        host.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", game))
        val created = assertIs<ServerMessage.RoomCreated>(hostInbox.next())

        val p2 = MqttLobbyChannel(brokers, scope)
        val p2Inbox = p2.collectInto()
        p2.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, created.code.lowercase(), "Sam"))
        val joined2 = assertIs<ServerMessage.RoomJoined>(p2Inbox.next())
        assertEquals(2, joined2.you.slot)
        assertEquals("Mario Party", joined2.game.title)
        assertEquals(joined2.you, assertIs<ServerMessage.PlayerJoined>(hostInbox.next()).player)

        val p3 = MqttLobbyChannel(brokers, scope)
        val p3Inbox = p3.collectInto()
        p3.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, created.code, "Kim"))
        val joined3 = assertIs<ServerMessage.RoomJoined>(p3Inbox.next())
        assertEquals(3, joined3.you.slot)
        assertIs<ServerMessage.PlayerJoined>(hostInbox.next())
        assertIs<ServerMessage.PlayerJoined>(p2Inbox.next()) // P2 hears about P3

        // WebRTC handshake: host -> joiner and back, exactly once despite two brokers carrying it.
        host.send(ClientMessage.Relay(joined2.you.id, SignalPayload.Offer("v=0 offer")))
        val offer = assertIs<ServerMessage.Relayed>(p2Inbox.next())
        assertEquals(created.you.id, offer.from)
        assertEquals(SignalPayload.Offer("v=0 offer"), offer.payload)
        p2.send(ClientMessage.Relay(created.you.id, SignalPayload.Answer("v=0 answer")))
        assertEquals(SignalPayload.Answer("v=0 answer"), assertIs<ServerMessage.Relayed>(hostInbox.next()).payload)
        assertNull(hostInbox.poll(300), "no duplicate deliveries")

        // P3's connection dies without a goodbye: the brokers' last-will tells the host.
        brokers.forEach { it.killClientsOtherThan(setOf()) { id -> id.contains(p3.debugClientId()) } }
        val left = assertIs<ServerMessage.PlayerLeft>(hostInbox.next())
        assertEquals(3, left.slot)
        assertEquals(3, assertIs<ServerMessage.PlayerLeft>(p2Inbox.next()).slot) // host tells P2 too

        // Host closes: everyone is told.
        host.close()
        assertIs<ServerMessage.RoomClosed>(p2Inbox.next())

        // Nothing readable went through the public broker.
        val leaked = eavesdropper.any { it.payload.toString(Charsets.ISO_8859_1).contains("Sam") }
        assertFalse(leaked, "player names must not appear in broker traffic")
        assertTrue(eavesdropper.isNotEmpty())
    }

    @Test
    fun hostSharesItsRelayWithJoinersWithoutLeakingIt() = runBlocking<Unit> {
        val brokers = listOf(InMemoryBroker("a"))
        val eavesdropper = brokers[0].spyOnEverything()
        val relay = IceServerConfig(listOf("turn:global.relay.metered.ca:80"), "relayuser123", "relaysecret456")

        val host = MqttLobbyChannel(brokers, scope, sharedIceServers = listOf(relay))
        val hostInbox = host.collectInto()
        host.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", game))
        val created = assertIs<ServerMessage.RoomCreated>(hostInbox.next())

        val joiner = MqttLobbyChannel(brokers, scope)
        val joinerInbox = joiner.collectInto()
        joiner.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, created.code, "Sam"))
        val joined = assertIs<ServerMessage.RoomJoined>(joinerInbox.next())
        assertEquals(listOf(relay), joined.iceServers)

        val leaked = eavesdropper.any { it.payload.toString(Charsets.ISO_8859_1).contains("relaysecret456") }
        assertFalse(leaked, "the relay login must not appear in broker traffic")
        host.close()
        joiner.close()
    }

    @Test
    fun wrongCodeTimesOutWithAFriendlyError() = runBlocking<Unit> {
        val brokers = listOf(InMemoryBroker("a"))
        val joiner = MqttLobbyChannel(brokers, scope, joinTimeoutMs = 500)
        val inbox = joiner.collectInto()
        joiner.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, "ZZZZZZ", "Sam"))
        val error = assertIs<ServerMessage.Error>(inbox.next())
        assertEquals(ErrorCode.ROOM_NOT_FOUND, error.code)
        assertTrue("ZZZ-ZZZ" in error.message)
    }

    @Test
    fun fifthPlayerIsTurnedAway() = runBlocking<Unit> {
        val brokers = listOf(InMemoryBroker("a"))
        val host = MqttLobbyChannel(brokers, scope)
        val hostInbox = host.collectInto()
        host.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", game))
        val code = assertIs<ServerMessage.RoomCreated>(hostInbox.next()).code
        val joiners = List(3) {
            val j = MqttLobbyChannel(brokers, scope)
            val inbox = j.collectInto()
            j.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, code, "P$it"))
            assertIs<ServerMessage.RoomJoined>(inbox.next())
            j
        }
        val late = MqttLobbyChannel(brokers, scope)
        val lateInbox = late.collectInto()
        late.send(ClientMessage.JoinRoom(PROTOCOL_VERSION, code, "Late"))
        assertEquals(ErrorCode.ROOM_FULL, assertIs<ServerMessage.Error>(lateInbox.next()).code)
        (joiners + late + host).forEach { it.close() }
    }

    @Test
    fun noReachableBrokerIsAnError() = runBlocking<Unit> {
        val channel = MqttLobbyChannel(listOf(InMemoryBroker("x", reachable = false)), scope)
        val result = runCatching { channel.send(ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", game)) }
        assertIs<IOException>(result.exceptionOrNull())
    }

    // ------------------------------------------------------------------------- helpers

    private class Inbox(private val channel: Channel<ServerMessage>) {
        // Generous: key derivation is deliberately slow, and CI machines can be busy.
        suspend fun next(): ServerMessage = withTimeout(15_000) { channel.receive() }
        suspend fun poll(ms: Long): ServerMessage? = kotlinx.coroutines.withTimeoutOrNull(ms) { channel.receive() }
    }

    private fun SignalingChannel.collectInto(): Inbox {
        val channel = Channel<ServerMessage>(Channel.UNLIMITED)
        val source = this
        scope.launch { source.messages().collect { channel.send(it) } }
        return Inbox(channel)
    }

    /** Test hook: the channel's MQTT client id (via reflection, it's private). */
    private fun MqttLobbyChannel.debugClientId(): String =
        MqttLobbyChannel::class.java.getDeclaredField("clientId").apply { isAccessible = true }.get(this) as String
}

/** A tiny MQTT broker in memory: exact-match and "#" subscriptions, last wills, QoS 0. */
class InMemoryBroker(override val name: String, private val reachable: Boolean = true) : MqttWireFactory {
    private val sessions = mutableListOf<Session>()
    private val spies = mutableListOf<MutableList<MqttCodec.Packet.Publish>>()

    private inner class Session : MqttWire {
        val toClient = Channel<ByteArray>(Channel.UNLIMITED)
        val parser = MqttCodec.Parser()
        val subscriptions = mutableSetOf<String>()
        var clientId = ""
        var will: MqttCodec.Will? = null
        var graceful = false
        var open = true

        override suspend fun send(bytes: ByteArray) {
            for (packet in parser.feed(bytes)) onPacket(this, packet)
        }

        override suspend fun receive(): ByteArray? = toClient.receiveCatching().getOrNull()
        override suspend fun close() = drop(this)
    }

    override suspend fun open(): MqttWire {
        if (!reachable) throw IOException("$name is down")
        return Session().also { synchronized(this) { sessions += it } }
    }

    fun spyOnEverything(): List<MqttCodec.Packet.Publish> = mutableListOf<MqttCodec.Packet.Publish>().also { synchronized(this) { spies += it } }

    /** Simulates a lost connection (no DISCONNECT), which triggers the client's last will. */
    fun killClientsOtherThan(@Suppress("UNUSED_PARAMETER") keep: Set<String>, match: (String) -> Boolean) {
        val victims = synchronized(this) { sessions.filter { match(it.clientId) } }
        victims.forEach { drop(it) }
    }

    private fun onPacket(s: Session, packet: MqttCodec.Packet) {
        when (packet) {
            is MqttCodec.Packet.Connect -> {
                s.clientId = packet.clientId
                s.will = packet.will
                s.toClient.trySend(MqttCodec.connAck(0))
            }
            is MqttCodec.Packet.Subscribe -> {
                synchronized(this) { s.subscriptions += packet.topics }
                s.toClient.trySend(MqttCodec.subAck(packet.packetId, packet.topics.map { 0 }))
            }
            is MqttCodec.Packet.Publish -> route(packet.topic, packet.payload)
            MqttCodec.Packet.PingReq -> s.toClient.trySend(MqttCodec.pingResp())
            MqttCodec.Packet.Disconnect -> s.graceful = true
            else -> Unit
        }
    }

    private fun route(topic: String, payload: ByteArray) {
        val targets = synchronized(this) {
            spies.forEach { it += MqttCodec.Packet.Publish(topic, payload) }
            sessions.filter { s -> s.open && s.subscriptions.any { it == topic || it == "#" } }
        }
        val bytes = MqttCodec.publish(topic, payload)
        targets.forEach { it.toClient.trySend(bytes) }
    }

    private fun drop(s: Session) {
        val will = synchronized(this) {
            if (!s.open) return
            s.open = false
            sessions -= s
            if (s.graceful) null else s.will
        }
        s.toClient.close()
        will?.let { route(it.topic, it.payload) }
    }
}
