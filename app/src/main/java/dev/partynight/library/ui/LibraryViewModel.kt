package dev.partynight.library.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.library.data.ScanState
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform
import dev.partynight.settings.UserSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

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
    settings: UserSettingsStore,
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

    fun onFolderPicked(uri: Uri) = library.setFolder(uri)
    fun rescan() = library.rescan()
    fun setFilter(f: LibraryFilter) { filter.value = f }
}
