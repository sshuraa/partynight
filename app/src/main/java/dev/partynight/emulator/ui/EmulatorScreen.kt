package dev.partynight.emulator.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.ui.theme.PartyColors
import dev.partynight.emulator.CoreId
import dev.partynight.emulator.EmulatorState
import dev.partynight.netplay.session.NetplaySession

@Composable
fun EmulatorScreen(viewModel: EmulatorViewModel, netplaySlot: Int, onQuit: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val net = viewModel.netplayStatus?.collectAsStateWithLifecycle()?.value
    val context = LocalContext.current
    val chat = viewModel.chat?.collectAsStateWithLifecycle()?.value
    var menuVisible by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    // Only a game in progress needs a confirmation; error screens and "game ended" just go back.
    val inProgress = state is EmulatorUiState.Running && net?.phase !is NetplaySession.Phase.Ended
    val askToLeave = { if (inProgress) confirmLeave = true else onQuit() }
    val userPaused by viewModel.userPaused.collectAsStateWithLifecycle()
    val showPerformance by viewModel.showPerformance.collectAsStateWithLifecycle()
    val isHost = viewModel.netplay?.isHost == true
    val paused = inProgress && (net?.paused == true || (net == null && userPaused))

    GameWindowEffects()
    PauseWithLifecycle(viewModel)
    BackHandler {
        when {
            confirmLeave -> confirmLeave = false
            menuVisible -> menuVisible = false
            else -> askToLeave()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toasts.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The emulator renders straight into this SurfaceView from its own thread (EGL).
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = viewModel.attachSurface(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = viewModel.attachSurface(null)
                    })
                }
            },
        )
        // Tap anywhere to toggle the menu (until the touch-controls overlay owns the screen).
        Box(
            Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { menuVisible = !menuVisible },
        )

        when (val s = state) {
            is EmulatorUiState.Loading -> CenterCard {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(s.message, color = Color.White)
            }

            is EmulatorUiState.CoreMissing -> CenterCard {
                Text("${s.core.displayName} isn't installed", fontWeight = FontWeight.Black, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (s.core == CoreId.TEST_CORE) "The test core should be built with the app; try a clean build."
                    else "Emulator cores are downloaded separately (they're GPL-licensed). On your PC, run\n" +
                        "./gradlew :app:fetchLibretroCores\nthen reinstall the app. Cores are arm64-only, so use a real phone.",
                    color = Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Default,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onQuit) { Text("Back") }
            }

            is EmulatorUiState.Failed -> CenterCard {
                Text("The game stopped", fontWeight = FontWeight.Black, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(s.message, color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onQuit) { Text("Back") }
            }

            is EmulatorUiState.Running -> {
                if (showPerformance) {
                    StatsChip(s, netplaySlot, viewModel.netplay?.inputDelay, net?.resyncs ?: 0, Modifier.align(Alignment.TopEnd).padding(12.dp))
                }
                if (!paused && (s.stats.state == EmulatorState.WAITING_FOR_SURFACE || s.stats.state == EmulatorState.PAUSED)) {
                    Text("Paused", color = Color.White, modifier = Modifier.align(Alignment.Center))
                }
            }
        }

        if (net != null) NetplayOverlay(net, isHost = isHost, onQuit = onQuit)

        if (paused) {
            PausedCard(
                online = net != null,
                canResume = viewModel.canPause,
                onResume = viewModel::togglePause,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        AnimatedVisibility(
            visible = menuVisible && state is EmulatorUiState.Running,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            // Stand-in for the full quick menu (next modules): enough to exercise save states.
            Row(
                Modifier.padding(12.dp).clip(RoundedCornerShape(16.dp)).background(PartyColors.Hud).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (viewModel.canUseSaveStates) {
                    FilledTonalButton(onClick = { viewModel.quickSave(); menuVisible = false }) { Text("Quick save") }
                    FilledTonalButton(onClick = { viewModel.quickLoad(); menuVisible = false }) { Text("Quick load") }
                    OutlinedButton(onClick = { viewModel.reset(); menuVisible = false }) { Text("Reset") }
                }
                if (viewModel.canPause) {
                    FilledTonalButton(onClick = { viewModel.togglePause(); menuVisible = false }) {
                        Text(
                            when {
                                paused -> "Resume"
                                net != null -> "Pause for everyone"
                                else -> "Pause"
                            },
                        )
                    }
                }
                if (isHost && net != null && net.phase is NetplaySession.Phase.Running) {
                    OutlinedButton(onClick = { viewModel.resyncNow(); menuVisible = false }) { Text("Re-sync") }
                }
                Button(onClick = { askToLeave() }) { Text(if (netplaySlot == 0) "Quit" else "Leave game") }
            }
        }

        // Chat (online games): the full panel with the menu, recent messages as pop-ups otherwise.
        if (chat != null && state is EmulatorUiState.Running) {
            AnimatedVisibility(
                visible = menuVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                ChatPanel(chat, onSend = viewModel::sendChat)
            }
            if (!menuVisible) ChatPopups(chat, Modifier.align(Alignment.BottomStart))
        }

        if (confirmLeave) {
            LeaveDialog(
                online = net != null,
                isHost = isHost,
                onLeave = {
                    confirmLeave = false
                    onQuit()
                },
                onStay = { confirmLeave = false },
            )
        }
    }
}

/**
 * Shown on every screen while the game is paused. Only the host (or a local player) gets the
 * Resume button; taps elsewhere still open the menu and chat underneath.
 */
@Composable
private fun PausedCard(online: Boolean, canResume: Boolean, onResume: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(PartyColors.HudStrong).padding(horizontal = 32.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Paused", color = Color.White, fontWeight = FontWeight.Black, fontSize = 28.sp)
        if (online) {
            Spacer(Modifier.height(6.dp))
            Text(
                if (canResume) "The game is paused for everyone." else "The host paused the game.",
                color = Color.White.copy(alpha = 0.8f),
            )
        }
        if (canResume) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onResume) { Text("Resume") }
        }
    }
}

/** "Are you sure?", with what leaving means for this player. */
@Composable
private fun LeaveDialog(online: Boolean, isHost: Boolean, onLeave: () -> Unit, onStay: () -> Unit) {
    val (title, body, action) = when {
        !online -> Triple("Quit the game?", "Progress since your last in-game save will be lost.", "Quit")
        isHost -> Triple(
            "End the game for everyone?",
            "You're the host, so leaving ends the online game for all players.",
            "End game",
        )
        else -> Triple(
            "Leave the game?",
            "The others will keep playing without you, and you can't rejoin this game.",
            "Leave",
        )
    }
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onLeave) { Text(action, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onStay) { Text("Keep playing") } },
    )
}

/** Online-play messages layered over the game. */
@Composable
private fun NetplayOverlay(status: NetplaySession.Status, isHost: Boolean, onQuit: () -> Unit) {
    when (val phase = status.phase) {
        is NetplaySession.Phase.Ended -> CenterCard {
            Text("Online game ended", fontWeight = FontWeight.Black, color = Color.White)
            Spacer(Modifier.height(8.dp))
            Text(phase.reason, color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onQuit) { Text("Back to library") }
        }
        NetplaySession.Phase.SyncingSave -> Banner("Syncing save data with the other players…", spinner = true)
        NetplaySession.Phase.Resyncing -> Banner("The games drifted apart. Re-syncing…", spinner = true)
        NetplaySession.Phase.Running -> when {
            status.stalled && status.waitingFor.isNotEmpty() ->
                Banner("Waiting for " + status.waitingFor.sorted().joinToString(", ") { "P$it" } + "…", spinner = true)
            status.stalled -> Banner(if (isHost) "Waiting for the other players…" else "Waiting for the host…", spinner = true)
            status.leftPlayers.isNotEmpty() -> Unit // shown briefly via the chip; game continues without them
        }
    }
}

@Composable
private fun Banner(text: String, spinner: Boolean) {
    Box(Modifier.fillMaxSize().padding(top = 16.dp), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(PartyColors.Hud).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (spinner) CircularProgressIndicator(Modifier.height(16.dp).widthIn(max = 16.dp), strokeWidth = 2.dp, color = Color.White)
            Text(text, color = Color.White, fontSize = 14.sp)
        }
    }
}

@Composable
private fun StatsChip(s: EmulatorUiState.Running, netplaySlot: Int, inputDelay: Int?, resyncs: Int, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            buildString {
                append("%.1f".format(s.stats.fps))
                // PAL (European) games run at 50 by design; show the target so 50 doesn't look like slowdown.
                if (s.stats.targetFps > 0f) append("/%.0f".format(s.stats.targetFps))
                append(" fps")
                if (s.stats.isPal) append(" PAL")
                append(" · %dx%d".format(s.stats.width, s.stats.height))
                if (s.stats.videoLabel.isNotEmpty()) append(" · ").append(s.stats.videoLabel)
            },
            color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
        )
        Text(
            (s.coreInfo ?: s.title) + if (netplaySlot > 0) " · P$netplaySlot" else "",
            color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp,
        )
        if (inputDelay != null) {
            Text(
                "online · delay $inputDelay · frame ${s.stats.netFrame}" + if (resyncs > 0) " · resyncs $resyncs" else "",
                color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp, fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun CenterCard(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(24.dp)
                .clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

/** Landscape, full screen, screen kept on while the game is visible; restored on exit. */
@Composable
private fun GameWindowEffects() {
    val view = LocalView.current
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(Unit) {
        val previousOrientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = previousOrientation
        }
    }
}

@Composable
private fun PauseWithLifecycle(viewModel: EmulatorViewModel) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewModel.setPaused(true)
                Lifecycle.Event.ON_RESUME -> viewModel.setPaused(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
