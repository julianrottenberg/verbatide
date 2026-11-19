package com.julianrottenberg.verbatide

import android.content.Context
import kotlin.concurrent.thread

/**
 * The audio kept for the dictation in flight (if the user opted in) and the
 * history entry that takes it over. Written from a worker thread and read from
 * callbacks, hence volatile. All disk work here must stay off the main thread.
 */
class PendingRecording(
    private val ctx: Context,
) {
    @Volatile var id: String? = null
        private set

    @Volatile private var durMs: Int = 0

    /** A dictation that never reaches the cloud must not inherit the previous one's audio handle. */
    fun clear() {
        id = null
        durMs = 0
    }

    /** Deletes the kept file: the utterance turned out to be a command, not dictation. */
    fun discard() {
        id?.let { RecordingStore.delete(ctx, it) }
        id = null
    }

    /** True when this dictation's audio should be kept (so it is worth encoding a WAV for it). */
    fun wanted(): Boolean {
        val p = AppPrefs.of(ctx)
        return RecordingStore.enabled(p) && HistoryManager.enabled(p)
    }

    /** Writes [wav] when the user opted into keeping audio. The id is only published once the write worked. */
    fun save(wav: ByteArray) {
        val p = AppPrefs.of(ctx)
        if (!RecordingStore.enabled(p) || !HistoryManager.enabled(p)) return
        val newId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}"
        if (RecordingStore.save(ctx, newId, wav) == null) return
        id = newId
        durMs = (wav.size - 44).coerceAtLeast(0) / 32
    }

    /** A history record for one dictation; the timestamp is set on delivery. Checks the file on disk. */
    fun entry(
        text: String,
        provider: String,
        model: String,
        languageHint: String?,
        fallbackDepth: Int,
        sttMs: Long,
    ): HistoryEntry {
        val kept = id?.takeIf { RecordingStore.fileFor(ctx, it).isFile }
        return HistoryEntry(
            ts = System.currentTimeMillis(),
            text = text,
            provider = provider,
            lang = languageHint,
            model = model,
            fallbackDepth = fallbackDepth,
            sttMs = sttMs,
            recording = kept ?: "",
            durMs = if (kept != null) durMs else 0,
        )
    }

    /** Appends [e] on a worker thread (a full read + rewrite of the history file), handing the audio over to it. */
    fun record(e: HistoryEntry) {
        // Hand the file reference over before the write: the entry owns it even
        // if the append happens on another thread.
        val kept = id
        if (kept != null) {
            RecordingStore.registerInFlight(kept)
            clear()
        }
        thread(name = "verbatide-history") {
            HistoryManager.append(ctx, e)
            if (kept != null) RecordingStore.releaseInFlight(kept)
        }
    }
}
