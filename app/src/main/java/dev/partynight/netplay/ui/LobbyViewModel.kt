package dev.partynight.netplay.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.netplay.lobby.LobbyEvent
import dev.partynight.netplay.lobby.LobbyManager
import dev.partynight.netplay.lobby.LobbyState
import dev.partynight.protocol.NetcodeMode
import dev.partynight.protocol.RoomCode
import dev.partynight.settings.UserSettingsStore
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LobbyViewModel(
    private val lobby: LobbyManager,
    library: RomLibraryRepository,
    private val settings: UserSettingsStore,
    hostRomId: String?,
) : ViewModel() {

    val state: StateFlow<LobbyState> = lobby.state
    val events: SharedFlow<LobbyEvent> = lobby.events
    val playerName: StateFlow<String> = settings.playerName.stateIn(viewModelScope, SharingStarted.Eagerly, "Player")
    val isHostMode = hostRomId != null

    init {
        if (hostRomId != null) {
            val rom = library.findById(hostRomId)
            if (rom != null && lobby.state.value !is LobbyState.InRoom) lobby.host(rom)
        } else {
            lobby.dismissError()
        }
    }

    /** Returns false if the code is malformed (UI shows inline error). */
    fun join(rawCode: String): Boolean {
        val code = RoomCode.normalize(rawCode) ?: return false
        lobby.join(code)
        return true
    }

    fun setPlayerName(name: String) {
        viewModelScope.launch { settings.setPlayerName(name) }
    }

    fun setAutoDelay(auto: Boolean) = lobby.updateSettings { it.copy(autoDelay = auto) }
    fun setDelayFrames(frames: Int) = lobby.updateSettings { it.copy(inputDelayFrames = frames, autoDelay = false) }
    fun setMode(mode: NetcodeMode) = lobby.updateSettings { it.copy(mode = mode) }
    fun startGame() = lobby.startGame()
    fun leave() = lobby.leave()
    fun retry() = lobby.dismissError()
}
