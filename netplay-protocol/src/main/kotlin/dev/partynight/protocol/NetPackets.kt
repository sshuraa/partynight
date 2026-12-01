package dev.partynight.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One controller's state for one frame, packed into 8 bytes on the wire.
 * Covers both the N64 pad and the GameCube pad (unused fields stay 0).
 */
data class PadState(
    /** Bitmask of [Buttons]. */
    val buttons: Int = 0,
    /** Main stick, -128..127 (+X = right, +Y = up). */
    val stickX: Int = 0,
    val stickY: Int = 0,
    /** GameCube C-stick, -128..127, same axes (N64 C-buttons are digital and live in [buttons]). */
    val cStickX: Int = 0,
    val cStickY: Int = 0,
    /** GameCube analog triggers, 0..255. */
    val triggerL: Int = 0,
    val triggerR: Int = 0,
) {
    /**
     * All 8 bytes in one Long, the format the native emulator bridge consumes (one atomic store per
     * frame, no allocation): bits 0-15 buttons, then stickX, stickY, cStickX, cStickY, triggerL,
     * triggerR as one byte each. Must stay in sync with PadState::unpack in input_mapper.cpp.
     */
    fun pack(): Long =
        (buttons.toLong() and 0xFFFF) or
            ((stickX.coerceIn(-128, 127).toLong() and 0xFF) shl 16) or
            ((stickY.coerceIn(-128, 127).toLong() and 0xFF) shl 24) or
            ((cStickX.coerceIn(-128, 127).toLong() and 0xFF) shl 32) or
            ((cStickY.coerceIn(-128, 127).toLong() and 0xFF) shl 40) or
            ((triggerL.coerceIn(0, 255).toLong() and 0xFF) shl 48) or
            ((triggerR.coerceIn(0, 255).toLong() and 0xFF) shl 56)

    fun isPressed(button: Int): Boolean = buttons and button != 0

    companion object {
        const val WIRE_SIZE = 8
        val NEUTRAL = PadState()

        fun unpack(v: Long) = PadState(
            buttons = (v and 0xFFFF).toInt(),
            stickX = (v shr 16).toByte().toInt(),
            stickY = (v shr 24).toByte().toInt(),
            cStickX = (v shr 32).toByte().toInt(),
            cStickY = (v shr 40).toByte().toInt(),
            triggerL = ((v shr 48) and 0xFF).toInt(),
            triggerR = ((v shr 56) and 0xFF).toInt(),
        )
    }
}

object Buttons {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val Z = 1 shl 2
    const val START = 1 shl 3
    const val DPAD_UP = 1 shl 4
    const val DPAD_DOWN = 1 shl 5
    const val DPAD_LEFT = 1 shl 6
    const val DPAD_RIGHT = 1 shl 7
    const val L = 1 shl 8
    const val R = 1 shl 9
    const val C_UP = 1 shl 10
    const val C_DOWN = 1 shl 11
    const val C_LEFT = 1 shl 12
    const val C_RIGHT = 1 shl 13
    const val X = 1 shl 14   // GameCube
    const val Y = 1 shl 15   // GameCube
}

/**
 * Binary packets on the *unreliable, unordered* data channel (UDP-like: no head-of-line blocking).
 * Loss is handled by redundancy: every packet repeats the last few frames of input instead of
 * waiting for retransmits.
 */
sealed interface NetPacket {
    /** Joiner -> host: this player's inputs for [startFrame] .. startFrame+inputs.size-1. */
    data class LocalInputs(
        val slot: Int,
        /** Highest frame for which this joiner has received the host's confirmed inputs. */
        val ackFrame: Int,
        val startFrame: Int,
        val inputs: List<PadState>,
    ) : NetPacket

    /** Host -> joiners: authoritative inputs of every player, frames[i][slot-1]. */
    data class ConfirmedInputs(
        val startFrame: Int,
        val playerCount: Int,
        val frames: List<List<PadState>>,
    ) : NetPacket

    data class Ping(val seq: Int, val timestampNanos: Long) : NetPacket
    data class Pong(val seq: Int, val timestampNanos: Long) : NetPacket
}

object NetPacketCodec {
    const val TYPE_LOCAL_INPUTS: Byte = 0x01
    const val TYPE_CONFIRMED_INPUTS: Byte = 0x02
    const val TYPE_PING: Byte = 0x03
    const val TYPE_PONG: Byte = 0x04

    /** Upper bound on frames per packet; keeps every packet well under one MTU (~1200 bytes). */
    const val MAX_FRAMES_PER_PACKET = 32

    fun encode(packet: NetPacket): ByteArray = when (packet) {
        is NetPacket.LocalInputs -> {
            require(packet.inputs.size in 1..MAX_FRAMES_PER_PACKET)
            val buf = buffer(1 + 1 + 4 + 4 + 1 + packet.inputs.size * PadState.WIRE_SIZE)
            buf.put(TYPE_LOCAL_INPUTS)
            buf.put(packet.slot.toByte())
            buf.putInt(packet.ackFrame)
            buf.putInt(packet.startFrame)
            buf.put(packet.inputs.size.toByte())
            packet.inputs.forEach { buf.putPad(it) }
            buf.array()
        }

        is NetPacket.ConfirmedInputs -> {
            require(packet.frames.size in 1..MAX_FRAMES_PER_PACKET)
            require(packet.playerCount in 1..MAX_PLAYERS)
            val buf = buffer(1 + 4 + 1 + 1 + packet.frames.size * packet.playerCount * PadState.WIRE_SIZE)
            buf.put(TYPE_CONFIRMED_INPUTS)
            buf.putInt(packet.startFrame)
            buf.put(packet.frames.size.toByte())
            buf.put(packet.playerCount.toByte())
            packet.frames.forEach { frame ->
                require(frame.size == packet.playerCount)
                frame.forEach { buf.putPad(it) }
            }
            buf.array()
        }

        is NetPacket.Ping -> buffer(1 + 2 + 8).put(TYPE_PING).putShort(packet.seq.toShort())
            .putLong(packet.timestampNanos).array()

        is NetPacket.Pong -> buffer(1 + 2 + 8).put(TYPE_PONG).putShort(packet.seq.toShort())
            .putLong(packet.timestampNanos).array()
    }

    /** Returns null for malformed or unknown packets. Never throws on hostile input. */
    fun decode(bytes: ByteArray): NetPacket? = try {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        when (buf.get()) {
            TYPE_LOCAL_INPUTS -> {
                val slot = buf.get().toInt()
                val ack = buf.getInt()
                val start = buf.getInt()
                val count = buf.get().toInt() and 0xFF
                if (slot !in 1..MAX_PLAYERS || count !in 1..MAX_FRAMES_PER_PACKET) return null
                NetPacket.LocalInputs(slot, ack, start, List(count) { buf.getPad() })
            }

            TYPE_CONFIRMED_INPUTS -> {
                val start = buf.getInt()
                val count = buf.get().toInt() and 0xFF
                val players = buf.get().toInt() and 0xFF
                if (count !in 1..MAX_FRAMES_PER_PACKET || players !in 1..MAX_PLAYERS) return null
                NetPacket.ConfirmedInputs(start, players, List(count) { List(players) { buf.getPad() } })
            }

            TYPE_PING -> NetPacket.Ping(buf.getShort().toInt() and 0xFFFF, buf.getLong())
            TYPE_PONG -> NetPacket.Pong(buf.getShort().toInt() and 0xFFFF, buf.getLong())
            else -> null
        }
    } catch (_: RuntimeException) {
        null // BufferUnderflowException etc.
    }

    /** Cheap type check for the hot path (avoid decoding input packets just to route pings). */
    fun peekType(bytes: ByteArray): Byte = if (bytes.isEmpty()) 0 else bytes[0]

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)

    private fun ByteBuffer.putPad(p: PadState) {
        putShort(p.buttons.toShort())
        put(p.stickX.coerceIn(-128, 127).toByte())
        put(p.stickY.coerceIn(-128, 127).toByte())
        put(p.cStickX.coerceIn(-128, 127).toByte())
        put(p.cStickY.coerceIn(-128, 127).toByte())
        put(p.triggerL.coerceIn(0, 255).toByte())
        put(p.triggerR.coerceIn(0, 255).toByte())
    }

    private fun ByteBuffer.getPad() = PadState(
        buttons = getShort().toInt() and 0xFFFF,
        stickX = get().toInt(),
        stickY = get().toInt(),
        cStickX = get().toInt(),
        cStickY = get().toInt(),
        triggerL = get().toInt() and 0xFF,
        triggerR = get().toInt() and 0xFF,
    )
}
