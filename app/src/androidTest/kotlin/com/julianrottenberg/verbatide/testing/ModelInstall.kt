package com.julianrottenberg.verbatide.testing

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.julianrottenberg.verbatide.DownloadState
import com.julianrottenberg.verbatide.Model
import com.julianrottenberg.verbatide.ModelDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Puts a catalog model on the device with the app's own [ModelDownloader]
 * (pinned SHA-256 and size, staging directory, completion marker). The model
 * stays in the app's files directory, so only the first run downloads.
 */
object ModelInstall {
    private const val TAG = "VerbatidePerf"

    fun ensure(
        ctx: Context,
        model: Model,
    ) {
        if (ModelDownloader.isInstalled(ctx, model)) return
        val done = CountDownLatch(1)
        var failure: String? = null
        val started = SystemClock.elapsedRealtime()
        val lastLogged = AtomicLong(0)
        ModelDownloader.download(ctx, model) { state ->
            when (state) {
                is DownloadState.Downloading -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastLogged.get() > 10_000) {
                        lastLogged.set(now)
                        Log.i(TAG, "downloading ${model.name}: ${(state.progress * 100).toInt()}%")
                    }
                }
                DownloadState.Extracting -> Log.i(TAG, "extracting ${model.name}")
                DownloadState.Done -> done.countDown()
                is DownloadState.Error -> {
                    failure = "${state.reason}: ${state.message}"
                    done.countDown()
                }
            }
        }
        assertTrue("model download timed out", done.await(25, TimeUnit.MINUTES))
        assertEquals(
            "downloading ${model.name} failed (the first run needs the network once): $failure",
            null,
            failure,
        )
        Log.i(TAG, "${model.name} installed in ${(SystemClock.elapsedRealtime() - started) / 1000} s")
        assertTrue(ModelDownloader.isInstalled(ctx, model))
    }
}
