package com.julianrottenberg.verbatide.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.TextDiff
import com.julianrottenberg.verbatide.TextDiffKind
import com.julianrottenberg.verbatide.TextDiffPart
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.EmptyState
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.StatusPill
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(nav: AppNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val viewModel: HistoryViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedTs by rememberSaveable { mutableLongStateOf(NO_ENTRY) }
    var showOverflow by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    val selectedEntry = (state.visible.firstOrNull { it.ts == selectedTs } ?: state.entries.firstOrNull { it.ts == selectedTs })
    val closeDetails = {
        viewModel.stopPlayback()
        selectedTs = NO_ENTRY
    }

    LifecycleResumeEffect(Unit) {
        viewModel.reload()
        onPauseOrDispose { viewModel.stopPlayback() }
    }
    LaunchedEffect(query) { viewModel.setQuery(query) }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(selectedTs, selectedEntry) {
        if (selectedTs != NO_ENTRY && selectedEntry == null && !state.isLoading) selectedTs = NO_ENTRY
    }
    BackHandler(enabled = selectedEntry != null, onBack = closeDetails)

    ScreenScaffold(
        title = stringResource(R.string.tab_history),
        onBack = null,
        snackbarHostState = snackbarHostState,
        actions = {
            IconButton(onClick = { showOverflow = true }) {
                Icon(AppIcons.MoreVert, contentDescription = stringResource(R.string.history_options_cd))
            }
            DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.history_clear_all)) },
                    leadingIcon = { Icon(AppIcons.Delete, contentDescription = null) },
                    enabled = state.totalCount > 0,
                    onClick = {
                        showOverflow = false
                        confirmClear = true
                    },
                )
            }
        },
        header = {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.history_search)) },
                leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(AppIcons.Close, contentDescription = stringResource(R.string.history_clear_search_cd))
                            }
                        }
                    } else {
                        null
                    },
            )
        },
    ) {
        when {
            state.isLoading && state.entries.isEmpty() -> {
                item(key = "loading") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(48.dp),
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.history_loading))
                    }
                }
            }

            state.entries.isEmpty() -> {
                item(key = "empty") {
                    EmptyState(
                        icon = AppIcons.History,
                        title = stringResource(R.string.history_empty_title),
                        body =
                            if (state.historyEnabled) {
                                stringResource(R.string.history_empty_body)
                            } else {
                                stringResource(R.string.history_empty_body_off)
                            },
                        action =
                            if (!state.historyEnabled) {
                                { Button(onClick = { nav.open(Routes.PRIVACY) }) { Text(stringResource(R.string.history_open_privacy)) } }
                            } else {
                                null
                            },
                    )
                }
            }

            state.searching && state.days.isEmpty() -> {
                item(key = "searching") {
                    ListFooterProgress(stringResource(R.string.history_searching))
                }
            }

            state.days.isEmpty() -> {
                item(key = "no-matches") {
                    EmptyState(
                        icon = AppIcons.Search,
                        title = stringResource(R.string.history_no_matches),
                        body = stringResource(R.string.history_no_matches_body),
                    )
                }
            }

            else -> {
                state.days.forEach { day ->
                    stickyHeader(key = "day-${day.date.toEpochDay()}") {
                        Text(
                            text = day.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.background)
                                    .padding(horizontal = 8.dp, vertical = 12.dp)
                                    .semantics { heading() },
                        )
                    }
                    items(day.entries, key = { entry -> entry.ts }) { entry ->
                        HistoryRow(entry = entry, onClick = { selectedTs = entry.ts })
                    }
                }
                if (state.hasMore) {
                    // Composed only when the end of the list scrolls into view;
                    // keyed on the lines read so a page that added nothing new
                    // still moves on to the next.
                    item(key = "more") {
                        LaunchedEffect(state.loadedLines) { viewModel.loadMore() }
                        ListFooterProgress(stringResource(R.string.history_loading_more))
                    }
                }
                if (state.searchCapped) {
                    item(key = "capped") {
                        Text(
                            text = pluralStringResource(R.plurals.history_search_capped, HistoryManager.SEARCH_LIMIT, HistoryManager.SEARCH_LIMIT),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp),
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.history_confirm_clear_title),
            text = pluralStringResource(R.plurals.history_confirm_clear_text, state.totalCount, state.totalCount),
            confirmLabel = stringResource(R.string.history_delete_all),
            destructive = true,
            onConfirm = {
                closeDetails()
                viewModel.clearAll()
            },
            onDismiss = { confirmClear = false },
        )
    }

    if (selectedEntry != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = closeDetails, sheetState = sheetState) {
            HistoryDetail(
                entry = selectedEntry!!,
                state = state,
                snackbarHostState = snackbarHostState,
                onCopy = {
                    com.julianrottenberg.verbatide.SensitiveClip.copy(context, selectedEntry!!.text)
                    scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.history_copied)) }
                },
                onShare = { shareTranscription(context, selectedEntry!!) },
                onPlay = { viewModel.togglePlayback(selectedEntry!!) },
                onRetranscribe = { viewModel.retranscribe(selectedEntry!!) },
                onCleanup = { viewModel.rerunCleanup(selectedEntry!!) },
                onDeleted = {
                    closeDetails()
                    viewModel.delete(selectedEntry!!)
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    onClick: () -> Unit,
) {
    val time = remember(entry.ts) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.ts)) }
    val resources = LocalResources.current
    val providerModel = listOf(providerLabel(resources, entry.provider), entry.model).filter { it.isNotBlank() }.joinToString(" · ")
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(time, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (providerModel.isNotBlank() || entry.cleanupChanged() || entry.recording.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (providerModel.isNotBlank()) {
                        StatusPill(
                            text = providerModel,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    if (entry.cleanupChanged()) {
                        StatusPill(
                            text = stringResource(R.string.history_badge_cleaned),
                            container = VerbatideThemeExt.colors.successContainer,
                            content = VerbatideThemeExt.colors.onSuccessContainer,
                            icon = AppIcons.AutoFixHigh,
                        )
                    }
                    if (entry.recording.isNotBlank()) {
                        StatusPill(
                            text = stringResource(R.string.history_badge_audio),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                            icon = AppIcons.PlayArrow,
                        )
                    }
                }
            }
            if (entry.failure.isNotBlank()) {
                Text(
                    text = stringResource(R.string.history_issue, failureText(entry.failure)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryDetail(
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

    Column(
        modifier =
            Modifier
                .fillMaxHeight(0.94f)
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
                if (entry.recording.isNotBlank()) stringResource(R.string.history_audio_yes, entry.durMs / 1000) else stringResource(R.string.history_audio_no),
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
        SnackbarHost(hostState = snackbarHostState)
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
    icon: androidx.compose.ui.graphics.vector.ImageVector,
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

private fun HistoryEntry.cleanupChanged(): Boolean = cleaned && rawText.isNotBlank() && rawText != text

private fun shareTranscription(
    context: android.content.Context,
    entry: HistoryEntry,
) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, entry.text)
        }
    context.startActivity(Intent.createChooser(send, context.getString(R.string.history_share_chooser)))
}

private const val NO_ENTRY = -1L

/** A stored failure note in the UI language (see [com.julianrottenberg.verbatide.FailureText]). */
@Composable
private fun failureText(note: String): String {
    val resources = androidx.compose.ui.platform.LocalResources.current
    return androidx.compose.runtime.remember(note, resources) {
        com.julianrottenberg.verbatide.FailureText.describe(note) { id, args ->
            if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
        }
    }
}

/** A small spinner with a line of text, for "loading more" and "searching" rows. */
@Composable
private fun ListFooterProgress(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, androidx.compose.ui.Alignment.CenterHorizontally),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * History stores providers by id ("groq", "on-device") so entries read the
 * same in every language and app version; on screen they get their display
 * name, and "on-device" is translated.
 */
internal fun providerLabel(
    resources: android.content.res.Resources,
    id: String,
): String =
    when {
        id.isBlank() -> ""
        id == "on-device" -> resources.getString(R.string.history_provider_on_device)
        else -> com.julianrottenberg.verbatide.Provider.entries.firstOrNull { it.name.equals(id, ignoreCase = true) }?.displayName ?: id
    }
