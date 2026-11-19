package com.julianrottenberg.verbatide.robolectric

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.DownloadState
import com.julianrottenberg.verbatide.MODEL_CATALOG
import com.julianrottenberg.verbatide.ModelDownloadService
import com.julianrottenberg.verbatide.ModelDownloader
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ModelDownloadServiceTest {
    private val model = MODEL_CATALOG.first()

    private fun intent() =
        Intent(ApplicationProvider.getApplicationContext(), ModelDownloadService::class.java).putExtra("archive", model.archive)

    @Test fun `with no download running it stops itself`() {
        val controller = Robolectric.buildService(ModelDownloadService::class.java, intent()).create().startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test fun `while a download runs it is in the foreground, and it stops when the download ends`() {
        val tmp = kotlin.io.path.createTempDirectory("dl").toFile()
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val ended = CountDownLatch(1)
        // A download that blocks until the test lets it fail.
        ModelDownloader.download(
            model,
            File(tmp, "models"),
            File(tmp, "cache").apply { mkdirs() },
            { if (it is DownloadState.Error || it is DownloadState.Done) ended.countDown() },
            async = true,
        ) { _, _, _ ->
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            throw java.io.IOException("test network down")
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))

        val controller = Robolectric.buildService(ModelDownloadService::class.java, intent()).create().startCommand(0, 1)
        val shadow = shadowOf(controller.get())
        assertNotNull("a foreground notification is shown", shadow.lastForegroundNotification)
        assertTrue(!shadow.isStoppedBySelf)

        release.countDown()
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        // The service's listener runs on the download thread right after.
        val deadline = System.currentTimeMillis() + 5_000
        while (!shadow.isStoppedBySelf && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue("stops once nothing is downloading", shadow.isStoppedBySelf)
        tmp.deleteRecursively()
    }
}
