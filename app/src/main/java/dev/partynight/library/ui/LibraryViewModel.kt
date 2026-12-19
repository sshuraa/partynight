package dev.partynight.library.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.library.data.ScanState
import dev.partynight.library.model.RomEntry
import dev.partynight.netplay.ice.RelayTestResult
import dev.partynight.protocol.Platform
import dev.partynight.settings.EmulatorSettings
import dev.partynight.ui.theme.ThemeMode
import dev.partynight.settings.LobbyMode
import dev.partynight.settings.RelaySettings
import dev.partynight.settings.ServerAddress
import dev.partynight.settings.UserSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryFilter(val label: String) { ALL("All"), PARTY("Mario Party"), N64("N64"), GAMECUBE("GameCube") }

data class LibraryUiState(
    val hasFolder: Boolean = false,
    val roms: List<RomEntry> = emptyList(),
    val totalCount: Int = 0,
    val filter: LibraryFilter = LibraryFilter.ALL,
    val scan: ScanState = ScanState.Idle,
)

class LibraryViewModel(
    private val library: RomLibraryRepository,
    private val settings: UserSettingsStore,
    private val relayTester: suspend (RelaySettings) -> RelayTestResult,
) : ViewModel() {

    private val filter = MutableStateFlow(LibraryFilter.ALL)

    val state: StateFlow<LibraryUiState> = combine(
        library.roms, library.scanState, filter, settings.romFolderUri,
    ) { roms, scan, filter, folder ->
        LibraryUiState(
            hasFolder = folder != null,
            roms = roms.filter { rom ->
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.PARTY -> rom.knownGame != null
                    LibraryFilter.N64 -> rom.platform == Platform.N64
                    LibraryFilter.GAMECUBE -> rom.platform == Platform.GAMECUBE
                }
            },
            totalCount = roms.size,
            filter = filter,
            scan = scan,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    /** Signaling server the lobby connects to (editable from the ⋮ menu). */
    val serverUrl: StateFlow<String> =
        settings.signalingUrl.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val lobbyMode: StateFlow<LobbyMode> =
        settings.lobbyMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LobbyMode.ONLINE)

    val forceRelay: StateFlow<Boolean> =
        settings.forceRelay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val relay: StateFlow<RelaySettings> =
        settings.relay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RelaySettings())

    val themeMode: StateFlow<ThemeMode> =
        settings.themeMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }

    val emulatorSettings: StateFlow<EmulatorSettings> =
        settings.emulator.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EmulatorSettings())

    fun saveEmulatorSettings(value: EmulatorSettings) {
        viewModelScope.launch { settings.setEmulator(value) }
    }

    /** Null = not run yet; "Testing…" while running. */
    val relayTest = MutableStateFlow<String?>(null)

    /** Tests the values as typed in the dialog, saved or not. */
    fun testRelay(relay: RelaySettings) {
        if (relayTest.value == TESTING) return
        relayTest.value = TESTING
        viewModelScope.launch {
            val result = runCatching { relayTester(relay) }.getOrElse { RelayTestResult(false, "Test crashed: ${it.message}") }
            relayTest.value = (if (result.ok) "✓ " else "✗ ") + result.message
        }
    }

    /** Returns false if the own-server address can't be understood. */
    fun saveLobbySettings(mode: LobbyMode, serverInput: String, forceRelay: Boolean, relay: RelaySettings): Boolean {
        val url = if (mode == LobbyMode.SERVER) ServerAddress.normalize(serverInput) ?: return false else null
        viewModelScope.launch {
            settings.setLobbyMode(mode)
            settings.setForceRelay(forceRelay)
            settings.setRelay(relay)
            url?.let { settings.setSignalingUrl(it) }
        }
        return true
    }

    companion object {
        const val TESTING = "Testing relay…"
    }

    fun onFolderPicked(uri: Uri) = library.setFolder(uri)
    fun rescan() = library.rescan()
    fun setFilter(f: LibraryFilter) { filter.value = f }
}
