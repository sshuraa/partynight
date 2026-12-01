package dev.partynight.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * JSON messages on the *reliable, ordered* WebRTC data channel between host and each joiner.
 * Low-frequency lobby/session control only. Per-frame input goes over the unreliable channel
 * as compact binary packets (see [NetPacketCodec]).
 */
@Serializable
enum class NetcodeMode {
    /** Lockstep with a fixed input delay. Works for every core; the only option for GameCube. */
    DELAY,

    /** Predict remote inputs and re-simulate on mispredict. N64 only (needs fast, small save states). */
    ROLLBACK,
}

@Serializable
data class NetcodeSettings(
    val mode: NetcodeMode = NetcodeMode.DELAY,
    /** Frames between pressing a button and it taking effect (60 fps -> 1 frame ≈ 16.7 ms). */
    val inputDelayFrames: Int = 2,
    /** Host recalculates [inputDelayFrames] from the worst ping in the room. */
    val autoDelay: Boolean = true,
    val maxRollbackFrames: Int = 6,
) {
    companion object {
        const val MIN_DELAY = 0
        const val MAX_DELAY = 8
        private const val FRAME_MS = 1000.0 / 60.0

        /**
         * In the star topology a joiner's input travels to the host and comes back confirmed before
         * the joiner may use it, so the delay must cover a full round trip. Plus one frame of jitter.
         */
        fun recommendedDelay(worstRttMs: Int): Int =
            (kotlin.math.ceil(worstRttMs / FRAME_MS).toInt() + 1).coerceIn(1, MAX_DELAY)
    }
}

@Serializable
sealed interface ControlMessage {
    /** Host -> joiners, about once a second: current settings and everyone's ping to the host. */
    @Serializable
    @SerialName("snapshot")
    data class LobbySnapshot(
        val settings: NetcodeSettings,
        /** slot -> round-trip time to host in ms. */
        val pings: Map<Int, Int>,
        /** slot -> "DIRECT" or "RELAYED" (how that player's link to the host travels). */
        val routes: Map<Int, String> = emptyMap(),
    ) : ControlMessage

    /** Host -> joiners: everyone boots the core with these settings and starts at frame 0. */
    @Serializable
    @SerialName("start")
    data class StartGame(val settings: NetcodeSettings) : ControlMessage

    // ---- In-game (netplay engine) ----

    /** Joiner -> host: a blob (save data / save state) arrived intact and was applied. */
    @Serializable
    @SerialName("blob_ack")
    data class BlobAck(val blobId: Int) : ControlMessage

    /**
     * Joiner -> host: hash of emulated RAM at the start of [frame], for desync detection.
     * [epoch] = number of resyncs so far, so a hash from before a resync is never compared after it.
     */
    @Serializable
    @SerialName("desync_check")
    data class DesyncCheck(val frame: Long, val hash: Long, val epoch: Int = 0) : ControlMessage

    /** Host -> joiners: emulators drifted apart; hold still, a save state for [frame] is coming. */
    @Serializable
    @SerialName("resync_begin")
    data class ResyncBegin(val frame: Long) : ControlMessage

    /**
     * Chat. Joiner -> host: just [text] (the host ignores any name/slot a joiner claims).
     * Host -> joiners: [text] stamped with the sender's [fromSlot] and [name] from the room roster.
     * The host doesn't echo a message back to its sender, who already shows it locally.
     */
    @Serializable
    @SerialName("chat")
    data class Chat(val text: String, val fromSlot: Int = 0, val name: String = "") : ControlMessage

    /**
     * Host -> joiners: the host paused or resumed the game for everyone. The engine itself is
     * frozen by the host simply not confirming further frames (so everyone stops on the same frame);
     * this message only lets joiners show "Paused by host" instead of "Waiting for…".
     */
    @Serializable
    @SerialName("pause")
    data class Pause(val paused: Boolean) : ControlMessage

    /** Either direction: graceful goodbye so the other side doesn't wait for an ICE timeout. */
    @Serializable
    @SerialName("bye")
    data object Bye : ControlMessage
}
