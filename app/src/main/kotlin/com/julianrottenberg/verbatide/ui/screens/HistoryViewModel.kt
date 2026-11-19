package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import android.media.MediaPlayer
import androidx.annotation.StringRes
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.CleanupGuard
import com.julianrottenberg.verbatide.FailureText
import com.julianrottenberg.verbatide.uiStrings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingSource
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.RedoCleanup
import com.julianrottenberg.verbatide.RedoTranscribe
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.mainPrefs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class HistoryOperation {
    RETRANSCRIBE,
    CLEANUP,
}

internal data class HistoryDay(
    val date: LocalDate,
    val label: String,
    val entries: List<HistoryEntry>,
)

internal data class HistoryUiState(
    /** Entries loaded so far, newest first: the first pages of the file. */
    val entries: List<HistoryEntry> = emptyList(),
    /** What the list shows: [entries], or the search results while a search is active. */
    val visible: List<HistoryEntry> = emptyList(),
    val days: List<HistoryDay> = emptyList(),
    /** Every entry in the file, not just the loaded ones. */
    val totalCount: Int = 0,
    /** Lines read from the file so far; changes with every page, even one that added no entries. */
    val loadedLines: Int = 0,
    val hasMore: Boolean = false,
    val searchActive: Boolean = false,
    val searching: Boolean = false,
    val searchCapped: Boolean = false,
    val historyEnabled: Boolean = true,
    val isLoading: Boolean = true,
    val busyEntryTs: Long? = null,
    val busyOperation: HistoryOperation? = null,
    val playingRecordingId: String? = null,
) {
    val isBusy: Boolean get() = busyOperation != null
}

private data class HistorySnapshot(
    val entries: List<HistoryEntry> = emptyList(),
    val loadedLines: Int = 0,
    val hasMore: Boolean = false,
    val totalCount: Int = 0,
    val historyEnabled: Boolean = true,
    val isLoading: Boolean = true,
    val busyEntryTs: Long? = null,
    val busyOperation: HistoryOperation? = null,
    val playingRecordingId: String? = null,
)

private data class SearchSnapshot(
    val query: String = "",
    val results: List<HistoryEntry>? = null,
    val capped: Boolean = false,
)

/**
 * History opens with the newest page ([HistoryManager.PAGE_SIZE] entries) and
 * loads the next page when the list is scrolled to its end, so opening it
 * costs the same with a week of dictations as with a year. Search streams the
 * whole file in the background and keeps only the matches.
 */
@OptIn(FlowPreview::class)
internal class HistoryViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val snapshot = MutableStateFlow(HistorySnapshot())
    private val search = MutableStateFlow(SearchSnapshot())
    private val searchQuery = MutableStateFlow("")

    // Bumped whenever the stored history may have changed, so an active
    // search runs again and does not show a deleted or outdated entry.
    private val dataVersion = MutableStateFlow(0)
    private var reloadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    private fun str(
        @StringRes id: Int,
        vararg args: Any,
    ): String = getApplication<Application>().getString(id, *args)

    val uiState: StateFlow<HistoryUiState> =
        combine(snapshot, search) { current, found ->
            val searchActive = found.query.isNotEmpty()
            val visible = if (searchActive) found.results.orEmpty() else current.entries
            HistoryUiState(
                entries = current.entries,
                visible = visible,
                days = groupByDay(visible),
                totalCount = current.totalCount,
                loadedLines = current.loadedLines,
                hasMore = current.hasMore && !searchActive,
                searchActive = searchActive,
                searching = searchActive && found.results == null,
                searchCapped = searchActive && found.capped,
                historyEnabled = current.historyEnabled,
                isLoading = current.isLoading,
                busyEntryTs = current.busyEntryTs,
                busyOperation = current.busyOperation,
                playingRecordingId = current.playingRecordingId,
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUiState())

    init {
        reload()
        viewModelScope.launch {
            combine(
                searchQuery.debounce(200).map { it.trim() }.distinctUntilChanged(),
                dataVersion,
            ) { q, _ -> q }
                .collectLatest { q ->
                    if (q.isEmpty()) {
                        search.value = SearchSnapshot()
                        return@collectLatest
                    }
                    search.update { if (it.query == q) it else SearchSnapshot(query = q) }
                    val job = currentCoroutineContext().job
                    val found =
                        withContext(Dispatchers.IO) {
                            val context = getApplication<Application>()
                            val existing = RecordingStore.existingIds(context)
                            val result = HistoryManager.search(context, q) { job.isActive }
                            result.entries.map { it.withoutMissingAudio(existing) } to result.capped
                        }
                    search.value = SearchSnapshot(q, found.first, found.second)
                }
        }
    }

    fun setQuery(query: String) {
        searchQuery.value = query
    }

    // A reload asked for while one is running (a redo finished meanwhile)
    // runs once more afterwards, so the list never shows the older state.
    private var reloadAgain = false

    /**
     * Reads the newest entries again, as many lines as are loaded now (at least
     * one page), so returning to the screen or finishing a redo keeps the
     * scroll depth.
     */
    fun reload() {
        if (reloadJob?.isActive == true) {
            reloadAgain = true
            return
        }
        reloadAgain = false
        loadMoreJob?.cancel()
        val want = maxOf(HistoryManager.PAGE_SIZE, snapshot.value.loadedLines)
        reloadJob =
            viewModelScope.launch {
                val context = getApplication<Application>()
                val loaded =
                    withContext(Dispatchers.IO) {
                        // Retention also runs when nothing new is dictated.
                        HistoryManager.tidy(context)
                        val existing = RecordingStore.existingIds(context)
                        val page = HistoryManager.page(context, skip = 0, limit = want)
                        Loaded(
                            entries = page.entries.map { it.withoutMissingAudio(existing) }.sortedByDescending { it.ts },
                            lines = page.lines,
                            hasMore = page.hasMore,
                            total = HistoryManager.count(context),
                            enabled = HistoryManager.enabled(context.mainPrefs()),
                        )
                    }
                snapshot.update {
                    it.copy(
                        entries = loaded.entries,
                        loadedLines = loaded.lines,
                        hasMore = loaded.hasMore,
                        totalCount = loaded.total,
                        historyEnabled = loaded.enabled,
                        isLoading = false,
                    )
                }
                dataVersion.value++
            }.also { job ->
                job.invokeOnCompletion { if (reloadAgain) viewModelScope.launch { reload() } }
            }
    }

    /** Loads the next page; the list asks for it when its end comes into view. */
    fun loadMore() {
        val current = snapshot.value
        if (!current.hasMore || loadMoreJob?.isActive == true || reloadJob?.isActive == true) return
        loadMoreJob =
            viewModelScope.launch {
                val context = getApplication<Application>()
                val page =
                    withContext(Dispatchers.IO) {
                        val existing = RecordingStore.existingIds(context)
                        val p = HistoryManager.page(context, skip = current.loadedLines)
                        p.copy(entries = p.entries.map { it.withoutMissingAudio(existing) })
                    }
                snapshot.update { state ->
                    // A dictation saved since the last page shifts the window by
                    // one line, so the first entry here can be one already shown.
                    val known = state.entries.mapTo(HashSet()) { it.ts }
                    state.copy(
                        entries = (state.entries + page.entries.filter { it.ts !in known }).sortedByDescending { it.ts },
                        loadedLines = state.loadedLines + page.lines,
                        hasMore = page.hasMore,
                    )
                }
            }
    }

    private class Loaded(
        val entries: List<HistoryEntry>,
        val lines: Int,
        val hasMore: Boolean,
        val total: Int,
        val enabled: Boolean,
    )

    // Recordings pruned by the keep-at-most cap stay referenced in older
    // entries; drop those references so Play and Re-transcribe aren't offered
    // for files that are gone.
    private fun HistoryEntry.withoutMissingAudio(existing: Set<String>): HistoryEntry =
        if (recording.isNotBlank() && recording !in existing) copy(recording = "", durMs = 0) else this

    fun delete(entry: HistoryEntry) {
        stopPlayback()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { HistoryManager.removeByTs(getApplication(), entry.ts) }
            snapshot.update { state ->
                val wasLoaded = state.entries.any { it.ts == entry.ts }
                state.copy(
                    entries = state.entries.filterNot { it.ts == entry.ts },
                    loadedLines = if (wasLoaded) (state.loadedLines - 1).coerceAtLeast(0) else state.loadedLines,
                    totalCount = (state.totalCount - 1).coerceAtLeast(0),
                )
            }
            search.update { found -> found.copy(results = found.results?.filterNot { it.ts == entry.ts }) }
            _messages.emit(str(R.string.history_entry_deleted))
        }
    }

    fun clearAll() {
        stopPlayback()
        viewModelScope.launch {
            val cleared = withContext(Dispatchers.IO) { HistoryManager.clear(getApplication()) }
            if (!cleared) {
                // Show what is really left rather than an empty list.
                reload()
                _messages.emit(str(R.string.history_clear_failed))
                return@launch
            }
            snapshot.update { it.copy(entries = emptyList(), loadedLines = 0, hasMore = false, totalCount = 0) }
            dataVersion.value++
            _messages.emit(str(R.string.history_cleared))
        }
    }

    fun rerunCleanup(entry: HistoryEntry) {
        if (snapshot.value.isBusy()) return
        val source = entry.rawText.ifBlank { entry.text }
        if (source.isBlank()) return
        startOperation(entry, HistoryOperation.CLEANUP)
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) { RedoCleanup.runAsync(getApplication(), source) }
                val cleaned = outcome.text
                val prefs = getApplication<Application>().mainPrefs()
                val level = CleanupLevel.current(prefs)
                val guardOn = prefs.getBoolean(CleanupLevel.KEY_GUARD, CleanupLevel.DEF_GUARD)
                val verdict = cleaned?.let { CleanupGuard.check(source, it, level, hasTone = false) }
                if (cleaned.isNullOrBlank()) {
                    _messages.emit(str(R.string.history_cleanup_failed, SecurePrefs.redact(outcome.error ?: str(R.string.history_unknown_error))))
                } else if (guardOn && verdict is CleanupGuard.Verdict.Reject) {
                    // Same rule as live dictation: an answer that changed more
                    // than the level allows is not saved over the entry.
                    _messages.emit(
                        str(R.string.history_cleanup_kept, verdict.percent, getApplication<Application>().getString(level.titleRes)),
                    )
                } else {
                    val updated =
                        entry.copy(
                            text = cleaned,
                            rawText = source,
                            cleaned = true,
                            cleanupProvider = outcome.provider,
                            cleanupModel = outcome.model,
                            reasoning = outcome.reasoning,
                            cleanupMs = outcome.elapsedMs,
                            failure = "",
                        )
                    val saved = withContext(Dispatchers.IO) { HistoryManager.replace(getApplication(), entry.ts, updated) }
                    _messages.emit(
                        if (saved) str(R.string.history_cleaned_with, providerLabel(getApplication<Application>().resources, outcome.provider)) else str(R.string.history_entry_gone),
                    )
                }
            } catch (error: Exception) {
                _messages.emit(str(R.string.history_cleanup_failed, FailureText.forUser(error.message, getApplication<Application>().uiStrings())))
            } finally {
                finishOperation()
            }
        }
    }

    fun retranscribe(entry: HistoryEntry) {
        if (snapshot.value.isBusy() || entry.recording.isBlank()) return
        startOperation(entry, HistoryOperation.RETRANSCRIBE)
        viewModelScope.launch {
            try {
                val wav = withContext(Dispatchers.IO) { RecordingStore.read(getApplication(), entry.recording) }
                if (wav == null || wav.isEmpty()) {
                    _messages.emit(str(R.string.history_recording_missing))
                    return@launch
                }
                val outcome = withContext(Dispatchers.IO) { RedoTranscribe.runAsync(getApplication(), wav) }
                val fresh = outcome.text
                if (fresh.isNullOrBlank()) {
                    _messages.emit(str(R.string.history_transcription_failed, SecurePrefs.redact(outcome.error ?: str(R.string.history_unknown_error))))
                } else {
                    val updated =
                        entry.copy(
                            text = fresh,
                            rawText = "",
                            cleaned = false,
                            lang = outcome.language ?: entry.lang,
                            provider = outcome.provider.ifBlank { entry.provider },
                            model = outcome.model.ifBlank { entry.model },
                            fallbackDepth = 0,
                            sttMs = outcome.elapsedMs,
                            cleanupProvider = "",
                            cleanupModel = "",
                            reasoning = "",
                            cleanupMs = 0,
                            failure = "",
                        )
                    val saved = withContext(Dispatchers.IO) { HistoryManager.replace(getApplication(), entry.ts, updated) }
                    _messages.emit(if (saved) str(R.string.history_retranscribed, providerLabel(getApplication<Application>().resources, outcome.provider)) else str(R.string.history_entry_gone))
                }
            } catch (error: Exception) {
                _messages.emit(str(R.string.history_transcription_failed, FailureText.forUser(error.message, getApplication<Application>().uiStrings())))
            } finally {
                finishOperation()
            }
        }
    }

    /**
     * Playback is confined to the main thread (viewModelScope) and uses
     * prepareAsync, so two quick taps can never create two players. Every
     * start, stop and onCleared bumps [playGeneration]; a player whose
     * generation is stale is released instead of started.
     */
    private var playGeneration = 0

    fun togglePlayback(entry: HistoryEntry) {
        if (entry.recording.isBlank()) return
        if (snapshot.value.playingRecordingId == entry.recording) {
            stopPlayback()
            return
        }
        releasePlayer()
        val gen = ++playGeneration
        viewModelScope.launch {
            // Decrypted segment by segment as MediaPlayer reads, never to a
            // file and never all at once.
            val source = withContext(Dispatchers.IO) { RecordingStore.openSource(getApplication(), entry.recording) }
            if (gen != playGeneration) {
                source?.close()
                return@launch
            }
            if (source == null || source.size == 0L) {
                source?.close()
                snapshot.update { it.copy(playingRecordingId = null) }
                _messages.emit(str(R.string.history_recording_missing))
                return@launch
            }
            val player = MediaPlayer()
            mediaPlayer = player
            player.setOnPreparedListener { prepared ->
                if (mediaPlayer === prepared && gen == playGeneration) {
                    prepared.start()
                    snapshot.update { it.copy(playingRecordingId = entry.recording) }
                } else {
                    prepared.release()
                }
            }
            player.setOnCompletionListener { completed ->
                if (mediaPlayer === completed) {
                    mediaPlayer = null
                    snapshot.update { it.copy(playingRecordingId = null) }
                }
                completed.release()
            }
            player.setOnErrorListener { failed, _, _ ->
                if (mediaPlayer === failed) {
                    mediaPlayer = null
                    snapshot.update { it.copy(playingRecordingId = null) }
                }
                failed.release()
                _messages.tryEmit(str(R.string.history_play_failed))
                true
            }
            try {
                player.setDataSource(SourceDataSource(source))
                player.prepareAsync()
            } catch (_: Exception) {
                source.close()
                releasePlayer()
                snapshot.update { it.copy(playingRecordingId = null) }
                _messages.emit(str(R.string.history_play_failed))
            }
        }
    }

    fun stopPlayback() {
        playGeneration++
        releasePlayer()
        snapshot.update { it.copy(playingRecordingId = null) }
    }

    override fun onCleared() {
        playGeneration++
        releasePlayer()
    }

    private fun releasePlayer() {
        val player = mediaPlayer ?: return
        mediaPlayer = null
        runCatching { player.stop() }
        runCatching { player.release() }
    }

    private fun startOperation(
        entry: HistoryEntry,
        operation: HistoryOperation,
    ) {
        stopPlayback()
        snapshot.update { it.copy(busyEntryTs = entry.ts, busyOperation = operation) }
    }

    private fun finishOperation() {
        snapshot.update { it.copy(busyEntryTs = null, busyOperation = null) }
        reload()
    }

    private fun HistorySnapshot.isBusy(): Boolean = busyOperation != null

    private fun groupByDay(entries: List<HistoryEntry>): List<HistoryDay> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
        return entries
            .groupBy { entry -> Instant.ofEpochMilli(entry.ts).atZone(zone).toLocalDate() }
            .map { (date, dayEntries) ->
                val label =
                    when (date) {
                        today -> str(R.string.history_today)
                        today.minusDays(1) -> str(R.string.history_yesterday)
                        else -> date.format(formatter)
                    }
                HistoryDay(date, label, dayEntries)
            }.sortedByDescending { it.date }
    }
}

/** A kept recording handed to [MediaPlayer] without a file: sealed audio is decrypted as it is read. */
private class SourceDataSource(
    private val source: RecordingSource,
) : android.media.MediaDataSource() {
    override fun readAt(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        size: Int,
    ): Int = source.readAt(position, buffer, offset, size)

    override fun getSize(): Long = source.size

    override fun close() = source.close()
}
