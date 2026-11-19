package com.julianrottenberg.verbatide.ui.screens

import android.app.Application
import android.media.MediaPlayer
import androidx.annotation.StringRes
import com.julianrottenberg.verbatide.CleanupLevel
import com.julianrottenberg.verbatide.CleanupGuard
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
    val entries: List<HistoryEntry> = emptyList(),
    val days: List<HistoryDay> = emptyList(),
    val historyEnabled: Boolean = true,
    val isLoading: Boolean = true,
    val busyEntryTs: Long? = null,
    val busyOperation: HistoryOperation? = null,
    val playingRecordingId: String? = null,
) {
    val totalCount: Int get() = entries.size
    val isBusy: Boolean get() = busyOperation != null
}

private data class HistorySnapshot(
    val entries: List<HistoryEntry> = emptyList(),
    val historyEnabled: Boolean = true,
    val isLoading: Boolean = true,
    val busyEntryTs: Long? = null,
    val busyOperation: HistoryOperation? = null,
    val playingRecordingId: String? = null,
)

internal class HistoryViewModel(
    application: Application,
) : AndroidViewModel(application) {
    private val snapshot = MutableStateFlow(HistorySnapshot())
    private val searchQuery = MutableStateFlow("")
    private var reloadJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    private fun str(
        @StringRes id: Int,
        vararg args: Any,
    ): String = getApplication<Application>().getString(id, *args)

    // Lower-cased search text per entry, built once per loaded list on the
    // first search instead of rebuilding every summary on every keystroke.
    // Only touched from the single uiState collector.
    private var indexedEntries: List<HistoryEntry>? = null
    private var searchIndex: List<String> = emptyList()

    private fun searchIndexFor(entries: List<HistoryEntry>): List<String> {
        if (indexedEntries !== entries) {
            searchIndex = entries.map { e -> (e.text + "\n" + e.rawText + "\n" + e.summarize()).lowercase(Locale.ROOT) }
            indexedEntries = entries
        }
        return searchIndex
    }

    @OptIn(FlowPreview::class)
    val uiState: StateFlow<HistoryUiState> =
        combine(snapshot, searchQuery.debounce(200).distinctUntilChanged()) { current, query ->
            val filtered =
                if (query.isBlank()) {
                    current.entries
                } else {
                    val q = query.trim().lowercase(Locale.ROOT)
                    val index = searchIndexFor(current.entries)
                    current.entries.filterIndexed { i, _ -> index[i].contains(q) }
                }
            HistoryUiState(
                entries = current.entries,
                days = groupByDay(filtered),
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
    }

    fun setQuery(query: String) {
        searchQuery.value = query
    }

    // A reload asked for while one is running (a redo finished meanwhile)
    // runs once more afterwards, so the list never shows the older state.
    private var reloadAgain = false

    fun reload() {
        if (reloadJob?.isActive == true) {
            reloadAgain = true
            return
        }
        reloadAgain = false
        reloadJob =
            viewModelScope.launch {
                val (entries, enabled) =
                    withContext(Dispatchers.IO) {
                        val context = getApplication<Application>()
                        // Recordings pruned by the keep-at-most cap stay referenced
                        // in older entries; drop those references so Play and
                        // Re-transcribe aren't offered for files that are gone.
                        val existing = com.julianrottenberg.verbatide.RecordingStore.existingIds(context)
                        HistoryManager.load(context).map { e ->
                            if (e.recording.isNotBlank() && e.recording !in existing) e.copy(recording = "", durMs = 0) else e
                        } to HistoryManager.enabled(context.mainPrefs())
                    }
                snapshot.update {
                    it.copy(entries = entries, historyEnabled = enabled, isLoading = false)
                }
            }.also { job ->
                job.invokeOnCompletion { if (reloadAgain) viewModelScope.launch { reload() } }
            }
    }

    fun delete(entry: HistoryEntry) {
        stopPlayback()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { HistoryManager.removeByTs(getApplication(), entry.ts) }
            snapshot.update { state -> state.copy(entries = state.entries.filterNot { it.ts == entry.ts }) }
            _messages.emit(str(R.string.history_entry_deleted))
        }
    }

    fun clearAll() {
        stopPlayback()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { HistoryManager.clear(getApplication()) }
            snapshot.update { it.copy(entries = emptyList()) }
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
                        if (saved) str(R.string.history_cleaned_with, outcome.provider) else str(R.string.history_entry_gone),
                    )
                }
            } catch (error: Exception) {
                _messages.emit(str(R.string.history_cleanup_failed, SecurePrefs.redact(error.message ?: error.javaClass.simpleName)))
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
                    _messages.emit(if (saved) str(R.string.history_retranscribed, outcome.provider) else str(R.string.history_entry_gone))
                }
            } catch (error: Exception) {
                _messages.emit(str(R.string.history_transcription_failed, SecurePrefs.redact(error.message ?: error.javaClass.simpleName)))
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
            val file = RecordingStore.fileFor(getApplication(), entry.recording)
            val exists = withContext(Dispatchers.IO) { file.isFile }
            if (gen != playGeneration) return@launch
            if (!exists) {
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
                player.setDataSource(file.absolutePath)
                player.prepareAsync()
            } catch (_: Exception) {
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
