package dev.partynight.library.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.SubcomposeAsyncImage
import dev.partynight.library.cover.CoverArt
import dev.partynight.library.model.Region
import dev.partynight.ui.theme.PartyStripe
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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.library.data.ScanState
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onPlaySolo: (RomEntry) -> Unit,
    onHost: (RomEntry) -> Unit,
    onJoin: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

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
        onOpenSettings = onOpenSettings,
    )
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
    onOpenSettings: () -> Unit,
    initiallySelected: RomEntry? = null,
) {
    var selected by remember { mutableStateOf(initiallySelected) }
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize()) {
        LibraryHeader(hasFolder = state.hasFolder, onJoin = onJoin, onRescan = onRescan, onOpenSettings = onOpenSettings)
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
    onOpenSettings: () -> Unit,
) {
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
        IconButton(onClick = onOpenSettings, modifier = Modifier.padding(start = 4.dp)) { Icon(Icons.Default.Settings, "Settings") }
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
