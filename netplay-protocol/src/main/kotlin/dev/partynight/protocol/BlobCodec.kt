package dev.partynight.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Large binary transfers (battery saves, save states) over the reliable, ordered "bulk" data channel.
 *
 * A transfer is one header message followed by chunks, all on the same ordered channel, so the
 * header always arrives first:
 *   header: 'H' | id:u32 | kind:u8 | frame:i64 | rawSize:u32 | packedSize:u32 | crc32(raw):u32
 *   chunk:  'C' | id:u32 | offset:u32 | bytes...
 * Payloads are deflate-compressed (save states are mostly zeros and shrink ~5-10x).
 */
object BlobCodec {
    const val CHUNK_SIZE = 16 * 1024
    private const val HEADER: Byte = 'H'.code.toByte()
    private const val CHUNK: Byte = 'C'.code.toByte()
    private const val MAX_RAW_SIZE = 256 * 1024 * 1024

    /**
     * SAVE_RAM: the host's battery save, applied after boot (N64).
     * SAVE_STATE: a full state during a re-sync.
     * BOOT_FILES: files a joiner needs *before* booting (GameCube: the host's memory card and the
     * shared clock), so every console starts from the same data.
     * Append only: the kind travels as its ordinal.
     */
    enum class Kind { SAVE_RAM, SAVE_STATE, BOOT_FILES }

    data class Header(val id: Int, val kind: Kind, val frame: Long, val rawSize: Int, val packedSize: Int, val crc: Int)

    /** Splits [raw] into the messages to send, in order. */
    fun encode(id: Int, kind: Kind, frame: Long, raw: ByteArray): List<ByteArray> {
        val packed = deflate(raw)
        val header = ByteBuffer.allocate(1 + 4 + 1 + 8 + 4 + 4 + 4).order(ByteOrder.BIG_ENDIAN)
            .put(HEADER).putInt(id).put(kind.ordinal.toByte()).putLong(frame)
            .putInt(raw.size).putInt(packed.size).putInt(crc(raw)).array()
        val out = ArrayList<ByteArray>(1 + packed.size / CHUNK_SIZE + 1)
        out += header
        var offset = 0
        while (offset < packed.size) {
            val n = minOf(CHUNK_SIZE, packed.size - offset)
            out += ByteBuffer.allocate(9 + n).order(ByteOrder.BIG_ENDIAN)
                .put(CHUNK).putInt(id).putInt(offset).put(packed, offset, n).array()
            offset += n
        }
        return out
    }

    /** Reassembles transfers from one sender. Not thread-safe; feed from a single thread or lock. */
    class Receiver(private val onComplete: (Header, ByteArray) -> Unit, private val onError: (String) -> Unit = {}) {
        private var header: Header? = null
        private var buffer = ByteArray(0)
        private var received = 0

        fun feed(message: ByteArray) {
            if (message.isEmpty()) return
            val buf = ByteBuffer.wrap(message).order(ByteOrder.BIG_ENDIAN)
            try {
                when (buf.get()) {
                    HEADER -> {
                        val h = Header(
                            id = buf.getInt(),
                            kind = Kind.entries.getOrNull(buf.get().toInt()) ?: return onError("unknown blob kind"),
                            frame = buf.getLong(),
                            rawSize = buf.getInt(),
                            packedSize = buf.getInt(),
                            crc = buf.getInt(),
                        )
                        if (h.rawSize !in 0..MAX_RAW_SIZE || h.packedSize !in 0..MAX_RAW_SIZE) return onError("blob too large")
                        header = h
                        buffer = ByteArray(h.packedSize)
                        received = 0
                        if (h.packedSize == 0) finish(h)
                    }
                    CHUNK -> {
                        val h = header ?: return
                        val id = buf.getInt()
                        val offset = buf.getInt()
                        val n = buf.remaining()
                        if (id != h.id || offset < 0 || offset + n > buffer.size) return onError("bad chunk")
                        buf.get(buffer, offset, n)
                        received += n
                        if (received >= h.packedSize) finish(h)
                    }
                }
            } catch (e: RuntimeException) {
                onError("malformed blob message: ${e.message}")
            }
        }

        private fun finish(h: Header) {
            header = null
            val raw = try {
                inflate(buffer, h.rawSize)
            } catch (e: Exception) {
                return onError("blob ${h.id} didn't decompress")
            }
            buffer = ByteArray(0)
            if (crc(raw) != h.crc) return onError("blob ${h.id} failed its checksum")
            onComplete(h, raw)
        }
    }

    fun crc(data: ByteArray): Int = CRC32().apply { update(data) }.value.toInt()

    private fun deflate(raw: ByteArray): ByteArray {
        if (raw.isEmpty()) return raw
        val deflater = Deflater(Deflater.BEST_SPEED)
        deflater.setInput(raw)
        deflater.finish()
        val out = java.io.ByteArrayOutputStream(raw.size / 4 + 64)
        val chunk = ByteArray(64 * 1024)
        while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
        deflater.end()
        return out.toByteArray()
    }

    private fun inflate(packed: ByteArray, rawSize: Int): ByteArray {
        if (rawSize == 0) return ByteArray(0)
        val inflater = Inflater()
        inflater.setInput(packed)
        val out = ByteArray(rawSize)
        var n = 0
        while (n < rawSize && !inflater.finished()) {
            val r = inflater.inflate(out, n, rawSize - n)
            if (r == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            n += r
        }
        inflater.end()
        check(n == rawSize) { "short blob" }
        return out
    }
}
