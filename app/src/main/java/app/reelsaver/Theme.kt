package app.reelsaver

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// Cool paper and ink, so saved thumbnails bring the colour; vermilion marks what you can act on.
private val Light = lightColorScheme(
    primary = Color(0xFFD93A12), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE4DB), onPrimaryContainer = Color(0xFF5C1503),
    secondary = Color(0xFF3D4650), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E9ED), onSecondaryContainer = Color(0xFF14181D),
    tertiary = Color(0xFF1B7F5C), onTertiary = Color.White,
    background = Color(0xFFF4F5F7), onBackground = Color(0xFF14181D),
    surface = Color(0xFFF4F5F7), onSurface = Color(0xFF14181D),
    surfaceVariant = Color(0xFFE6E9ED), onSurfaceVariant = Color(0xFF59636D),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEDEFF2), surfaceContainerHighest = Color(0xFFE6E9ED),
    outline = Color(0xFFA9B2BB), outlineVariant = Color(0xFFDDE1E6),
    error = Color(0xFFB3261E), onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF7A54), onPrimary = Color(0xFF3B0D00),
    primaryContainer = Color(0xFF57200F), onPrimaryContainer = Color(0xFFFFDBD0),
    secondary = Color(0xFFC3CBD4), onSecondary = Color(0xFF1A1F25),
    secondaryContainer = Color(0xFF2B323A), onSecondaryContainer = Color(0xFFEEF1F4),
    tertiary = Color(0xFF6CCFA8), onTertiary = Color(0xFF00382A),
    background = Color(0xFF101317), onBackground = Color(0xFFEEF1F4),
    surface = Color(0xFF101317), onSurface = Color(0xFFEEF1F4),
    surfaceVariant = Color(0xFF2B323A), onSurfaceVariant = Color(0xFFA3ADB8),
    surfaceContainerLowest = Color(0xFF0B0E11), surfaceContainerLow = Color(0xFF1A1F25), surfaceContainer = Color(0xFF1A1F25),
    surfaceContainerHigh = Color(0xFF242A32), surfaceContainerHighest = Color(0xFF2B323A),
    outline = Color(0xFF5B6570), outlineVariant = Color(0xFF2B323A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)

private val StowType = Typography().run {
    copy(
        displaySmall = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
        headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

private val StowShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val prefs by Settings.prefs.collectAsState()
    val dark = when (prefs.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colors = when {
        prefs.phoneColors && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    val view = LocalView.current
    val window = (context as? Activity)?.window
    if (window != null) {
        SideEffect {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(colorScheme = colors, typography = StowType, shapes = StowShapes, content = content)
}

/** One hand-drawn set: 24×24, round 1.8 strokes. */
object StowIcons {
    private fun icon(name: String, vararg strokes: String, width: Float = 1.8f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            strokes.forEach {
                addPath(
                    addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val Save = icon("Save", "M4 13.5V17a3 3 0 0 0 3 3h10a3 3 0 0 0 3-3v-3.5", "M12 4v10.5", "M7.8 10.5L12 14.7l4.2-4.2")
    val Grid = icon(
        "Grid", "M5.5 4.5h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z",
        "M14.5 4.5h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z",
        "M5.5 13.5h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z",
        "M14.5 13.5h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z",
    )
    val Tune = icon("Tune", "M4 7.5h9", "M18.5 7.5H20", "M15.7 5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5z", "M4 16.5h1.5", "M11 16.5h9", "M8.3 14a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5z")
    val Paste = icon("Paste", "M9.5 3.8h5a.7.7 0 0 1 .7.7v2a.7.7 0 0 1-.7.7h-5a.7.7 0 0 1-.7-.7v-2a.7.7 0 0 1 .7-.7z", "M8.8 5.5H7A1.8 1.8 0 0 0 5.2 7.300v11A1.8 1.8 0 0 0 7 20.100h10a1.800 1.800 0 0 0 1.800-1.800v-11A1.800 1.800 0 0 0 17 5.500h-1.800")
    val Close = icon("Close", "M6.5 6.5l11 11", "M17.5 6.5l-11 11")
    val Check = icon("Check", "M5 12.5l4.500 4.500L19 7.500", width = 2.2f)
    val Retry = icon("Retry", "M19.500 12a7.500 7.500 0 1 1-2.300-5.400", "M19.500 4v4.200h-4.200")
    val Share = icon("Share", "M12 15V4", "M8 7.700l4-4 4 4", "M5 12.500V18a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5.500")
    val Delete = icon("Delete", "M4.500 7h15", "M9.500 7V4.500h5V7", "M6.500 7l.8 11.600A1.500 1.500 0 0 0 8.800 20h6.400a1.500 1.500 0 0 0 1.500-1.400L17.500 7", "M10.300 11v5", "M13.700 11v5")
    val Link = icon("Link", "M10 14a4 4 0 0 0 5.700 0l3-3A4 4 0 0 0 13 5.300l-1 1", "M14 10a4 4 0 0 0-5.700 0l-3 3A4 4 0 0 0 11 18.700l1-1")
    val Search = icon("Search", "M11 4.500a6.500 6.500 0 1 0 0 13 6.500 6.500 0 0 0 0-13z", "M16 16l4 4")
    val More = icon("More", "M5.500 12h.01", "M12 12h.01", "M18.500 12h.01", width = 2.8f)
    val Video = icon("Video", "M8 5.500v13l10.500-6.500z")
    val Photo = icon("Photo", "M6 4.500h12A1.500 1.500 0 0 1 19.500 6v12a1.500 1.500 0 0 1-1.500 1.500H6A1.500 1.500 0 0 1 4.500 18V6A1.500 1.500 0 0 1 6 4.500z", "M5 16.500l4.500-4.500 4 4 2-2 4 4", "M15.300 8.800h.01")
    val Sound = icon("Sound", "M9 17.500V6.300L19 4.500v11", "M9 17.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0z", "M19 15.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0z")
    val Open = icon("Open", "M14 4.500h5.500V10", "M19.500 4.500L11 13", "M18 14v4a1.500 1.500 0 0 1-1.500 1.500H6A1.500 1.500 0 0 1 4.500 18V7.500A1.500 1.500 0 0 1 6 6h4")
    val Warning = icon("Warning", "M12 4.500L3.500 19h17z", "M12 10v4", "M12 16.500h.01")
    val Chevron = icon("Chevron", "M9.500 6l6 6-6 6")
}
