package com.julianrottenberg.verbatide.screenshots

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.LocalData
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.VerbatideApp
import com.julianrottenberg.verbatide.ui.screens.DictionaryScreen
import com.julianrottenberg.verbatide.ui.screens.HistoryScreen
import com.julianrottenberg.verbatide.ui.screens.PrivacyScreen
import com.julianrottenberg.verbatide.ui.screens.SettingsScreen
import com.julianrottenberg.verbatide.ui.screens.TonesScreen
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

abstract class GoldenScreenshotTestBase {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val goldenDir = File(System.getProperty("verbatide.goldenDir") ?: "src/test/resources/goldens")
    private val outDir = File(System.getProperty("verbatide.screenshotDir") ?: "build/screenshots").apply { mkdirs() }
    private val recording = System.getProperty("verbatide.recordScreenshots") == "true"

    @Before
    fun pinEnvironment() {
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(FIXED_NOW_MS - System.currentTimeMillis()))
        context.filesDir.mkdirs()
        LocalData.allowPlain(context)
        val resolver = context.contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
    }

    fun shoot(
        name: String,
        dark: Boolean,
        waitForText: String,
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
        waitForText(waitForText)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        val actual = compose.onRoot().captureToImage().asAndroidBitmap()
        val actualFile = File(outDir, "$name-actual.png")
        actual.writePng(actualFile)
        val goldenFile = File(goldenDir, "$name.png")
        if (recording) {
            goldenDir.mkdirs()
            actual.writePng(goldenFile)
            return
        }
        assertTrue(
            "Missing golden ${goldenFile.absolutePath}. Review the actual image at " +
                "${actualFile.absolutePath}, then record references with -Pverbatide.recordScreenshots.",
            goldenFile.isFile,
        )
        val expected = BitmapFactory.decodeFile(goldenFile.absolutePath)
            ?: throw AssertionError("Could not decode golden ${goldenFile.absolutePath}")
        compare(name, expected, actual, goldenFile, actualFile)
    }

    fun seedHistory() {
        context.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
            .edit()
            .putInt(HistoryManager.KEY_HISTORY_MAX_DAYS, 0)
            .commit()
        assertTrue(
            HistoryManager.append(
                context,
                HistoryEntry(
                    ts = FIXED_NOW_MS - 26 * 3600_000L,
                    text = "Can you send me the quarterly numbers by Thursday? I think they're still waiting on it.",
                    provider = "groq",
                    model = "whisper-large-v3-turbo",
                    rawText = "um can you send me the quarterly numbers by thursday i think their still waiting on it",
                    cleaned = true,
                    cleanupProvider = "groq",
                ),
            ),
        )
        assertTrue(
            HistoryManager.append(
                context,
                HistoryEntry(
                    ts = FIXED_NOW_MS - 600_000L,
                    text = "Remind me to call the dentist tomorrow morning.",
                    provider = "on-device",
                    model = "Parakeet 110M",
                ),
            ),
        )
        assertEquals(2, HistoryManager.load(context).size)
    }

    fun seedDictionary() {
        assertTrue(
            DictionaryManager.save(
                context,
                listOf(
                    DictEntry(1, "verba tide", "Verbatide"),
                    DictEntry(2, "kotlin", "Kotlin"),
                    DictEntry(3, "forge jo", "Forgejo", enabled = false),
                ),
            ),
        )
        assertEquals(3, DictionaryManager.load(context).size)
    }

    private fun waitForText(text: String) {
        repeat(300) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(50)
        }
        throw AssertionError("Timed out waiting for '$text'")
    }

    private fun compare(
        name: String,
        expected: Bitmap,
        actual: Bitmap,
        goldenFile: File,
        actualFile: File,
    ) {
        if (expected.width != actual.width || expected.height != actual.height) {
            throw AssertionError(
                "Golden size mismatch for $name: expected ${expected.width}x${expected.height}, " +
                    "got ${actual.width}x${actual.height}. Actual: ${actualFile.absolutePath}",
            )
        }
        val expectedPixels = IntArray(expected.width * expected.height)
        val actualPixels = IntArray(actual.width * actual.height)
        expected.getPixels(expectedPixels, 0, expected.width, 0, 0, expected.width, expected.height)
        actual.getPixels(actualPixels, 0, actual.width, 0, 0, actual.width, actual.height)
        val diff = Bitmap.createBitmap(actual.width, actual.height, Bitmap.Config.ARGB_8888)
        val diffPixels = IntArray(actualPixels.size)
        var mismatches = 0
        var maxDelta = 0
        for (index in expectedPixels.indices) {
            val before = expectedPixels[index]
            val after = actualPixels[index]
            val delta = channelDelta(before, after)
            maxDelta = maxOf(maxDelta, delta)
            if (delta > CHANNEL_TOLERANCE) {
                mismatches++
                diffPixels[index] = 0xFFFF0000.toInt()
            } else {
                val gray = (after ushr 16) and 0xFF
                diffPixels[index] = (0xFF000000.toInt() or (gray shl 16) or (gray shl 8) or gray)
            }
        }
        if (mismatches == 0) return
        diff.setPixels(diffPixels, 0, diff.width, 0, 0, diff.width, diff.height)
        val diffFile = File(outDir, "$name-diff.png")
        diff.writePng(diffFile)
        throw AssertionError(
            "Golden mismatch for $name: $mismatches of ${actualPixels.size} pixels exceed " +
                "$CHANNEL_TOLERANCE levels of per-channel difference; maximum delta is $maxDelta. " +
                "Golden: ${goldenFile.absolutePath}. Actual: ${actualFile.absolutePath}. " +
                "Diff: ${diffFile.absolutePath}",
        )
    }

    private fun channelDelta(a: Int, b: Int): Int =
        maxOf(
            abs(((a ushr 24) and 0xFF) - ((b ushr 24) and 0xFF)),
            abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
            abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)),
            abs((a and 0xFF) - (b and 0xFF)),
        )

    private fun Bitmap.writePng(file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val FIXED_NOW_MS = 1_768_478_400_000L
        const val CHANNEL_TOLERANCE = 8
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() =
        shoot("home-dark", dark = true, waitForText = "Three steps and you can dictate into any app.") {
            VerbatideApp()
        }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() =
        shoot("settings-dark", dark = true, waitForText = "Privacy & data") {
            SettingsScreen(it)
        }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLightGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() =
        shoot("settings-light", dark = false, waitForText = "Privacy & data") {
            SettingsScreen(it)
        }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() {
        seedHistory()
        shoot("history-dark", dark = true, waitForText = "Remind me to call the dentist tomorrow morning.") {
            HistoryScreen(it)
        }
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TonesDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() =
        shoot("tones-dark", dark = true, waitForText = "Professional email") {
            TonesScreen(it)
        }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() {
        seedDictionary()
        shoot("dictionary-dark", dark = true, waitForText = "verba tide") {
            DictionaryScreen(it)
        }
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivacyDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    fun matchesGolden() =
        shoot("privacy-dark", dark = true, waitForText = "Save dictations") {
            PrivacyScreen(it)
        }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeLargeFontDarkGoldenScreenshotTest : GoldenScreenshotTestBase() {
    @Test
    @Config(sdk = [35], qualifiers = "en-w411dp-h891dp-420dpi", fontScale = 2.0f)
    fun matchesGolden() =
        shoot("home-font200-dark", dark = true, waitForText = "Three steps and you can dictate into any app.") {
            VerbatideApp()
        }
}
