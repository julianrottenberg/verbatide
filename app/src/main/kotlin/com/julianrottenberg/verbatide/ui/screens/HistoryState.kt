package com.julianrottenberg.verbatide.ui.screens

import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.RecordingSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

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

internal data class HistorySnapshot(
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

internal data class SearchSnapshot(
    val query: String = "",
    val results: List<HistoryEntry>? = null,
    val capped: Boolean = false,
)

/** Entries (newest first) under Today, Yesterday or their date, newest day first. */
internal fun groupHistoryByDay(
    entries: List<HistoryEntry>,
    todayLabel: String,
    yesterdayLabel: String,
): List<HistoryDay> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
    return entries
        .groupBy { entry -> Instant.ofEpochMilli(entry.ts).atZone(zone).toLocalDate() }
        .map { (date, dayEntries) ->
            val label =
                when (date) {
                    today -> todayLabel
                    today.minusDays(1) -> yesterdayLabel
                    else -> date.format(formatter)
                }
            HistoryDay(date, label, dayEntries)
        }.sortedByDescending { it.date }
}

/** A kept recording handed to [MediaPlayer] without a file: sealed audio is decrypted as it is read. */
internal class SourceDataSource(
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
