package dev.partynight.library.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.SubcomposeAsyncImage
import dev.partynight.library.cover.CoverArt
import dev.partynight.library.model.Region
import dev.partynight.ui.theme.PartyStripe
import dev.partynight.ui.theme.ThemeMode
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onPlaySolo: (RomEntry) -> Unit,
    onHost: (RomEntry) -> Unit,
    onJoin: () -> Unit,
    onBridgeTest: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var serverDialogOpen by remember { mutableStateOf(false) }
    var emulatorDialogOpen by remember { mutableStateOf(false) }
    var appearanceDialogOpen by remember { mutableStateOf(false) }

    // System folder picker (Storage Access Framework). No broad storage permission needed.
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::onFolderPicked)
    }

    LibraryLayout(
        state = state,
        onPickFolder = { pickFolder.launch(null) },
        onRescan = viewModel::rescan,
        onFilter = viewModel::setFilter,
        onJoin = onJoin,
        onPlaySolo = onPlaySolo,
        onHost = onHost,
        menu = listOf(
            "Appearance…" to { appearanceDialogOpen = true },
            "Emulator settings…" to { emulatorDialogOpen = true },
            "Lobby server…" to { serverDialogOpen = true },
            "Change ROM folder" to { pickFolder.launch(null) },
            "Run emulator self-test" to onBridgeTest,
        ),
    )

    if (appearanceDialogOpen) {
        val mode by viewModel.themeMode.collectAsStateWithLifecycle()
        AppearanceDialog(
            current = mode,
            onSelect = viewModel::setThemeMode,
            onDismiss = { appearanceDialogOpen = false },
        )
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

    if (emulatorDialogOpen) {
        val current by viewModel.emulatorSettings.collectAsStateWithLifecycle()
        EmulatorSettingsDialog(
            current = current,
            onSave = { viewModel.saveEmulatorSettings(it); emulatorDialogOpen = false },
            onDismiss = { emulatorDialogOpen = false },
        )
    }
}

/** The library without its view model (also what the screenshot tests render). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryLayout(
    state: LibraryUiState,
    onPickFolder: () -> Unit,
    onRescan: () -> Unit,
    onFilter: (LibraryFilter) -> Unit,
    onJoin: () -> Unit,
    onPlaySolo: (RomEntry) -> Unit,
    onHost: (RomEntry) -> Unit,
    menu: List<Pair<String, () -> Unit>>,
    initiallySelected: RomEntry? = null,
) {
    var selected by remember { mutableStateOf(initiallySelected) }
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize()) {
        LibraryHeader(hasFolder = state.hasFolder, onJoin = onJoin, onRescan = onRescan, menu = menu)
        PartyStripe(Modifier.fillMaxWidth())

        val scan = state.scan
        if (scan is ScanState.Scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            Text(
                "Scanning: ${scan.romsFound} found so far",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }

        when {
            !state.hasFolder -> EmptyState(
                title = "Add your games",
                body = "Pick the folder where you keep your own N64 (.z64, .n64, .v64) and " +
                    "GameCube (.iso, .gcm, .rvz) game dumps. Subfolders are scanned too.",
                action = "Choose ROM folder",
                onAction = onPickFolder,
            )

            state.totalCount == 0 && scan !is ScanState.Scanning -> EmptyState(
                title = "No games in that folder",
                body = (scan as? ScanState.Failed)?.message
                    ?: "Nothing there looks like an N64 or GameCube game. Pick the folder that holds your dumps.",
                action = "Choose another folder",
                onAction = onPickFolder,
            )

            else -> {
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterRow(state.filter, onFilter, Modifier.weight(1f))
                    Text(
                        if (state.roms.size == 1) "1 game" else "${state.roms.size} games",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 140.dp),
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 28.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                ) {
                    items(state.roms, key = { it.id }) { rom ->
                        GameCard(rom, onClick = { selected = rom })
                    }
                }
            }
        }
    }
    }

    selected?.let { rom ->
        ModalBottomSheet(
            onDismissRequest = { selected = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            GameActionSheet(
                rom = rom,
                onPlaySolo = { selected = null; onPlaySolo(rom) },
                onHost = { selected = null; onHost(rom) },
            )
        }
    }
}

@Composable
private fun LibraryHeader(
    hasFolder: Boolean,
    onJoin: () -> Unit,
    onRescan: () -> Unit,
    menu: List<Pair<String, () -> Unit>>,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Party Night",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        if (hasFolder) {
            IconButton(onClick = onRescan) { Icon(Icons.Default.Refresh, "Rescan folder") }
        }
        Button(onClick = onJoin, contentPadding = PaddingValues(horizontal = 20.dp)) {
            Text("Join game")
        }
        Box {
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "More options") }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                menu.forEach { (label, action) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { menuOpen = false; action() })
                }
            }
        }
    }
}

@Composable
private fun FilterRow(current: LibraryFilter, onSelect: (LibraryFilter) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryFilter.entries.forEach { f ->
            val on = f == current
            FilterChip(
                selected = on,
                onClick = { onSelect(f) },
                label = { Text(f.label, style = MaterialTheme.typography.labelLarge) },
                shape = RoundedCornerShape(50),
                border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.onBackground,
                    selectedLabelColor = MaterialTheme.colorScheme.background,
                ),
            )
        }
    }
}

@Composable
internal fun GameActionSheet(rom: RomEntry, onPlaySolo: () -> Unit, onHost: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(bottom = 28.dp).navigationBarsPadding(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Box(
            Modifier.width(132.dp).aspectRatio(0.72f).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            SubcomposeAsyncImage(
                model = CoverArt.candidateUrl(rom),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { CoverPlaceholder(rom) },
                error = { CoverPlaceholder(rom) },
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(rom.title, style = MaterialTheme.typography.headlineSmall)
            Text(
                "${platformLabel(rom.platform)}, ${regionName(rom.region)}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (rom.platform == Platform.N64) "Online: input delay or rollback"
                else "Online: input delay (rollback isn't practical for GameCube)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                rom.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onHost, modifier = Modifier.height(52.dp), contentPadding = PaddingValues(horizontal = 22.dp)) {
                    Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Host online game")
                }
                FilledTonalButton(onClick = onPlaySolo, modifier = Modifier.height(52.dp), contentPadding = PaddingValues(horizontal = 22.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Play on this device")
                }
            }
        }
    }
}

private fun regionName(region: Region) = when (region) {
    Region.USA -> "USA"
    Region.EUROPE -> "Europe"
    Region.JAPAN -> "Japan"
    Region.OTHER -> "region unknown"
}

@Composable
private fun EmptyState(title: String, body: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 460.dp),
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAction, modifier = Modifier.height(52.dp), contentPadding = PaddingValues(horizontal = 24.dp)) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(action)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Only use games you own and dumped yourself.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/** Library ⋮ → Appearance. Applies immediately. */
@Composable
internal fun AppearanceDialog(current: ThemeMode, onSelect: (ThemeMode) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Appearance") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ThemeMode.entries.forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onSelect(mode) }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = mode == current, onClick = { onSelect(mode) })
                        ThemeSwatch(mode)
                        Spacer(Modifier.width(12.dp))
                        Text(mode.label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Tiny preview of a theme: its background with a violet button dot (half-and-half for "system"). */
@Composable
private fun ThemeSwatch(mode: ThemeMode) {
    val light = Color(0xFFF6F2FD)
    val dark = Color(0xFF170F26)
    Row(
        Modifier.size(width = 40.dp, height = 28.dp).clip(RoundedCornerShape(8.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
    ) {
        when (mode) {
            ThemeMode.LIGHT -> Box(Modifier.fillMaxSize().background(light), Alignment.Center) { Dot(Color(0xFF6A3BD6)) }
            ThemeMode.DARK -> Box(Modifier.fillMaxSize().background(dark), Alignment.Center) { Dot(Color(0xFFB79CFF)) }
            ThemeMode.SYSTEM -> {
                Box(Modifier.weight(1f).fillMaxHeight().background(light))
                Box(Modifier.weight(1f).fillMaxHeight().background(dark))
            }
        }
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(color))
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
