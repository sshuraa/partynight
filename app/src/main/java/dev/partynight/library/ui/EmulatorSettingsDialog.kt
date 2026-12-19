package dev.partynight.library.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.unit.dp
import dev.partynight.settings.EmulatorSettings
import dev.partynight.settings.ShaderCompilation
import dev.partynight.settings.VideoBackend
import kotlin.math.roundToInt

/** Library ⋮ → Emulator settings. Changes apply the next time a game starts. */
@Composable
internal fun EmulatorSettingsDialog(
    current: EmulatorSettings,
    onSave: (EmulatorSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var s by remember(current) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Emulator settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Heading("GameCube")
                Label("Video backend")
                VideoBackend.entries.forEach { backend ->
                    Choice(s.gameCubeBackend == backend, backend.label, backend.description) { s = s.copy(gameCubeBackend = backend) }
                }
                ScaleSlider(
                    title = "Internal resolution",
                    value = s.gameCubeResolution,
                    label = EmulatorSettings.gameCubeResolutionLabel(s.gameCubeResolution),
                    onChange = { s = s.copy(gameCubeResolution = it) },
                )
                Label("Shader compilation")
                ShaderCompilation.entries.forEach { mode ->
                    Choice(s.gameCubeShaders == mode, mode.label, mode.description) { s = s.copy(gameCubeShaders = mode) }
                }
                Toggle("Widescreen hack", "Renders 16:9. Some menus or effects may stretch.", s.gameCubeWidescreenHack) {
                    s = s.copy(gameCubeWidescreenHack = it)
                }
                Toggle("Dual core", "Faster on your own. Online games always use single core so everyone stays in sync.", s.gameCubeDualCore) {
                    s = s.copy(gameCubeDualCore = it)
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Heading("N64")
                ScaleSlider(
                    title = "Internal resolution",
                    value = s.n64Resolution,
                    label = EmulatorSettings.n64ResolutionLabel(s.n64Resolution),
                    onChange = { s = s.copy(n64Resolution = it) },
                )

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Toggle("Performance overlay", "Frame rate, resolution and video backend in the corner.", s.showPerformance) {
                    s = s.copy(showPerformance = it)
                }
                Text(
                    "Changes apply the next time a game starts. European (PAL) games run at 50 fps by design.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(s) }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { s = EmulatorSettings() }) { Text("Defaults") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Label(text: String) {
    Text(text, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Choice(selected: Boolean, title: String, body: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.Top) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ScaleSlider(title: String, value: Int, label: String, onChange: (Int) -> Unit) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 1f..EmulatorSettings.MAX_RESOLUTION.toFloat(),
            steps = EmulatorSettings.MAX_RESOLUTION - 2,
        )
    }
}

@Composable
private fun Toggle(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
