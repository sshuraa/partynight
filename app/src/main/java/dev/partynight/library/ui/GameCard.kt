package dev.partynight.library.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import dev.partynight.library.cover.CoverArt
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform
import dev.partynight.ui.theme.PartyTheme

private val CoverShape = RoundedCornerShape(16.dp)

/**
 * A game on the shelf: box art, then the title and a quiet platform/region line. No card plate;
 * pressing or D-pad focus rings the cover and lifts it a little, so gamepad navigation is visible.
 */
@Composable
fun GameCard(rom: RomEntry, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val highlight = focused || pressed
    val scale by animateFloatAsState(if (highlight) 1.04f else 1f, label = "cover-scale")
    val ring = if (highlight) MaterialTheme.colorScheme.primary else Color.Transparent

    Column(
        modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .border(3.dp, ring, CoverShape)
                .padding(if (highlight) 3.dp else 0.dp)
                .clip(CoverShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            SubcomposeAsyncImage(
                model = CoverArt.candidateUrl(rom),
                contentDescription = rom.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { CoverPlaceholder(rom) },
                error = { CoverPlaceholder(rom) },
            )
            if (rom.knownGame?.supportsRollback == true) {
                Tag("Rollback", Modifier.align(Alignment.TopEnd).padding(8.dp))
            }
        }
        Text(
            rom.title,
            style = MaterialTheme.typography.titleSmall,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 3.dp, start = 2.dp),
        ) {
            Text(platformLabel(rom.platform), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                rom.region.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/**
 * Generated cover for games without art: a flat platform-coloured panel, the console name at the
 * top like a case spine label, and the title set large at the bottom.
 */
@Composable
fun CoverPlaceholder(rom: RomEntry) {
    val color = PartyTheme.colors.cover(rom.platform)
    Column(Modifier.fillMaxSize().background(color).padding(14.dp)) {
        Text(platformLabel(rom.platform), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
        Box(Modifier.weight(1f))
        Text(rom.title, color = Color.White, style = MaterialTheme.typography.titleLarge)
    }
}

/** Small yellow tag on a cover (e.g. "Rollback"): player 4's colour, which reads on any art. */
@Composable
private fun Tag(text: String, modifier: Modifier = Modifier) {
    val palette = PartyTheme.colors
    Text(
        text,
        color = palette.onPlayer(4),
        style = MaterialTheme.typography.labelSmall,
        modifier = modifier.clip(RoundedCornerShape(50)).background(palette.player(4)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

fun platformLabel(p: Platform) = when (p) {
    Platform.N64 -> "N64"
    Platform.GAMECUBE -> "GameCube"
}
