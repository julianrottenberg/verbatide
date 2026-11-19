package com.julianrottenberg.verbatide

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt

/**
 * One microphone capture: 16 kHz mono 16-bit PCM into memory, with a live
 * input level and a hard size cap enforced while recording.
 *
 * The old loop grew without bound and the 25 MB limit was only checked after
 * the user stopped, so a long dictation was thrown away whole. Here the loop
 * stops itself at [maxBytes] and reports it through [onLimit]; the caller
 * transcribes what was captured.
 *
 * [stop] joins the capture thread before reading the buffer, so the last
 * chunk read by the thread is never lost to a race with the reader.
 */
class AudioCapture(
    /** Resolves the failure reasons the user is shown. */
    private val strings: UiStrings,
    private val maxBytes: Int,
    private val onLevel: (Float) -> Unit,
    private val onLimit: () -> Unit,
    /** The microphone stopped delivering audio (device error, route change). */
    private val onError: (String) -> Unit = {},
) {
    sealed interface StartResult {
        data object Started : StartResult

        data class Failed(
            val reason: String,
        ) : StartResult
    }

    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private val pcm = PcmBuffer(SAMPLE_RATE * 2 * 30, maxBytes)

    /** Seconds of audio captured so far. Safe to read from any thread. */
    @Volatile var capturedBytes: Int = 0
        private set

    val capturedMs: Long get() = capturedBytes * 1000L / BYTES_PER_SECOND

    @SuppressLint("MissingPermission") // Checked by the caller before start().
    fun start(): StartResult {
        val bufSize =
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (bufSize <= 0) return StartResult.Failed(strings.get(R.string.audio_error_unavailable))
        val r =
            try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize * 2,
                )
            } catch (_: SecurityException) {
                return StartResult.Failed(strings.get(R.string.audio_error_permission))
            } catch (_: IllegalArgumentException) {
                return StartResult.Failed(strings.get(R.string.audio_error_open))
            }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            return StartResult.Failed(strings.get(R.string.audio_error_open))
        }
        try {
            r.startRecording()
        } catch (_: IllegalStateException) {
            r.release()
            return StartResult.Failed(strings.get(R.string.audio_error_busy))
        }
        record = r
        running = true
        worker =
            Thread({ loop(r, bufSize) }, "verbatide-capture").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        return StartResult.Started
    }

    private fun loop(
        r: AudioRecord,
        bufSize: Int,
    ) {
        // The recorder is released here, by the thread that reads from it,
        // once its last read has returned: releasing it from stop() while a
        // slow driver is still inside read() is a native crash.
        try {
            readLoop(r, bufSize)
        } finally {
            runCatching { r.release() }
        }
    }

    private fun readLoop(
        r: AudioRecord,
        bufSize: Int,
    ) {
        val buf = ByteArray(bufSize)
        var lastLevelAt = 0L
        var emptyReads = 0
        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n < 0) {
                // ERROR_DEAD_OBJECT / ERROR_INVALID_OPERATION: the device is
                // gone. Leave the loop *and* tell the service, which otherwise
                // stays in "recording" with a frozen timer.
                if (running) {
                    running = false
                    onError(strings.get(R.string.audio_error_stopped, n))
                }
                break
            }
            if (n == 0) {
                // A blocking read should never return 0; don't spin if it does.
                if (++emptyReads > 50) {
                    running = false
                    onError(strings.get(R.string.audio_error_stopped_audio))
                    break
                }
                Thread.sleep(10)
                continue
            }
            emptyReads = 0
            val room = maxBytes - pcm.size()
            val take = minOf(n, room).coerceAtLeast(0)
            // After stop() has handed the recording over, a late chunk from a
            // driver that was slow to return is dropped, never appended to a
            // buffer that already left.
            synchronized(pcm) { if (!handedOver) pcm.write(buf, 0, take) }
            capturedBytes = pcm.size()
            val now = System.nanoTime()
            if (now - lastLevelAt > 50_000_000L) {
                lastLevelAt = now
                onLevel(level(buf, n))
            }
            if (take < n || pcm.size() >= maxBytes) {
                running = false
                onLimit()
                break
            }
        }
    }

    /** Stops capture and returns everything recorded. Idempotent. */
    fun stop(): ByteArray {
        running = false
        record?.let { r ->
            // stop() makes a blocked read() return; the capture thread then
            // leaves its loop and releases the recorder (see [loop]).
            runCatching { r.stop() }
            // Wait for the loop to flush its last chunk before taking the buffer.
            runCatching { worker?.join(1_000) }
            if (worker?.isAlive == true) android.util.Log.w("AudioCapture", "Capture thread still running 1 s after stop; its last chunk is dropped")
        }
        record = null
        worker = null
        return synchronized(pcm) {
            handedOver = true
            pcm.take()
        }
    }

    // Set once stop() has taken the recording; guarded by the pcm monitor.
    private var handedOver = false

    /**
     * The recording so far. Unlike ByteArrayOutputStream (whose reset() keeps
     * the whole backing array), [take] hands the bytes over and drops the
     * storage, so a stopped capture that is still referenced while the audio
     * is decoded does not hold a second copy of a long recording. Grows by
     * half, never past the size cap.
     */
    private class PcmBuffer(
        initial: Int,
        private val cap: Int,
    ) {
        private var data = ByteArray(minOf(initial, cap))
        private var count = 0

        fun size(): Int = count

        fun write(
            src: ByteArray,
            off: Int,
            len: Int,
        ) {
            val need = count + len
            if (need > data.size) data = data.copyOf(minOf(maxOf(need, data.size + data.size / 2), maxOf(cap, need)))
            System.arraycopy(src, off, data, count, len)
            count = need
        }

        fun take(): ByteArray {
            val out = if (count == data.size) data else data.copyOf(count)
            data = ByteArray(0)
            count = 0
            return out
        }
    }

    /**
     * Discards the recording without returning it. Callers are on the main
     * thread (a hold on the bubble, a shutdown), and stop() waits up to a
     * second for the capture thread, so the stop runs on a worker; the
     * microphone is released within milliseconds either way.
     */
    fun discard() {
        running = false
        Workers.run("verbatide-capture") { stop() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BYTES_PER_SECOND = SAMPLE_RATE * 2

        /**
         * Below this, in the loudest 100 ms of a recording, nothing was said:
         * a muted or covered mic reads around -70 to -90 dBFS and a quiet room
         * around -60 to -50. The bar sits low on purpose: refusing a quiet
         * speaker's dictation is worse than sending one recording of silence.
         */
        const val SILENCE_DBFS = -55.0

        /** Level of the loudest 100 ms window of 16-bit little-endian PCM, in dBFS (-120 for digital silence). */
        fun loudestWindowDb(pcm: ByteArray): Double {
            val window = SAMPLE_RATE / 10
            val samples = pcm.size / 2
            if (samples == 0) return -120.0
            var best = 0.0
            var start = 0
            while (start < samples) {
                val end = minOf(start + window, samples)
                var sum = 0.0
                for (i in start until end) {
                    val s = ((pcm[i * 2 + 1].toInt() shl 8) or (pcm[i * 2].toInt() and 0xFF)).toShort().toDouble()
                    sum += s * s
                }
                best = maxOf(best, sum / (end - start))
                start = end
            }
            val rms = sqrt(best) / 32768.0
            return if (rms <= 0.0) -120.0 else 20 * kotlin.math.log10(rms)
        }

        /** False for a recording with no sound in it (muted or covered mic, an accidental tap). */
        fun hasSound(pcm: ByteArray): Boolean = loudestWindowDb(pcm) >= SILENCE_DBFS

        /** RMS of a 16-bit little-endian buffer mapped to 0..1 on a rough dB curve. */
        internal fun level(
            buf: ByteArray,
            n: Int,
        ): Float {
            val samples = n / 2
            if (samples == 0) return 0f
            var sum = 0.0
            for (i in 0 until samples) {
                val s = ((buf[i * 2 + 1].toInt() shl 8) or (buf[i * 2].toInt() and 0xFF)).toShort().toDouble()
                sum += s * s
            }
            val rms = sqrt(sum / samples) / 32768.0
            if (rms <= 0.0) return 0f
            // -50 dBFS (quiet room) .. -10 dBFS (loud speech) -> 0..1
            val db = 20 * kotlin.math.log10(rms)
            return ((db + 50) / 40).toFloat().coerceIn(0f, 1f)
        }
    }
}
