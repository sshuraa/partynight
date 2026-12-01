package dev.partynight.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.partynight.protocol.Platform

object PartyColors {
    val Night = Color(0xFF0E1020)
    val Surface = Color(0xFF181B33)
    val SurfaceHigh = Color(0xFF232747)
    val Accent = Color(0xFFFFC83D)     // warm "party" yellow
    val AccentAlt = Color(0xFF4FD1FF)

    /** Classic 4-player colors: P1 red, P2 blue, P3 green, P4 yellow. */
    val players = listOf(Color(0xFFFF5A5F), Color(0xFF3D8BFF), Color(0xFF3DDC84), Color(0xFFFFD23F))
    fun player(slot: Int): Color = players.getOrElse(slot - 1) { Color.Gray }

    fun platform(p: Platform): Color = when (p) {
        Platform.N64 -> Color(0xFF6C5CE7)
        Platform.GAMECUBE -> Color(0xFF8E44AD)
    }

    val PingGood = Color(0xFF3DDC84)
    val PingOk = Color(0xFFFFB020)
    val PingBad = Color(0xFFFF5A5F)
    fun ping(ms: Int?): Color = when {
        ms == null -> Color.Gray
        ms < 60 -> PingGood
        ms < 120 -> PingOk
        else -> PingBad
    }
}

private val scheme = darkColorScheme(
    primary = PartyColors.Accent,
    onPrimary = Color(0xFF1A1300),
    secondary = PartyColors.AccentAlt,
    onSecondary = Color(0xFF00222E),
    background = PartyColors.Night,
    onBackground = Color(0xFFE9EAF5),
    surface = PartyColors.Surface,
    onSurface = Color(0xFFE9EAF5),
    surfaceVariant = PartyColors.SurfaceHigh,
    onSurfaceVariant = Color(0xFFB5B8D6),
    surfaceContainer = PartyColors.Surface,
    surfaceContainerHigh = PartyColors.SurfaceHigh,
    error = Color(0xFFFF6B6B),
)

private val typography = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.Black, letterSpacing = 0.5.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Bold),
        displaySmall = TextStyle(fontWeight = FontWeight.Black, fontSize = 44.sp, letterSpacing = 6.sp),
    )
}

@Composable
fun PartyNightTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
