package dev.partynight.settings.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.BuildConfig
import dev.partynight.settings.EmulatorSettings
import dev.partynight.settings.LobbyMode
import dev.partynight.settings.RelayMode
import dev.partynight.settings.RelaySettings
import dev.partynight.settings.ShaderCompilation
import dev.partynight.settings.VideoBackend
import dev.partynight.ui.theme.PartyTheme
import dev.partynight.ui.theme.ThemeMode

/** The tabs of the Settings screen, in order. */
enum class SettingsTab(val label: String, val summary: String) {
    APPEARANCE("Appearance", "How Party Night looks."),
    EMULATOR("Emulator", "Picture quality and speed. Changes apply the next time a game starts."),
    ONLINE("Online play", "How rooms are found and how players connect."),
    LIBRARY("Library", "Where your games are."),
    ABOUT("About", "Version, troubleshooting and licences."),
}

@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit, onSelfTest: () -> Unit) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val emulator by viewModel.emulator.collectAsStateWithLifecycle()
    val online by viewModel.online.collectAsStateWithLifecycle()
    val relayTest by viewModel.relayTest.collectAsStateWithLifecycle()
    val library by viewModel.libraryInfo.collectAsStateWithLifecycle()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::onFolderPicked)
    }
    SettingsLayout(
        themeMode = themeMode, onThemeMode = viewModel::setThemeMode,
        emulator = emulator, onEmulator = viewModel::setEmulator,
        online = online, relayTest = relayTest, onTestRelay = viewModel::testRelay, onSaveOnline = viewModel::saveOnline,
        library = library, onPickFolder = { pickFolder.launch(null) }, onRescan = viewModel::rescan,
        versionName = BuildConfig.VERSION_NAME, onSelfTest = onSelfTest,
        onBack = onBack,
    )
}

/** Settings without the view model (also what the screenshot tests render). */
@Composable
fun SettingsLayout(
    themeMode: ThemeMode,
    onThemeMode: (ThemeMode) -> Unit,
    emulator: EmulatorSettings,
    onEmulator: (EmulatorSettings) -> Unit,
    online: OnlineSettings?,
    relayTest: String?,
    onTestRelay: (RelaySettings) -> Unit,
    onSaveOnline: (OnlineSettings) -> Boolean,
    library: LibraryInfo,
    onPickFolder: () -> Unit,
    onRescan: () -> Unit,
    versionName: String,
    onSelfTest: () -> Unit,
    onBack: () -> Unit,
    initialTab: SettingsTab = SettingsTab.APPEARANCE,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    val content: @Composable () -> Unit = {
        when (tab) {
            SettingsTab.APPEARANCE -> AppearancePane(themeMode, onThemeMode)
            SettingsTab.EMULATOR -> EmulatorPane(emulator, onEmulator)
            SettingsTab.ONLINE -> OnlinePane(online, relayTest, onTestRelay, onSaveOnline)
            SettingsTab.LIBRARY -> LibraryPane(library, onPickFolder, onRescan)
            SettingsTab.ABOUT -> AboutPane(versionName, onSelfTest)
        }
    }

    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 720.dp) {
                // Landscape handhelds: tabs down the left, the open tab on the right.
                Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    Column(Modifier.width(268.dp).fillMaxHeight().padding(start = 12.dp, end = 8.dp, top = 6.dp)) {
                        Header(onBack)
                        Spacer(Modifier.height(12.dp))
                        SettingsTab.entries.forEach { t ->
                            SideTab(t.label, selected = t == tab) { tab = t }
                        }
                    }
                    Column(
                        Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 32.dp, top = 22.dp, bottom = 32.dp),
                    ) {
                        Column(Modifier.widthIn(max = 720.dp)) {
                            PaneTitle(tab)
                            content()
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    Box(Modifier.padding(start = 12.dp, top = 6.dp)) { Header(onBack) }
                    TopTabs(tab) { tab = it }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                        PaneTitle(tab)
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to library") }
        Spacer(Modifier.width(4.dp))
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
    }
}

@Composable
private fun SideTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(MaterialTheme.shapes.extraLarge)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopTabs(current: SettingsTab, onSelect: (SettingsTab) -> Unit) {
    PrimaryScrollableTabRow(
        selectedTabIndex = current.ordinal,
        containerColor = MaterialTheme.colorScheme.background,
        edgePadding = 20.dp,
    ) {
        SettingsTab.entries.forEach { t ->
            Tab(selected = t == current, onClick = { onSelect(t) }, text = { Text(t.label, style = MaterialTheme.typography.labelLarge) })
        }
    }
}

@Composable
private fun PaneTitle(tab: SettingsTab) {
    Text(tab.label, style = MaterialTheme.typography.headlineSmall)
    Text(
        tab.summary,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp, bottom = 20.dp),
    )
}

// ------------------------------------------------------------------------------------- panes

@Composable
private fun AppearancePane(current: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    SettingsGroup("Theme") {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ThemeMode.entries.forEach { mode ->
                ThemeCard(mode, selected = mode == current, onClick = { onSelect(mode) }, modifier = Modifier.weight(1f))
            }
        }
        Hint("Match the system follows your device's dark mode setting.", Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun EmulatorPane(s: EmulatorSettings, onChange: (EmulatorSettings) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SettingsGroup("GameCube") {
            SettingLabel("Video backend")
            VideoBackend.entries.forEach { backend ->
                Choice(s.gameCubeBackend == backend, backend.label, backend.description) { onChange(s.copy(gameCubeBackend = backend)) }
            }
            GroupDivider()
            ScaleSlider(
                title = "Internal resolution",
                value = s.gameCubeResolution,
                label = EmulatorSettings.gameCubeResolutionLabel(s.gameCubeResolution),
                max = EmulatorSettings.MAX_RESOLUTION,
                onChange = { onChange(s.copy(gameCubeResolution = it)) },
            )
            GroupDivider()
            SettingLabel("Shader compilation")
            ShaderCompilation.entries.forEach { mode ->
                Choice(s.gameCubeShaders == mode, mode.label, mode.description) { onChange(s.copy(gameCubeShaders = mode)) }
            }
            GroupDivider()
            Toggle("Widescreen hack", "Renders 16:9. Some menus or effects may stretch.", s.gameCubeWidescreenHack) {
                onChange(s.copy(gameCubeWidescreenHack = it))
            }
            Toggle("Dual core", "Faster on your own. Online games always use single core so everyone stays in sync.", s.gameCubeDualCore) {
                onChange(s.copy(gameCubeDualCore = it))
            }
        }
        SettingsGroup("N64") {
            ScaleSlider(
                title = "Internal resolution",
                value = s.n64Resolution,
                label = EmulatorSettings.n64ResolutionLabel(s.n64Resolution),
                max = EmulatorSettings.MAX_RESOLUTION,
                onChange = { onChange(s.copy(n64Resolution = it)) },
            )
        }
        SettingsGroup("While playing") {
            Toggle("Performance overlay", "Frame rate, resolution and video backend in the corner.", s.showPerformance) {
                onChange(s.copy(showPerformance = it))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("European (PAL) games run at 50 fps by design.", Modifier.weight(1f))
            TextButton(onClick = { onChange(EmulatorSettings()) }, enabled = s != EmulatorSettings()) { Text("Reset to defaults") }
        }
    }
}

@Composable
private fun OnlinePane(
    saved: OnlineSettings?,
    relayTest: String?,
    onTestRelay: (RelaySettings) -> Unit,
    onSave: (OnlineSettings) -> Boolean,
) {
    if (saved == null) {
        CircularProgressIndicator()
        return
    }
    // Edits stay local until Save: the server address is checked then, and relay logins are all-or-nothing.
    var draft by remember(saved) { mutableStateOf(saved) }
    var addressError by remember { mutableStateOf(false) }
    var justSaved by remember { mutableStateOf(false) }
    var showSecret by remember { mutableStateOf(false) }
    val edit: (OnlineSettings) -> Unit = { draft = it; addressError = false; justSaved = false }
    val relay = draft.relay

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SettingsGroup("Lobby") {
            Choice(
                draft.mode == LobbyMode.ONLINE,
                "Built-in online lobby (recommended)",
                "Works over the internet with no server: the host's device runs the room.",
            ) { edit(draft.copy(mode = LobbyMode.ONLINE)) }
            Choice(
                draft.mode == LobbyMode.SERVER,
                "My own server",
                "A Party Night signaling server you run (a PC on your Wi-Fi or a cloud server).",
            ) { edit(draft.copy(mode = LobbyMode.SERVER)) }
            if (draft.mode == LobbyMode.SERVER) {
                OutlinedTextField(
                    value = draft.serverUrl,
                    onValueChange = { edit(draft.copy(serverUrl = it)) },
                    singleLine = true,
                    isError = addressError,
                    label = { Text("Server address") },
                    supportingText = { Text(if (addressError) "That doesn't look like an address. Try 192.168.0.10" else "For example 192.168.0.10") },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }

        SettingsGroup("Relay") {
            Hint(
                "For players who can't connect directly (often on mobile data). Use a free Metered Open Relay " +
                    "login from dashboard.metered.ca. Only the host needs one: joiners use the host's relay.",
                Modifier.padding(bottom = 4.dp),
            )
            Choice(relay.mode == RelayMode.OFF, "Off", null) { edit(draft.copy(relay = relay.copy(mode = RelayMode.OFF))) }
            Choice(relay.mode == RelayMode.LOGIN, "Username and credential", null) { edit(draft.copy(relay = relay.copy(mode = RelayMode.LOGIN))) }
            Choice(relay.mode == RelayMode.API_KEY, "Metered API key", null) { edit(draft.copy(relay = relay.copy(mode = RelayMode.API_KEY))) }
            val secretVisual = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
            val showToggle: @Composable () -> Unit = {
                TextButton(onClick = { showSecret = !showSecret }) { Text(if (showSecret) "Hide" else "Show") }
            }
            val field = Modifier.fillMaxWidth().padding(top = 4.dp)
            when (relay.mode) {
                RelayMode.OFF -> Unit
                RelayMode.LOGIN -> {
                    OutlinedTextField(
                        value = relay.server, onValueChange = { edit(draft.copy(relay = relay.copy(server = it))) },
                        singleLine = true, label = { Text("Server") }, shape = MaterialTheme.shapes.medium, modifier = field,
                        supportingText = { Text("As in your dashboard snippet. Free 20 GB plan: ${RelaySettings.FREE_PLAN_SERVER}") },
                    )
                    OutlinedTextField(
                        value = relay.username, onValueChange = { edit(draft.copy(relay = relay.copy(username = it))) },
                        singleLine = true, label = { Text("Username") }, shape = MaterialTheme.shapes.medium, modifier = field,
                    )
                    OutlinedTextField(
                        value = relay.credential, onValueChange = { edit(draft.copy(relay = relay.copy(credential = it))) },
                        singleLine = true, label = { Text("Credential") }, shape = MaterialTheme.shapes.medium, modifier = field,
                        visualTransformation = secretVisual, trailingIcon = showToggle,
                    )
                }
                RelayMode.API_KEY -> {
                    OutlinedTextField(
                        value = relay.meteredApp, onValueChange = { edit(draft.copy(relay = relay.copy(meteredApp = it))) },
                        singleLine = true, label = { Text("App name") }, shape = MaterialTheme.shapes.medium, modifier = field,
                        supportingText = { Text("The part before .metered.live") },
                    )
                    OutlinedTextField(
                        value = relay.meteredApiKey, onValueChange = { edit(draft.copy(relay = relay.copy(meteredApiKey = it))) },
                        singleLine = true, label = { Text("API key") }, shape = MaterialTheme.shapes.medium, modifier = field,
                        visualTransformation = secretVisual, trailingIcon = showToggle,
                    )
                }
            }
            if (relay.mode != RelayMode.OFF) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = { onTestRelay(relay) },
                        enabled = relay.cleaned().isComplete && relayTest != SettingsViewModel.TESTING,
                    ) { Text("Test relay") }
                    relayTest?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (it.startsWith("✗")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp).weight(1f),
                        )
                    }
                }
            }
            GroupDivider()
            Toggle(
                "Always use relay (testing)",
                "Forces the connection through the relay, so you can test it with two devices on the same Wi-Fi. Turn off for normal play.",
                draft.forceRelay,
            ) { edit(draft.copy(forceRelay = it)) }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { if (onSave(draft)) justSaved = true else addressError = true },
                enabled = draft != saved,
                contentPadding = PaddingValues(horizontal = 28.dp),
                modifier = Modifier.height(52.dp),
            ) { Text("Save changes") }
            Spacer(Modifier.width(12.dp))
            if (draft != saved) {
                TextButton(onClick = { edit(saved) }) { Text("Discard") }
            } else if (justSaved) {
                Dot(PartyTheme.colors.good)
                Spacer(Modifier.width(8.dp))
                Text("Saved", style = MaterialTheme.typography.labelLarge, color = PartyTheme.colors.good)
            }
        }
    }
}

@Composable
private fun LibraryPane(info: LibraryInfo, onPickFolder: () -> Unit, onRescan: () -> Unit) {
    SettingsGroup("Games folder") {
        Text(info.folder ?: "No folder chosen yet", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
        Hint(
            when {
                info.folder == null -> "Pick the folder where you keep your own N64 and GameCube game dumps."
                info.scanning -> "Scanning…"
                info.gameCount == 1 -> "1 game found. Subfolders are included."
                else -> "${info.gameCount} games found. Subfolders are included."
            },
            Modifier.padding(top = 2.dp),
        )
        Row(Modifier.padding(top = 14.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onPickFolder) { Text(if (info.folder == null) "Choose folder" else "Change folder") }
            FilledTonalButton(onClick = onRescan, enabled = info.folder != null && !info.scanning) { Text("Rescan now") }
        }
    }
}

@Composable
private fun AboutPane(versionName: String, onSelfTest: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SettingsGroup(null) {
            Text("Party Night", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 4.dp))
            Hint("Version $versionName")
        }
        SettingsGroup("Troubleshooting") {
            Text("Emulator self-test", style = MaterialTheme.typography.titleSmall)
            Hint("Runs a tiny built-in test core to check video, audio and controls without a game.")
            FilledTonalButton(onClick = onSelfTest, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) { Text("Run self-test") }
        }
        SettingsGroup("Licences") {
            Hint("Party Night ships no games and no BIOS files. Use only games you own and dumped yourself.")
            Hint("The N64 and GameCube emulator cores are GPL-licensed libretro builds.", Modifier.padding(top = 6.dp))
            Hint("Fonts: Lilita One and Nunito, under the SIL Open Font License.", Modifier.padding(top = 6.dp, bottom = 2.dp))
        }
    }
}
