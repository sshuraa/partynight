package dev.partynight.netplay.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import dev.partynight.ui.theme.PartyColors

@OptIn(ExperimentalMaterial3Api::class)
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

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(if (viewModel.isHostMode) "Host game" else "Join game") },
                navigationIcon = {
                    IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Leave lobby") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                LobbyState.Idle ->
                    if (viewModel.isHostMode) Centered { CircularProgressIndicator() }
                    else JoinForm(viewModel)

                is LobbyState.Connecting -> Centered {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(s.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                is LobbyState.Failed -> Centered {
                    Text("Couldn't connect", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
                    Spacer(Modifier.height(8.dp))
                    Text(s.message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = exit) { Text("Back to library") }
                        if (!viewModel.isHostMode) Button(onClick = viewModel::retry) { Text("Try again") }
                    }
                }

                is LobbyState.InRoom -> RoomView(s, viewModel)
            }
        }
    }
}

// ---------------------------------------------------------------------------------- join form

@Composable
private fun JoinForm(viewModel: LobbyViewModel) {
    val savedName by viewModel.playerName.collectAsStateWithLifecycle()
    var name by remember(savedName) { mutableStateOf(savedName) }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val submit = {
        viewModel.setPlayerName(name)
        if (!viewModel.join(code)) error = "Room codes are 6 letters/numbers, like ${RoomCode.format("K7PQ2M")}"
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Enter the room code your friend shared.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = code,
            onValueChange = { code = RoomCode.sanitizePartial(it); error = null },
            label = { Text("Room code") },
            singleLine = true,
            isError = error != null,
            supportingText = { error?.let { Text(it) } },
            textStyle = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 8.sp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(16) },
            label = { Text("Your name") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = submit,
            enabled = code.length == RoomCode.LENGTH,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Join") }
        Text(
            "You'll need the same game (same region and version) as the host in your library.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------------- room view

@Composable
private fun RoomView(state: LobbyState.InRoom, viewModel: LobbyViewModel) {
    val isHost = state.role == Role.HOST
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RoomCodeCard(state.roomCode, state.game.title)

        Section("Players ${state.players.size}/$MAX_PLAYERS") {
            (1..MAX_PLAYERS).forEach { slot ->
                PlayerSlotRow(slot, state.players.firstOrNull { it.slot == slot })
            }
        }

        Section("Netcode") {
            NetcodeControls(
                settings = state.settings,
                editable = isHost,
                rollbackAllowed = state.rollbackAllowed,
                viewModel = viewModel,
            )
        }

        if (isHost) {
            Button(
                onClick = viewModel::startGame,
                enabled = state.canStart,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(
                    when {
                        state.players.size < 2 -> "Waiting for players…"
                        !state.canStart -> "Connecting players…"
                        else -> "Start game"
                    },
                    fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Text(
                "Waiting for the host to start…",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RoomCodeCard(code: String, gameTitle: String) {
    val context = LocalContext.current
    val pretty = RoomCode.format(code)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("ROOM CODE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(pretty, style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
            Text(gameTitle, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { copyToClipboard(context, code) }) { Text("Copy") }
                Button(onClick = { shareCode(context, pretty, gameTitle) }) {
                    Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Invite")
                }
            }
        }
    }
}

@Composable
private fun PlayerSlotRow(slot: Int, player: LobbyPlayer?) {
    val color = PartyColors.player(slot)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(if (player != null) color else color.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) { Text("P$slot", fontWeight = FontWeight.Black, color = if (player != null) Color.White else color) }

        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (player == null) {
                Text("Open slot", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    player.name + if (player.isLocal) " (you)" else "",
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    when {
                        player.isHost -> "Host"
                        player.status == PeerStatus.CONNECTING -> "Connecting…"
                        player.status == PeerStatus.FAILED -> "Connection failed"
                        player.status == PeerStatus.DISCONNECTED -> "Reconnecting…"
                        else -> "Connected"
                    },
                    style = MaterialTheme.typography.labelSmall,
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
    val (label, color) = when (route) {
        ConnectionRoute.DIRECT -> "Direct" to PartyColors.PingGood
        ConnectionRoute.RELAYED -> "Relayed" to PartyColors.PingOk
    }
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Colored latency pill: green < 60 ms, amber < 120 ms, red above. */
@Composable
fun PingBadge(pingMs: Int?) {
    val color = PartyColors.ping(pingMs)
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(pingMs?.let { "$it ms" } ?: "— ms", color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetcodeControls(
    settings: NetcodeSettings,
    editable: Boolean,
    rollbackAllowed: Boolean,
    viewModel: LobbyViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val modes = listOf(NetcodeMode.DELAY to "Input delay", NetcodeMode.ROLLBACK to "Rollback")
            modes.forEachIndexed { index, (mode, label) ->
                SegmentedButton(
                    selected = settings.mode == mode,
                    onClick = { viewModel.setMode(mode) },
                    enabled = editable && (mode == NetcodeMode.DELAY || rollbackAllowed),
                    shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                ) { Text(label) }
            }
        }
        if (!rollbackAllowed) {
            Text(
                "Rollback is coming in a later update; input delay keeps everyone perfectly in sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Input delay: ${settings.inputDelayFrames} frames (~${settings.inputDelayFrames * 17} ms)", fontWeight = FontWeight.Bold)
                Text(
                    if (settings.mode == NetcodeMode.ROLLBACK) "Lower delay = more rollbacks (visual corrections)."
                    else "Higher delay = smoother sync on laggy connections.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("Auto", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(8.dp))
            Switch(checked = settings.autoDelay, onCheckedChange = viewModel::setAutoDelay, enabled = editable)
        }
        val manual = editable && !settings.autoDelay
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { viewModel.setDelayFrames(settings.inputDelayFrames - 1) },
                enabled = manual && settings.inputDelayFrames > NetcodeSettings.MIN_DELAY,
            ) { Text("−", fontWeight = FontWeight.Black) }
            // Frame "pips" give a quick visual of how much delay is in play.
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..NetcodeSettings.MAX_DELAY).forEach { i ->
                    Box(
                        Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(3.dp)).background(
                            if (i <= settings.inputDelayFrames) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    )
                }
            }
            OutlinedButton(
                onClick = { viewModel.setDelayFrames(settings.inputDelayFrames + 1) },
                enabled = manual && settings.inputDelayFrames < NetcodeSettings.MAX_DELAY,
            ) { Text("+", fontWeight = FontWeight.Black) }
        }
        if (!editable) {
            Text("Only the host can change netcode settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------------------------- utilities

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            content()
        }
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
