package com.julianrottenberg.verbatide

import android.content.Context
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

    /** (Re)loads the model chosen in settings, or the first installed one. Blocking. */
    fun reload(ctx: Context) {
        synchronized(loadLock) {
            val app = ctx.applicationContext
            val prefs = app.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
            val chosen = prefs.getString("model_name", "").orEmpty()
            val name = chosen.ifBlank { LocalTranscriber.availableModels(app).firstOrNull().orEmpty() }
            val created = if (name.isBlank()) null else LocalTranscriber.create(app, name)
            synchronized(decodeLock) {
                val old = transcriber
                transcriber = created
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
        synchronized(decodeLock) {
            // Resolved under the lock release() takes: an instance captured
            // earlier may have been freed by a switch or a shutdown.
            if (!stillWanted()) return null
            val current = transcriber ?: return null
            return current.transcribe(samples, sampleRate)
        }
    }

    fun release() {
        synchronized(decodeLock) {
            transcriber?.release()
            transcriber = null
        }
    }
}
