package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.TextDiff
import com.julianrottenberg.verbatide.TextDiffKind
import com.julianrottenberg.verbatide.TextDiffPart
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The sheet one history entry opens in. It stays below the status bar, and
 * its content pads for the navigation bar only.
 *
 * Material3 (1.4) pads a sheet's content for the status bar by as much as the
 * sheet overlaps it at that moment, so a sheet whose top reaches into the
 * status bar changes its own height, and where it comes to rest, as it moves
 * (issuetracker.google.com/issues/285847707). The detail used to fill 94 % of
 * the height, which put its top inside the status bar on phones with a tall
 * one. Here the sheet never reaches the status bar, and its height does not
 * depend on where it is.
 *
 * The sheet is its own window. [statusBarsPadding] reads the insets of the
 * window it is laid out in; `windowInsetsPadding(WindowInsets.statusBars)`
 * here would read this screen's window instead, which need not have them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryDetailSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.statusBarsPadding(),
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
        content = content,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryDetail(
    entry: HistoryEntry,
    state: HistoryUiState,
    snackbarHostState: SnackbarHostState,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onPlay: () -> Unit,
    onRetranscribe: () -> Unit,
    onCleanup: () -> Unit,
    onDeleted: () -> Unit,
) {
    var confirmDelete by rememberSaveable(entry.ts) { mutableStateOf(false) }
    val resources = LocalResources.current
    val busyHere = state.busyEntryTs == entry.ts
    val cleanupBusy = busyHere && state.busyOperation == HistoryOperation.CLEANUP
    val transcribeBusy = busyHere && state.busyOperation == HistoryOperation.RETRANSCRIBE
    val playing = state.playingRecordingId == entry.recording
    val diff by produceState<List<TextDiffPart>?>(initialValue = null, entry.ts, entry.rawText, entry.text) {
        value =
            if (entry.cleanupChanged()) {
                withContext(Dispatchers.Default) { TextDiff.wordDiff(entry.rawText, entry.text) }
            } else {
                emptyList()
            }
    }

    // The content takes the height it needs, up to the whole sheet, and
    // scrolls; the snackbar floats over its bottom edge, where it is seen
    // however far the content is scrolled and does not resize the sheet.
    Box {
        Column(
            modifier =
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.transcription_title), style = MaterialTheme.typography.headlineSmall)
            Text(
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.ts)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    when {
                        cleanupBusy -> stringResource(R.string.history_busy_cleanup)
                        transcribeBusy -> stringResource(R.string.history_busy_transcribe)
                        else -> stringResource(R.string.history_busy_other)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.history_final_text), style = MaterialTheme.typography.titleMedium)
                SelectionContainer {
                    Text(entry.text, style = MaterialTheme.typography.bodyLarge)
                }
            }

            if (entry.cleanupChanged()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.history_diff_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.history_diff_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (diff == null) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    } else {
                        // Strike-through and highlight are visual only; TalkBack reads
                        // a spoken version that names each removed and added run.
                        val spoken =
                            remember(diff) {
                                val runs = TextDiff.runs(diff.orEmpty())
                                if (runs.none { it.kind != TextDiffKind.UNCHANGED }) {
                                    resources.getString(R.string.history_diff_unchanged)
                                } else {
                                    runs
                                        .filter { it.text.isNotBlank() }
                                        .joinToString(" ") { run ->
                                            val text = run.text.trim()
                                            when (run.kind) {
                                                TextDiffKind.REMOVED -> resources.getString(R.string.history_diff_removed, text)
                                                TextDiffKind.ADDED -> resources.getString(R.string.history_diff_added, text)
                                                TextDiffKind.UNCHANGED -> text
                                            }
                                        }
                                }
                            }
                        SelectionContainer {
                            Text(
                                text = diffAnnotated(diff.orEmpty()),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics { contentDescription = spoken },
                            )
                        }
                    }
                }
            }

            DetailSection(title = stringResource(R.string.history_details)) {
                DetailLine(stringResource(R.string.history_label_time), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(entry.ts)))
                DetailLine(stringResource(R.string.history_label_provider), providerLabel(LocalResources.current, entry.provider).ifBlank { "—" })
                DetailLine(
                    stringResource(R.string.history_label_fallback),
                    if (entry.fallbackDepth > 0) {
                        stringResource(R.string.history_fallback_slot, entry.fallbackDepth + 1)
                    } else {
                        stringResource(R.string.history_fallback_primary)
                    },
                )
                DetailLine(stringResource(R.string.history_label_model), entry.model.ifBlank { "—" })
                DetailLine(stringResource(R.string.history_label_language), entry.lang?.ifBlank { "—" } ?: "—")
                DetailLine(
                    stringResource(R.string.history_label_stt_time),
                    if (entry.sttMs > 0) stringResource(R.string.history_ms, entry.sttMs) else "—",
                )
                DetailLine(stringResource(R.string.history_label_cleanup), if (entry.cleaned) stringResource(R.string.toggle_on) else stringResource(R.string.toggle_off))
                DetailLine(stringResource(R.string.history_label_cleanup_provider), providerLabel(LocalResources.current, entry.cleanupProvider).ifBlank { "—" })
                DetailLine(stringResource(R.string.history_label_cleanup_model), entry.cleanupModel.ifBlank { "—" })
                DetailLine(stringResource(R.string.history_label_reasoning), entry.reasoning.ifBlank { "—" })
                DetailLine(
                    stringResource(R.string.history_label_cleanup_time),
                    if (entry.cleanupMs > 0) stringResource(R.string.history_ms, entry.cleanupMs) else "—",
                )
                DetailLine(stringResource(R.string.history_label_failure), failureText(entry.failure).ifBlank { "—" })
                DetailLine(
                    stringResource(R.string.history_label_stored_audio),
                    when {
                        entry.recording.isBlank() -> stringResource(R.string.history_audio_no)
                        // Kept only so this failure can be retried; it goes on its own.
                        entry.audioUntil > 0 ->
                            stringResource(
                                R.string.history_audio_until,
                                entry.durMs / 1000,
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.audioUntil)),
                            )
                        else -> stringResource(R.string.history_audio_yes, entry.durMs / 1000)
                    },
                )
            }

            Text(stringResource(R.string.history_actions), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DetailAction(stringResource(R.string.action_copy), AppIcons.ContentCopy, enabled = !state.isBusy, onClick = onCopy)
                DetailAction(stringResource(R.string.history_share), AppIcons.Share, enabled = !state.isBusy, onClick = onShare)
                if (entry.recording.isNotBlank()) {
                    DetailAction(
                        text = if (playing) stringResource(R.string.history_stop_audio) else stringResource(R.string.history_play_audio),
                        icon = if (playing) AppIcons.Stop else AppIcons.PlayArrow,
                        enabled = !state.isBusy,
                        onClick = onPlay,
                    )
                }
            }
            if (entry.recording.isNotBlank()) {
                OutlinedButton(
                    onClick = onRetranscribe,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    if (transcribeBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(AppIcons.Refresh, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.history_retranscribe))
                }
            }
            if (entry.rawText.ifBlank { entry.text }.isNotBlank()) {
                OutlinedButton(
                    onClick = onCleanup,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    if (cleanupBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(AppIcons.AutoFixHigh, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.history_rerun_cleanup))
                }
            }
            TextButton(
                onClick = { confirmDelete = true },
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(AppIcons.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.history_delete_entry), color = MaterialTheme.colorScheme.error)
            }
        }
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.history_delete_entry_title),
            text = entry.text.take(160) + if (entry.text.length > 160) "…" else "",
            confirmLabel = stringResource(R.string.history_confirm_delete_entry),
            destructive = true,
            onConfirm = onDeleted,
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun DetailAction(
    text: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}

@Composable
private fun DetailSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun DetailLine(
    label: String,
    value: String,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun diffAnnotated(parts: List<TextDiffPart>): AnnotatedString {
    val removedStyle = SpanStyle(color = MaterialTheme.colorScheme.error, textDecoration = TextDecoration.LineThrough)
    val addedStyle =
        SpanStyle(
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            background = MaterialTheme.colorScheme.primaryContainer,
            fontWeight = FontWeight.SemiBold,
        )
    return buildAnnotatedString {
        parts.forEach { part ->
            when (part.kind) {
                TextDiffKind.UNCHANGED -> append(part.text)
                TextDiffKind.REMOVED -> withStyle(removedStyle) { append(part.text) }
                TextDiffKind.ADDED -> withStyle(addedStyle) { append(part.text) }
            }
        }
    }
}
