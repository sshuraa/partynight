package dev.partynight.protocol.lobby

import dev.partynight.protocol.ClientMessage
import dev.partynight.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow

/**
 * How the lobby talks to "the server": either a real signaling server over a WebSocket, or the
 * built-in online lobby where the hosting phone runs the room itself and messages travel through
 * public MQTT brokers ([MqttLobbyChannel]). The lobby code above doesn't know the difference.
 */
interface SignalingChannel {
    /** Human-readable target, for error messages ("ws://192.168.0.10:8080/ws", "the online lobby"). */
    val description: String

    suspend fun connect()

    /** Messages "from the server" until the channel closes. */
    fun messages(): Flow<ServerMessage>

    suspend fun send(message: ClientMessage)

    suspend fun close()
}
