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

    // Bumped by [release]. A load that started before a release does not
    // install its model when it finishes: a shutdown during a load would
    // otherwise leave 100-500 MB resident until the idle timer.
    @Volatile private var releases = 0

    val ready: Boolean get() = transcriber != null

    /** Directory name of the loaded model, or "" when none is loaded. */
    @Volatile var loadedModel: String = ""
        private set

    /*
     * The model (100-500 MB of native memory) is not kept resident in the
     * always-on service: it loads when a recording starts (in parallel with
     * the user speaking) or when History re-transcribes, and is released after
     * [IDLE_RELEASE_MS] without use.
     */
    private const val IDLE_RELEASE_MS = 10 * 60 * 1000L

    @Volatile private var lastUsedAt = 0L
    private val idleHandler by lazy { Handler(Looper.getMainLooper()) }
    private val idleRelease =
        Runnable {
            if (SystemClock.elapsedRealtime() - lastUsedAt >= IDLE_RELEASE_MS) {
                Workers.run("verbatide-model") { releaseIfIdle() }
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
            val generation = releases
            val app = ctx.applicationContext
            val name = LocalTranscriber.resolveModel(app)
            // Free the current model first: building the new one next to it
            // held two models (up to ~1 GB of native memory) at once, which on
            // a mid-range phone invites the low-memory killer.
            synchronized(decodeLock) {
                transcriber?.release()
                transcriber = null
                loadedModel = ""
            }
            val created = if (name.isBlank()) null else LocalTranscriber.create(app, name)
            synchronized(decodeLock) {
                if (releases != generation) {
                    // Released while this load ran: the release wins.
                    created?.release()
                    Log.i(TAG, "Dropped $name: the engine was released while it loaded")
                    return
                }
                transcriber = created
                loadedModel = if (created != null) name else ""
            }
            Log.i(TAG, if (created != null) "Loaded $name" else "No on-device model loaded")
        }
    }

    /** [reload] on a background thread; for settings screens and imports. */
    fun reloadAsync(ctx: Context) {
        val app = ctx.applicationContext
        Workers.run("verbatide-model") { reload(app) }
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
        touch()
        synchronized(decodeLock) {
            // Resolved under the lock release() takes: an instance captured
            // earlier may have been freed by a switch or a shutdown.
            if (!stillWanted()) return null
            val current = transcriber ?: return null
            return current.transcribePcm(pcm, sampleRate, stillWanted).also { touch() }
        }
    }

    fun release() {
        synchronized(decodeLock) {
            releases++
            transcriber?.release()
            transcriber = null
            loadedModel = ""
        }
    }
}
