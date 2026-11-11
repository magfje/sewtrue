package app.truesize.ui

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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Brand palette: warm cream paper, terracotta thread, soft teal. */
object Brand {
    val Cream = Color(0xFFFBF6EE)
    val Paper = Color(0xFFFFFDF8)
    val Terracotta = Color(0xFFB8573A)
    val TerracottaLight = Color(0xFFF6DACD)
    val Teal = Color(0xFF2F7D78)
    val TealLight = Color(0xFFCDE8E4)
    val Mustard = Color(0xFFC9962E)
    val Ink = Color(0xFF2B2420)
    val Outline = Color(0xFFD9CBB8)
    val Success = Color(0xFF2E7D4F)
}

private val LightColors = lightColorScheme(
    primary = Brand.Terracotta,
    onPrimary = Color.White,
    primaryContainer = Brand.TerracottaLight,
    onPrimaryContainer = Color(0xFF4A1F10),
    secondary = Brand.Teal,
    onSecondary = Color.White,
    secondaryContainer = Brand.TealLight,
    onSecondaryContainer = Color(0xFF0E3633),
    tertiary = Brand.Mustard,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF5E3B8),
    onTertiaryContainer = Color(0xFF3F2D00),
    background = Brand.Cream,
    onBackground = Brand.Ink,
    surface = Brand.Paper,
    onSurface = Brand.Ink,
    surfaceVariant = Color(0xFFF2E9DC),
    onSurfaceVariant = Color(0xFF5C5048),
    surfaceContainer = Color(0xFFF7F0E5),
    surfaceContainerHigh = Color(0xFFF2E9DC),
    surfaceContainerLow = Color(0xFFFFFAF2),
    outline = Color(0xFFA89887),
    outlineVariant = Brand.Outline,
    error = Color(0xFFB3261E),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF0A585),
    onPrimary = Color(0xFF4A1F10),
    primaryContainer = Color(0xFF7A3A24),
    onPrimaryContainer = Color(0xFFFFDBCE),
    secondary = Color(0xFF8FD0C9),
    onSecondary = Color(0xFF003733),
    secondaryContainer = Color(0xFF1F4F4B),
    onSecondaryContainer = Color(0xFFCDE8E4),
    tertiary = Color(0xFFE8C26A),
    onTertiary = Color(0xFF3F2D00),
    tertiaryContainer = Color(0xFF5B4300),
    onTertiaryContainer = Color(0xFFF5E3B8),
    background = Color(0xFF1C1815),
    onBackground = Color(0xFFEDE0D4),
    surface = Color(0xFF231E1A),
    onSurface = Color(0xFFEDE0D4),
    surfaceVariant = Color(0xFF3A322C),
    onSurfaceVariant = Color(0xFFD7C3B5),
    surfaceContainer = Color(0xFF2A2420),
    surfaceContainerHigh = Color(0xFF332C27),
    surfaceContainerLow = Color(0xFF211C19),
    outline = Color(0xFF9F8D80),
    outlineVariant = Color(0xFF52443B),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.SemiBold),
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 40.sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 26.sp),
        bodyLarge = t.bodyLarge.copy(fontSize = 18.sp, lineHeight = 27.sp),
        bodyMedium = t.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
        labelLarge = t.labelLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

/** Material You colours from the wallpaper, if the platform has them (Android 12+). */
@Composable
expect fun platformDynamicColors(dark: Boolean): ColorScheme?

/** Converts ARGB pixels into an image for previews. */
expect fun pixelsToImageBitmap(pixels: IntArray, width: Int, height: Int): ImageBitmap

@Composable
fun TrueSizeTheme(useMaterialYou: Boolean = false, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = (if (useMaterialYou) platformDynamicColors(dark) else null) ?: if (dark) DarkColors else LightColors
    MaterialTheme(colorScheme = colors, typography = AppTypography, shapes = AppShapes, content = content)
}

val CaptionStyle: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
