package dev.partynight.protocol

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun roomCodesAreValidAndNormalize() {
        repeat(1000) {
            val code = RoomCode.generate(Random(it))
            assertEquals(code, RoomCode.normalize(code))
            assertEquals(code, RoomCode.normalize(RoomCode.format(code).lowercase()))
        }
        assertNull(RoomCode.normalize("ABC12"))      // too short
        assertNull(RoomCode.normalize("ABCDE0"))     // '0' is not in the alphabet
        assertEquals("ABC-DEF", RoomCode.format("ABCDEF"))
        assertEquals("ABCD", RoomCode.sanitizePartial("a-b c d"))
    }

    @Test
    fun inputPacketsRoundTrip() {
        val pads = listOf(
            PadState(Buttons.A or Buttons.START, stickX = -128, stickY = 127),
            PadState(Buttons.Y or Buttons.X, cStickX = 5, cStickY = -5, triggerL = 255, triggerR = 128),
        )
        val local = NetPacket.LocalInputs(slot = 3, ackFrame = 1_000_000, startFrame = 1_000_005, inputs = pads)
        assertEquals(local, NetPacketCodec.decode(NetPacketCodec.encode(local)))

        val confirmed = NetPacket.ConfirmedInputs(
            startFrame = 42, playerCount = 4,
            frames = List(MAX_FRAMES_PER_PACKET_TEST) { f -> List(4) { p -> PadState(buttons = f * 4 + p) } },
        )
        assertEquals(confirmed, NetPacketCodec.decode(NetPacketCodec.encode(confirmed)))

        val ping = NetPacket.Ping(seq = 65535, timestampNanos = Long.MAX_VALUE)
        assertEquals(ping, NetPacketCodec.decode(NetPacketCodec.encode(ping)))
    }

    @Test
    fun maxSizedPacketFitsInOneDatagram() {
        val confirmed = NetPacket.ConfirmedInputs(
            0, 4, List(NetPacketCodec.MAX_FRAMES_PER_PACKET) { List(4) { PadState.NEUTRAL } },
        )
        assertTrue(NetPacketCodec.encode(confirmed).size <= 1200)
    }

    @Test
    fun garbageNeverThrows() {
        val rnd = Random(7)
        repeat(10_000) { NetPacketCodec.decode(rnd.nextBytes(rnd.nextInt(0, 64))) }
        assertNull(NetPacketCodec.decode(byteArrayOf()))
    }

    @Test
    fun signalingJsonRoundTrip() {
        val fp = GameFingerprint(Platform.N64, "NMVE", 0, "1A2B3C4D5E6F7A8B", "Mario Party 3")
        val msgs: List<ClientMessage> = listOf(
            ClientMessage.CreateRoom(PROTOCOL_VERSION, "Alex", fp),
            ClientMessage.JoinRoom(PROTOCOL_VERSION, "ABCDEF", "Sam"),
            ClientMessage.Relay("p2", SignalPayload.Ice("0", 0, "candidate:1 1 udp ...")),
            ClientMessage.Leave,
        )
        msgs.forEach { m ->
            val json = SignalJson.encodeToString(ClientMessage.serializer(), m)
            assertEquals(m, SignalJson.decodeFromString(ClientMessage.serializer(), json))
        }
        val control = ControlMessage.LobbySnapshot(NetcodeSettings(), mapOf(2 to 48, 3 to 95))
        val json = SignalJson.encodeToString(ControlMessage.serializer(), control)
        assertEquals(control, SignalJson.decodeFromString(ControlMessage.serializer(), json))
    }

    @Test
    fun padStatePacksIntoOneLongLosslessly() {
        val extremes = listOf(
            PadState.NEUTRAL,
            PadState(0xFFFF, -128, 127, 127, -128, 255, 0),
            PadState(Buttons.A or Buttons.C_UP, stickX = -1, stickY = 1, triggerL = 128, triggerR = 255),
        )
        extremes.forEach { assertEquals(it, PadState.unpack(it.pack())) }
        // Byte layout is shared with the C++ bridge: buttons in the low 16 bits, stickX next.
        assertEquals(0x00FF_0001L, PadState(Buttons.A, stickX = -1).pack())
    }

    @Test
    fun recommendedDelayScalesWithPing() {
        assertEquals(1, NetcodeSettings.recommendedDelay(0))
        assertEquals(5, NetcodeSettings.recommendedDelay(60))   // full 60 ms round trip -> 4 frames + 1
        assertEquals(3, NetcodeSettings.recommendedDelay(20))
        assertEquals(NetcodeSettings.MAX_DELAY, NetcodeSettings.recommendedDelay(2000))
    }

    @Test
    fun blobsRoundTripCompressedAndChunked() {
        val raw = ByteArray(300_000) { i -> if (i % 1000 < 10) (i / 7).toByte() else 0 } // state-like: mostly zeros
        val messages = BlobCodec.encode(7, BlobCodec.Kind.SAVE_STATE, 1234L, raw)
        assertTrue(messages.size in 2..20, "compressed into a few chunks, got ${messages.size}")
        messages.forEach { assertTrue(it.size <= BlobCodec.CHUNK_SIZE + 9) }

        var got: Pair<BlobCodec.Header, ByteArray>? = null
        val receiver = BlobCodec.Receiver({ h, data -> got = h to data })
        messages.forEach(receiver::feed)
        val (header, data) = got!!
        assertEquals(1234L, header.frame)
        assertEquals(BlobCodec.Kind.SAVE_STATE, header.kind)
        assertTrue(raw.contentEquals(data))

        // Empty blobs (a game without battery save) still complete.
        var empty: ByteArray? = null
        BlobCodec.Receiver({ _, d -> empty = d }).let { r -> BlobCodec.encode(1, BlobCodec.Kind.SAVE_RAM, 0, ByteArray(0)).forEach(r::feed) }
        assertEquals(0, empty!!.size)
    }

    @Test
    fun corruptedBlobIsRejected() {
        val messages = BlobCodec.encode(3, BlobCodec.Kind.SAVE_RAM, 0, ByteArray(5000) { it.toByte() }).toMutableList()
        messages[1] = messages[1].copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        var error: String? = null
        var completed = false
        val receiver = BlobCodec.Receiver({ _, _ -> completed = true }, { error = it })
        messages.forEach(receiver::feed)
        assertTrue(!completed && error != null)
    }

    private companion object {
        const val MAX_FRAMES_PER_PACKET_TEST = 16
    }
}
