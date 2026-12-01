package dev.partynight.netplay.signaling

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalJson
import dev.partynight.protocol.lobby.SignalingChannel
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One WebSocket connection to your own signaling server. Create a new instance per lobby session. */
class SignalingClient(private val http: HttpClient, private val url: String) : SignalingChannel {
    override val description: String get() = url

    private var session: DefaultClientWebSocketSession? = null
    private val sendLock = Mutex()

    override suspend fun connect() {
        session = http.webSocketSession(url)
    }

    /** Server messages until the socket closes. Unknown/malformed messages are skipped. */
    override fun messages(): Flow<ServerMessage> = flow {
        val s = checkNotNull(session) { "connect() first" }
        for (frame in s.incoming) {
            if (frame !is Frame.Text) continue
            val message = runCatching { SignalJson.decodeFromString(ServerMessage.serializer(), frame.readText()) }.getOrNull()
            if (message != null) emit(message)
        }
    }

    override suspend fun send(message: ClientMessage) {
        val s = session ?: return
        val text = SignalJson.encodeToString(ClientMessage.serializer(), message)
        sendLock.withLock { s.send(Frame.Text(text)) }
    }

    override suspend fun close() {
        session?.close()
        session = null
    }
}
