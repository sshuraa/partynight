package dev.partynight.library.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import dev.partynight.settings.RelayMode
import dev.partynight.settings.RelaySettings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.library.data.ScanState
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform
import dev.partynight.settings.LobbyMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onPlaySolo: (RomEntry) -> Unit,
    onHost: (RomEntry) -> Unit,
    onJoin: () -> Unit,
    onBridgeTest: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<RomEntry?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var serverDialogOpen by remember { mutableStateOf(false) }

    // System folder picker (Storage Access Framework). No broad storage permission needed.
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::onFolderPicked)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Party Night", style = MaterialTheme.typography.headlineMedium) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                actions = {
                    FilledTonalButton(onClick = onJoin, modifier = Modifier.padding(end = 4.dp)) { Text("Join game") }
                    if (state.hasFolder) {
                        IconButton(onClick = viewModel::rescan) { Icon(Icons.Default.Refresh, "Rescan") }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "More") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Change ROM folder") },
                                onClick = { menuOpen = false; pickFolder.launch(null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Lobby server…") },
                                onClick = { menuOpen = false; serverDialogOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Run emulator self-test") },
                                onClick = { menuOpen = false; onBridgeTest() },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            val scan = state.scan
            if (scan is ScanState.Scanning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "Scanning… ${scan.romsFound} games found · ${scan.current}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            when {
                !state.hasFolder -> EmptyState(
                    title = "Add your games",
                    body = "Pick the folder where you keep your own N64 (.z64, .n64, .v64) and " +
                        "GameCube (.iso, .gcm, .rvz) game dumps. Subfolders are scanned too.",
                    action = "Choose ROM folder",
                    onAction = { pickFolder.launch(null) },
                )

                state.totalCount == 0 && scan !is ScanState.Scanning -> EmptyState(
                    title = "No games found",
                    body = (scan as? ScanState.Failed)?.message
                        ?: "That folder has no recognizable N64 or GameCube games. Try another folder?",
                    action = "Choose another folder",
                    onAction = { pickFolder.launch(null) },
                )

                else -> {
                    FilterRow(state.filter, viewModel::setFilter)
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.roms, key = { it.id }) { rom ->
                            GameCard(rom, onClick = { selected = rom })
                        }
                    }
                }
            }
        }
    }

    if (serverDialogOpen) {
        val currentUrl by viewModel.serverUrl.collectAsStateWithLifecycle()
        val currentMode by viewModel.lobbyMode.collectAsStateWithLifecycle()
        val currentForceRelay by viewModel.forceRelay.collectAsStateWithLifecycle()
        val currentRelay by viewModel.relay.collectAsStateWithLifecycle()
        val relayTest by viewModel.relayTest.collectAsStateWithLifecycle()
        LobbySettingsDialog(
            currentMode = currentMode,
            currentUrl = currentUrl,
            currentForceRelay = currentForceRelay,
            currentRelay = currentRelay,
            relayTest = relayTest,
            onTestRelay = viewModel::testRelay,
            onSave = viewModel::saveLobbySettings,
            onDismiss = { serverDialogOpen = false; viewModel.relayTest.value = null },
        )
    }

    selected?.let { rom ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            GameActionSheet(
                rom = rom,
                onPlaySolo = { selected = null; onPlaySolo(rom) },
                onHost = { selected = null; onHost(rom) },
            )
        }
    }
}

@Composable
private fun FilterRow(current: LibraryFilter, onSelect: (LibraryFilter) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryFilter.entries.forEach { f ->
            FilterChip(selected = f == current, onClick = { onSelect(f) }, label = { Text(f.label) })
        }
    }
}

@Composable
private fun GameActionSheet(rom: RomEntry, onPlaySolo: () -> Unit, onHost: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(rom.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
        Text(
            buildString {
                append("${platformLabel(rom.platform)} · ${rom.region.label} · ${rom.fileName}")
                append(
                    if (rom.platform == Platform.N64) "\nNetcode: input delay or rollback"
                    else "\nNetcode: input delay (rollback isn't practical for GameCube)",
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Button(onClick = onHost, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Host online game")
        }
        OutlinedButton(onClick = onPlaySolo, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Play on this device")
        }
    }
}

@Composable
private fun EmptyState(title: String, body: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(8.dp))
        Text(body, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAction) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(action)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Only use games you own and dumped yourself.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LobbySettingsDialog(
    currentMode: LobbyMode,
    currentUrl: String,
    currentForceRelay: Boolean,
    currentRelay: RelaySettings,
    relayTest: String?,
    onTestRelay: (RelaySettings) -> Unit,
    onSave: (LobbyMode, String, Boolean, RelaySettings) -> Boolean,
    onDismiss: () -> Unit,
) {
    var mode by remember(currentMode) { mutableStateOf(currentMode) }
    var forceRelay by remember(currentForceRelay) { mutableStateOf(currentForceRelay) }
    var text by remember(currentUrl) { mutableStateOf(currentUrl) }
    var error by remember { mutableStateOf(false) }
    var relay by remember(currentRelay) { mutableStateOf(currentRelay) }
    var showSecret by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lobby server") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ModeOption(
                    selected = mode == LobbyMode.ONLINE,
                    title = "Built-in online lobby (recommended)",
                    body = "Works over the internet with no server: the host's phone runs the room.",
                    onClick = { mode = LobbyMode.ONLINE },
                )
                ModeOption(
                    selected = mode == LobbyMode.SERVER,
                    title = "My own server",
                    body = "A Party Night signaling server you run (PC on your Wi-Fi or a cloud server).",
                    onClick = { mode = LobbyMode.SERVER },
                )
                if (mode == LobbyMode.SERVER) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it; error = false },
                        singleLine = true,
                        isError = error,
                        label = { Text("Server address") },
                        supportingText = { Text(if (error) "That doesn't look like an address" else "e.g. 192.168.0.10") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Relay", fontWeight = FontWeight.Bold)
                Text(
                    "For players who can't connect directly (often on mobile data). Free Metered Open Relay " +
                        "login from dashboard.metered.ca. Only the host needs one: joiners use the host's relay.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RelayModeOption(relay.mode == RelayMode.OFF, "Off") { relay = relay.copy(mode = RelayMode.OFF) }
                RelayModeOption(relay.mode == RelayMode.LOGIN, "Username and credential") { relay = relay.copy(mode = RelayMode.LOGIN) }
                RelayModeOption(relay.mode == RelayMode.API_KEY, "Metered API key") { relay = relay.copy(mode = RelayMode.API_KEY) }
                val secretVisual = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
                val showToggle: @Composable () -> Unit = {
                    TextButton(onClick = { showSecret = !showSecret }) { Text(if (showSecret) "Hide" else "Show") }
                }
                when (relay.mode) {
                    RelayMode.OFF -> Unit
                    RelayMode.LOGIN -> {
                        OutlinedTextField(
                            value = relay.server,
                            onValueChange = { relay = relay.copy(server = it) },
                            singleLine = true,
                            label = { Text("Server") },
                            supportingText = {
                                Text("As in your dashboard snippet. Free 20 GB plan: ${RelaySettings.FREE_PLAN_SERVER}")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = relay.username,
                            onValueChange = { relay = relay.copy(username = it) },
                            singleLine = true,
                            label = { Text("Username") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = relay.credential,
                            onValueChange = { relay = relay.copy(credential = it) },
                            singleLine = true,
                            label = { Text("Credential") },
                            visualTransformation = secretVisual,
                            trailingIcon = showToggle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    RelayMode.API_KEY -> {
                        OutlinedTextField(
                            value = relay.meteredApp,
                            onValueChange = { relay = relay.copy(meteredApp = it) },
                            singleLine = true,
                            label = { Text("App name") },
                            supportingText = { Text("The part before .metered.live") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = relay.meteredApiKey,
                            onValueChange = { relay = relay.copy(meteredApiKey = it) },
                            singleLine = true,
                            label = { Text("API key") },
                            visualTransformation = secretVisual,
                            trailingIcon = showToggle,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (relay.mode != RelayMode.OFF) {
                    OutlinedButton(
                        onClick = { onTestRelay(relay) },
                        enabled = relay.cleaned().isComplete && relayTest != LibraryViewModel.TESTING,
                    ) { Text("Test relay") }
                    relayTest?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (it.startsWith("✗")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().clickable { forceRelay = !forceRelay }.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Always use relay (testing)", fontWeight = FontWeight.Bold)
                        Text(
                            "Forces the connection through the relay, so you can test it with two devices on the same Wi-Fi. Turn off for normal play.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = forceRelay, onCheckedChange = { forceRelay = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (onSave(mode, text, forceRelay, relay)) onDismiss() else error = true }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RelayModeOption(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

@Composable
private fun ModeOption(selected: Boolean, title: String, body: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
