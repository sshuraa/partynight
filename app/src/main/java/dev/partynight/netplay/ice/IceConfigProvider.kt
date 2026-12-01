package dev.partynight.netplay.ice

import android.util.Log
import dev.partynight.protocol.IceServerConfig
import dev.partynight.settings.RelayMode
import dev.partynight.settings.RelaySettings
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Which servers WebRTC may use to connect two phones:
 *  - STUN (free, unlimited): lets each phone learn its public address, enough for most home Wi-Fi.
 *  - TURN relay (Metered Open Relay, free 20 GB/month): only used when a direct connection is
 *    impossible, typically both players on mobile data. The game's traffic is tiny (input packets),
 *    so the free tier covers on the order of a hundred hours of relayed play.
 *
 * The relay login is entered in the app (Library ⋮ → Lobby server), in either of two forms:
 *  - the static username/credential shown in the Metered dashboard (simplest), or
 *  - an app name + API key, used to fetch fresh credentials at session start.
 * Without one, the app still works with STUN only (and a host may share its relay when you join).
 */
class IceConfigProvider(
    private val http: HttpClient,
    private val relaySettings: suspend () -> RelaySettings,
) {
    private val lock = Mutex()
    private var cached: List<IceServerConfig>? = null
    private var cachedFor: RelaySettings? = null
    private var cachedAtMs = 0L

    /** STUN plus this device's relay, per the current settings. Cached briefly. */
    suspend fun iceServers(): List<IceServerConfig> = iceServersFor(relaySettings())

    /** Same, for explicit settings (e.g. "Test relay" on values not saved yet). */
    suspend fun iceServersFor(settings: RelaySettings): List<IceServerConfig> = lock.withLock {
        val clean = settings.cleaned()
        val now = System.currentTimeMillis()
        cached?.takeIf { cachedFor == clean && now - cachedAtMs < CACHE_MS }?.let { return it }
        val relay = when {
            !clean.isComplete -> emptyList()
            clean.mode == RelayMode.LOGIN -> staticRelay(clean.username, clean.credential, clean.server)
            else -> fetchRelay(clean.meteredApp, clean.meteredApiKey)
        }
        val servers = STUN + relay
        // Don't remember a failed credentials fetch: retry next time instead of for 30 minutes.
        if (!clean.isComplete || relay.isNotEmpty()) {
            cached = servers
            cachedFor = clean
            cachedAtMs = now
        }
        servers
    }

    private suspend fun fetchRelay(app: String, apiKey: String): List<IceServerConfig> = withTimeoutOrNull(5_000) {
        try {
            val url = "https://$app.metered.live/api/v1/turn/credentials?apiKey=$apiKey"
            val response = http.get(url)
            if (!response.status.isSuccess()) {
                Log.w(TAG, "Relay credentials request failed: ${response.status}")
                return@withTimeoutOrNull emptyList()
            }
            parse(response.bodyAsText()).filter { cfg -> cfg.urls.any { it.startsWith("turn") } }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't fetch relay credentials: ${e.message}")
            emptyList()
        }
    } ?: emptyList()

    companion object {
        private const val TAG = "PartyNightIce"
        private const val CACHE_MS = 30 * 60 * 1000L

        fun hasRelay(servers: List<IceServerConfig>): Boolean = servers.any { cfg -> cfg.urls.any { it.startsWith("turn") } }

        val STUN = listOf(
            IceServerConfig(listOf("stun:stun.cloudflare.com:3478")),
            IceServerConfig(listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")),
        )

        /**
         * Metered's static relay login. Several transports so at least one gets through restrictive
         * networks: UDP 80, TCP 80, UDP 443, and TLS on 443 (looks like ordinary HTTPS).
         */
        fun staticRelay(
            username: String,
            credential: String,
            host: String = RelaySettings.DEFAULT_SERVER,
        ): List<IceServerConfig> = listOf(
            IceServerConfig(
                listOf(
                    "turn:$host:80",
                    "turn:$host:80?transport=tcp",
                    "turn:$host:443",
                    "turns:$host:443?transport=tcp",
                ),
                username,
                credential,
            ),
        )

        /** Metered returns a WebRTC iceServers array; "urls" may be a string or an array. */
        fun parse(json: String): List<IceServerConfig> =
            Json.parseToJsonElement(json).jsonArray.mapNotNull { element ->
                val obj = element.jsonObject
                val urls = when (val u = obj["urls"] ?: obj["url"]) {
                    is JsonArray -> u.map { it.jsonPrimitive.content }
                    is JsonPrimitive -> listOf(u.content)
                    else -> return@mapNotNull null
                }
                IceServerConfig(urls, obj["username"]?.jsonPrimitive?.content, obj["credential"]?.jsonPrimitive?.content)
            }
    }
}
