package dev.partynight.emulator.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.partynight.netplay.lobby.ChatLine
import dev.partynight.protocol.ChatRules
import kotlinx.coroutines.delay

/** How long a new message stays on screen while the chat is closed. */
private const val POPUP_MS = 7_000L
private const val POPUP_LINES = 3
private val PanelColor = Color(0xCC101225)

/** Player colors, as in the games: P1 red, P2 blue, P3 green, P4 yellow. */
fun slotColor(slot: Int): Color = when (slot) {
    1 -> Color(0xFFFF5A52)
    2 -> Color(0xFF4FA3FF)
    3 -> Color(0xFF5BD46A)
    4 -> Color(0xFFFFD84D)
    else -> Color.White.copy(alpha = 0.6f)
}

/**
 * The open chat (left side, shown with the in-game menu): history plus a text box.
 * Taps on the panel are consumed so they don't close the menu underneath.
 */
@Composable
fun ChatPanel(lines: List<ChatLine>, onSend: (String) -> Unit, modifier: Modifier = Modifier) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex) }
    val send = {
        if (draft.isNotBlank()) {
            onSend(draft)
            draft = ""
        }
    }

    Column(
        modifier
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(12.dp)
            .imePadding() // keep the text box above the keyboard
            .width(300.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(PanelColor)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Chat", color = Color.White, fontWeight = FontWeight.Bold)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (lines.isEmpty()) {
                item { Text("No messages yet. Say hi!", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp) }
            }
            items(lines, key = { it.id }) { ChatLineText(it) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(ChatRules.MAX_LENGTH) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Message") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = Color.White,
                    focusedBorderColor = Color.White.copy(alpha = 0.8f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.35f),
                    focusedPlaceholderColor = Color.White.copy(alpha = 0.5f),
                    unfocusedPlaceholderColor = Color.White.copy(alpha = 0.5f),
                ),
            )
            FilledTonalButton(onClick = send, enabled = draft.isNotBlank()) { Text("Send") }
        }
    }
}

/** While the chat is closed: the newest messages from others fade in on the left for a few seconds. */
@Composable
fun ChatPopups(lines: List<ChatLine>, modifier: Modifier = Modifier) {
    // Re-check the clock only while something is on screen.
    val now by produceState(System.currentTimeMillis(), lines) {
        while (true) {
            value = System.currentTimeMillis()
            if (lines.none { !it.isLocal && value - it.atMs < POPUP_MS }) break
            delay(500)
        }
    }
    val recent = lines.filter { !it.isLocal && now - it.atMs < POPUP_MS }.takeLast(POPUP_LINES)
    Column(
        modifier.windowInsetsPadding(WindowInsets.displayCutout).padding(start = 12.dp, bottom = 16.dp).widthIn(max = 320.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        recent.forEach { line ->
            key(line.id) {
                val appear = remember { MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(visibleState = appear, enter = fadeIn()) {
                    ChatLineText(
                        line,
                        Modifier.clip(RoundedCornerShape(10.dp)).background(PanelColor).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatLineText(line: ChatLine, modifier: Modifier = Modifier) {
    if (line.isSystem) {
        Text(line.text, modifier, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, fontStyle = FontStyle.Italic)
        return
    }
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = slotColor(line.slot), fontWeight = FontWeight.Bold)) {
                append(if (line.isLocal) "You" else line.name.ifBlank { "P${line.slot}" })
            }
            withStyle(SpanStyle(color = Color.White)) { append(": ${line.text}") }
        },
        modifier,
        fontSize = 14.sp,
    )
}
