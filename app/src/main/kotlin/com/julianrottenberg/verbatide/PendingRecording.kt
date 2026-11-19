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
) : RecordingSink {
    @Volatile override var id: String? = null
        private set

    @Volatile private var durMs: Int = 0

    /** Takes the handle: the caller now owns the file and its in-flight mark. */
    private fun detach(): String? {
        val old = id
        id = null
        durMs = 0
        return old
    }

    /**
     * Deletes the kept file of a dictation that will get no history entry (it
     * was cancelled, silent, a command, or superseded). The handle is taken at
     * once, so a later dictation's file is never the one deleted; the disk
     * work happens on a worker thread.
     */
    override fun discard() {
        val old = detach() ?: return
        thread(name = "verbatide-history") {
            RecordingStore.delete(ctx, old)
            RecordingStore.releaseInFlight(old)
        }
    }

    /** True when this dictation's audio should be kept (so it is worth encoding a WAV for it). */
    override fun wanted(): Boolean {
        val p = AppPrefs.of(ctx)
        return RecordingStore.enabled(p) && HistoryManager.enabled(p)
    }

    /** Writes [wav] when the user opted into keeping audio. The id is only published once the write worked. */
    override fun save(wav: ByteArray) {
        val p = AppPrefs.of(ctx)
        if (!RecordingStore.enabled(p) || !HistoryManager.enabled(p)) return
        val newId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}"
        // Marked before the write: a prune running meanwhile (another entry's
        // retention) must not delete the file before an entry owns it.
        RecordingStore.registerInFlight(newId)
        if (RecordingStore.save(ctx, newId, wav) == null) {
            RecordingStore.releaseInFlight(newId)
            return
        }
        id = newId
        durMs = (wav.size - 44).coerceAtLeast(0) / 32
    }

    /** A history record for one dictation; the timestamp is set on delivery. Checks the file on disk. */
    override fun entry(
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
    override fun record(e: HistoryEntry) {
        // Hand the file reference over before the write: the entry owns it even
        // if the append happens on another thread. It stays marked in flight
        // (since save) until the entry is on disk.
        val kept = detach()
        thread(name = "verbatide-history") {
            HistoryManager.append(ctx, e)
            if (kept != null) RecordingStore.releaseInFlight(kept)
        }
    }
}
