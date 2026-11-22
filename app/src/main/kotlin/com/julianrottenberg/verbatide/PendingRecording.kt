package com.julianrottenberg.verbatide

import android.content.Context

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

    /** The dictation (attempt token) the current handle belongs to. Tokens only grow. */
    private var owner: Long = Long.MIN_VALUE

    /** Takes the handle: the caller now owns the file and its in-flight mark. */
    @Synchronized
    private fun detach(): String? {
        val old = id
        id = null
        durMs = 0
        owner = Long.MIN_VALUE
        return old
    }

    /**
     * Deletes the kept file of a dictation that will get no history entry (it
     * was cancelled, silent, a command, or superseded). With [owner], only
     * that dictation's file: a slow stage of an old dictation that notices it
     * is stale must not delete the audio of the one now running. The handle
     * is taken at once; the disk work happens on a worker thread.
     */
    override fun discard(owner: Long?) {
        val old =
            synchronized(this) {
                if (owner != null && owner != this.owner) return
                detach()
            } ?: return
        deleteLater(old)
    }

    private fun deleteLater(id: String) {
        Workers.run("verbatide-history") {
            RecordingStore.delete(ctx, id)
            RecordingStore.releaseInFlight(id)
        }
    }

    /** True when this dictation's audio should be kept. */
    override fun wanted(): Boolean {
        val p = AppPrefs.of(ctx)
        return RecordingStore.enabled(p) && HistoryManager.enabled(p)
    }

    /**
     * Writes [pcm], with its WAV header, for dictation [owner] when the user
     * opted into keeping audio. The id is only published once the write worked,
     * and never over the handle of a newer dictation: a stale save deletes its
     * own file.
     */
    override fun save(
        pcm: ByteArray,
        owner: Long,
    ) {
        val p = AppPrefs.of(ctx)
        if (!RecordingStore.enabled(p) || !HistoryManager.enabled(p)) return
        keep(pcm, owner, sealedOnly = false)
    }

    /**
     * With Keep recordings off, a failed dictation's audio is still kept, so
     * it can be retried from History: encrypted only (never plain on a phone
     * without a working key store), and only while History is on. The entry
     * that takes it says when it goes ([HistoryEntry.audioUntil]).
     */
    override fun keepForRetry(
        pcm: ByteArray,
        owner: Long,
    ): Boolean {
        val p = AppPrefs.of(ctx)
        if (RecordingStore.enabled(p) || !HistoryManager.enabled(p)) return false
        return keep(pcm, owner, sealedOnly = true)
    }

    /** Writes the file and takes the handle for dictation [owner]. True when this dictation now holds kept audio. */
    private fun keep(
        pcm: ByteArray,
        owner: Long,
        sealedOnly: Boolean,
    ): Boolean {
        val newId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}"
        // Marked before the write: a prune running meanwhile (another entry's
        // retention) must not delete the file before an entry owns it.
        RecordingStore.registerInFlight(newId)
        if (RecordingStore.savePcm(ctx, newId, pcm, sealedOnly) == null) {
            RecordingStore.releaseInFlight(newId)
            return false
        }
        val superseded =
            synchronized(this) {
                if (this.owner > owner) {
                    true
                } else {
                    // An older handle still held here was never claimed by an entry.
                    id?.takeIf { this.owner < owner }?.let { deleteLater(it) }
                    id = newId
                    durMs = pcm.size / 32
                    this.owner = owner
                    false
                }
            }
        if (superseded) deleteLater(newId)
        return !superseded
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
        val kept = id?.takeIf { RecordingStore.exists(ctx, it) }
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

    override fun historyEpoch(): Long = HistoryManager.epoch()

    /**
     * Appends [e] on a worker thread (one line added to the history file),
     * handing the audio over to it. Not written when history was cleared
     * since [epoch].
     */
    override fun record(
        e: HistoryEntry,
        epoch: Long,
        owner: Long,
    ) {
        // Hand the file reference over before the write: the entry owns it even
        // if the append happens on another thread. It stays marked in flight
        // (since save) until the entry is on disk. Only this dictation's file:
        // when a newer dictation holds the handle by now, the entry goes in
        // without audio (its own file was discarded when the newer one began).
        val kept =
            synchronized(this) {
                if (this.owner != owner) null else detach()
            }
        val entry = if (kept == null && e.recording.isNotBlank()) e.copy(recording = "", durMs = 0) else e
        Workers.run("verbatide-history") {
            val written = HistoryManager.append(ctx, entry, epoch)
            if (written) CloudBackup.maybeAutoBackup(ctx)
            if (kept != null) {
                // No entry (history off, or cleared since this dictation began):
                // nothing would ever reference the audio, so it goes now.
                if (!written) RecordingStore.delete(ctx, kept)
                RecordingStore.releaseInFlight(kept)
            }
        }
    }
}
