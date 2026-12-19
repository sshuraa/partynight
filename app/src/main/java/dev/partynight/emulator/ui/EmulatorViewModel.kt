package dev.partynight.emulator.ui

import android.content.Context
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.partynight.emulator.CoreId
import kotlinx.coroutines.withContext
import java.io.File
import dev.partynight.emulator.dolphin.DolphinFiles
import dev.partynight.emulator.DolphinNetplayBoot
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
import dev.partynight.settings.EmulatorSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface EmulatorUiState {
    data class Loading(val message: String = "Starting emulator…") : EmulatorUiState
    data class CoreMissing(val core: CoreId) : EmulatorUiState
    data class Running(val title: String, val coreInfo: String?, val stats: EmulatorStats) : EmulatorUiState
    data class Failed(val message: String) : EmulatorUiState
}

/** Special romId for the built-in bridge test core (no ROM needed). */
const val TEST_CORE_ROM_ID = "__bridge_test__"

class EmulatorViewModel(
    private val appContext: Context,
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
    /** Library ⋮ → Emulator settings, read when the game starts. */
    private val emulatorSettings: Flow<EmulatorSettings> = flowOf(EmulatorSettings()),
) : ViewModel() {

    /** Whether to show the fps/resolution chip (Emulator settings). */
    val showPerformance: StateFlow<Boolean> = emulatorSettings.map { it.showPerformance }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun sendChat(text: String) {
        onSendChat?.invoke(text)
    }


    /** Online status (save sync, waiting for players, resync), or null in local play. */
    val netplayStatus: StateFlow<NetplaySession.Status>? = netplay?.status

    private val _state = MutableStateFlow<EmulatorUiState>(EmulatorUiState.Loading())
    val state: StateFlow<EmulatorUiState> = _state.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toasts: SharedFlow<String> = _toasts.asSharedFlow()

    private var session: EmulatorSession? = null
    private val title: String
    /** GameCube host online: where the session's memory card lives, to copy new saves back afterwards. */
    private var hostCardWriteBack: Pair<java.io.File, java.io.File>? = null

    init {
        val rom = if (romId == TEST_CORE_ROM_ID) null else library.findById(romId)
        title = rom?.title ?: "Bridge test"
        val core = rom?.let { CoreId.forPlatform(it.platform) } ?: CoreId.TEST_CORE

        when {
            netplayMissing -> _state.value = EmulatorUiState.Failed("The online session ended before the game started.")
            romId != TEST_CORE_ROM_ID && rom == null -> _state.value = EmulatorUiState.Failed("This game is no longer in your library.")
            netplay != null && core == CoreId.DOLPHIN && rom != null -> viewModelScope.launch {
                // GameCube online: everyone boots from the host's memory card and clock.
                val boot = try {
                    withContext(Dispatchers.IO) { prepareGameCubeNetplay(netplay, rom.fingerprint.gameId) }
                } catch (e: Exception) {
                    _state.value = EmulatorUiState.Failed(e.message ?: "Couldn't set up the memory card")
                    return@launch
                } ?: return@launch
                startEmulator(core, rom, boot)
            }
            else -> viewModelScope.launch { startEmulator(core, rom, null) }
        }
    }

    private suspend fun startEmulator(core: CoreId, rom: dev.partynight.library.model.RomEntry?, dolphinBoot: DolphinNetplayBoot?) {
        try {
            val launch = netplay?.let { NetplayLaunch(it.isHost, it) }
            val settings = runCatching { emulatorSettings.first() }.getOrDefault(EmulatorSettings())
            val created = EmulatorSession.create(appContext, core, rom, launch, dolphinBoot, settings)
            session = created
            netplay?.attachEmulator(created)
            created.start()
            surface?.let(created::attachSurface)
            gamepad.platform = core.platform ?: Platform.N64
            val net = netplay
            gamepad.listener = if (net != null) {
                { pad -> net.setLocalPad(pad) }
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

    /**
     * Host: copies its memory card into a fresh session folder, picks the clock and sends both.
     * Joiner: waits for them and writes the card. Returns null (after setting Failed) on timeout.
     */
    private suspend fun prepareGameCubeNetplay(net: NetplaySession, gameId: String): DolphinNetplayBoot? {
        val offline = EmulatorSession.offlineSaveDir(appContext, CoreId.DOLPHIN)
        val folder = DolphinFiles.prepareNetplayFolder(appContext, offline)
        val sessionCard = DolphinFiles.cardDir(File(folder, "User"), gameId)
        return if (net.isHost) {
            val myCard = DolphinFiles.cardDir(File(offline, "User"), gameId)
            DolphinFiles.copyCard(myCard, sessionCard)
            val rtc = System.currentTimeMillis() / 1000
            net.sendBootFiles(DolphinFiles.packBootFiles(sessionCard, rtc))
            hostCardWriteBack = sessionCard to myCard
            DolphinNetplayBoot(folder, rtc)
        } else {
            _state.value = EmulatorUiState.Loading("Getting the host's memory card…")
            val data = net.awaitBootFiles()
            if (data == null) {
                _state.value = EmulatorUiState.Failed("The host's memory card didn't arrive. Try starting the game again.")
                return null
            }
            _state.value = EmulatorUiState.Loading()
            DolphinNetplayBoot(folder, DolphinFiles.unpackBootFiles(data, sessionCard))
        }
    }

    /** The SurfaceView's surface, kept so a session that starts later (settings, memory card sync) still gets it. */
    private var surface: Surface? = null

    fun attachSurface(surface: Surface?) {
        this.surface = surface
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

    /** Host, online: send everyone the host's current game state (the "Re-sync" button). */
    fun resyncNow() {
        netplay?.resyncNow()
        viewModelScope.launch { _toasts.emit("Re-syncing everyone to your game…") }
    }

    init {
        // Host: say once when automatic sync checks give up, so a visible mismatch can be fixed by hand.
        val net = netplay
        if (net != null && net.isHost) viewModelScope.launch {
            net.status.first { it.syncChecksPaused }
            _toasts.emit("Sync checks paused after repeated re-syncs. If games look different, tap the screen and choose Re-sync.")
        }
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
        val writeBack = hostCardWriteBack
        // Closing joins the emulation thread and writes the battery save: never on the main thread.
        backgroundScope.launch(Dispatchers.IO) {
            s.close()
            // GameCube host: keep what was saved during the online game (joiners' copies are discarded).
            writeBack?.let { (sessionCard, myCard) -> runCatching { DolphinFiles.copyCard(sessionCard, myCard) } }
        }
    }

    private companion object {
        const val QUICK_SLOT = 0
    }
}
