package dev.partynight.netplay.lobby

import dev.partynight.library.model.RomEntry
import dev.partynight.netplay.webrtc.ConnectionRoute
import dev.partynight.netplay.webrtc.PeerStatus
import dev.partynight.protocol.ControlMessage
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.NetcodeSettings

enum class Role { HOST, JOINER }

enum class LobbyPhase { WAITING, IN_GAME }

/** One line in the room's chat. [slot] 0 = a system notice ("Sam left"). */
data class ChatLine(
    val id: Long,
    val slot: Int,
    val name: String,
    val text: String,
    val atMs: Long,
    val isLocal: Boolean,
) {
    val isSystem: Boolean get() = slot == 0
}

data class LobbyPlayer(
    val id: String,
    val name: String,
    /** Controller port 1..4 (host = 1, joiners get 2, 3, 4 in join order, freed slots reused). */
    val slot: Int,
    val isHost: Boolean,
    val isLocal: Boolean,
    val status: PeerStatus,
    /** Round-trip time to the host, ms. Null for the host itself or before the first measurement. */
    val pingMs: Int?,
    /** Direct or through the relay, for this player's link to the host. Null for the host / unknown. */
    val route: ConnectionRoute? = null,
    /** Why the connection failed, when known (shown under "Connection failed"). */
    val detail: String? = null,
)

sealed interface LobbyState {
    data object Idle : LobbyState

    data class Connecting(val role: Role, val message: String) : LobbyState

    data class InRoom(
        val role: Role,
        val roomCode: String,
        val localSlot: Int,
        val game: GameFingerprint,
        val rom: RomEntry?,
        val players: List<LobbyPlayer>,
        val settings: NetcodeSettings,
        val phase: LobbyPhase,
        val rollbackAllowed: Boolean,
        val canStart: Boolean,
    ) : LobbyState

    data class Failed(val message: String) : LobbyState
}

sealed interface LobbyEvent {
    /** Everyone boots the emulator now. The lockstep/rollback engine takes over from here. */
    data class GameStarted(val rom: RomEntry, val settings: NetcodeSettings, val localSlot: Int) : LobbyEvent
    // The engine for this game is available as LobbyManager.currentGame.

    data class SessionEnded(val reason: String) : LobbyEvent
}

/**
 * What the in-game netplay engine needs from the lobby: the three data channels to each peer.
 * Implemented by [LobbyManager]; faked in the engine's unit tests.
 *
 *  - input:   unreliable + unordered binary (per-frame input packets)
 *  - control: reliable + ordered JSON ([ControlMessage])
 *  - bulk:    reliable + ordered binary (save data / save state transfers, see BlobCodec)
 *
 * Joiners address the host as slot 1; the host addresses each joiner by its slot.
 */
interface NetplayTransport {
    val localSlot: Int
    val isHost: Boolean

    /** Joiner -> host. */
    fun sendToHost(packet: ByteArray)

    /** Host -> every joiner. */
    fun broadcast(packet: ByteArray)

    /** Host -> one joiner. */
    fun sendToSlot(slot: Int, packet: ByteArray)

    /** Called on a network thread with (fromSlot, packet). Pass null to stop listening. */
    fun setInputListener(listener: ((fromSlot: Int, packet: ByteArray) -> Unit)?)

    fun sendControlTo(slot: Int, message: ControlMessage)

    /** False if the channel is closed or its buffer is full (back off and retry). */
    fun sendBulkTo(slot: Int, message: ByteArray): Boolean

    /** Bytes queued on the bulk channel to [slot], for flow control. */
    fun bulkBufferedBytes(slot: Int): Long

    fun setGameListener(listener: GameChannelListener?)
}

/** In-game events from the lobby layer. Called on network/lobby threads. */
interface GameChannelListener {
    fun onControl(fromSlot: Int, message: ControlMessage)
    fun onBulk(fromSlot: Int, message: ByteArray)
    fun onPeerLeft(slot: Int)
    fun onSessionEnded(reason: String)
}
