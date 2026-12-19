package dev.partynight.settings.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.library.data.ScanState
import dev.partynight.netplay.ice.RelayTestResult
import dev.partynight.settings.EmulatorSettings
import dev.partynight.settings.LobbyMode
import dev.partynight.settings.RelaySettings
import dev.partynight.settings.ServerAddress
import dev.partynight.settings.UserSettingsStore
import dev.partynight.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The saved online-play settings (the Online play tab edits a copy and saves it as a whole). */
data class OnlineSettings(
    val mode: LobbyMode = LobbyMode.ONLINE,
    val serverUrl: String = "",
    val forceRelay: Boolean = false,
    val relay: RelaySettings = RelaySettings(),
)

/** What the Library tab shows. */
data class LibraryInfo(
    val folder: String? = null,
    val gameCount: Int = 0,
    val scanning: Boolean = false,
)

class SettingsViewModel(
    private val library: RomLibraryRepository,
    private val settings: UserSettingsStore,
    private val relayTester: suspend (RelaySettings) -> RelayTestResult,
) : ViewModel() {

    // ----------------------------------------------------------------------------- appearance

    val themeMode: StateFlow<ThemeMode> =
        settings.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }

    // ------------------------------------------------------------------------------- emulator

    val emulator: StateFlow<EmulatorSettings> =
        settings.emulator.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EmulatorSettings())

    /** Saved on every change; read when the next game starts. */
    fun setEmulator(value: EmulatorSettings) {
        viewModelScope.launch { settings.setEmulator(value) }
    }

    // ----------------------------------------------------------------------------------- online

    val online: StateFlow<OnlineSettings?> = combine(
        settings.lobbyMode, settings.signalingUrl, settings.forceRelay, settings.relay,
    ) { mode, url, force, relay -> OnlineSettings(mode, url, force, relay) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Null = not run yet; [TESTING] while running; then a line starting with ✓ or ✗. */
    val relayTest = MutableStateFlow<String?>(null)

    /** Tests the values as typed, saved or not. */
    fun testRelay(relay: RelaySettings) {
        if (relayTest.value == TESTING) return
        relayTest.value = TESTING
        viewModelScope.launch {
            val result = runCatching { relayTester(relay) }.getOrElse { RelayTestResult(false, "Test crashed: ${it.message}") }
            relayTest.value = (if (result.ok) "✓ " else "✗ ") + result.message
        }
    }

    /** Returns false if the own-server address can't be understood (nothing is saved then). */
    fun saveOnline(value: OnlineSettings): Boolean {
        val url = if (value.mode == LobbyMode.SERVER) ServerAddress.normalize(value.serverUrl) ?: return false else null
        viewModelScope.launch {
            settings.setLobbyMode(value.mode)
            settings.setForceRelay(value.forceRelay)
            settings.setRelay(value.relay)
            url?.let { settings.setSignalingUrl(it) }
        }
        return true
    }

    // ---------------------------------------------------------------------------------- library

    val libraryInfo: StateFlow<LibraryInfo> = combine(settings.romFolderUri, library.roms, library.scanState) { folder, roms, scan ->
        LibraryInfo(folder?.let(::folderLabel), roms.size, scan is ScanState.Scanning)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryInfo())

    fun onFolderPicked(uri: Uri) = library.setFolder(uri)
    fun rescan() = library.rescan()

    companion object {
        const val TESTING = "Testing relay…"

        /**
         * A readable name for a Storage Access Framework folder URI:
         * `content://…/tree/primary%3AGames%2FROMs` → "Internal storage/Games/ROMs".
         */
        fun folderLabel(uri: String): String {
            val id = java.net.URLDecoder.decode(uri.substringAfterLast("/tree/"), "UTF-8")
            val volume = id.substringBefore(':', "")
            val path = id.substringAfter(':', id)
            val root = when {
                volume.isEmpty() -> return path.ifEmpty { uri }
                volume == "primary" -> "Internal storage"
                else -> "SD card"
            }
            return if (path.isEmpty()) root else "$root/$path"
        }
    }
}
