package dev.partynight

import android.content.Context
import dev.partynight.emulator.input.GamepadInput
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.library.scan.RomScanner
import dev.partynight.netplay.ice.IceConfigProvider
import dev.partynight.netplay.ice.RelayTestResult
import dev.partynight.settings.RelaySettings
import dev.partynight.netplay.lobby.LobbyManager
import dev.partynight.netplay.webrtc.WebRtcEngine
import dev.partynight.settings.UserSettingsStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency injection: one instance of each long-lived service for the whole app.
 * (Swap for Hilt later if the graph grows; it's small enough that this stays readable.)
 */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = UserSettingsStore(context)

    val library = RomLibraryRepository(context, RomScanner(context.contentResolver), settings, appScope)

    private val httpClient by lazy {
        HttpClient(OkHttp) {
            install(WebSockets) { pingIntervalMillis = 15_000 }
        }
    }

    private val webRtc by lazy { WebRtcEngine(context) }

    /** Hardware gamepad events from MainActivity, routed to the running game. */
    val gamepad = GamepadInput()

    private val ice by lazy { IceConfigProvider(httpClient, settings::currentRelay) }

    val lobby by lazy { LobbyManager(httpClient, webRtc, library, settings, ice, appScope) }

    /** "Test relay" in Lobby server settings: can these (possibly unsaved) relay settings get an address? */
    suspend fun testRelay(relay: RelaySettings): RelayTestResult {
        val clean = relay.cleaned()
        if (!clean.isComplete) return RelayTestResult(false, "Fill in the relay login first.")
        val servers = ice.iceServersFor(clean)
        if (!IceConfigProvider.hasRelay(servers)) {
            return RelayTestResult(false, "Couldn't get relay credentials from Metered. Check the app name and API key.")
        }
        return webRtc.testRelay(servers)
    }
}
