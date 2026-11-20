package com.julianrottenberg.verbatide.screenshots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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
        waitForText: String? = null,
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
        // A screen whose state arrives from a view model: wait for the text that proves it.
        if (waitForText != null) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(waitForText).fetchSemanticsNodes().isNotEmpty() }
        }
        // Screens load on Dispatchers.IO; give them a moment, then settle.
        Thread.sleep(1000)
        // Results that view models post back to the main thread.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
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

    private val ctx get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun seedHistory() {
        val now = System.currentTimeMillis()
        val h = com.julianrottenberg.verbatide.HistoryManager
        h.append(
            ctx,
            com.julianrottenberg.verbatide.HistoryEntry(
                ts = now - 26 * 3600_000L,
                text = "Can you send me the quarterly numbers by Thursday? I think they're still waiting on it.",
                provider = "groq",
                model = "whisper-large-v3-turbo",
                rawText = "um can you send me the quarterly numbers by thursday i think their still waiting on it",
                cleaned = true,
                cleanupProvider = "groq",
            ),
        )
        h.append(
            ctx,
            com.julianrottenberg.verbatide.HistoryEntry(
                ts = now - 600_000L,
                text = "Remind me to call the dentist tomorrow morning.",
                provider = "on-device",
                model = "Parakeet 110M",
            ),
        )
    }

    @Test fun historyLight() {
        seedHistory()
        shoot("06-history", false) { HistoryScreen(it) }
    }

    @Test fun historyDark() {
        seedHistory()
        shoot("06-history", true) { HistoryScreen(it) }
    }

    @Test fun dictionaryLight() {
        com.julianrottenberg.verbatide.DictionaryManager.save(
            ctx,
            listOf(
                com.julianrottenberg.verbatide.DictEntry(1, "verba tide", "Verbatide"),
                com.julianrottenberg.verbatide.DictEntry(2, "kotlin", "Kotlin"),
                com.julianrottenberg.verbatide.DictEntry(3, "forge jo", "Forgejo", enabled = false),
            ),
        )
        org.junit.Assert.assertEquals(3, com.julianrottenberg.verbatide.DictionaryManager.load(ctx).size)
        shoot("07-dictionary", false) { DictionaryScreen(it) }
    }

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

    /** Launcher icon foreground on its background, as a circle and a squircle mask would show it. */
    @Test fun icon() {
        compose.setContent {
            androidx.compose.foundation.layout.Row {
                for (shape in listOf(androidx.compose.foundation.shape.CircleShape, androidx.compose.foundation.shape.RoundedCornerShape(28))) {
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(com.julianrottenberg.verbatide.R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier =
                            androidx.compose.ui.Modifier
                                .size(androidx.compose.ui.unit.Dp(144f))
                                .clip(shape)
                                .background(androidx.compose.ui.graphics.Color(0xFF1F6F64)),
                    )
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "00-icon.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun diagnosticsLight() = shoot("10-diagnostics", false) { DiagnosticsScreen(it) }

    @Test fun transcriptionDark() = shoot("03-transcription", true) { TranscriptionScreen(it) }

    @Test fun personalizeDark() = shoot("05-personalize", true) { PersonalizeScreen(it) }

    @Test fun privacyDark() = shoot("09-privacy", true) { PrivacyScreen(it) }

    @Test fun diagnosticsDark() = shoot("10-diagnostics", true) { DiagnosticsScreen(it) }

    @Test fun aboutLight() = shoot("11-about", false) { com.julianrottenberg.verbatide.ui.screens.AboutScreen(it) }

    @Test fun tonesDark() = shoot("08-tones", true) { TonesScreen(it) }

    // --- German -------------------------------------------------------------
    // Same screens with the locale qualifier set to German, so the values-de
    // resources are what gets rendered.

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun homeGerman() {
        shoot("01-home-de", false) { VerbatideApp() }
        compose.onNodeWithText("Drei Schritte, dann kannst du in jede App diktieren.").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun settingsGerman() {
        shoot("02-settings-de", false) { SettingsScreen(it) }
        compose.onNodeWithText("Privatsphäre & Daten").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun cleanupGerman() {
        cleanupOn()
        shoot("04-cleanup-de", false) { CleanupScreen(it) }
        compose.onNodeWithText("Transkripte bereinigen").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun privacyGerman() {
        shoot("09-privacy-de", false) { PrivacyScreen(it) }
        compose.onNodeWithText("Diktate speichern").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun tonesGerman() {
        shoot("08-tones-de", false) { TonesScreen(it) }
        compose.onNodeWithText("Formell").assertExists()
        compose.onNodeWithText("Geschäftliche E-Mail").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun diagnosticsGerman() {
        shoot("10-diagnostics-de", false) { DiagnosticsScreen(it) }
        // The daily check is off by default, so the usage line says how to run it.
        compose.onNodeWithText("Nicht geprüft.", substring = true).assertExists()
    }

    /** 200% font scale: text must wrap, not clip, and rows must grow. */
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun homeLargeFont() = shoot("12-home-font200", false) { VerbatideApp() }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun cleanupLargeFont() {
        cleanupOn()
        shoot("12-cleanup-font200", false) { CleanupScreen(it) }
    }

    /** Tablet width: the rail, and Settings as a list with the chosen section beside it. */
    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h1200dp-320dpi")
    fun settingsTablet() = shoot("13-settings-tablet", false) { com.julianrottenberg.verbatide.ui.VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.SETTINGS) }

    /** Everything set up: mic granted, service on, a model installed, one dictation done. */
    private fun readyState() {
        org.robolectric.Shadows.shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val me = android.content.ComponentName(ctx, com.julianrottenberg.verbatide.WhisperAccessibilityService::class.java).flattenToString()
        android.provider.Settings.Secure.putString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, me)
        val archive = com.julianrottenberg.verbatide.MODEL_CATALOG.first().archive
        // An installed model is its files, not just the marker (see
        // ModelDownloader.isInstalled): a token table and a CTC graph.
        File(ctx.filesDir, "models/$archive").apply {
            mkdirs()
            resolve("tokens.txt").writeText("a 0")
            resolve("model.int8.onnx").writeText("x")
            resolve(".complete").writeText(archive)
        }
        com.julianrottenberg.verbatide.AppPrefs.of(ctx).edit().putString("model_name", archive).commit()
        seedHistory()
    }

    @Test fun homeReadyLight() {
        readyState()
        shoot("01-home-ready", false) { VerbatideApp() }
        // The fixture really is "ready": the setup checklist must be gone.
        compose.onNodeWithText("Ready to dictate").assertExists()
    }

    @Test fun homeReadyDark() {
        readyState()
        shoot("01-home-ready", true) { VerbatideApp() }
    }

    /** Tablet width with the whole app: tabs on a rail, content at reading width. */
    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-240dpi")
    fun appTablet() {
        readyState()
        shoot("13-home-tablet", false) { VerbatideApp() }
    }

    /** A model installed and in use beside ones still to download: the chips and the leading icons. */
    @Test fun transcriptionInstalledLight() {
        readyState()
        shoot("03-transcription-installed", false, waitForText = "Installed, in use") { com.julianrottenberg.verbatide.ui.VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.TRANSCRIPTION) }
    }

    @Test fun transcriptionInstalledDark() {
        readyState()
        shoot("03-transcription-installed", true, waitForText = "Installed, in use") { com.julianrottenberg.verbatide.ui.VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.TRANSCRIPTION) }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun transcriptionInstalledLargeFont() {
        readyState()
        shoot("12-transcription-font200", false, waitForText = "Installed, in use") { com.julianrottenberg.verbatide.ui.VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.TRANSCRIPTION) }
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun transcriptionGerman() {
        readyState()
        shoot("03-transcription-de", false, waitForText = "Installiert, in Verwendung") { com.julianrottenberg.verbatide.ui.VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.TRANSCRIPTION) }
    }

    /** A large tablet: Settings list plus a two-column detail pane. */
    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-240dpi")
    fun settingsTabletWide() {
        readyState()
        shoot("13-settings-tablet-wide", false) { VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.SETTINGS) }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-240dpi")
    fun settingsTabletWideDark() {
        readyState()
        shoot("13-settings-tablet-wide", true) { VerbatideApp(startRoute = com.julianrottenberg.verbatide.ui.Routes.SETTINGS) }
    }

    /** The first-run checklist while the speech model downloads and the other steps wait. */
    private fun withRunningDownload(show: () -> Unit) {
        val model = com.julianrottenberg.verbatide.recommendedModel(java.util.Locale.getDefault().language)
        val tmp = kotlin.io.path.createTempDirectory("shot").toFile()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        com.julianrottenberg.verbatide.ModelDownloader.download(model, File(tmp, "models"), File(tmp, "cache").apply { mkdirs() }, { }, async = true) { _, _, progress ->
            progress(0.42f)
            entered.countDown()
            release.await(30, java.util.concurrent.TimeUnit.SECONDS)
            throw java.io.IOException("done")
        }
        entered.await(10, java.util.concurrent.TimeUnit.SECONDS)
        try {
            show()
        } finally {
            release.countDown()
        }
    }

    @Test fun homeDownloadingLight() = withRunningDownload { shoot("01-home-downloading", false) { VerbatideApp() } }

    @Test fun homeDownloadingDark() = withRunningDownload { shoot("01-home-downloading", true) { VerbatideApp() } }

    @Test
    @Config(sdk = [35], qualifiers = "de-w411dp-h891dp-420dpi")
    fun homeDownloadingGerman() = withRunningDownload { shoot("01-home-downloading-de", false) { VerbatideApp() } }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun homeDownloadingLargeFont() = withRunningDownload { shoot("12-home-downloading-font200", false) { VerbatideApp() } }
}
