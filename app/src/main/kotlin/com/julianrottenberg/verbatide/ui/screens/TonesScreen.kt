package com.julianrottenberg.verbatide.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julianrottenberg.verbatide.AppToneMapping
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
                pickerOpen && selectedTone != null -> "Apps for ${selectedTone.label}"
                selectedTone != null -> selectedTone.label
                else -> "App tones"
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
                    ) { Text("Save") }
                }

                selectedToneKey == null -> {
                    TextButton(onClick = { showCreateTone = true }) {
                        Icon(AppIcons.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("New tone")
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
                        label = { Text("Search apps") },
                        leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
                        trailingIcon =
                            if (pickerQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { pickerQuery = "" }) {
                                        Icon(AppIcons.Close, contentDescription = "Clear app search")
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
                        Text("Loading tones…")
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
                            Text("Loading installed apps…")
                        }
                    }
                } else if (visibleApps.isEmpty()) {
                    item(key = "apps-empty") {
                        EmptyState(
                            icon = if (pickerQuery.isBlank()) AppIcons.PhoneAndroid else AppIcons.Search,
                            title = if (pickerQuery.isBlank()) "No launchable apps found" else "No matching apps",
                            body =
                                if (pickerQuery.isBlank()) {
                                    "Package Manager returned no apps with a launcher activity."
                                } else {
                                    "Try an app name or package name. Hidden selections are kept when you save."
                                },
                        )
                    }
                } else {
                    items(visibleApps, key = { app -> app.packageName }) { app ->
                        val currentMapping = state.mappings.firstOrNull { it.packageName == app.packageName }
                        val otherTone =
                            currentMapping
                                ?.takeIf { it.toneKey != selectedTone.key }
                                ?.let { mapping -> state.tones.firstOrNull { it.key == mapping.toneKey }?.label }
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
                        "Only Save applies this selection. Back discards changes, and apps hidden by search keep their selection.",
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
                        Text(tone.description, style = MaterialTheme.typography.bodyLarge)
                        if (isDefault) {
                            Text(
                                "Default is the fallback for every app without an assigned tone. It adds no style instruction, " +
                                    "so the cleanup model only fixes grammar and punctuation.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (!isDefault) {
                    item(key = "instruction") {
                        var instruction by rememberSaveable(tone.key) { mutableStateOf(tone.instruction) }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "Instruction sent to the cleanup model",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            OutlinedTextField(
                                value = instruction,
                                onValueChange = { instruction = it },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 4,
                                label = { Text("Tone instruction") },
                                placeholder = { Text("For example: Rewrite the text in a formal register.") },
                            )
                            Text(
                                "Back discards unsaved edits. Save stores the instruction for this tone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                            Button(
                                enabled = !saving,
                                onClick = {
                                    scope.launch {
                                        saving = true
                                        try {
                                            viewModel.saveInstruction(tone.key, instruction)
                                        } finally {
                                            saving = false
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Icon(AppIcons.Check, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Save instruction")
                            }
                            if (builtIn != null && builtIn.instruction != tone.instruction) {
                                OutlinedButton(
                                    enabled = !saving,
                                    onClick = {
                                        scope.launch {
                                            saving = true
                                            try {
                                                viewModel.resetInstruction(tone.key)
                                                instruction = builtIn.instruction
                                            } finally {
                                                saving = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Icon(AppIcons.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Reset to built-in instruction")
                                }
                            }
                        }
                    }

                    item(key = "assigned-heading") {
                        Text(
                            "Assigned apps",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 8.dp),
                        )
                    }
                    if (toneMappings.isEmpty()) {
                        item(key = "assigned-empty") {
                            Text(
                                "No apps assigned yet.",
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
                            Text("Add apps")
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
                                Text("Delete custom tone", color = MaterialTheme.colorScheme.error)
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
                        "Apps without an assigned tone use Default. Tone instructions guide cleanup after transcription; " +
                            "they do not change which words the transcription model hears.",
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
            existingTones = state.tones,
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
            title = "Delete ${tone.label}?",
            text = "Apps assigned to it fall back to Default. Its instruction and all app assignments are deleted.",
            confirmLabel = "Delete tone",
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

@Composable
private fun ToneRow(
    tone: Tone,
    assigned: List<AppToneMapping>,
    apps: List<LauncherApp>,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(tone.label, style = MaterialTheme.typography.titleMedium)
            Text(tone.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (assigned.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    assigned.take(5).forEach { mapping ->
                        AppIcon(
                            app = apps.firstOrNull { it.packageName == mapping.packageName },
                            size = 28.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (assigned.size > 5) {
                        Text("+${assigned.size - 5}", style = MaterialTheme.typography.labelLarge)
                    }
                }
                Text(
                    "${assigned.size} assigned ${if (assigned.size == 1) "app" else "apps"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("No apps assigned", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AssignedAppRow(
    mapping: AppToneMapping,
    app: LauncherApp?,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(app = app)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(mapping.appLabel, style = MaterialTheme.typography.bodyLarge)
                Text(mapping.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(AppIcons.Close, contentDescription = "Remove ${mapping.appLabel} from this tone")
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: LauncherApp,
    selected: Boolean,
    currentTone: String?,
    onToggle: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
                .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Spacer(Modifier.width(4.dp))
        AppIcon(app = app)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            if (currentTone != null) {
                Text(
                    "Currently: $currentTone. Saving moves this app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AppIcon(
    app: LauncherApp?,
    size: Dp = 40.dp,
) {
    val icon = app?.icon
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier.size(size),
            contentScale = ContentScale.Fit,
        )
    } else {
        Icon(
            AppIcons.PhoneAndroid,
            contentDescription = null,
            modifier = Modifier.size(size),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CreateToneDialog(
    existingTones: List<Tone>,
    saving: Boolean,
    onCreate: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by rememberSaveable { mutableStateOf("") }
    var instruction by rememberSaveable { mutableStateOf("") }
    val normalizedLabel = label.trim()
    val normalizedInstruction = instruction.trim()
    val duplicate = existingTones.any { it.label.equals(normalizedLabel, ignoreCase = true) }
    val labelError =
        when {
            normalizedLabel.isEmpty() -> "Name cannot be empty"
            duplicate -> "A tone with this name already exists"
            else -> null
        }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("New tone") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    singleLine = true,
                    label = { Text("Name") },
                    placeholder = { Text("For example: Sarcastic") },
                    isError = labelError != null,
                    supportingText = { Text(labelError ?: "Shown in your tone list") },
                )
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    minLines = 3,
                    label = { Text("Instruction") },
                    placeholder = { Text("Rewrite the text dripping with sarcasm.") },
                    isError = normalizedInstruction.isEmpty(),
                    supportingText = {
                        Text(if (normalizedInstruction.isEmpty()) "Instruction cannot be empty" else "Sent to the cleanup model for assigned apps")
                    },
                )
                if (saving) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && labelError == null && normalizedInstruction.isNotEmpty(),
                onClick = { onCreate(normalizedLabel, normalizedInstruction) },
            ) { Text("Create") }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = onDismiss,
            ) { Text("Cancel") }
        },
    )
}
