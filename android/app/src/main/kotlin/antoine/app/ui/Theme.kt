package antoine.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// The desktop's colours (desktop/src/renderer/style.css). In these roles:
//   surface = the window, surfaceContainer* = cards, secondaryContainer = quiet buttons,
//   primaryContainer = the accent as a fill, primary = the accent as text (readable on every surface)
private val Light = lightColorScheme(
    primary = Color(0xFF195BC1), onPrimary = Color.White,
    primaryContainer = Color(0xFF1F6FEB), onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFFE0E3E8), onSecondaryContainer = Color(0xFF1D1D1F),
    background = Color(0xFFEEF0F3), onBackground = Color(0xFF1D1D1F),
    surface = Color(0xFFEEF0F3), onSurface = Color(0xFF1D1D1F), onSurfaceVariant = Color(0xFF5C5D65),
    surfaceContainerLow = Color.White, surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    outline = Color(0xFF7C7D85), outlineVariant = Color(0x1A000000),
    error = Color(0xFFC42B45), errorContainer = Color(0xFFFBE4E8),
    tertiary = Color(0xFF1E8A3A), tertiaryContainer = Color(0xFFDDF3E2),
)

// black, not the desktop's grey: on a phone's screen the cards then float on nothing
private val Dark = darkColorScheme(
    primary = Color(0xFF86B2F5), onPrimary = Color.Black,
    primaryContainer = Color(0xFF1F6FEB), onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFF2C2C2E), onSecondaryContainer = Color(0xFFF5F5F7),
    background = Color.Black, onBackground = Color(0xFFF5F5F7),
    surface = Color.Black, onSurface = Color(0xFFF5F5F7), onSurfaceVariant = Color(0xFFA3A3AB),
    surfaceContainerLow = Color(0xFF1C1C1E), surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF2C2C2E),
    outline = Color(0xFF85868E), outlineVariant = Color(0x24FFFFFF),
    error = Color(0xFFFF7085), errorContainer = Color(0xFF3D171E),
    tertiary = Color(0xFF3FB950), tertiaryContainer = Color(0xFF14331B),
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.em)

// Apple's text steps in the phone's own font, so every script and the user's font choice keep working
private val Type = Typography(
    displaySmall = type(56, 60, FontWeight.Bold, -0.035).copy(fontFeatureSettings = "tnum"),
    headlineMedium = type(34, 40, FontWeight.Bold, -0.025),
    headlineSmall = type(22, 28, FontWeight.SemiBold, -0.015),
    titleLarge = type(22, 28, FontWeight.Bold, -0.015),
    titleMedium = type(17, 22, FontWeight.SemiBold, -0.01),
    titleSmall = type(13, 18, FontWeight.SemiBold),
    bodyLarge = type(17, 24, tracking = -0.01),
    bodyMedium = type(15, 21),
    bodySmall = type(13, 18),
    labelLarge = type(17, 22, FontWeight.SemiBold, -0.01),
    labelMedium = type(13, 18, FontWeight.SemiBold),
)

/** The desktop's look on a phone, light or dark as the system is. */
@Composable
fun AntoineTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Type, content = content)
