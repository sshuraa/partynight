package dev.partynight.protocol.lobby

import dev.partynight.protocol.ErrorCode
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.HOST_SLOT
import dev.partynight.protocol.IceServerConfig
import dev.partynight.protocol.MAX_PLAYERS
import dev.partynight.protocol.PlayerInfo
import dev.partynight.protocol.RoomCode
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalPayload
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Anything that can receive server messages (a WebSocket in production, a fake in tests). */
fun interface MessageSink {
    suspend fun send(message: ServerMessage)
}

class Member(val info: PlayerInfo, val sink: MessageSink)

class Room(val code: String, val game: GameFingerprint, val hostId: String) {
    val members = LinkedHashMap<String, Member>()
    var locked = false

    fun freeSlot(): Int? = (HOST_SLOT + 1..MAX_PLAYERS).firstOrNull { s -> members.values.none { it.info.slot == s } }
}

sealed interface JoinResult {
    data class Ok(val room: Room, val member: Member) : JoinResult
    data class Rejected(val code: ErrorCode, val message: String) : JoinResult
}

/**
 * In-memory room table: room codes, controller slots, and relaying WebRTC signaling between the
 * host and joiners. Used by the standalone signaling server (many rooms) and by the hosting phone
 * itself in the built-in online lobby (one room). All mutations go through one mutex.
 */
class RoomRegistry(
    private val iceServersFor: (playerId: String) -> List<IceServerConfig> = { emptyList() },
    private val maxRooms: Int = 10_000,
) {
    private val mutex = Mutex()
    private val rooms = HashMap<String, Room>()

    suspend fun roomCount(): Int = mutex.withLock { rooms.size }

    /** [code] lets the caller pick the room code (the phone lobby needs it before going online). */
    suspend fun create(name: String, game: GameFingerprint, sink: MessageSink, code: String? = null): JoinResult {
        val (room, member) = mutex.withLock {
            if (rooms.size >= maxRooms) {
                return JoinResult.Rejected(ErrorCode.SERVER_FULL, "Server is full, try again later")
            }
            var roomCode = code ?: RoomCode.generate()
            while (roomCode in rooms) roomCode = RoomCode.generate()
            val host = Member(PlayerInfo(newId(), cleanName(name), HOST_SLOT), sink)
            val room = Room(roomCode, game, host.info.id).also { it.members[host.info.id] = host }
            rooms[roomCode] = room
            room to host
        }
        sink.send(ServerMessage.RoomCreated(room.code, member.info, iceServersFor(member.info.id)))
        return JoinResult.Ok(room, member)
    }

    suspend fun join(rawCode: String, name: String, sink: MessageSink): JoinResult {
        val code = RoomCode.normalize(rawCode)
            ?: return JoinResult.Rejected(ErrorCode.ROOM_NOT_FOUND, "That room code isn't valid")

        val (room, member, others) = mutex.withLock {
            val room = rooms[code]
                ?: return JoinResult.Rejected(ErrorCode.ROOM_NOT_FOUND, "No room with code ${RoomCode.format(code)}")
            if (room.locked) return JoinResult.Rejected(ErrorCode.ROOM_LOCKED, "That game has already started")
            val slot = room.freeSlot() ?: return JoinResult.Rejected(ErrorCode.ROOM_FULL, "Room is full (4/4)")
            val member = Member(PlayerInfo(newId(), cleanName(name), slot), sink)
            val others = room.members.values.toList()
            room.members[member.info.id] = member
            Triple(room, member, others)
        }

        sink.send(
            ServerMessage.RoomJoined(
                code = room.code,
                you = member.info,
                hostId = room.hostId,
                players = (others.map { it.info } + member.info).sortedBy { it.slot },
                game = room.game,
                iceServers = iceServersFor(member.info.id),
            ),
        )
        // The host reacts to PlayerJoined by sending this joiner a WebRTC offer.
        others.forEach { it.sink.trySend(ServerMessage.PlayerJoined(member.info)) }
        return JoinResult.Ok(room, member)
    }

    suspend fun relay(room: Room, from: Member, to: String, payload: SignalPayload) {
        val target = mutex.withLock { room.members[to] } ?: return
        // Star topology: only host <-> joiner links exist, so refuse joiner <-> joiner relays.
        if (from.info.id != room.hostId && to != room.hostId) return
        target.sink.trySend(ServerMessage.Relayed(from.info.id, payload))
    }

    suspend fun setLocked(room: Room, by: Member, locked: Boolean) = mutex.withLock {
        if (by.info.id == room.hostId) room.locked = locked
    }

    suspend fun leave(room: Room, member: Member) {
        val (closed, remaining) = mutex.withLock {
            if (room.members.remove(member.info.id) == null) return
            val closed = member.info.id == room.hostId
            if (closed) rooms.remove(room.code)
            closed to room.members.values.toList()
        }
        // No host migration: the host runs the authoritative input timeline, so the room ends with it.
        val message = if (closed) ServerMessage.RoomClosed("The host left the room")
        else ServerMessage.PlayerLeft(member.info.id, member.info.slot)
        remaining.forEach { it.sink.trySend(message) }
    }

    private fun newId() = UUID.randomUUID().toString().take(8)

    private fun cleanName(raw: String) =
        raw.filter { !it.isISOControl() }.trim().take(16).ifEmpty { "Player" }

    private suspend fun MessageSink.trySend(message: ServerMessage) {
        runCatching { send(message) } // a peer whose socket just died is cleaned up by its own handler
    }
}
