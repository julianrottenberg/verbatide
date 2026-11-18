package com.julianrottenberg.verbatide.screenshots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.VerbatideApp
import com.julianrottenberg.verbatide.ui.screens.CleanupScreen
import com.julianrottenberg.verbatide.ui.screens.DiagnosticsScreen
import com.julianrottenberg.verbatide.ui.screens.DictionaryScreen
import com.julianrottenberg.verbatide.ui.screens.HistoryScreen
import com.julianrottenberg.verbatide.ui.screens.PersonalizeScreen
import com.julianrottenberg.verbatide.ui.screens.PrivacyScreen
import com.julianrottenberg.verbatide.ui.screens.SettingsScreen
import com.julianrottenberg.verbatide.ui.screens.TonesScreen
import com.julianrottenberg.verbatide.ui.screens.TranscriptionScreen
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders each screen to a PNG for visual review (there is no emulator in
 * the build environment). Opt-in: see app/build.gradle.kts. These assert
 * nothing beyond "renders without crashing"; the pictures are the output.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val outDir = File(System.getProperty("verbatide.screenshotDir") ?: "build/screenshots").apply { mkdirs() }

    private fun shoot(
        name: String,
        dark: Boolean,
        content: @Composable (AppNav) -> Unit,
    ) {
        compose.setContent {
            VerbatideTheme(darkTheme = dark) {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNav(controller) }
                content(nav)
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun homeLight() = shoot("01-home", false) { VerbatideApp() }

    @Test fun homeDark() = shoot("01-home", true) { VerbatideApp() }

    @Test fun settingsLight() = shoot("02-settings", false) { SettingsScreen(it) }

    @Test fun settingsDark() = shoot("02-settings", true) { SettingsScreen(it) }

    @Test fun transcriptionLight() = shoot("03-transcription", false) { TranscriptionScreen(it) }

    private fun cleanupOn() {
        androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()
            .getSharedPreferences("phonewhisper", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("use_post_processing", true)
            .commit()
    }

    @Test fun cleanupLight() {
        cleanupOn()
        shoot("04-cleanup", false) { CleanupScreen(it) }
    }

    @Test fun cleanupDark() {
        cleanupOn()
        shoot("04-cleanup", true) { CleanupScreen(it) }
    }

    @Test fun personalizeLight() = shoot("05-personalize", false) { PersonalizeScreen(it) }

    @Test fun historyLight() = shoot("06-history", false) { HistoryScreen(it) }

    @Test fun dictionaryLight() = shoot("07-dictionary", false) { DictionaryScreen(it) }

    @Test fun tonesLight() = shoot("08-tones", false) { TonesScreen(it) }

    @Test fun privacyLight() = shoot("09-privacy", false) { PrivacyScreen(it) }

    /** The overlay bubble in its three states, on a light and a dark backdrop. */
    @Test fun bubble() {
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                for (bg in listOf(0xFFF6F7F7, 0xFF0D181C)) {
                    androidx.compose.foundation.layout.Row(
                        androidx.compose.ui.Modifier.background(androidx.compose.ui.graphics.Color(bg)),
                    ) {
                        for ((i, mode) in com.julianrottenberg.verbatide.BubbleView.Mode.entries.withIndex()) {
                            androidx.compose.ui.viewinterop.AndroidView(
                                factory = { ctx ->
                                    com.julianrottenberg.verbatide.BubbleView(ctx).apply {
                                        this.mode = mode
                                        if (mode == com.julianrottenberg.verbatide.BubbleView.Mode.RECORDING) level = 0.6f + 0.2f * i
                                    }
                                },
                                modifier = androidx.compose.ui.Modifier.size(androidx.compose.ui.unit.Dp(96f)),
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "00-bubble.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun diagnosticsLight() = shoot("10-diagnostics", false) { DiagnosticsScreen(it) }
}
