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
 * Studio: neutrální podklad a jediná výrazná barva. Oranžové je všechno, na co se dá klepnout, a hlas druhého
 * člověka; uživatel sám je neutrální.
 */
private val Light = lightColorScheme(
    // Čitelná i jako text na šedé kartě (5,2 : 1) a na podbarvené větě (4,9 : 1).
    primary = Color(0xFFB0400F), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE6DA), onPrimaryContainer = Color(0xFF8A3006),
    secondary = Color(0xFFB0400F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE6DA), onSecondaryContainer = Color(0xFF1B1B1A),
    tertiary = Color(0xFF8A3006), onTertiary = Color.White,
    background = Color.White, onBackground = Color(0xFF1B1B1A),
    surface = Color.White, onSurface = Color(0xFF1B1B1A), onSurfaceVariant = Color(0xFF5F5F5B),
    surfaceVariant = Color(0xFFF1F1EF), surfaceTint = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F7F5), surfaceContainer = Color(0xFFF2F2F0),
    surfaceContainerHigh = Color(0xFFF0F0EE), surfaceContainerHighest = Color(0xFFE7E7E4),
    outline = Color(0xFF8B8B86), outlineVariant = Color(0xFFE2E2DE),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFBEAE8), onErrorContainer = Color(0xFF7D1D17),
    inverseSurface = Color(0xFF2B2C2C), inverseOnSurface = Color(0xFFF2F2F0), inversePrimary = Color(0xFFFFAF8A),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF8051), onPrimary = Color(0xFF241207),
    primaryContainer = Color(0xFF4B2B20), onPrimaryContainer = Color(0xFFFFAF8A),
    secondary = Color(0xFFFF8051), onSecondary = Color(0xFF241207),
    secondaryContainer = Color(0xFF4B2B20), onSecondaryContainer = Color(0xFFFAF9F7),
    tertiary = Color(0xFFFFAF8A), onTertiary = Color(0xFF241207),
    background = Color(0xFF141416), onBackground = Color(0xFFFAF9F7),
    surface = Color(0xFF141416), onSurface = Color(0xFFFAF9F7), onSurfaceVariant = Color(0xFFA9A9B2),
    surfaceVariant = Color(0xFF262629), surfaceTint = Color(0xFF141416),
    surfaceContainerLowest = Color(0xFF121313), surfaceContainerLow = Color(0xFF1E1E21), surfaceContainer = Color(0xFF242427),
    surfaceContainerHigh = Color(0xFF28282C), surfaceContainerHighest = Color(0xFF303035),
    outline = Color(0xFF858581), outlineVariant = Color(0xFF2E2E33),
    error = Color(0xFFF2A39C), onError = Color(0xFF4A0F0B), errorContainer = Color(0xFF3D2422), onErrorContainer = Color(0xFFF6CFCB),
    inverseSurface = Color(0xFFFAF9F7), inverseOnSurface = Color(0xFF1B1B1A), inversePrimary = Color(0xFFA43910),
)

private val ColorScheme.isLight get() = surface.luminance() > 0.5f

/** Barvy hlasů v proužcích a grafech, stejné jako v přepisu. */
val ColorScheme.myVoice: Color get() = onSurfaceVariant
val ColorScheme.otherVoice: Color get() = primary

/** Sloupce hlasitosti, které se ještě nepřehrály. */
val ColorScheme.quietBars: Color get() = if (isLight) Color(0xFF82828A) else Color(0xFF777783)

/** Karta s úkoly a rozsvícený roh přehrávače. */
val ColorScheme.warmCard: Color get() = if (isLight) Color(0xFFFFF3EC) else Color(0xFF2C2421)
val ColorScheme.warmEdge: Color get() = if (isLight) Color(0xFFFFE1D1) else Color(0xFF422920)

/** O čem hovor byl: tišší než jméno, čitelnější než popisky. */
val ColorScheme.softText: Color get() = if (isLight) Color(0xFF3D3D3B) else Color(0xFFD0CFD5)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)

private val Type = Typography(
    headlineLarge = style(38, 46, FontWeight.Bold).copy(letterSpacing = (-1.6).sp),
    headlineMedium = style(28, 32, FontWeight.Bold).copy(letterSpacing = (-1).sp),
    headlineSmall = style(20, 27, FontWeight.Medium),
    titleLarge = style(24, 30, FontWeight.Medium),
    titleMedium = style(17, 22, FontWeight.SemiBold),
    titleSmall = style(14, 20, FontWeight.SemiBold),
    bodyLarge = style(15, 22),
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
