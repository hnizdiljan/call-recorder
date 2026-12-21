package cz.hnizdil.callrecorder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Barvy podle schváleného návrhu: čistý podklad, šedé karty a dvě barvy hlasů – modrá je uživatel
 * (a zároveň všechno, na co se dá klepnout), zelená druhá strana.
 */
private val Light = lightColorScheme(
    // Čitelná i jako text na šedé kartě: 4,7 : 1.
    primary = Color(0xFF2968CE), onPrimary = Color.White,
    primaryContainer = Color(0xFFE4EEFC), onPrimaryContainer = Color(0xFF1F5FC4),
    secondary = Color(0xFF2968CE), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4EEFC), onSecondaryContainer = Color(0xFF1B1B1A),
    tertiary = Color(0xFF2C7A45), onTertiary = Color.White,
    background = Color.White, onBackground = Color(0xFF1B1B1A),
    surface = Color.White, onSurface = Color(0xFF1B1B1A), onSurfaceVariant = Color(0xFF656561),
    surfaceVariant = Color(0xFFF1F1EF), surfaceTint = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F7F5), surfaceContainer = Color(0xFFF2F2F0),
    surfaceContainerHigh = Color(0xFFFAFAF9), surfaceContainerHighest = Color(0xFFE7E7E4),
    outline = Color(0xFF8B8B86), outlineVariant = Color(0xFFE2E2DE),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBEAE8), onErrorContainer = Color(0xFF7D1D17),
    inverseSurface = Color(0xFF2B2C2C), inverseOnSurface = Color(0xFFF2F2F0), inversePrimary = Color(0xFFA9C8FB),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7FADF8), onPrimary = Color(0xFF0B2247),
    primaryContainer = Color(0xFF20355A), onPrimaryContainer = Color(0xFFA9C8FB),
    secondary = Color(0xFF7FADF8), onSecondary = Color(0xFF0B2247),
    secondaryContainer = Color(0xFF20355A), onSecondaryContainer = Color(0xFFECECEA),
    tertiary = Color(0xFF82CC9A), onTertiary = Color(0xFF0D2E19),
    background = Color(0xFF171818), onBackground = Color(0xFFECECEA),
    surface = Color(0xFF171818), onSurface = Color(0xFFECECEA), onSurfaceVariant = Color(0xFFABABA7),
    surfaceVariant = Color(0xFF262727), surfaceTint = Color(0xFF171818),
    surfaceContainerLowest = Color(0xFF121313), surfaceContainerLow = Color(0xFF1E1F1F), surfaceContainer = Color(0xFF252626),
    surfaceContainerHigh = Color(0xFF2A2B2B), surfaceContainerHighest = Color(0xFF363737),
    outline = Color(0xFF858581), outlineVariant = Color(0xFF353636),
    error = Color(0xFFF2A39C), onError = Color(0xFF4A0F0B), errorContainer = Color(0xFF3D2422), onErrorContainer = Color(0xFFF6CFCB),
    inverseSurface = Color(0xFFECECEA), inverseOnSurface = Color(0xFF1B1B1A), inversePrimary = Color(0xFF1F5FC4),
)

/** Barva proužku druhé strany; text jejího jména je tmavší ([ColorScheme.tertiary]), aby se dobře četl. */
val ColorScheme.otherVoice: Color get() = if (surface.luminance() > 0.5f) Color(0xFF4A9E66) else Color(0xFF63B982)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)

private val Type = Typography(
    headlineSmall = style(20, 27, FontWeight.Medium),
    titleLarge = style(24, 30, FontWeight.Medium),
    titleMedium = style(17, 23, FontWeight.Medium),
    titleSmall = style(14, 20),
    bodyLarge = style(16, 23),
    bodyMedium = style(14, 20),
    bodySmall = style(13, 18),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(14, 20),
    labelSmall = style(12, 16),
)

private val Rounding = Shapes(
    small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(24.dp),
)

/** Světlé nebo tmavé barvy podle systému. */
@Composable
fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light, Rounding, Type, content)
