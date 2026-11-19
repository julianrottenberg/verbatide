package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * One dictation in the history (JSON Lines, see [HistoryManager]).
 *
 * Defaults: enabled, 50 MB cap OR 90 days, whichever fires first; oldest
 * entries are dropped. The user can set max MB (0 = unlimited) and max days
 * (0 = keep forever) independently, plus clear-all. Stored at
 * filesDir/transcription_history.json; search runs over the loaded entries,
 * which is enough at these caps, so there is no database.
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
}

object HistoryManager {
    const val KEY_HISTORY_ENABLED = "history_enabled"
    const val KEY_HISTORY_MAX_MB = "history_max_mb"
    const val KEY_HISTORY_MAX_DAYS = "history_max_days"
    const val DEF_HISTORY_ENABLED = true
    const val DEF_MAX_MB = 50
    const val DEF_MAX_DAYS = 90

    // The name predates the JSON Lines format; kept so upgrades find the file.
    private const val FILENAME = "transcription_history.json"
    private const val KEY_COMPACTED_AT = "history_compacted_at"
    private const val COMPACT_INTERVAL_MS = 12 * 3600_000L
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

    /**
     * Bumped by [clear]. A dictation notes it when it starts; its entry is
     * written only if no "Delete all" happened in between, so a dictation
     * that was still in flight cannot bring a deleted history back.
     */
    private val epoch = java.util.concurrent.atomic.AtomicLong(0)

    fun epoch(): Long = epoch.get()

    /**
     * Appends [entry]. False when nothing was written: history is off, the
     * history was cleared since [startEpoch], or storage failed. The caller
     * then owns the entry's kept recording and must delete it.
     */
    fun append(
        ctx: Context,
        entry: HistoryEntry,
        startEpoch: Long? = null,
    ): Boolean {
        val prefs = AppPrefs.of(ctx)
        if (!enabled(prefs)) return false
        synchronized(this) {
            if (startEpoch != null && startEpoch != epoch.get()) return false
            val store = HistoryStore(historyFile(ctx), prefs)
            val result = store.append(entry)
            if (result == null) {
                LogStore.add("history", "Couldn't save a dictation to history (storage error)")
                return false
            }
            // Prune recordings only against what is actually on disk. A plain
            // append doesn't read the file; it is read only when recordings
            // are over their cap.
            syncAudio(ctx, prefs, result.kept) { store.load() }
            return true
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
            epoch.incrementAndGet()
            try {
                // Not just the main file: the corrupt sidecar is a full copy of
                // every transcript, and the temp file may hold the last few.
                filesFor(historyFile(ctx)).forEach { it.delete() }
                RecordingStore.clear(ctx)
            } catch (_: Exception) {
            }
        }
    }

    /** Number of entries; counts lines without parsing them (JSON Lines), or parses the old array format. */
    fun count(ctx: Context): Int =
        synchronized(this) {
            try {
                HistoryStore(historyFile(ctx)).count()
            } catch (_: Exception) {
                0
            }
        }

    /** The newest entry with text, read from the end of the file without loading the rest. */
    fun latest(ctx: Context): HistoryEntry? =
        synchronized(this) {
            try {
                HistoryStore(historyFile(ctx)).latest()
            } catch (_: Exception) {
                null
            }
        }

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
        compacted: List<HistoryEntry>?,
        load: () -> List<HistoryEntry>,
    ) {
        val files = RecordingStore.count(ctx)
        if (!RecordingStore.enabled(prefs)) {
            if (files > 0) RecordingStore.clear(ctx)
            return
        }
        // Orphans appear only when retention dropped entries (compacted) or
        // when there are more files than the cap; otherwise nothing to do and
        // the history file isn't read at all.
        if (files == 0 || (compacted == null && files <= RecordingStore.maxFiles(prefs))) return
        val ids = (compacted ?: load()).mapNotNull { it.recording.takeIf { id -> id.isNotBlank() } }
        RecordingStore.prune(ctx, ids, RecordingStore.maxFiles(prefs))
    }

    /**
     * The history file: one JSON object per line (JSON Lines), oldest first.
     *
     * Appending a dictation writes one line instead of rewriting the whole
     * file, so the cost no longer grows with the size of the history. The
     * whole file is rewritten only when it has to be: retention (size cap or
     * age, the age check at most twice a day), a delete, a replace, or the
     * one-time conversion of the old single-JSON-array format. A damaged line
     * (a write cut off by a crash) costs that line only, not the whole file;
     * damaged lines are kept in the `.corrupt` sidecar.
     *
     * Order is still a contract: retention drops from the front, so every
     * rewrite goes through [rewrite], which sorts ascending.
     */
    internal class HistoryStore(
        private val file: File,
        private val prefs: SharedPreferences? = null,
    ) {
        /** Result of an append: [kept] is set when retention rewrote the file. */
        data class Appended(
            val kept: List<HistoryEntry>?,
        )

        /** Appends one entry; null if it could not be written. */
        fun append(
            entry: HistoryEntry,
            now: Long = System.currentTimeMillis(),
            maxBytes: Long = (prefs?.getInt(KEY_HISTORY_MAX_MB, DEF_MAX_MB) ?: DEF_MAX_MB) * 1024L * 1024L,
            maxDays: Int = prefs?.getInt(KEY_HISTORY_MAX_DAYS, DEF_MAX_DAYS) ?: DEF_MAX_DAYS,
        ): Appended? {
            synchronized(this) {
                val legacy = isLegacyArray()
                if (!legacy && !appendLine(entry)) return null
                val ageDue = maxDays > 0 && now - lastCompactedAt() > COMPACT_INTERVAL_MS
                val sizeDue = maxBytes > 0 && file.length() > maxBytes
                if (!legacy && !ageDue && !sizeDue) return Appended(kept = null)
                val all = readOldestFirst() + if (legacy) listOf(entry) else emptyList()
                val kept = retain(all, now, maxBytes, maxDays)
                if (!rewrite(kept)) return null
                prefs?.edit()?.putLong(KEY_COMPACTED_AT, now)?.apply()
                return Appended(kept)
            }
        }

        fun load(): List<HistoryEntry> = readOldestFirst().sortedByDescending { it.ts }

        fun count(): Int {
            if (!file.isFile) return 0
            if (isLegacyArray()) return readOldestFirst().size
            return file.bufferedReader().useLines { lines -> lines.count { it.isNotBlank() } }
        }

        /**
         * The newest entry with text. Lines are appended in time order, so the
         * file is scanned backwards in blocks and parsing stops at the first
         * match: Home shows the last dictation without reading 50 MB.
         */
        fun latest(): HistoryEntry? {
            if (!file.isFile || file.length() == 0L) return null
            if (isLegacyArray()) return load().firstOrNull { it.text.isNotBlank() }
            java.io.RandomAccessFile(file, "r").use { raf ->
                var pos = raf.length()
                var carry = ByteArray(0)
                val block = 64 * 1024
                while (pos > 0) {
                    val start = maxOf(0L, pos - block)
                    val buf = ByteArray((pos - start).toInt())
                    raf.seek(start)
                    raf.readFully(buf)
                    val chunk = buf + carry
                    // Everything before the first newline may be a partial line;
                    // keep it for the next (earlier) block unless at file start.
                    val firstNl = if (start == 0L) -1 else chunk.indexOf('\n'.code.toByte())
                    val complete = if (firstNl < 0) chunk else chunk.copyOfRange(firstNl + 1, chunk.size)
                    carry = if (firstNl < 0) ByteArray(0) else chunk.copyOfRange(0, firstNl)
                    val lines = String(complete, Charsets.UTF_8).split('\n').filter { it.isNotBlank() }
                    for (line in lines.asReversed()) {
                        val e = runCatching { fromJson(JSONObject(line)) }.getOrNull() ?: continue
                        if (e.text.isNotBlank()) return e
                    }
                    pos = start
                }
            }
            return null
        }

        /** The removed entries, or null if the file could not be written. */
        fun removeByTs(ts: Long): List<HistoryEntry>? {
            synchronized(this) {
                val all = readOldestFirst()
                val removed = all.filter { it.ts == ts }
                if (removed.isEmpty()) return removed
                return if (rewrite(all.filter { it.ts != ts })) removed else null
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
                return rewrite(all.filter { it.ts != ts } + entry)
            }
        }

        fun clear() {
            synchronized(this) { filesFor(file).forEach { it.delete() } }
        }

        /** Age and size retention; drops from the oldest end. */
        private fun retain(
            entries: List<HistoryEntry>,
            now: Long,
            maxBytes: Long,
            maxDays: Int,
        ): List<HistoryEntry> {
            val cutoff = if (maxDays > 0) now - maxDays * 24L * 3600_000L else Long.MIN_VALUE
            var kept = entries.filter { it.ts >= cutoff }.sortedBy { it.ts }
            if (maxBytes > 0) {
                // Trim to 90% of the cap, not just under it: trimming to the
                // cap left the file one dictation short of it, so every later
                // dictation rewrote the whole file again.
                val target = maxBytes * 9 / 10
                var total = kept.sumOf { sizeOf(it) }
                var drop = 0
                while (total > target && drop < kept.size) {
                    total -= sizeOf(kept[drop])
                    drop++
                }
                kept = kept.drop(drop)
            }
            return kept
        }

        private fun lastCompactedAt(): Long = prefs?.getLong(KEY_COMPACTED_AT, 0L) ?: 0L

        // Bytes on disk (UTF-8), to compare with the file length and the cap;
        // counting characters undercounted every non-ASCII transcript.
        private fun sizeOf(e: HistoryEntry): Long = toJson(e).toString().toByteArray(Charsets.UTF_8).size + 1L

        private fun isLegacyArray(): Boolean {
            if (!file.isFile || file.length() == 0L) return false
            return file.bufferedReader().use { r ->
                var c = r.read()
                while (c != -1 && Character.isWhitespace(c)) c = r.read()
                c == '['.code
            }
        }

        private fun appendLine(entry: HistoryEntry): Boolean =
            try {
                // A write cut off by a crash leaves a last line without its
                // newline; start on a fresh line so only that line is damaged.
                val needsBreak = file.length() > 0 && java.io.RandomAccessFile(file, "r").use { f ->
                    f.seek(f.length() - 1)
                    f.read() != '\n'.code
                }
                FileOutputStream(file, true).bufferedWriter().use {
                    if (needsBreak) it.write("\n")
                    it.write(toJson(entry).toString() + "\n")
                }
                true
            } catch (_: Exception) {
                false
            }

        private fun readOldestFirst(): List<HistoryEntry> {
            if (!file.exists() || file.length() == 0L) return emptyList()
            if (isLegacyArray()) {
                // The pre-JSON-Lines format: one array. Converted on the next write.
                return try {
                    val arr = JSONArray(file.readText())
                    (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }.sortedBy { it.ts }
                } catch (_: Exception) {
                    // Unparseable as a whole: move it aside rather than let the
                    // next write replace every dictation with nothing.
                    runCatching { file.renameTo(File(file.parentFile, file.name + CORRUPT_SUFFIX)) }
                    emptyList()
                }
            }
            // Line by line: the file can be tens of MB, and holding it as one
            // String next to the parsed entries doubled the memory a load
            // needed.
            val good = ArrayList<HistoryEntry>()
            val bad = ArrayList<String>()
            try {
                file.bufferedReader().useLines { lines ->
                    lines.filter { it.isNotBlank() }.forEach { line ->
                        runCatching { good += fromJson(JSONObject(line)) }.onFailure { bad += line }
                    }
                }
            } catch (_: Exception) {
                return emptyList()
            }
            if (bad.isNotEmpty()) {
                // Keep what could not be read, then drop it from the main file.
                runCatching {
                    File(file.parentFile, file.name + CORRUPT_SUFFIX).appendText(bad.joinToString("\n", postfix = "\n"))
                }
                rewrite(good)
            }
            good.sortBy { it.ts }
            return good
        }

        /** Whole-file rewrite via a temp file, oldest first. True on success. */
        private fun rewrite(entries: List<HistoryEntry>): Boolean {
            val tmp = File(file.parentFile, file.name + TEMP_SUFFIX)
            return try {
                tmp.bufferedWriter().use { w ->
                    entries.sortedBy { it.ts }.forEach { w.write(toJson(it).toString()); w.write("\n") }
                }
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                true
            } catch (_: Exception) {
                tmp.delete()
                false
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
