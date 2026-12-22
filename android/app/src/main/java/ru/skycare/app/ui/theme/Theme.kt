package ru.skycare.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Ocean = Color(0xFF125ACB)
private val Ink = Color(0xFF102549)
private val Paper = Color(0xFFF3F7FC)
private val Line = Color(0xFFE0E8F4)

private val Sky = Color(0xFF98CDFF)
private val SkyInk = Color(0xFF062C59)

val Ok = Color(0xFF11684A)
val OkContainer = Color(0xFFE1F1EA)
val Warn = Color(0xFF8E5400)
val WarnContainer = Color(0xFFFAEFDB)
val Crit = Color(0xFFA32316)
val CritContainer = Color(0xFFFAE6E3)

val OkDark = Color(0xFF69D6A7)
val OkContainerDark = Color(0xFF123526)
val WarnDark = Color(0xFFE9B457)
val WarnContainerDark = Color(0xFF3A2A0E)
val CritDark = Color(0xFFF0897B)
val CritContainerDark = Color(0xFF3A1511)

private val LightColors = lightColorScheme(
    primary = Ocean,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDEBFF),
    onPrimaryContainer = Color(0xFF103B85),
    secondary = Color(0xFF143771),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDEBFF),
    onSecondaryContainer = Color(0xFF103B85),
    background = Paper,
    onBackground = Ink,
    surface = Color.White,
    onSurface = Ink,
    surfaceVariant = Color(0xFFF5F7FB),
    onSurfaceVariant = Color(0xFF5B6676),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F9FC),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF5F7FB),
    surfaceContainerHighest = Color(0xFFF3F7FC),
    outline = Line,
    outlineVariant = Line,
    error = Crit,
    onError = Color.White,
    errorContainer = CritContainer,
    onErrorContainer = Color(0xFF5E1009),
)

private val DarkColors = darkColorScheme(
    primary = Sky,
    onPrimary = SkyInk,
    primaryContainer = Color(0xFF173E71),
    onPrimaryContainer = Color(0xFFDBECFF),
    secondary = Color(0xFFC4DCFF),
    onSecondary = Color(0xFF102C54),
    secondaryContainer = Color(0xFF214776),
    onSecondaryContainer = Color(0xFFDBECFF),
    background = Color(0xFF091426),
    onBackground = Color(0xFFE6F0FF),
    surface = Color(0xFF102139),
    onSurface = Color(0xFFE6F0FF),
    surfaceVariant = Color(0xFF192D49),
    onSurfaceVariant = Color(0xFFB1C6DE),
    surfaceContainerLowest = Color(0xFF071020),
    surfaceContainerLow = Color(0xFF0C1B30),
    surfaceContainer = Color(0xFF102139),
    surfaceContainerHigh = Color(0xFF192E49),
    surfaceContainerHighest = Color(0xFF223956),
    outline = Color(0xFF263E5F),
    outlineVariant = Color(0xFF263E5F),
    error = CritDark,
    onError = Color(0xFF3A1511),
    errorContainer = CritContainerDark,
    onErrorContainer = Color(0xFFFFDAD4),
)

/** Цвета состояний, зависящие от темы: в Material-схему они не укладываются. */
data class StatusColors(
    val ok: Color,
    val okContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val crit: Color,
    val critContainer: Color,
)

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(Ok, OkContainer, Warn, WarnContainer, Crit, CritContainer)
}

private val SkyCareTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    headlineSmall = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.8.sp),
)

@Composable
fun SkyCareTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val status = if (darkTheme) {
        StatusColors(OkDark, OkContainerDark, WarnDark, WarnContainerDark, CritDark, CritContainerDark)
    } else {
        StatusColors(Ok, OkContainer, Warn, WarnContainer, Crit, CritContainer)
    }

    CompositionLocalProvider(LocalStatusColors provides status) {
        MaterialTheme(
            colorScheme = colors,
            typography = SkyCareTypography,
            content = content,
        )
    }
}
