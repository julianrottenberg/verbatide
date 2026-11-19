package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.DictEntry
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.EmptyState
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup

@Composable
fun DictionaryScreen(nav: AppNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val viewModel: DictionaryViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var editor by remember { mutableStateOf<DictionaryEditor?>(null) }

    LifecycleResumeEffect(Unit) {
        viewModel.reload()
        onPauseOrDispose {}
    }
    LaunchedEffect(viewModel) {
        viewModel.saveFailures.collect {
            snackbarHostState.showSnackbar(resources.getString(R.string.dictionary_save_failed), withDismissAction = true)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.deletions.collect { deleted ->
            val result =
                snackbarHostState.showSnackbar(
                    message = resources.getString(R.string.dictionary_deleted, deleted.entry.pattern),
                    actionLabel = resources.getString(R.string.action_undo),
                    withDismissAction = true,
                )
            if (result == SnackbarResult.ActionPerformed) viewModel.upsert(deleted.entry)
        }
    }

    ScreenScaffold(title = stringResource(R.string.dictionary_title), onBack = nav::back, snackbarHostState = snackbarHostState) {
        settingsGroup(
            title = null,
            key = "dictionary-switch",
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            title = stringResource(R.string.dictionary_use),
                            subtitle =
                                if (state.enabled) {
                                    stringResource(R.string.dictionary_enabled)
                                } else {
                                    stringResource(R.string.dictionary_off)
                                },
                            icon = AppIcons.MenuBook,
                            checked = state.enabled,
                            onCheckedChange = viewModel::setEnabled,
                        )
                    },
                ),
            footer = resources.getString(R.string.dictionary_footer),
        )
        item(key = "add-entry") {
            Button(
                onClick = { editor = DictionaryEditor(null) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 16.dp),
            ) {
                Icon(AppIcons.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.dictionary_add))
            }
        }

        when {
            state.isLoading && state.entries.isEmpty() -> {
                item(key = "loading") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.dictionary_loading))
                    }
                }
            }

            state.entries.isEmpty() -> {
                item(key = "empty") {
                    EmptyState(
                        icon = AppIcons.MenuBook,
                        title = stringResource(R.string.dictionary_empty_title),
                        body = stringResource(R.string.dictionary_empty_body),
                    )
                }
            }

            else -> {
                items(state.entries, key = { entry -> entry.id }) { entry ->
                    DictionaryRow(
                        entry = entry,
                        onEdit = { editor = DictionaryEditor(entry) },
                        onDelete = { viewModel.delete(entry) },
                    )
                }
            }
        }
    }

    editor?.let { current ->
        DictionaryEntryDialog(
            existing = current.entry,
            entries = state.entries,
            onSave = { entry ->
                viewModel.upsert(entry)
                editor = null
            },
            onDismiss = { editor = null },
        )
    }
}

@Composable
private fun DictionaryRow(
    entry: DictEntry,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.pattern, style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (entry.replacement.isBlank()) {
                        stringResource(R.string.dictionary_no_replacement)
                    } else {
                        stringResource(R.string.dictionary_replace_with, entry.replacement)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (entry.enabled) stringResource(R.string.dictionary_entry_enabled) else stringResource(R.string.dictionary_entry_disabled),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(AppIcons.Delete, contentDescription = stringResource(R.string.dictionary_delete_cd, entry.pattern))
            }
        }
    }
}

@Composable
private fun DictionaryEntryDialog(
    existing: DictEntry?,
    entries: List<DictEntry>,
    onSave: (DictEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    var pattern by rememberSaveable(existing?.id) { mutableStateOf(existing?.pattern.orEmpty()) }
    var replacement by rememberSaveable(existing?.id) { mutableStateOf(existing?.replacement.orEmpty()) }
    var enabled by rememberSaveable(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    val normalizedPattern = pattern.trim()
    val duplicate =
        entries.any { entry ->
            entry.id != existing?.id && entry.pattern.trim().equals(normalizedPattern, ignoreCase = true)
        }
    val patternError =
        when {
            normalizedPattern.isEmpty() -> stringResource(R.string.dictionary_pattern_empty)
            duplicate -> stringResource(R.string.dictionary_pattern_duplicate)
            else -> null
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (existing == null) stringResource(R.string.dictionary_new_title) else stringResource(R.string.dictionary_edit_title),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.dictionary_pattern)) },
                    singleLine = true,
                    isError = patternError != null,
                    supportingText = { Text(patternError ?: stringResource(R.string.dictionary_pattern_hint)) },
                )
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.dictionary_replacement)) },
                    singleLine = true,
                    supportingText = { Text(stringResource(R.string.dictionary_replacement_hint)) },
                )
                SwitchRow(
                    title = stringResource(R.string.dictionary_enabled_row),
                    subtitle =
                        if (enabled) {
                            stringResource(R.string.dictionary_enabled_sub)
                        } else {
                            stringResource(R.string.dictionary_disabled_sub)
                        },
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = patternError == null,
                onClick = {
                    onSave(
                        DictEntry(
                            id = existing?.id ?: System.currentTimeMillis(),
                            pattern = normalizedPattern,
                            replacement = replacement.trim(),
                            enabled = enabled,
                        ),
                    )
                },
            ) {
                Text(if (existing == null) stringResource(R.string.dictionary_add_action) else stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private data class DictionaryEditor(
    val entry: DictEntry?,
)
