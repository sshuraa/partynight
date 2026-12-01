package dev.partynight.protocol.mqtt

import java.io.ByteArrayOutputStream

/**
 * The subset of MQTT 3.1.1 the online lobby needs: connect (with a last-will message), subscribe,
 * QoS 0 publish, keep-alive pings, disconnect. Both directions are implemented so the in-memory
 * test broker can reuse the same parser.
 */
object MqttCodec {
    data class Will(val topic: String, val payload: ByteArray)

    sealed interface Packet {
        data class Connect(val clientId: String, val keepAliveSec: Int, val will: Will?) : Packet
        data class ConnAck(val returnCode: Int) : Packet
        data class Subscribe(val packetId: Int, val topics: List<String>) : Packet
        data class SubAck(val packetId: Int, val codes: List<Int>) : Packet
        class Publish(val topic: String, val payload: ByteArray, val qos: Int = 0, val packetId: Int = 0) : Packet
        data class PubAck(val packetId: Int) : Packet
        data object PingReq : Packet
        data object PingResp : Packet
        data object Disconnect : Packet
        data class Unknown(val type: Int) : Packet
    }

    // ------------------------------------------------------------------------------- encoding

    fun connect(clientId: String, keepAliveSec: Int, will: Will?): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeString("MQTT")
        body.write(4) // protocol level 3.1.1
        var flags = 0x02 // clean session
        if (will != null) flags = flags or 0x04 // will flag, QoS 0, not retained
        body.write(flags)
        body.writeShort(keepAliveSec)
        body.writeString(clientId)
        if (will != null) {
            body.writeString(will.topic)
            body.writeBinary(will.payload)
        }
        return packet(0x10, body.toByteArray())
    }

    fun connAck(returnCode: Int): ByteArray = packet(0x20, byteArrayOf(0, returnCode.toByte()))

    fun subscribe(packetId: Int, topic: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeShort(packetId)
        body.writeString(topic)
        body.write(0) // requested QoS 0
        return packet(0x82, body.toByteArray())
    }

    fun subAck(packetId: Int, codes: List<Int>): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeShort(packetId)
        codes.forEach { body.write(it) }
        return packet(0x90, body.toByteArray())
    }

    fun publish(topic: String, payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        body.writeString(topic)
        body.write(payload)
        return packet(0x30, body.toByteArray())
    }

    fun pubAck(packetId: Int): ByteArray = packet(0x40, byteArrayOf((packetId shr 8).toByte(), packetId.toByte()))
    fun pingReq(): ByteArray = byteArrayOf(0xC0.toByte(), 0)
    fun pingResp(): ByteArray = byteArrayOf(0xD0.toByte(), 0)
    fun disconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0)

    private fun packet(header: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 5)
        out.write(header)
        var length = body.size
        do { // "remaining length": 7 bits per byte, high bit = more bytes follow
            var digit = length % 128
            length /= 128
            if (length > 0) digit = digit or 0x80
            out.write(digit)
        } while (length > 0)
        out.write(body)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeShort(v: Int) { write((v shr 8) and 0xFF); write(v and 0xFF) }
    private fun ByteArrayOutputStream.writeBinary(b: ByteArray) { writeShort(b.size); write(b) }
    private fun ByteArrayOutputStream.writeString(s: String) = writeBinary(s.toByteArray(Charsets.UTF_8))

    // ------------------------------------------------------------------------------- decoding

    /**
     * Incremental parser: WebSocket frames don't have to line up with MQTT packets, so bytes are
     * buffered until a whole packet is available.
     */
    class Parser(private val maxPacketSize: Int = 1 shl 20) {
        private var buffer = ByteArray(0)

        fun feed(bytes: ByteArray): List<Packet> {
            buffer += bytes
            val packets = ArrayList<Packet>()
            while (true) {
                if (buffer.size < 2) break
                var multiplier = 1
                var length = 0
                var pos = 1
                var complete = false
                while (pos < buffer.size && pos <= 4) {
                    val digit = buffer[pos].toInt() and 0xFF
                    length += (digit and 0x7F) * multiplier
                    multiplier *= 128
                    pos++
                    if (digit and 0x80 == 0) { complete = true; break }
                }
                if (!complete) {
                    require(pos <= 4) { "malformed remaining length" }
                    break
                }
                require(length <= maxPacketSize) { "MQTT packet too large ($length bytes)" }
                if (buffer.size < pos + length) break
                val header = buffer[0].toInt() and 0xFF
                packets += decode(header, buffer.copyOfRange(pos, pos + length))
                buffer = buffer.copyOfRange(pos + length, buffer.size)
            }
            return packets
        }

        private fun decode(header: Int, body: ByteArray): Packet {
            val r = Reader(body)
            return when (header shr 4) {
                1 -> {
                    r.string() // "MQTT"
                    r.byte()   // level
                    val flags = r.byte()
                    val keepAlive = r.short()
                    val clientId = r.string()
                    val will = if (flags and 0x04 != 0) Will(r.string(), r.binary()) else null
                    Packet.Connect(clientId, keepAlive, will)
                }
                2 -> { r.byte(); Packet.ConnAck(r.byte()) }
                3 -> {
                    val qos = (header shr 1) and 0x03
                    val topic = r.string()
                    val id = if (qos > 0) r.short() else 0
                    Packet.Publish(topic, r.rest(), qos, id)
                }
                4 -> Packet.PubAck(r.short())
                8 -> {
                    val id = r.short()
                    val topics = ArrayList<String>()
                    while (r.remaining() > 0) { topics += r.string(); r.byte() }
                    Packet.Subscribe(id, topics)
                }
                9 -> Packet.SubAck(r.short(), generateSequence { if (r.remaining() > 0) r.byte() else null }.toList())
                12 -> Packet.PingReq
                13 -> Packet.PingResp
                14 -> Packet.Disconnect
                else -> Packet.Unknown(header shr 4)
            }
        }
    }

    private class Reader(private val b: ByteArray) {
        private var i = 0
        fun remaining() = b.size - i
        fun byte(): Int = b[i++].toInt() and 0xFF
        fun short(): Int = (byte() shl 8) or byte()
        fun binary(): ByteArray { val n = short(); return b.copyOfRange(i, i + n).also { i += n } }
        fun string(): String = String(binary(), Charsets.UTF_8)
        fun rest(): ByteArray = b.copyOfRange(i, b.size).also { i = b.size }
    }
}
