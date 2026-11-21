package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.FailureText
import com.julianrottenberg.verbatide.HistoryEntry
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SensitiveClip
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.Routes
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.EmptyState
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import kotlinx.coroutines.launch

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
                        horizontalAlignment = Alignment.CenterHorizontally,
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
                    val copied = SensitiveClip.copy(context, selectedEntry!!.text)
                    val message = if (copied) R.string.history_copied else R.string.history_copy_failed
                    scope.launch { snackbarHostState.showSnackbar(resources.getString(message)) }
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

private fun shareTranscription(
    context: Context,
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

/** A stored failure note in the UI language (see [FailureText]). */
@Composable
internal fun failureText(note: String): String {
    val resources = LocalResources.current
    return remember(note, resources) {
        FailureText.describe(note) { id, args ->
            if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
        }
    }
}

/** A small spinner with a line of text, for "loading more" and "searching" rows. */
@Composable
private fun ListFooterProgress(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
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
    resources: Resources,
    id: String,
): String =
    when {
        id.isBlank() -> ""
        id == "on-device" -> resources.getString(R.string.history_provider_on_device)
        else -> Provider.entries.firstOrNull { it.name.equals(id, ignoreCase = true) }?.displayName ?: id
    }
