package dev.partynight.signaling

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ErrorCode
import dev.partynight.protocol.PROTOCOL_VERSION
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalJson
import dev.partynight.protocol.lobby.JoinResult
import dev.partynight.protocol.lobby.MessageSink
import dev.partynight.protocol.lobby.RoomRegistry
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory

/** Handles one WebSocket: at most one room membership per connection. */
class ClientConnection(
    private val session: DefaultWebSocketSession,
    private val registry: RoomRegistry,
) {
    private val log = LoggerFactory.getLogger(ClientConnection::class.java)
    private val sendLock = Mutex()
    private val sink = MessageSink { message ->
        val text = SignalJson.encodeToString(ServerMessage.serializer(), message)
        sendLock.withLock { session.send(Frame.Text(text)) }
    }

    private var membership: JoinResult.Ok? = null
    private var joinAttempts = 0

    suspend fun run() {
        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val message = runCatching {
                    SignalJson.decodeFromString(ClientMessage.serializer(), frame.readText())
                }.getOrNull()
                if (message == null) {
                    sink.send(ServerMessage.Error(ErrorCode.BAD_REQUEST, "Malformed message"))
                    continue
                }
                handle(message)
            }
        } finally {
            membership?.let { registry.leave(it.room, it.member) }
        }
    }

    private suspend fun handle(message: ClientMessage) {
        val current = membership
        when (message) {
            is ClientMessage.CreateRoom -> {
                if (!checkVersion(message.protocolVersion) || current != null) return
                accept(registry.create(message.playerName, message.game, sink))
                membership?.let { log.info("room {} created ({})", it.room.code, it.room.game.title) }
            }

            is ClientMessage.JoinRoom -> {
                if (!checkVersion(message.protocolVersion) || current != null) return
                if (++joinAttempts > MAX_JOIN_ATTEMPTS) {
                    sink.send(ServerMessage.Error(ErrorCode.RATE_LIMITED, "Too many attempts, reconnect and try again"))
                    return
                }
                accept(registry.join(message.code, message.playerName, sink))
            }

            is ClientMessage.Relay -> current?.let { registry.relay(it.room, it.member, message.to, message.payload) }
            is ClientMessage.LockRoom -> current?.let { registry.setLocked(it.room, it.member, message.locked) }
            ClientMessage.Leave -> current?.let {
                registry.leave(it.room, it.member)
                membership = null
            }
        }
    }

    private suspend fun accept(result: JoinResult) {
        when (result) {
            is JoinResult.Ok -> membership = result
            is JoinResult.Rejected -> sink.send(ServerMessage.Error(result.code, result.message))
        }
    }

    private suspend fun checkVersion(version: Int): Boolean {
        if (version == PROTOCOL_VERSION) return true
        sink.send(ServerMessage.Error(ErrorCode.VERSION_MISMATCH, "Please update the app (protocol $version vs $PROTOCOL_VERSION)"))
        return false
    }

    private companion object {
        const val MAX_JOIN_ATTEMPTS = 10
    }
}
