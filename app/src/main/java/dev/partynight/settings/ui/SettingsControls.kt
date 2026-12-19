package dev.partynight.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.partynight.ui.theme.PartyTheme
import dev.partynight.ui.theme.ThemeMode
import kotlin.math.roundToInt

/** A titled panel of related settings. */
@Composable
internal fun SettingsGroup(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        title?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
        }
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 18.dp, vertical = 14.dp),
            content = content,
        )
    }
}

@Composable
internal fun GroupDivider() {
    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SettingLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** One option of a single-choice list: radio, title, and a line saying what it does. */
@Composable
internal fun Choice(selected: Boolean, title: String, body: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(role = Role.RadioButton, onClick = onClick).padding(vertical = 2.dp),
        // With a description, the radio lines up with the title; without one, it's centred on it.
        verticalAlignment = if (body == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = if (body == null) 0.dp else 12.dp, bottom = if (body == null) 0.dp else 8.dp, end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            body?.let { Hint(it) }
        }
    }
}

/** An on/off setting: title and explanation on the left, switch on the right. */
@Composable
internal fun Toggle(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(role = Role.Switch) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Hint(body)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A 1x–4x style stepped slider with its current value spelled out on the right. */
@Composable
internal fun ScaleSlider(title: String, value: Int, label: String, max: Int, onChange: (Int) -> Unit) {
    Column(Modifier.padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 1f..max.toFloat(),
            steps = max - 2,
        )
    }
}

/**
 * A theme option drawn as a tiny Party Night library in that theme (header, four-colour band,
 * covers, a violet button), so the choice shows what you'll get. "System" is split down the middle.
 */
@Composable
internal fun ThemeCard(mode: ThemeMode, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ring = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.45f)
                .border(if (selected) 3.dp else 1.dp, ring, MaterialTheme.shapes.medium)
                .padding(if (selected) 3.dp else 1.dp)
                .clip(RoundedCornerShape(15.dp)),
        ) {
            when (mode) {
                ThemeMode.LIGHT -> MiniLibrary(dark = false)
                ThemeMode.DARK -> MiniLibrary(dark = true)
                ThemeMode.SYSTEM -> Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(0.dp))) { MiniLibrary(dark = false) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { MiniLibrary(dark = true) }
                }
            }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = onClick)
            Text(mode.label, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun MiniLibrary(dark: Boolean) {
    val bg = if (dark) Color(0xFF170F26) else Color(0xFFF6F2FD)
    val ink = if (dark) Color(0xFFF3EDFF) else Color(0xFF22163A)
    val cover = if (dark) Color(0xFF2D2145) else Color(0xFFE2D8F4)
    val button = if (dark) Color(0xFFB79CFF) else Color(0xFF6A3BD6)
    Column(Modifier.fillMaxSize().background(bg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(34.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(ink))
            Spacer(Modifier.weight(1f))
            Box(Modifier.width(22.dp).height(9.dp).clip(RoundedCornerShape(50)).background(button))
        }
        Row(Modifier.fillMaxWidth().height(2.dp)) {
            PartyTheme.colors.playerFills.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) }
        }
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(4) { Box(Modifier.weight(1f).aspectRatio(0.72f).clip(RoundedCornerShape(4.dp)).background(cover)) }
        }
    }
}

/** A small round marker, e.g. next to a status line. */
@Composable
internal fun Dot(color: Color, size: Int = 8) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(50)).background(color))
}
