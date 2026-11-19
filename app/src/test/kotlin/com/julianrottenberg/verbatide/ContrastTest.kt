package com.julianrottenberg.verbatide

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.julianrottenberg.verbatide.ui.theme.DarkColors
import com.julianrottenberg.verbatide.ui.theme.DarkExtended
import com.julianrottenberg.verbatide.ui.theme.ExtendedColors
import com.julianrottenberg.verbatide.ui.theme.LightColors
import com.julianrottenberg.verbatide.ui.theme.LightExtended
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * WCAG 2.2 contrast for every text-on-background pair the theme defines, in
 * light and dark: 4.5:1 for text (SC 1.4.3), 3:1 for outlines (SC 1.4.11).
 * A palette tweak that makes a label hard to read fails here, not on a phone.
 */
class ContrastTest {
    private fun channel(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun ratio(
        a: Color,
        b: Color,
    ): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(
        theme: String,
        pairs: List<Triple<String, Color, Color>>,
        min: Double,
    ) {
        val failures =
            pairs.mapNotNull { (name, fg, bg) ->
                ratio(fg, bg).takeIf { it < min }?.let { "%s %s: %.2f".format(theme, name, it) }
            }
        assertTrue("below $min:1: $failures", failures.isEmpty())
    }

    private fun textPairs(
        c: ColorScheme,
        e: ExtendedColors,
    ): List<Triple<String, Color, Color>> {
        val surfaces =
            listOf(
                "surface" to c.surface,
                "background" to c.background,
                "surfaceContainerLowest" to c.surfaceContainerLowest,
                "surfaceContainerLow" to c.surfaceContainerLow,
                "surfaceContainer" to c.surfaceContainer,
                "surfaceContainerHigh" to c.surfaceContainerHigh,
                "surfaceContainerHighest" to c.surfaceContainerHighest,
            )
        val onSurfaces =
            surfaces.flatMap { (bgName, bg) ->
                listOf(
                    Triple("onSurface/$bgName", c.onSurface, bg),
                    Triple("onSurfaceVariant/$bgName", c.onSurfaceVariant, bg),
                    Triple("primary/$bgName", c.primary, bg),
                    Triple("error/$bgName", c.error, bg),
                )
            }
        val text =
            listOf(
                "recording/surface" to (e.recording to c.surface),
                "success/surface" to (e.success to c.surface),
                "warning/surface" to (e.warning to c.surface),
            ).map { (n, p) -> Triple(n, p.first, p.second) }
        return onSurfaces + text +
            listOf(
                Triple("onPrimary/primary", c.onPrimary, c.primary),
                Triple("onPrimaryContainer/primaryContainer", c.onPrimaryContainer, c.primaryContainer),
                Triple("onSecondary/secondary", c.onSecondary, c.secondary),
                Triple("onSecondaryContainer/secondaryContainer", c.onSecondaryContainer, c.secondaryContainer),
                Triple("onTertiary/tertiary", c.onTertiary, c.tertiary),
                Triple("onTertiaryContainer/tertiaryContainer", c.onTertiaryContainer, c.tertiaryContainer),
                Triple("onError/error", c.onError, c.error),
                Triple("onErrorContainer/errorContainer", c.onErrorContainer, c.errorContainer),
                Triple("onSurfaceVariant/surfaceVariant", c.onSurfaceVariant, c.surfaceVariant),
                Triple("inverseOnSurface/inverseSurface (snackbar)", c.inverseOnSurface, c.inverseSurface),
                Triple("inversePrimary/inverseSurface (snackbar action)", c.inversePrimary, c.inverseSurface),
                Triple("onRecording/recording (bubble)", e.onRecording, e.recording),
                Triple("onSuccessContainer/successContainer", e.onSuccessContainer, e.successContainer),
                Triple("onWarningContainer/warningContainer", e.onWarningContainer, e.warningContainer),
            )
    }

    @Test fun `light theme text meets 4,5 to 1`() = check("light", textPairs(LightColors, LightExtended), 4.5)

    @Test fun `dark theme text meets 4,5 to 1`() = check("dark", textPairs(DarkColors, DarkExtended), 4.5)

    @Test fun `outlines meet 3 to 1 against their surfaces`() {
        for ((theme, c) in listOf("light" to LightColors, "dark" to DarkColors)) {
            check(
                theme,
                listOf(
                    Triple("outline/surface", c.outline, c.surface),
                    Triple("outline/surfaceContainerLow", c.outline, c.surfaceContainerLow),
                ),
                3.0,
            )
        }
    }
}
