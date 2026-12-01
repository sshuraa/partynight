package dev.partynight.emulator.ui

import android.content.Context
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.emulator.CoreId
import dev.partynight.emulator.CoreNotInstalledException
import dev.partynight.emulator.EmulatorSession
import dev.partynight.emulator.EmulatorState
import dev.partynight.emulator.EmulatorStats
import dev.partynight.emulator.NetplayLaunch
import dev.partynight.emulator.input.GamepadInput
import dev.partynight.library.data.RomLibraryRepository
import dev.partynight.netplay.lobby.ChatLine
import dev.partynight.netplay.session.NetplaySession
import dev.partynight.protocol.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface EmulatorUiState {
    data object Loading : EmulatorUiState
    data class CoreMissing(val core: CoreId) : EmulatorUiState
    data class Running(val title: String, val coreInfo: String?, val stats: EmulatorStats) : EmulatorUiState
    data class Failed(val message: String) : EmulatorUiState
}

/** Special romId for the built-in bridge test core (no ROM needed). */
const val TEST_CORE_ROM_ID = "__bridge_test__"

class EmulatorViewModel(
    appContext: Context,
    library: RomLibraryRepository,
    private val gamepad: GamepadInput,
    private val backgroundScope: CoroutineScope,
    romId: String,
    /** Controller port (0..3) the local player drives in local play. */
    private val localPort: Int,
    /** Non-null for an online game: the engine supplies every frame's inputs. */
    val netplay: NetplaySession? = null,
    /** Online game requested, but the session is already gone (e.g. host left during loading). */
    netplayMissing: Boolean = false,
    /** The room's chat (online games only). */
    val chat: StateFlow<List<ChatLine>>? = null,
    private val onSendChat: ((String) -> Unit)? = null,
) : ViewModel() {

    fun sendChat(text: String) {
        onSendChat?.invoke(text)
    }


    /** Online status (save sync, waiting for players, resync), or null in local play. */
    val netplayStatus: StateFlow<NetplaySession.Status>? = netplay?.status

    private val _state = MutableStateFlow<EmulatorUiState>(EmulatorUiState.Loading)
    val state: StateFlow<EmulatorUiState> = _state.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toasts: SharedFlow<String> = _toasts.asSharedFlow()

    private var session: EmulatorSession? = null
    private val title: String

    init {
        val rom = if (romId == TEST_CORE_ROM_ID) null else library.findById(romId)
        title = rom?.title ?: "Bridge test"
        val core = rom?.let { CoreId.forPlatform(it.platform) } ?: CoreId.TEST_CORE

        when {
            netplayMissing -> _state.value = EmulatorUiState.Failed("The online session ended before the game started.")
            romId != TEST_CORE_ROM_ID && rom == null -> _state.value = EmulatorUiState.Failed("This game is no longer in your library.")
            else -> try {
                val launch = netplay?.let { NetplayLaunch(it.isHost, it) }
                val created = EmulatorSession.create(appContext, core, rom, launch)
                session = created
                netplay?.attachEmulator(created)
                created.start()
                gamepad.platform = core.platform ?: Platform.N64
                gamepad.listener = if (netplay != null) {
                    { pad -> netplay.setLocalPad(pad) }
                } else {
                    { pad -> session?.setPad(localPort, pad) }
                }
                pollStats()
            } catch (e: CoreNotInstalledException) {
                _state.value = EmulatorUiState.CoreMissing(e.core)
            } catch (e: Exception) {
                _state.value = EmulatorUiState.Failed(e.message ?: "Couldn't start the emulator")
            }
        }
    }

    fun attachSurface(surface: Surface?) {
        session?.attachSurface(surface)
    }

    private var backgrounded = false
    private val _userPaused = MutableStateFlow(false)

    /** Local games: paused from the menu (stays paused when the app comes back to the front). */
    val userPaused: StateFlow<Boolean> = _userPaused.asStateFlow()

    /** Who may pause: anyone playing locally; online, only the host (it pauses everyone). */
    val canPause: Boolean get() = netplay?.isHost ?: true

    /** The app went to the background (true) or came back (false). */
    fun setPaused(paused: Boolean) {
        backgrounded = paused
        applyLocalPause()
        // A host who leaves the app (a call, a notification…) pauses everyone rather than
        // leaving them staring at "Waiting for P1". They resume it when they're back.
        if (paused) netplay?.takeIf { it.isHost }?.setPausedForEveryone(true)
    }

    /** The Pause / Resume button. */
    fun togglePause() {
        val net = netplay
        if (net != null) {
            if (net.isHost) net.setPausedForEveryone(!net.status.value.paused)
            return
        }
        _userPaused.value = !_userPaused.value
        applyLocalPause()
    }

    private fun applyLocalPause() {
        session?.setPaused(backgrounded || _userPaused.value)
    }

    fun reset() {
        session?.reset()
    }

    /** Save states, loading and reset would desync an online game, so they're local-only. */
    val canUseSaveStates: Boolean get() = netplay == null

    fun quickSave() {
        if (!canUseSaveStates) return
        val s = session ?: return
        viewModelScope.launch { _toasts.emit(if (s.saveState(QUICK_SLOT)) "State saved" else "Couldn't save state") }
    }

    fun quickLoad() {
        if (!canUseSaveStates) return
        val s = session ?: return
        viewModelScope.launch {
            _toasts.emit(
                when {
                    !s.hasState(QUICK_SLOT) -> "No saved state yet"
                    s.loadState(QUICK_SLOT) -> "State loaded"
                    else -> "Couldn't load state"
                },
            )
        }
    }

    private fun pollStats() {
        viewModelScope.launch {
            while (isActive) {
                val s = session ?: break
                val stats = s.stats()
                s.takeMessage()?.let { message ->
                    if (stats.state == EmulatorState.ERROR) _state.value = EmulatorUiState.Failed(message)
                    else _toasts.emit(message)
                }
                if (stats.state == EmulatorState.ERROR) break
                if (stats.state != EmulatorState.LOADING) {
                    _state.value = EmulatorUiState.Running(title, s.coreInfo(), stats)
                }
                delay(if (stats.state == EmulatorState.LOADING) 100 else 500)
            }
        }
    }

    override fun onCleared() {
        netplay?.end("You left the game")
        gamepad.listener = null
        gamepad.reset()
        val s = session ?: return
        session = null
        // Closing joins the emulation thread and writes the battery save: never on the main thread.
        backgroundScope.launch(Dispatchers.IO) { s.close() }
    }

    private companion object {
        const val QUICK_SLOT = 0
    }
}
