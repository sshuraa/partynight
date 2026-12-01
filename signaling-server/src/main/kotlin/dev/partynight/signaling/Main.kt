package dev.partynight.signaling

import dev.partynight.protocol.lobby.RoomRegistry
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import kotlin.time.Duration.Companion.seconds

/**
 * Party Night signaling server.
 *
 * Run locally:   ./gradlew :signaling-server:run
 * Package:       ./gradlew :signaling-server:installDist  -> build/install/signaling-server/bin/
 *
 * Environment variables:
 *   PORT          HTTP port (default 8080)
 *   STUN_URLS     comma-separated STUN URLs (default: Google's public STUN)
 *   TURN_URLS     comma-separated TURN URLs, e.g. "turn:turn.example.com:3478?transport=udp"
 *   TURN_SECRET   coturn "static-auth-secret" -> clients get short-lived TURN credentials
 */
fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val iceProvider = IceServerProvider.fromEnvironment()
    val registry = RoomRegistry(iceProvider::iceServersFor)

    embeddedServer(Netty, port = port) {
        install(WebSockets) {
            pingPeriod = 15.seconds
            timeout = 30.seconds
            maxFrameSize = 64 * 1024L
        }
        routing {
            get("/health") { call.respondText("ok rooms=${registry.roomCount()}") }
            webSocket("/ws") { ClientConnection(this, registry).run() }
        }
    }.start(wait = true)
}
