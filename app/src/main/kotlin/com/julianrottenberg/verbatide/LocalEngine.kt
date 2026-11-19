package com.julianrottenberg.verbatide

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * The one on-device recognizer in the process, shared by the dictation
 * service and by History's re-transcribe, so the model is loaded once and
 * every on-device path follows the same rules.
 *
 * Decoding and release both hold [decodeLock], so a model switch or shutdown
 * can never free native memory while a decode is running. Loads hold
 * [loadLock], so a caller that needs the model waits for a load already in
 * progress instead of starting a second one.
 */
object LocalEngine {
    private const val TAG = "LocalEngine"
    private val decodeLock = Any()
    private val loadLock = Any()

    @Volatile private var transcriber: LocalTranscriber? = null

    val ready: Boolean get() = transcriber != null

    /** Directory name of the loaded model, or "" when none is loaded. */
    @Volatile var loadedModel: String = ""
        private set

    /*
     * The model (100-500 MB of native memory) is not kept resident in the
     * always-on service: it loads when the service connects and when a
     * recording starts (in parallel with the user speaking), and is released
     * after [IDLE_RELEASE_MS] without use.
     */
    private const val IDLE_RELEASE_MS = 10 * 60 * 1000L

    @Volatile private var lastUsedAt = 0L
    private val idleHandler by lazy { Handler(Looper.getMainLooper()) }
    private val idleRelease =
        Runnable {
            if (SystemClock.elapsedRealtime() - lastUsedAt >= IDLE_RELEASE_MS) {
                Thread({ releaseIfIdle() }, "verbatide-model").start()
            }
        }

    private fun touch() {
        lastUsedAt = SystemClock.elapsedRealtime()
        idleHandler.removeCallbacks(idleRelease)
        idleHandler.postDelayed(idleRelease, IDLE_RELEASE_MS)
    }

    private fun releaseIfIdle() {
        synchronized(loadLock) {
            if (SystemClock.elapsedRealtime() - lastUsedAt < IDLE_RELEASE_MS) return
            release()
            Log.i(TAG, "Released the on-device model after ${IDLE_RELEASE_MS / 60000} idle minutes")
        }
    }

    /** (Re)loads the model [LocalTranscriber.resolveModel] picks. Blocking. */
    fun reload(ctx: Context) {
        touch()
        synchronized(loadLock) {
            val app = ctx.applicationContext
            val name = LocalTranscriber.resolveModel(app)
            val created = if (name.isBlank()) null else LocalTranscriber.create(app, name)
            synchronized(decodeLock) {
                val old = transcriber
                transcriber = created
                loadedModel = if (created != null) name else ""
                old?.release()
            }
            Log.i(TAG, if (created != null) "Loaded $name" else "No on-device model loaded")
        }
    }

    /** [reload] on a background thread; for settings screens and imports. */
    fun reloadAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread({ reload(app) }, "verbatide-model").start()
    }

    /**
     * True when a model is loaded, loading one first if a model is installed.
     * Waits for a load already in progress. Blocking: call off the main thread.
     */
    fun ensureLoaded(ctx: Context): Boolean {
        touch()
        if (transcriber != null) return true
        synchronized(loadLock) {
            if (transcriber != null) return true
            if (LocalTranscriber.availableModels(ctx.applicationContext).isEmpty()) return false
            reload(ctx)
            return transcriber != null
        }
    }

    /**
     * Decodes 16-bit PCM. Returns null when no model is loaded at the moment
     * of decoding, or when [stillWanted] says the result is no longer needed.
     */
    fun transcribe(
        pcm: ByteArray,
        sampleRate: Int = AudioCapture.SAMPLE_RATE,
        stillWanted: () -> Boolean = { true },
    ): String? {
        val samples = FloatArray(pcm.size / 2)
        for (i in samples.indices) {
            val lo = pcm[i * 2].toInt() and 0xFF
            val hi = pcm[i * 2 + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
        }
        touch()
        synchronized(decodeLock) {
            // Resolved under the lock release() takes: an instance captured
            // earlier may have been freed by a switch or a shutdown.
            if (!stillWanted()) return null
            val current = transcriber ?: return null
            return current.transcribe(samples, sampleRate, stillWanted).also { touch() }
        }
    }

    fun release() {
        synchronized(decodeLock) {
            transcriber?.release()
            transcriber = null
        }
    }
}
