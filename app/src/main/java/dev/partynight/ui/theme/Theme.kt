package dev.partynight.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.partynight.R
import dev.partynight.protocol.Platform

// Party Night's look: the four player colours are the identity (they're on every controller port,
// chat name and room code tile); app actions use a grape violet, the one hue no player has, so
// "people" and "buttons" never get mixed up. Dark mode is a deep grape night, light mode lavender paper.

/** Light, dark, or follow the phone (Library ⋮ → Appearance). */
enum class ThemeMode(val label: String) {
    SYSTEM("Match the system"),
    LIGHT("Light"),
    DARK("Dark");

    @Composable
    fun isDark(): Boolean = when (this) {
        SYSTEM -> isSystemInDarkTheme()
        LIGHT -> false
        DARK -> true
    }
}

// ------------------------------------------------------------------------------------ colours

private object Grape {
    // Dark ("late night")
    val Night = Color(0xFF170F26)
    val NightLowest = Color(0xFF110A1D)
    val NightLow = Color(0xFF1D1430)
    val NightMid = Color(0xFF241938)
    val NightHigh = Color(0xFF2D2145)
    val NightHighest = Color(0xFF372A53)
    val Haze = Color(0xFFF3EDFF)
    val HazeMuted = Color(0xFFBDB2D6)
    val VioletLight = Color(0xFFB79CFF)

    // Light ("daylight")
    val Paper = Color(0xFFF6F2FD)
    val PaperLow = Color(0xFFFBF9FF)
    val PaperMid = Color(0xFFF0EAFB)
    val PaperHigh = Color(0xFFE9E1F8)
    val PaperHighest = Color(0xFFE2D8F4)
    val Ink = Color(0xFF22163A)
    val InkMuted = Color(0xFF5B4E75)
    val Violet = Color(0xFF6A3BD6)
}

private val DarkColors = darkColorScheme(
    primary = Grape.VioletLight,
    onPrimary = Color(0xFF24124A),
    primaryContainer = Color(0xFF3F2C70),
    onPrimaryContainer = Color(0xFFE7DDFF),
    secondary = Color(0xFFD5C8F0),
    onSecondary = Color(0xFF2A1E43),
    secondaryContainer = Color(0xFF3A2D55),
    onSecondaryContainer = Color(0xFFEBE0FF),
    tertiary = Color(0xFFFFD36B),
    onTertiary = Color(0xFF3A2A00),
    background = Grape.Night,
    onBackground = Grape.Haze,
    surface = Grape.Night,
    onSurface = Grape.Haze,
    surfaceVariant = Grape.NightHigh,
    onSurfaceVariant = Grape.HazeMuted,
    surfaceDim = Grape.NightLowest,
    surfaceBright = Grape.NightHighest,
    surfaceContainerLowest = Grape.NightLowest,
    surfaceContainerLow = Grape.NightLow,
    surfaceContainer = Grape.NightMid,
    surfaceContainerHigh = Grape.NightHigh,
    surfaceContainerHighest = Grape.NightHighest,
    outline = Color(0xFF6E6189),
    outlineVariant = Color(0xFF3D3058),
    inverseSurface = Grape.Haze,
    inverseOnSurface = Grape.Ink,
    inversePrimary = Grape.Violet,
    error = Color(0xFFFF6B7D),
    onError = Color(0xFF4A0010),
    errorContainer = Color(0xFF6B1525),
    onErrorContainer = Color(0xFFFFDADC),
    scrim = Color.Black,
)

private val LightColors = lightColorScheme(
    primary = Grape.Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7DDFF),
    onPrimaryContainer = Color(0xFF270E5E),
    secondary = Color(0xFF5E5273),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6DCF7),
    onSecondaryContainer = Color(0xFF2C1F45),
    tertiary = Color(0xFF8A6200),
    onTertiary = Color.White,
    background = Grape.Paper,
    onBackground = Grape.Ink,
    surface = Grape.Paper,
    onSurface = Grape.Ink,
    surfaceVariant = Grape.PaperHigh,
    onSurfaceVariant = Grape.InkMuted,
    surfaceDim = Grape.PaperHighest,
    surfaceBright = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Grape.PaperLow,
    surfaceContainer = Grape.PaperMid,
    surfaceContainerHigh = Grape.PaperHigh,
    surfaceContainerHighest = Grape.PaperHighest,
    outline = Color(0xFF8A7DA3),
    outlineVariant = Color(0xFFD5CBE7),
    inverseSurface = Grape.NightMid,
    inverseOnSurface = Grape.Haze,
    inversePrimary = Grape.VioletLight,
    error = Color(0xFFC21F3C),
    onError = Color.White,
    errorContainer = Color(0xFFFFDADC),
    onErrorContainer = Color(0xFF40000D),
    scrim = Color.Black,
)

/** Colours that aren't part of Material's scheme: players, connection quality, covers. */
class PartyPalette(val isDark: Boolean) {
    /** Fills for player 1..4 (seat tokens, room code tiles, the four-colour band). Same in both modes. */
    val playerFills = listOf(Color(0xFFF0435A), Color(0xFF3D8BFF), Color(0xFF21BF73), Color(0xFFFFC531))

    /** Text/icons on a player fill: white on red, blue and green; dark ink on yellow. */
    fun onPlayer(slot: Int): Color = if (slot == 4) Color(0xFF2A1C00) else Color.White
    fun player(slot: Int): Color = playerFills.getOrElse(slot - 1) { Color.Gray }

    /** Player colour for text on the background (darker in light mode so yellow stays readable). */
    fun playerText(slot: Int): Color =
        if (isDark) player(slot)
        else listOf(Color(0xFFC21F3C), Color(0xFF1F5FD0), Color(0xFF0F8048), Color(0xFF8A6200)).getOrElse(slot - 1) { Color.Gray }

    val good = if (isDark) Color(0xFF4ADE8F) else Color(0xFF13834B)
    val ok = if (isDark) Color(0xFFFFB547) else Color(0xFFA35F00)
    val bad = if (isDark) Color(0xFFFF6B7D) else Color(0xFFC21F3C)
    fun ping(ms: Int?): Color = when {
        ms == null -> if (isDark) Color(0xFF8B80A3) else Color(0xFF8A7DA3)
        ms < 60 -> good
        ms < 120 -> ok
        else -> bad
    }

    /** Background for generated covers (games without box art). */
    fun cover(p: Platform): Color = when (p) {
        Platform.N64 -> Color(0xFF4B32A8)
        Platform.GAMECUBE -> Color(0xFF2E3A9E)
    }
}

private val LocalPartyPalette = staticCompositionLocalOf { PartyPalette(isDark = true) }

/** Party Night's extra colours: `PartyTheme.colors.player(2)`. */
object PartyTheme {
    val colors: PartyPalette
        @Composable @ReadOnlyComposable get() = LocalPartyPalette.current
}

/**
 * Fixed colours for things drawn over the running game, which look the same in either mode
 * (the game picture is what's behind them, not the app background).
 */
object PartyColors {
    val Hud = Color(0xE0170F26)
    val HudStrong = Color(0xF0170F26)
    val HudText = Color(0xFFF3EDFF)
    private val dark = PartyPalette(isDark = true)
    fun player(slot: Int): Color = dark.player(slot)
    fun ping(ms: Int?): Color = dark.ping(ms)
}

// --------------------------------------------------------------------------------------- type

/** Chunky, game-show display face: wordmark, screen titles, room codes. One weight only. */
val Lilita = FontFamily(Font(R.font.lilita_one, FontWeight.Normal))

/** Rounded sans for everything else (variable font: one file, every weight). */
val Nunito = FontFamily(
    listOf(400, 500, 600, 700, 800, 900).map { w ->
        Font(
            R.font.nunito,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w)),
        )
    },
)

private fun display(size: Int, line: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = Lilita,
    fontWeight = FontWeight.Normal,
    fontSynthesis = FontSynthesis.None, // never fake-bold the single weight
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

private fun text(size: Double, line: Int, weight: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = Nunito,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.sp,
)

// Scale ~1.25 (12, 14, 16, 20, 25, 32, 40).
private val PartyTypography = Typography(
    displayLarge = display(56, 60),
    displayMedium = display(48, 52),
    displaySmall = display(40, 44),
    headlineLarge = display(32, 38),
    headlineMedium = display(28, 34, 0.2),
    headlineSmall = display(25, 30),
    titleLarge = display(22, 28),
    titleMedium = text(16.0, 22, 800),
    titleSmall = text(14.0, 19, 800),
    bodyLarge = text(16.0, 24, 500),
    bodyMedium = text(14.0, 20, 500),
    bodySmall = text(12.5, 17, 500),
    labelLarge = text(14.5, 20, 800, 0.1),
    labelMedium = text(12.5, 16, 700, 0.2),
    labelSmall = text(11.0, 14, 700, 0.3),
)

private val PartyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

@Composable
fun PartyNightTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors: ColorScheme = if (darkTheme) DarkColors else LightColors
    CompositionLocalProvider(LocalPartyPalette provides PartyPalette(darkTheme)) {
        MaterialTheme(colorScheme = colors, typography = PartyTypography, shapes = PartyShapes, content = content)
    }
}

/**
 * The four-colour band: one segment per player, like the edge of a game board. Party Night's
 * signature; used once per screen at most.
 */
@Composable
fun PartyStripe(modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val palette = PartyTheme.colors
    Row(modifier.height(height)) {
        palette.playerFills.forEach { color ->
            Box(Modifier.weight(1f).fillMaxHeight().background(color))
        }
    }
}
