package dev.partynight.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import dev.partynight.ui.theme.ThemeMode
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.partynight.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

/** Small persisted user settings. Larger data (the ROM library) lives in its own JSON cache. */
class UserSettingsStore(context: Context) {
    private val store = context.applicationContext.dataStore

    private object Keys {
        val romFolder = stringPreferencesKey("rom_folder_uri")
        val playerName = stringPreferencesKey("player_name")
        val signalingUrl = stringPreferencesKey("signaling_url")
        val lobbyMode = stringPreferencesKey("lobby_mode")
        val forceRelay = booleanPreferencesKey("force_relay")
        val relayMode = stringPreferencesKey("relay_mode")
        val relayUsername = stringPreferencesKey("relay_username")
        val relayCredential = stringPreferencesKey("relay_credential")
        val relayMeteredApp = stringPreferencesKey("relay_metered_app")
        val relayMeteredKey = stringPreferencesKey("relay_metered_key")
        val relayServer = stringPreferencesKey("relay_server")
        val gcBackend = stringPreferencesKey("emu_gc_backend")
        val gcResolution = intPreferencesKey("emu_gc_resolution")
        val gcShaders = stringPreferencesKey("emu_gc_shaders")
        val gcWidescreen = booleanPreferencesKey("emu_gc_widescreen_hack")
        val gcDualCore = booleanPreferencesKey("emu_gc_dual_core")
        val n64Resolution = intPreferencesKey("emu_n64_resolution")
        val showPerformance = booleanPreferencesKey("emu_show_performance")
        val themeMode = stringPreferencesKey("theme_mode")
    }

    val romFolderUri: Flow<String?> = store.data.map { it[Keys.romFolder] }
    val playerName: Flow<String> = store.data.map { it[Keys.playerName] ?: "Player" }
    val signalingUrl: Flow<String> = store.data.map { it[Keys.signalingUrl] ?: BuildConfig.SIGNALING_URL }

    suspend fun setRomFolder(uri: String) = store.edit { it[Keys.romFolder] = uri }
    suspend fun setPlayerName(name: String) = store.edit { it[Keys.playerName] = name.trim().take(16) }
    suspend fun setSignalingUrl(url: String) = store.edit { it[Keys.signalingUrl] = url.trim() }

    /** Built-in online lobby (no server needed) or your own signaling server at [signalingUrl]. */
    val lobbyMode: Flow<LobbyMode> = store.data.map { prefs ->
        prefs[Keys.lobbyMode]?.let { runCatching { LobbyMode.valueOf(it) }.getOrNull() } ?: LobbyMode.ONLINE
    }
    suspend fun setLobbyMode(mode: LobbyMode) = store.edit { it[Keys.lobbyMode] = mode.name }
    suspend fun currentLobbyMode(): LobbyMode = lobbyMode.first()

    /** Testing aid: route every connection through the TURN relay, even on the same Wi-Fi. */
    val forceRelay: Flow<Boolean> = store.data.map { it[Keys.forceRelay] ?: false }
    suspend fun setForceRelay(on: Boolean) = store.edit { it[Keys.forceRelay] = on }
    suspend fun currentForceRelay(): Boolean = forceRelay.first()

    /**
     * TURN relay login, entered in the app (Library ⋮ → Lobby server). Stored in app-private
     * storage, which other apps can't read; the app opts out of cloud backup (allowBackup=false).
     */
    val relay: Flow<RelaySettings> = store.data.map { prefs ->
        RelaySettings(
            mode = prefs[Keys.relayMode]?.let { runCatching { RelayMode.valueOf(it) }.getOrNull() } ?: RelayMode.OFF,
            username = prefs[Keys.relayUsername].orEmpty(),
            credential = prefs[Keys.relayCredential].orEmpty(),
            meteredApp = prefs[Keys.relayMeteredApp].orEmpty(),
            meteredApiKey = prefs[Keys.relayMeteredKey].orEmpty(),
            server = prefs[Keys.relayServer] ?: RelaySettings.DEFAULT_SERVER,
        )
    }
    suspend fun setRelay(settings: RelaySettings) = store.edit {
        val clean = settings.cleaned()
        it[Keys.relayMode] = clean.mode.name
        it[Keys.relayUsername] = clean.username
        it[Keys.relayCredential] = clean.credential
        it[Keys.relayMeteredApp] = clean.meteredApp
        it[Keys.relayMeteredKey] = clean.meteredApiKey
        it[Keys.relayServer] = clean.server
    }
    suspend fun currentRelay(): RelaySettings = relay.first()

    /** Library ⋮ → Appearance: light, dark, or follow the phone. */
    val themeMode: Flow<ThemeMode> = store.data.map { prefs ->
        prefs[Keys.themeMode]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM
    }
    suspend fun setThemeMode(mode: ThemeMode) = store.edit { it[Keys.themeMode] = mode.name }

    /** Library ⋮ → Emulator settings. Read when a game starts. */
    val emulator: Flow<EmulatorSettings> = store.data.map { prefs ->
        val defaults = EmulatorSettings()
        EmulatorSettings(
            gameCubeBackend = prefs[Keys.gcBackend]?.let { runCatching { VideoBackend.valueOf(it) }.getOrNull() } ?: defaults.gameCubeBackend,
            gameCubeResolution = prefs[Keys.gcResolution] ?: defaults.gameCubeResolution,
            gameCubeShaders = prefs[Keys.gcShaders]?.let { runCatching { ShaderCompilation.valueOf(it) }.getOrNull() } ?: defaults.gameCubeShaders,
            gameCubeWidescreenHack = prefs[Keys.gcWidescreen] ?: defaults.gameCubeWidescreenHack,
            gameCubeDualCore = prefs[Keys.gcDualCore] ?: defaults.gameCubeDualCore,
            n64Resolution = prefs[Keys.n64Resolution] ?: defaults.n64Resolution,
            showPerformance = prefs[Keys.showPerformance] ?: defaults.showPerformance,
        ).normalized()
    }
    suspend fun setEmulator(settings: EmulatorSettings) = store.edit {
        val s = settings.normalized()
        it[Keys.gcBackend] = s.gameCubeBackend.name
        it[Keys.gcResolution] = s.gameCubeResolution
        it[Keys.gcShaders] = s.gameCubeShaders.name
        it[Keys.gcWidescreen] = s.gameCubeWidescreenHack
        it[Keys.gcDualCore] = s.gameCubeDualCore
        it[Keys.n64Resolution] = s.n64Resolution
        it[Keys.showPerformance] = s.showPerformance
    }
    suspend fun currentEmulator(): EmulatorSettings = emulator.first()

    suspend fun currentPlayerName(): String = playerName.first()
    suspend fun currentSignalingUrl(): String = signalingUrl.first()
}

enum class LobbyMode {
    /** The hosting phone runs the room; the handshake travels encrypted via public MQTT brokers. */
    ONLINE,

    /** A signaling server you run yourself (PC on your Wi-Fi, or a cloud server). */
    SERVER,
}
