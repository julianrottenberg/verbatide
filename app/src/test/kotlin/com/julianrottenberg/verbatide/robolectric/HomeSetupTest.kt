package com.julianrottenberg.verbatide.robolectric

import android.app.Application
import android.content.Context
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.DownloadState
import com.julianrottenberg.verbatide.ModelDownloader
import com.julianrottenberg.verbatide.SetupStatus
import com.julianrottenberg.verbatide.recommendedModel
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.screens.SetupCard
import com.julianrottenberg.verbatide.ui.screens.TranscriptionViewModel
import com.julianrottenberg.verbatide.ui.theme.VerbatideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The first-run checklist: the model is step 1, one tap, and its progress shows in the step. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class HomeSetupTest {
    @get:Rule
    val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private val status =
        SetupStatus(
            micGranted = false,
            serviceOn = false,
            useLocal = true,
            modelInstalled = false,
            modelName = null,
            cloudReady = false,
            cloudSummary = "",
            cleanupOn = false,
            cleanupReady = false,
            cleanupLevel = CleanupLevel.DEFAULT,
            sideloaded = false,
        )

    private fun showSetup(vm: TranscriptionViewModel) {
        compose.setContent {
            VerbatideTheme {
                val controller = rememberNavController()
                val nav = remember(controller) { AppNav(controller) }
                SetupCard(status, nav, vm, onChanged = {}, onCloud = {})
            }
        }
        compose.waitForIdle()
    }

    @Test fun `getting the model is the first step and nothing downloads before the tap`() {
        val vm = TranscriptionViewModel(ctx as Application)
        showSetup(vm)
        val model = recommendedModel(java.util.Locale.getDefault().language)
        compose.onNodeWithText("Get the speech model").assertIsDisplayed()
        compose.onNodeWithText("Download").assertIsDisplayed()
        compose.onNodeWithText("Recommended for your phone's language: ${model.name}", substring = true).assertIsDisplayed()
        // Above the microphone and service steps.
        val engine = compose.onNodeWithText("Get the speech model").getUnclippedBoundsInRoot()
        val mic = compose.onNodeWithText("Allow the microphone").getUnclippedBoundsInRoot()
        assertTrue("the model step comes before the microphone step", engine.top < mic.top)
        assertTrue("no download was started without a tap", vm.progress.value.isEmpty())
    }

    @Test fun `a running download shows its progress in the step and the other steps stay available`() {
        val model = recommendedModel(java.util.Locale.getDefault().language)
        val tmp = kotlin.io.path.createTempDirectory("home-setup").toFile()
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val ended = CountDownLatch(1)
        ModelDownloader.download(
            model,
            File(tmp, "models"),
            File(tmp, "cache").apply { mkdirs() },
            { if (it is DownloadState.Error || it is DownloadState.Done) ended.countDown() },
            async = true,
        ) { _, _, progress ->
            progress(0.4f)
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            throw java.io.IOException("test network down")
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        try {
            // A new screen attaches to the download that is already running.
            val vm = TranscriptionViewModel(ctx as Application)
            showSetup(vm)
            compose.onNodeWithText("Downloading ${model.name}: 40%").assertIsDisplayed()
            compose.onNodeWithText("Cancel").assertIsDisplayed()
            compose.onNodeWithText("It keeps downloading", substring = true).assertIsDisplayed()
            compose.onAllNodesWithText("Download").assertCountEquals(0)
            // The microphone and service steps are right there to do meanwhile.
            compose.onNodeWithText("Allow").assertIsDisplayed()
            compose.onNodeWithText("Open settings").assertIsDisplayed()
            assertEquals(1, vm.progress.value.size)
        } finally {
            release.countDown()
            ended.await(10, TimeUnit.SECONDS)
            tmp.deleteRecursively()
        }
    }
}
