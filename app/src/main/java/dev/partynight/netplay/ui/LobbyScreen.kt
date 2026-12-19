package dev.partynight.netplay.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.unit.Dp
import dev.partynight.ui.theme.PartyTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.library.model.RomEntry
import dev.partynight.netplay.lobby.LobbyEvent
import dev.partynight.netplay.lobby.LobbyPlayer
import dev.partynight.netplay.lobby.LobbyState
import dev.partynight.netplay.lobby.Role
import dev.partynight.netplay.webrtc.ConnectionRoute
import dev.partynight.netplay.webrtc.PeerStatus
import dev.partynight.protocol.MAX_PLAYERS
import dev.partynight.protocol.NetcodeMode
import dev.partynight.protocol.NetcodeSettings
import dev.partynight.protocol.RoomCode

@Composable
fun LobbyScreen(
    viewModel: LobbyViewModel,
    onGameStarted: (rom: RomEntry, slot: Int) -> Unit,
    onExit: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            if (event is LobbyEvent.GameStarted) onGameStarted(event.rom, event.localSlot)
        }
    }

    val exit = { viewModel.leave(); onExit() }
    BackHandler(onBack = exit)

    val savedName by viewModel.playerName.collectAsStateWithLifecycle()
    LobbyLayout(
        state = state,
        isHostMode = viewModel.isHostMode,
        savedName = savedName,
        onExit = exit,
        onJoin = { name, code -> viewModel.setPlayerName(name); viewModel.join(code) },
        onRetry = viewModel::retry,
        actions = RoomActions(
            onStart = viewModel::startGame,
            onMode = viewModel::setMode,
            onAutoDelay = viewModel::setAutoDelay,
            onDelayFrames = viewModel::setDelayFrames,
        ),
    )
}

/** What the host can do in the room (the lobby view model, or no-ops in screenshot tests). */
class RoomActions(
    val onStart: () -> Unit = {},
    val onMode: (NetcodeMode) -> Unit = {},
    val onAutoDelay: (Boolean) -> Unit = {},
    val onDelayFrames: (Int) -> Unit = {},
)

/** The lobby without its view model. */
@Composable
fun LobbyLayout(
    state: LobbyState,
    isHostMode: Boolean,
    savedName: String,
    onExit: () -> Unit,
    onJoin: (name: String, code: String) -> Boolean,
    onRetry: () -> Unit,
    actions: RoomActions,
) {
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 24.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onExit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Leave lobby") }
            Spacer(Modifier.width(4.dp))
            Text(if (isHostMode) "Host game" else "Join game", style = MaterialTheme.typography.titleLarge)
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding()) {
            when (state) {
                LobbyState.Idle ->
                    if (isHostMode) Centered { CircularProgressIndicator() }
                    else JoinForm(savedName, onJoin)

                is LobbyState.Connecting -> Centered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(state.message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                is LobbyState.Failed -> Centered {
                    Text("Couldn't connect", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.widthIn(max = 480.dp),
                    )
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FilledTonalButton(onClick = onExit) { Text("Back to library") }
                        if (!isHostMode) Button(onClick = onRetry) { Text("Try again") }
                    }
                }

                is LobbyState.InRoom -> RoomView(state, actions)
            }
        }
    }
    }
}

// ---------------------------------------------------------------------------------- join form

@Composable
private fun JoinForm(savedName: String, onJoin: (name: String, code: String) -> Boolean) {
    var name by remember(savedName) { mutableStateOf(savedName) }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var codeFocused by remember { mutableStateOf(false) }
    val codeFocus = remember { FocusRequester() }

    val submit = {
        if (!onJoin(name, code)) error = "Room codes are 6 letters or numbers, like ${RoomCode.format("K7PQ2M")}"
    }
    LaunchedEffect(Unit) { runCatching { codeFocus.requestFocus() } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Type the room code your friend shared.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The tiles are the text field: typing fills them in, the next empty one is ringed.
            BasicTextField(
                value = code,
                onValueChange = { code = RoomCode.sanitizePartial(it); error = null },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                modifier = Modifier.focusRequester(codeFocus).onFocusChanged { codeFocused = it.isFocused }
                    .semantics { contentDescription = "Room code" },
                decorationBox = { inner ->
                    Box {
                        CodeTiles(code.padEnd(RoomCode.LENGTH), activeIndex = if (codeFocused) code.length else -1)
                        Box(Modifier.matchParentSize().alpha(0f)) { inner() }
                    }
                },
            )
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(16) },
                label = { Text("Your name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = submit,
                enabled = code.length == RoomCode.LENGTH,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("Join room", style = MaterialTheme.typography.titleMedium) }
            Text(
                "You need the same game (same region and version) as the host in your library.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ---------------------------------------------------------------------------------- room view

@Composable
private fun RoomView(state: LobbyState.InRoom, actions: RoomActions) {
    val isHost = state.role == Role.HOST
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Handhelds are landscape: code and start on the left, players and netcode on the right.
        val wide = maxWidth >= 720.dp
        if (wide) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Column(Modifier.weight(1f).fillMaxHeight().padding(bottom = 20.dp)) {
                    RoomCodeCard(state.roomCode, state.game.title)
                    Spacer(Modifier.weight(1f).height(16.dp))
                    StartArea(state, isHost, actions)
                }
                Column(
                    Modifier.weight(1.15f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    PlayersSection(state)
                    NetcodeSection(state, isHost, actions)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                RoomCodeCard(state.roomCode, state.game.title)
                PlayersSection(state)
                NetcodeSection(state, isHost, actions)
                StartArea(state, isHost, actions)
            }
        }
    }
}

@Composable
private fun PlayersSection(state: LobbyState.InRoom) {
    Section("Players", trailing = "${state.players.size} of $MAX_PLAYERS") {
        (1..MAX_PLAYERS).forEach { slot ->
            PlayerSlotRow(slot, state.players.firstOrNull { it.slot == slot })
        }
    }
}

@Composable
private fun NetcodeSection(state: LobbyState.InRoom, isHost: Boolean, actions: RoomActions) {
    Section("Netcode", trailing = if (isHost) null else "Set by the host") {
        NetcodeControls(
            settings = state.settings,
            editable = isHost,
            rollbackAllowed = state.rollbackAllowed,
            actions = actions,
        )
    }
}

@Composable
private fun StartArea(state: LobbyState.InRoom, isHost: Boolean, actions: RoomActions) {
    if (isHost) {
        Button(
            onClick = actions.onStart,
            enabled = state.canStart,
            modifier = Modifier.fillMaxWidth().height(60.dp),
        ) {
            Text(
                when {
                    state.players.size < 2 -> "Waiting for players…"
                    !state.canStart -> "Connecting players…"
                    else -> "Start game"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        }
    } else {
        Text(
            "Waiting for the host to start…",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RoomCodeCard(code: String, gameTitle: String) {
    val context = LocalContext.current
    val pretty = RoomCode.format(code)
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Room code", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        CodeTiles(code)
        Spacer(Modifier.height(14.dp))
        Text(gameTitle, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(onClick = { copyToClipboard(context, code) }) { Text("Copy code") }
            Button(onClick = { shareCode(context, pretty, gameTitle) }) {
                Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Invite")
            }
        }
    }
}

/**
 * A room code as game-board tiles, one player colour per tile, split 3 + 3 like the written
 * "ABC-DEF" form. Blank characters (while typing a code) show as empty tiles.
 */
@Composable
fun CodeTiles(code: String, modifier: Modifier = Modifier, tileWidth: Dp = 56.dp, activeIndex: Int = -1) {
    val palette = PartyTheme.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        code.forEachIndexed { i, ch ->
            if (i == 3) Spacer(Modifier.width(14.dp)) else if (i > 0) Spacer(Modifier.width(6.dp))
            val slot = i % 4 + 1
            val filled = ch != ' '
            Box(
                Modifier.size(width = tileWidth, height = tileWidth * 1.2f).clip(RoundedCornerShape(14.dp))
                    .background(if (filled) palette.player(slot) else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .then(
                        when {
                            i == activeIndex -> Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                            filled -> Modifier
                            else -> Modifier.border(2.dp, palette.player(slot).copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (filled) {
                    Text(
                        ch.toString(),
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = (tileWidth.value * 0.62f).sp),
                        color = palette.onPlayer(slot),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerSlotRow(slot: Int, player: LobbyPlayer?) {
    val palette = PartyTheme.colors
    val color = palette.player(slot)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Seat token: the player's colour when taken, an outlined empty seat otherwise.
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))
                .background(if (player != null) color else Color.Transparent)
                .then(if (player == null) Modifier.border(2.dp, color.copy(alpha = 0.5f), RoundedCornerShape(12.dp)) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "P$slot",
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp),
                color = if (player != null) palette.onPlayer(slot) else palette.playerText(slot).copy(alpha = 0.8f),
            )
        }

        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            if (player == null) {
                Text("Open seat", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    player.name + if (player.isLocal) " (you)" else "",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    when {
                        player.isHost -> "Host"
                        player.status == PeerStatus.CONNECTING -> "Connecting…"
                        player.status == PeerStatus.FAILED -> "Connection failed"
                        player.status == PeerStatus.DISCONNECTED -> "Reconnecting…"
                        else -> "Connected"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (player.status == PeerStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                player.detail?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (player != null && !player.isHost) {
            player.route?.let { RouteBadge(it) }
            Spacer(Modifier.width(6.dp))
            PingBadge(player.pingMs)
        }
    }
}

/** "Direct" when the phones talk straight to each other, "Relayed" when traffic goes via the relay server. */
@Composable
fun RouteBadge(route: ConnectionRoute) {
    val palette = PartyTheme.colors
    val (label, color) = when (route) {
        ConnectionRoute.DIRECT -> "Direct" to palette.good
        ConnectionRoute.RELAYED -> "Relayed" to palette.ok
    }
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Coloured latency pill: green under 60 ms, amber under 120 ms, red above. */
@Composable
fun PingBadge(pingMs: Int?) {
    val color = PartyTheme.colors.ping(pingMs)
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(pingMs?.let { "$it ms" } ?: "– ms", color = color, style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetcodeControls(
    settings: NetcodeSettings,
    editable: Boolean,
    rollbackAllowed: Boolean,
    actions: RoomActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val modes = listOf(NetcodeMode.DELAY to "Input delay", NetcodeMode.ROLLBACK to "Rollback")
            modes.forEachIndexed { index, (mode, label) ->
                SegmentedButton(
                    selected = settings.mode == mode,
                    onClick = { actions.onMode(mode) },
                    enabled = editable && (mode == NetcodeMode.DELAY || rollbackAllowed),
                    shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        inactiveContainerColor = Color.Transparent,
                    ),
                ) { Text(label, style = MaterialTheme.typography.labelLarge) }
            }
        }
        if (!rollbackAllowed) {
            Text(
                "Rollback isn't available for this game yet. Input delay keeps everyone in sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Input delay: ${settings.inputDelayFrames} frames (about ${settings.inputDelayFrames * 17} ms)",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (settings.mode == NetcodeMode.ROLLBACK) "Lower delay means more rollbacks (visual corrections)."
                    else "More delay keeps play smooth on laggy connections.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("Auto", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Switch(checked = settings.autoDelay, onCheckedChange = actions.onAutoDelay, enabled = editable)
        }
        val manual = editable && !settings.autoDelay
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton(
                onClick = { actions.onDelayFrames(settings.inputDelayFrames - 1) },
                enabled = manual && settings.inputDelayFrames > NetcodeSettings.MIN_DELAY,
            ) { Text("−", style = MaterialTheme.typography.titleLarge) }
            // Frame pips: a quick picture of how much delay is in play.
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                (1..NetcodeSettings.MAX_DELAY).forEach { i ->
                    Box(
                        Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(
                            if (i <= settings.inputDelayFrames) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHighest,
                        ),
                    )
                }
            }
            FilledTonalIconButton(
                onClick = { actions.onDelayFrames(settings.inputDelayFrames + 1) },
                enabled = manual && settings.inputDelayFrames < NetcodeSettings.MAX_DELAY,
            ) { Text("+", style = MaterialTheme.typography.titleLarge) }
        }
    }
}

// ---------------------------------------------------------------------------------- utilities

@Composable
private fun Section(title: String, trailing: String? = null, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            trailing?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) { content() }
}

private fun copyToClipboard(context: Context, code: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Room code", code))
    Toast.makeText(context, "Room code copied", Toast.LENGTH_SHORT).show()
}

private fun shareCode(context: Context, prettyCode: String, gameTitle: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "Join my $gameTitle game on Party Night! Room code: $prettyCode")
    }
    context.startActivity(Intent.createChooser(send, "Invite friends"))
}
