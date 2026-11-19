package com.julianrottenberg.verbatide.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.Tone
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.EmptyState
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import kotlinx.coroutines.launch

@Composable
fun TonesScreen(nav: AppNav) {
    val viewModel: TonesViewModel = viewModel()
    val resources = LocalResources.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val visibleApps by viewModel.filteredApps.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var selectedToneKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pickerQuery by rememberSaveable { mutableStateOf("") }
    var showCreateTone by remember { mutableStateOf(false) }
    var confirmDeleteTone by remember { mutableStateOf<Tone?>(null) }
    var saving by remember { mutableStateOf(false) }

    val selectedTone = state.tones.firstOrNull { it.key == selectedToneKey }
    val navigateBack = {
        if (pickerOpen) {
            pickerOpen = false
            pickerQuery = ""
            viewModel.setPickerQuery("")
        } else if (selectedToneKey != null) {
            // Detail edits and picker changes are staged locally until Save.
            selectedToneKey = null
            pickerOpen = false
        } else {
            nav.back()
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.reload()
        onPauseOrDispose {}
    }
    LaunchedEffect(pickerQuery) { viewModel.setPickerQuery(pickerQuery) }
    LaunchedEffect(state.isLoading, selectedToneKey, selectedTone) {
        if (!state.isLoading && selectedToneKey != null && selectedTone == null) {
            selectedToneKey = null
            pickerOpen = false
        }
    }
    BackHandler(enabled = selectedToneKey != null, onBack = navigateBack)

    ScreenScaffold(
        title =
            when {
                pickerOpen && selectedTone != null -> stringResource(R.string.tones_apps_for, selectedTone.displayLabel(resources))
                selectedTone != null -> selectedTone.displayLabel(resources)
                else -> stringResource(R.string.tones_title)
            },
        onBack = navigateBack,
        actions = {
            when {
                pickerOpen && selectedTone != null -> {
                    TextButton(
                        enabled = !saving && !state.appsLoading,
                        onClick = {
                            val toneKey = selectedTone.key
                            scope.launch {
                                saving = true
                                try {
                                    viewModel.applySelection(toneKey, pickerSelection)
                                    pickerOpen = false
                                    pickerQuery = ""
                                } finally {
                                    saving = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.action_save)) }
                }

                selectedToneKey == null -> {
                    TextButton(onClick = { showCreateTone = true }) {
                        Icon(AppIcons.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.tones_new))
                    }
                }
            }
        },
        header =
            if (pickerOpen) {
                {
                    OutlinedTextField(
                        value = pickerQuery,
                        onValueChange = { pickerQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        singleLine = true,
                        label = { Text(stringResource(R.string.tones_search)) },
                        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
                        trailingIcon =
                            if (pickerQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { pickerQuery = "" }) {
                                        Icon(AppIcons.Close, contentDescription = stringResource(R.string.tones_clear_search_cd))
                                    }
                                }
                            } else {
                                null
                            },
                    )
                }
            } else {
                null
            },
    ) {
        if (saving) {
            item(key = "saving") { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }
        when {
            state.isLoading && state.tones.isEmpty() -> {
                item(key = "loading") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.tones_loading))
                    }
                }
            }

            pickerOpen && selectedTone != null -> {
                if (state.appsLoading) {
                    item(key = "apps-loading") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(R.string.tones_loading_apps))
                        }
                    }
                } else if (visibleApps.isEmpty()) {
                    item(key = "apps-empty") {
                        EmptyState(
                            icon = if (pickerQuery.isBlank()) AppIcons.PhoneAndroid else AppIcons.Search,
                            title =
                                if (pickerQuery.isBlank()) {
                                    stringResource(R.string.tones_no_apps)
                                } else {
                                    stringResource(R.string.tones_no_match)
                                },
                            body =
                                if (pickerQuery.isBlank()) {
                                    stringResource(R.string.tones_no_apps_body)
                                } else {
                                    stringResource(R.string.tones_no_match_body)
                                },
                        )
                    }
                } else {
                    items(visibleApps, key = { app -> app.packageName }) { app ->
                        val currentMapping = state.mappings.firstOrNull { it.packageName == app.packageName }
                        val otherTone =
                            currentMapping
                                ?.takeIf { it.toneKey != selectedTone.key }
                                ?.let { mapping -> state.tones.firstOrNull { it.key == mapping.toneKey }?.displayLabel(resources) }
                        AppPickerRow(
                            app = app,
                            selected = app.packageName in pickerSelection,
                            currentTone = otherTone,
                            onToggle = {
                                pickerSelection =
                                    if (app.packageName in pickerSelection) {
                                        pickerSelection - app.packageName
                                    } else {
                                        pickerSelection + app.packageName
                                    }
                            },
                        )
                    }
                }
                item(key = "picker-note") {
                    Text(
                        stringResource(R.string.tones_picker_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            selectedTone != null -> {
                val tone = selectedTone
                val toneMappings = state.mappings.filter { it.toneKey == tone.key }
                val isDefault = tone.key == ToneManager.TONES.first().key
                val builtIn = ToneManager.TONES.firstOrNull { it.key == tone.key }

                item(key = "description") {
                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tone.displayDescription(resources), style = MaterialTheme.typography.bodyLarge)
                        if (isDefault) {
                            Text(
                                stringResource(R.string.tones_default_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (!isDefault) {
                    item(key = "instruction") {
                        ToneInstructionEditor(
                            tone = tone,
                            builtIn = builtIn,
                            saving = saving,
                            onSaving = { saving = it },
                            onSave = { viewModel.saveInstruction(tone.key, it) },
                            onReset = { viewModel.resetInstruction(tone.key) },
                        )
                    }

                    item(key = "assigned-heading") {
                        Text(
                            stringResource(R.string.tones_assigned),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 8.dp),
                        )
                    }
                    if (toneMappings.isEmpty()) {
                        item(key = "assigned-empty") {
                            Text(
                                stringResource(R.string.tones_no_assigned),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    } else {
                        items(toneMappings, key = { mapping -> "assigned-${mapping.packageName}" }) { mapping ->
                            AssignedAppRow(
                                mapping = mapping,
                                app = state.apps.firstOrNull { it.packageName == mapping.packageName },
                                enabled = !saving,
                                onRemove = {
                                    scope.launch {
                                        saving = true
                                        try {
                                            viewModel.removeMapping(mapping.packageName)
                                        } finally {
                                            saving = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                    item(key = "add-apps") {
                        OutlinedButton(
                            enabled = !saving,
                            onClick = {
                                pickerSelection = toneMappings.map { it.packageName }.toSet()
                                pickerQuery = ""
                                viewModel.setPickerQuery("")
                                pickerOpen = true
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 12.dp),
                        ) {
                            Icon(AppIcons.Add, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.tones_add_apps))
                        }
                    }

                    if (tone.isCustom) {
                        item(key = "delete-tone") {
                            TextButton(
                                enabled = !saving,
                                onClick = { confirmDeleteTone = tone },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 12.dp),
                            ) {
                                Icon(AppIcons.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.tones_delete_tone), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            else -> {
                items(state.tones, key = { tone -> tone.key }) { tone ->
                    ToneRow(
                        tone = tone,
                        assigned = state.mappings.filter { it.toneKey == tone.key },
                        apps = state.apps,
                        onClick = { selectedToneKey = tone.key },
                    )
                }
                item(key = "tones-footer") {
                    Text(
                        stringResource(R.string.tones_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    if (showCreateTone) {
        CreateToneDialog(
            existingLabels = state.tones.map { it.displayLabel(resources) },
            saving = saving,
            onDismiss = { showCreateTone = false },
            onCreate = { label, instruction ->
                scope.launch {
                    saving = true
                    try {
                        selectedToneKey = viewModel.createTone(label, instruction)
                        pickerOpen = false
                        showCreateTone = false
                    } finally {
                        saving = false
                    }
                }
            },
        )
    }

    confirmDeleteTone?.let { tone ->
        ConfirmDialog(
            title = stringResource(R.string.tones_confirm_delete_title, tone.label),
            text = stringResource(R.string.tones_confirm_delete_text),
            confirmLabel = stringResource(R.string.tones_delete_tone_confirm),
            destructive = true,
            onConfirm = {
                scope.launch {
                    saving = true
                    try {
                        viewModel.deleteTone(tone.key)
                        selectedToneKey = null
                        pickerOpen = false
                    } finally {
                        saving = false
                    }
                }
            },
            onDismiss = { confirmDeleteTone = null },
        )
    }
}
