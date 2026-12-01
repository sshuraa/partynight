package dev.partynight.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * JSON messages exchanged over the WebSocket between the app and the signaling server.
 *
 * The server only does three things: hands out room codes, assigns controller slots, and relays
 * WebRTC offers/answers/ICE candidates between the host and each joiner. Game traffic never touches
 * it; that flows peer-to-peer over WebRTC data channels (or via a TURN relay when NAT forces it).
 */
const val PROTOCOL_VERSION = 1
const val MAX_PLAYERS = 4
const val HOST_SLOT = 1

val SignalJson: Json = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
enum class Platform { N64, GAMECUBE }

/**
 * Identifies the exact game dump. Every player must have a matching ROM, otherwise the
 * emulators desync on frame one.
 *  - N64: [gameId] = 4-char cartridge code (e.g. "NMWE"), [contentHash] = header CRC1+CRC2.
 *  - GameCube: [gameId] = 6-char disc ID (e.g. "GP5E01"), [revision] = disc version,
 *    [contentHash] = disc number. (RVZ and ISO of the same disc match, which is what we want.)
 */
@Serializable
data class GameFingerprint(
    val platform: Platform,
    val gameId: String,
    val revision: Int,
    val contentHash: String,
    val title: String,
) {
    fun matches(other: GameFingerprint): Boolean =
        platform == other.platform && gameId == other.gameId &&
            revision == other.revision && contentHash == other.contentHash
}

@Serializable
data class PlayerInfo(
    val id: String,
    val name: String,
    /** Controller port, 1..4. The host is always 1. */
    val slot: Int,
)

@Serializable
data class IceServerConfig(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

// ---------------------------------------------------------------------------------------------
// Client -> Server
// ---------------------------------------------------------------------------------------------

@Serializable
sealed interface ClientMessage {
    @Serializable
    @SerialName("create_room")
    data class CreateRoom(
        val protocolVersion: Int,
        val playerName: String,
        val game: GameFingerprint,
    ) : ClientMessage

    @Serializable
    @SerialName("join_room")
    data class JoinRoom(
        val protocolVersion: Int,
        val code: String,
        val playerName: String,
    ) : ClientMessage

    /** Forward a WebRTC signaling payload to another member of the room. */
    @Serializable
    @SerialName("relay")
    data class Relay(val to: String, val payload: SignalPayload) : ClientMessage

    /** Host only: stop accepting joins once the match starts. */
    @Serializable
    @SerialName("lock_room")
    data class LockRoom(val locked: Boolean) : ClientMessage

    @Serializable
    @SerialName("leave")
    data object Leave : ClientMessage
}

// ---------------------------------------------------------------------------------------------
// Server -> Client
// ---------------------------------------------------------------------------------------------

@Serializable
sealed interface ServerMessage {
    @Serializable
    @SerialName("room_created")
    data class RoomCreated(
        val code: String,
        val you: PlayerInfo,
        val iceServers: List<IceServerConfig>,
    ) : ServerMessage

    @Serializable
    @SerialName("room_joined")
    data class RoomJoined(
        val code: String,
        val you: PlayerInfo,
        val hostId: String,
        val players: List<PlayerInfo>,
        val game: GameFingerprint,
        val iceServers: List<IceServerConfig>,
    ) : ServerMessage

    @Serializable
    @SerialName("player_joined")
    data class PlayerJoined(val player: PlayerInfo) : ServerMessage

    @Serializable
    @SerialName("player_left")
    data class PlayerLeft(val playerId: String, val slot: Int) : ServerMessage

    @Serializable
    @SerialName("relayed")
    data class Relayed(val from: String, val payload: SignalPayload) : ServerMessage

    @Serializable
    @SerialName("room_closed")
    data class RoomClosed(val reason: String) : ServerMessage

    @Serializable
    @SerialName("error")
    data class Error(val code: ErrorCode, val message: String) : ServerMessage
}

@Serializable
enum class ErrorCode { ROOM_NOT_FOUND, ROOM_FULL, ROOM_LOCKED, VERSION_MISMATCH, BAD_REQUEST, RATE_LIMITED, SERVER_FULL }

@Serializable
sealed interface SignalPayload {
    @Serializable
    @SerialName("offer")
    data class Offer(val sdp: String) : SignalPayload

    @Serializable
    @SerialName("answer")
    data class Answer(val sdp: String) : SignalPayload

    @Serializable
    @SerialName("ice")
    data class Ice(val sdpMid: String?, val sdpMLineIndex: Int, val candidate: String) : SignalPayload
}
