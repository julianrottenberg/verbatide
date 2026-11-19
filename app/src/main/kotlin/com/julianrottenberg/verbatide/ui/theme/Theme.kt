package com.julianrottenberg.verbatide.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Verbatide's palette. The name joins "verbatim" and "tide": speech flowing
 * into text. The brand is a deep sea-green (Tide) on cool neutrals; red
 * (Signal) is reserved for "recording" and destructive actions and is never
 * decorative.
 *
 * Dynamic (wallpaper) color is deliberately off: the recording red and the
 * status colors must mean the same thing on every phone.
 *
 * Contrast (WCAG): every on-* pair below is >= 4.5:1; primary on background
 * is >= 4.5:1 in both themes so tinted text links stay readable. In the light
 * theme the background is a tinted grey and panels are white, so grouped
 * settings read as cards without needing borders or shadows.
 */
object Palette {
    val Ink = Color(0xFF1B2430)
    val Tide = Color(0xFF1F6F64)
    val TideDark = Color(0xFF114B43)
    val TideLight = Color(0xFF86D5C5)
    val Foam = Color(0xFFD5EDE6)
    val Shoal = Color(0xFFEDF1F0)
    val Signal = Color(0xFFC4362C)
    val SignalLight = Color(0xFFFF8A80)
    val Deep = Color(0xFF0D181C)
    val Sand = Color(0xFF8A5A00)
    val SandLight = Color(0xFFF2C063)
}

internal val LightColors =
    lightColorScheme(
        primary = Palette.Tide,
        onPrimary = Color.White,
        primaryContainer = Palette.Foam,
        onPrimaryContainer = Color(0xFF07332C),
        inversePrimary = Palette.TideLight,
        secondary = Color(0xFF46605B),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFDDE7E4),
        onSecondaryContainer = Color(0xFF1A2E2A),
        tertiary = Palette.Sand,
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFFE0B0),
        onTertiaryContainer = Color(0xFF2C1A00),
        error = Color(0xFFB3261E),
        onError = Color.White,
        errorContainer = Color(0xFFF9DEDC),
        onErrorContainer = Color(0xFF410E0B),
        background = Palette.Shoal,
        onBackground = Palette.Ink,
        surface = Palette.Shoal,
        onSurface = Palette.Ink,
        surfaceVariant = Color(0xFFDDE3E2),
        onSurfaceVariant = Color(0xFF46505A),
        surfaceTint = Palette.Tide,
        inverseSurface = Color(0xFF2B3238),
        inverseOnSurface = Color(0xFFEEF1F1),
        outline = Color(0xFF707A82),
        outlineVariant = Color(0xFFC6CDD0),
        scrim = Color.Black,
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFD3DAD9),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFE4EAE9),
        surfaceContainerHigh = Color(0xFFDDE4E3),
        surfaceContainerHighest = Color(0xFFDBE2E1),
    )

internal val DarkColors =
    darkColorScheme(
        primary = Palette.TideLight,
        onPrimary = Color(0xFF00382F),
        primaryContainer = Color(0xFF1C4F46),
        onPrimaryContainer = Color(0xFFB4F1E3),
        inversePrimary = Palette.Tide,
        secondary = Color(0xFFB2CCC6),
        onSecondary = Color(0xFF1D3531),
        secondaryContainer = Color(0xFF2F4642),
        onSecondaryContainer = Color(0xFFCDE8E2),
        tertiary = Palette.SandLight,
        onTertiary = Color(0xFF462B00),
        tertiaryContainer = Color(0xFF5E4100),
        onTertiaryContainer = Color(0xFFFFDDA8),
        error = Color(0xFFF2B8B5),
        onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18),
        onErrorContainer = Color(0xFFF9DEDC),
        background = Palette.Deep,
        onBackground = Color(0xFFE2EBEB),
        surface = Palette.Deep,
        onSurface = Color(0xFFE2EBEB),
        surfaceVariant = Color(0xFF3A4648),
        onSurfaceVariant = Color(0xFFB4C1C3),
        surfaceTint = Palette.TideLight,
        inverseSurface = Color(0xFFE2EBEB),
        inverseOnSurface = Color(0xFF243034),
        outline = Color(0xFF8A9799),
        outlineVariant = Color(0xFF3A4648),
        scrim = Color.Black,
        surfaceBright = Color(0xFF2E3B40),
        surfaceDim = Palette.Deep,
        surfaceContainerLowest = Color(0xFF081115),
        surfaceContainerLow = Color(0xFF142126),
        surfaceContainer = Color(0xFF18262B),
        surfaceContainerHigh = Color(0xFF1F2F35),
        surfaceContainerHighest = Color(0xFF29393F),
    )

/** Roles Material does not have: the recording state and success. */
@Immutable
data class ExtendedColors(
    val recording: Color,
    val onRecording: Color,
    val success: Color,
    val onSuccessContainer: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

internal val LightExtended =
    ExtendedColors(
        recording = Palette.Signal,
        onRecording = Color.White,
        success = Color(0xFF1E6B3A),
        successContainer = Color(0xFFD3EFD9),
        onSuccessContainer = Color(0xFF0A2E16),
        warning = Color(0xFF8A5A00),
        warningContainer = Color(0xFFFFE6BF),
        onWarningContainer = Color(0xFF2C1A00),
    )

internal val DarkExtended =
    ExtendedColors(
        recording = Palette.SignalLight,
        onRecording = Color(0xFF3B0907),
        success = Color(0xFF8FD8A4),
        successContainer = Color(0xFF1C4A2B),
        onSuccessContainer = Color(0xFFD3EFD9),
        warning = Palette.SandLight,
        warningContainer = Color(0xFF4F3700),
        onWarningContainer = Color(0xFFFFE6BF),
    )

val LocalExtendedColors = staticCompositionLocalOf { LightExtended }

/*
 * System font, M3 scale, with heavier titles. Weight carries the hierarchy so
 * the app needs no decorative color to look structured. Sizes are in sp and
 * never capped, so the system font scale applies everywhere.
 */
private val base = Typography()
private val AppTypography =
    Typography(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge,
        bodyMedium = base.bodyMedium,
        bodySmall = base.bodySmall,
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.copy(fontWeight = FontWeight.SemiBold),
    )

/** Short uppercase section label above a group of settings. */
val SectionLabelStyle: TextStyle
    @Composable get() = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.6.sp)

private val AppShapes =
    Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(20.dp),
        large = RoundedCornerShape(28.dp),
        extraLarge = RoundedCornerShape(32.dp),
    )

@Composable
fun VerbatideTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors: ColorScheme = if (darkTheme) DarkColors else LightColors
    CompositionLocalProvider(LocalExtendedColors provides if (darkTheme) DarkExtended else LightExtended) {
        MaterialTheme(
            colorScheme = colors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

object VerbatideThemeExt {
    val colors: ExtendedColors
        @Composable get() = LocalExtendedColors.current
}
