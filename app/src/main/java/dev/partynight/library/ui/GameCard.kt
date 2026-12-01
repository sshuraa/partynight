package dev.partynight.library.ui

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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import dev.partynight.library.cover.CoverArt
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform
import dev.partynight.ui.theme.PartyColors

private val CardShape = RoundedCornerShape(14.dp)

/**
 * Console-style tile: box art on top, title + platform/region chips below.
 * Grows slightly when pressed or focused (so it also feels right when driven by a gamepad D-pad).
 */
@Composable
fun GameCard(rom: RomEntry, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val highlight = focused || pressed

    Column(
        modifier
            .scale(if (highlight) 1.04f else 1f)
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surface)
            .border(2.dp, if (highlight) MaterialTheme.colorScheme.primary else Color.Transparent, CardShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.72f)) {
            SubcomposeAsyncImage(
                model = CoverArt.candidateUrl(rom),
                contentDescription = rom.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { CoverPlaceholder(rom) },
                error = { CoverPlaceholder(rom) },
            )
            if (rom.knownGame?.supportsRollback == true) {
                Badge("ROLLBACK", PartyColors.AccentAlt, Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                rom.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                Badge(platformLabel(rom.platform), PartyColors.platform(rom.platform))
                Badge(rom.region.label, MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }
}

/** Generated cover for ROMs without art: platform-colored gradient plus the title. */
@Composable
fun CoverPlaceholder(rom: RomEntry) {
    val base = PartyColors.platform(rom.platform)
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(base, base.copy(alpha = 0.35f), PartyColors.Night))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            rom.title,
            color = Color.White,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Black,
            fontSize = 18.sp,
            lineHeight = 22.sp,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Color.White,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(color).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

fun platformLabel(p: Platform) = when (p) {
    Platform.N64 -> "N64"
    Platform.GAMECUBE -> "GameCube"
}
