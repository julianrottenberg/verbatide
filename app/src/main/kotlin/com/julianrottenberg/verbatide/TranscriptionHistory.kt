package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Append-only JSON transcript history.
 *
 * Defaults: enabled, 50 MB cap OR 90 days, whichever fires first; oldest
 * entries are dropped. User can set max MB (0=unlimited) and max days
 * (0=keep forever) independently, plus clear-all.
 *
 * Stored at filesDir/transcription_history.json — shared prefs stay light.
 * TODO: migrate to Room if you need query/indexing.
 */
data class HistoryEntry(
    val ts: Long,
    val text: String,
    val provider: String,
    val lang: String? = null,
    /** STT model that produced [text]. */
    val model: String = "",
    /** 0 = the primary provider answered; N = the (N+1)th entry of the chain. */
    val fallbackDepth: Int = 0,
    /** True when a cleanup pass ran and [text] is its output. */
    val cleaned: Boolean = false,
    val cleanupProvider: String = "",
    val cleanupModel: String = "",
    val reasoning: String = "",
    /** Wall-clock milliseconds per stage; 0 when the stage did not run. */
    val sttMs: Long = 0,
    val cleanupMs: Long = 0,
    /** Raw STT output, kept only when cleanup replaced it, so a better cleanup can be re-run. */
    val rawText: String = "",
    /** Why the pipeline degraded (timeout, quota, cleanup failed). Blank on success. */
    val failure: String = "",
    /** Identifier of the saved WAV under filesDir/recordings, blank when audio was not kept. */
    val recording: String = "",
    /** Audio length in milliseconds, so re-transcription does not re-parse the WAV. */
    val durMs: Int = 0,
) {
    /** One-line summary used under the timestamp in the history list. */
    fun summarize(): String {
        val stt =
            buildString {
                append(provider.ifBlank { "unknown" })
                if (model.isNotBlank()) append(" · ").append(model)
                if (fallbackDepth > 0) append(" (fallback #").append(fallbackDepth).append(")")
            }
        val parts = mutableListOf(stt)
        if (cleaned) {
            parts += "cleaned by " + cleanupProvider.ifBlank { "?" } +
                (if (cleanupModel.isNotBlank()) " · $cleanupModel" else "") +
                (if (reasoning.isNotBlank()) " · $reasoning" else "")
        }
        if (failure.isNotBlank()) parts += "⚠︎ $failure"
        if (recording.isNotBlank()) parts += "audio kept"
        if (sttMs > 0) parts += "${sttMs / 1000.0}s stt"
        if (cleanupMs > 0) parts += "${cleanupMs / 1000.0}s cleanup"
        lang?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.joinToString(" · ")
    }

    companion object {
        /** Compact age for list rows and the activity log ("3m ago"). */
        fun age(
            ts: Long,
            now: Long = System.currentTimeMillis(),
        ): String {
            val s = ((now - ts) / 1000).coerceAtLeast(0)
            return when {
                s < 60 -> "${s}s ago"
                s < 3600 -> "${s / 60}m ago"
                s < 86_400 -> "${s / 3600}h ago"
                else -> "${s / 86_400}d ago"
            }
        }
    }
}

object HistoryManager {
    const val KEY_HISTORY_ENABLED = "history_enabled"
    const val KEY_HISTORY_MAX_MB = "history_max_mb"
    const val KEY_HISTORY_MAX_DAYS = "history_max_days"
    const val DEF_HISTORY_ENABLED = true
    const val DEF_MAX_MB = 50
    const val DEF_MAX_DAYS = 90

    private const val FILENAME = "transcription_history.json"
    private const val CORRUPT_SUFFIX = ".corrupt"
    private const val TEMP_SUFFIX = ".tmp"

    fun historyFile(ctx: Context): File = File(ctx.filesDir, FILENAME)

    /**
     * Every file this feature may create. Clear and the backup rules must use
     * this list instead of guessing: a `.corrupt` sidecar that nobody deletes
     * keeps the transcripts the user just asked to wipe.
     */
    fun files(ctx: Context): List<File> = filesFor(historyFile(ctx))

    internal fun filesFor(main: File): List<File> =
        listOf(
            main,
            File(main.parentFile, main.name + CORRUPT_SUFFIX),
            File(main.parentFile, main.name + TEMP_SUFFIX),
        )

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_HISTORY_ENABLED, DEF_HISTORY_ENABLED)

    fun append(
        ctx: Context,
        entry: HistoryEntry,
    ) {
        val prefs = ctx.getSharedPreferences("phonewhisper", Context.MODE_PRIVATE)
        if (!enabled(prefs)) return
        synchronized(this) {
            // Prune recordings only against what is actually on disk: if the
            // write failed, the old list is still the truth.
            val kept = HistoryStore(historyFile(ctx), prefs).append(entry)
            if (kept == null) {
                LogStore.add("history", "Couldn't save a dictation to history (storage error)")
                return
            }
            syncAudio(ctx, prefs, kept)
        }
    }

    /** Newest first. The on-disk order is the opposite; see [HistoryStore]. */
    fun load(ctx: Context): List<HistoryEntry> =
        synchronized(this) {
            try {
                HistoryStore(historyFile(ctx)).load()
            } catch (_: Exception) {
                emptyList()
            }
        }

    fun clear(ctx: Context) {
        // Same monitor as append/replace/remove: a clear that races an append used
        // to leave the file deleted but the audio referenced (or vice versa).
        synchronized(this) {
            try {
                // Not just the main file: the corrupt sidecar is a full copy of
                // every transcript, and the temp file may hold the last few.
                filesFor(historyFile(ctx)).forEach { it.delete() }
                RecordingStore.clear(ctx)
            } catch (_: Exception) {
            }
        }
    }

    fun count(ctx: Context): Int = load(ctx).size

    fun bytesUsed(ctx: Context): Long =
        try {
            historyFile(ctx).length()
        } catch (_: Exception) {
            0L
        }

    fun removeByTs(
        ctx: Context,
        ts: Long,
    ) {
        synchronized(this) {
            // JSON first: if the write fails the entry stays and so must its audio.
            val removed = HistoryStore(historyFile(ctx)).removeByTs(ts) ?: return
            removed.forEach { RecordingStore.delete(ctx, it.recording) }
        }
    }

    /**
     * Replaces the entry whose timestamp matches [ts], used after a re-run
     * cleanup or re-transcription. Returns false and writes nothing when the
     * entry is gone: a redo that finishes after the user deleted the entry or
     * cleared history must not bring it back.
     */
    fun replace(
        ctx: Context,
        ts: Long,
        entry: HistoryEntry,
    ): Boolean =
        synchronized(this) {
            HistoryStore(historyFile(ctx)).replace(ts, entry)
        }

    /**
     * Keeps the audio directory in sync with the entries that survived retention.
     * Runs on every append: retention may have dropped entries whose WAVs are now
     * orphans, and a user who turned audio off expects the files gone.
     */
    private fun syncAudio(
        ctx: Context,
        prefs: SharedPreferences,
        entries: List<HistoryEntry>,
    ) {
        if (!RecordingStore.enabled(prefs)) {
            if (RecordingStore.count(ctx) > 0) RecordingStore.clear(ctx)
            return
        }
        val ids = entries.mapNotNull { it.recording.takeIf { id -> id.isNotBlank() } }
        RecordingStore.prune(ctx, ids, RecordingStore.maxFiles(prefs))
    }

    /**
     * The JSON file, always stored oldest-first by timestamp.
     *
     * That order is the contract, not an accident: append trims from the front to
     * drop the oldest entry, so a file written newest-first (which removeByTs
     * used to do via load()) made the next over-cap append throw away the newest
     * dictations. Every writer goes through [write], which sorts ascending.
     */
    internal class HistoryStore(
        private val file: File,
        private val prefs: SharedPreferences? = null,
    ) {
        /** Appends one entry, applies retention, and returns what survived, or null if the write failed. */
        fun append(
            entry: HistoryEntry,
            now: Long = System.currentTimeMillis(),
            maxBytes: Long = (prefs?.getInt(KEY_HISTORY_MAX_MB, DEF_MAX_MB) ?: DEF_MAX_MB) * 1024L * 1024L,
            maxDays: Int = prefs?.getInt(KEY_HISTORY_MAX_DAYS, DEF_MAX_DAYS) ?: DEF_MAX_DAYS,
        ): List<HistoryEntry>? {
            synchronized(this) {
                val cutoff = if (maxDays > 0) now - maxDays * 24L * 3600_000L else Long.MIN_VALUE
                var kept = (readOldestFirst() + entry).filter { it.ts >= cutoff }.sortedBy { it.ts }
                if (maxBytes > 0) {
                    var total = kept.sumOf { sizeOf(it) }
                    var drop = 0
                    // Oldest first, so the byte budget eats the front of the list.
                    while (total > maxBytes && drop < kept.size) {
                        total -= sizeOf(kept[drop])
                        drop++
                    }
                    kept = kept.drop(drop)
                }
                return if (write(kept)) kept else null
            }
        }

        fun load(): List<HistoryEntry> = readOldestFirst().sortedByDescending { it.ts }

        /** The removed entries, or null if the file could not be written. */
        fun removeByTs(ts: Long): List<HistoryEntry>? {
            synchronized(this) {
                val all = readOldestFirst()
                val removed = all.filter { it.ts == ts }
                if (removed.isEmpty()) return removed
                return if (write(all.filter { it.ts != ts })) removed else null
            }
        }

        /** True when an entry with [ts] existed and was replaced. */
        fun replace(
            ts: Long,
            entry: HistoryEntry,
        ): Boolean {
            synchronized(this) {
                val all = readOldestFirst()
                if (all.none { it.ts == ts }) return false
                return write(all.filter { it.ts != ts } + entry)
            }
        }

        fun clear() {
            synchronized(this) { filesFor(file).forEach { it.delete() } }
        }

        private fun sizeOf(e: HistoryEntry): Long = toJson(e).toString().length + 2L

        private fun readOldestFirst(): List<HistoryEntry> {
            val arr = readArray()
            return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }.sortedBy { it.ts }
        }

        /** Whole-file rewrite via a temp file, sorted oldest-first. True on success. */
        private fun write(entries: List<HistoryEntry>): Boolean {
            val arr = JSONArray()
            entries.sortedBy { it.ts }.forEach { arr.put(toJson(it)) }
            val tmp = File(file.parentFile, file.name + TEMP_SUFFIX)
            return try {
                tmp.writeText(arr.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(arr.toString())
                    tmp.delete()
                }
                true
            } catch (_: Exception) {
                tmp.delete()
                false
            }
        }

        private fun readArray(): JSONArray {
            if (!file.exists()) return JSONArray()
            return try {
                JSONArray(file.readText())
            } catch (_: Exception) {
                // Unparseable (truncated write, hand-restored backup). Move it aside
                // first: returning an empty array means the next append rewrites the
                // file, which would silently destroy every dictation in it.
                runCatching {
                    file.renameTo(File(file.parentFile, file.name + CORRUPT_SUFFIX))
                }
                JSONArray()
            }
        }
    }

    private fun toJson(e: HistoryEntry): JSONObject =
        JSONObject().apply {
            put("ts", e.ts)
            put("text", e.text)
            put("provider", e.provider)
            if (e.lang?.isNotBlank() == true) put("lang", e.lang)
            if (e.model.isNotBlank()) put("model", e.model)
            if (e.fallbackDepth > 0) put("backup", e.fallbackDepth)
            if (e.cleaned) put("cleaned", true)
            if (e.cleanupProvider.isNotBlank()) put("cleanup_provider", e.cleanupProvider)
            if (e.cleanupModel.isNotBlank()) put("cleanup_model", e.cleanupModel)
            if (e.reasoning.isNotBlank()) put("reasoning", e.reasoning)
            if (e.sttMs > 0) put("stt_ms", e.sttMs)
            if (e.cleanupMs > 0) put("cleanup_ms", e.cleanupMs)
            if (e.rawText.isNotBlank()) put("raw_text", e.rawText)
            if (e.failure.isNotBlank()) put("failure", e.failure)
            if (e.recording.isNotBlank()) put("recording", e.recording)
            if (e.durMs > 0) put("dur_ms", e.durMs)
        }

    private fun fromJson(o: JSONObject): HistoryEntry =
        HistoryEntry(
            ts = o.optLong("ts", 0L),
            text = o.optString("text", ""),
            provider = o.optString("provider", ""),
            lang = o.optString("lang", "").takeIf { it.isNotBlank() },
            model = o.optString("model", ""),
            fallbackDepth = o.optInt("backup", 0),
            cleaned = o.optBoolean("cleaned", false),
            cleanupProvider = o.optString("cleanup_provider", ""),
            cleanupModel = o.optString("cleanup_model", ""),
            reasoning = o.optString("reasoning", ""),
            sttMs = o.optLong("stt_ms", 0L),
            cleanupMs = o.optLong("cleanup_ms", 0L),
            rawText = o.optString("raw_text", ""),
            failure = o.optString("failure", ""),
            recording = o.optString("recording", ""),
            durMs = o.optInt("dur_ms", 0),
        )
}
