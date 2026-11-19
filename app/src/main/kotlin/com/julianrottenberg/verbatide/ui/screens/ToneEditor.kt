package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.Tone
import com.julianrottenberg.verbatide.ui.AppIcons
import kotlinx.coroutines.launch

@Composable
internal fun ToneInstructionEditor(
    tone: Tone,
    builtIn: Tone?,
    saving: Boolean,
    onSaving: (Boolean) -> Unit,
    onSave: suspend (String) -> Unit,
    onReset: suspend () -> Unit,
) {
    var instruction by rememberSaveable(tone.key) { mutableStateOf(tone.instruction) }
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.tones_instruction_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        OutlinedTextField(
            value = instruction,
            onValueChange = { instruction = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4,
            label = { Text(stringResource(R.string.tones_instruction_label)) },
            placeholder = { Text(stringResource(R.string.tones_instruction_placeholder)) },
        )
        Text(
            stringResource(R.string.tones_instruction_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Button(
            enabled = !saving,
            onClick = {
                scope.launch {
                    onSaving(true)
                    try {
                        onSave(instruction)
                    } finally {
                        onSaving(false)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(AppIcons.Check, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.tones_save_instruction))
        }
        if (builtIn != null && builtIn.instruction != tone.instruction) {
            OutlinedButton(
                enabled = !saving,
                onClick = {
                    scope.launch {
                        onSaving(true)
                        try {
                            onReset()
                            instruction = builtIn.instruction
                        } finally {
                            onSaving(false)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(AppIcons.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.tones_reset_instruction))
            }
        }
    }
}

@Composable
internal fun CreateToneDialog(
    existingLabels: List<String>,
    saving: Boolean,
    onCreate: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var label by rememberSaveable { mutableStateOf("") }
    var instruction by rememberSaveable { mutableStateOf("") }
    val normalizedLabel = label.trim()
    val normalizedInstruction = instruction.trim()
    val duplicate = existingLabels.any { it.equals(normalizedLabel, ignoreCase = true) }
    val labelError =
        when {
            normalizedLabel.isEmpty() -> stringResource(R.string.tones_name_empty)
            duplicate -> stringResource(R.string.tones_name_duplicate)
            else -> null
        }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.tones_new)) },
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
                    label = { Text(stringResource(R.string.tones_name)) },
                    placeholder = { Text(stringResource(R.string.tones_name_placeholder)) },
                    isError = labelError != null,
                    supportingText = { Text(labelError ?: stringResource(R.string.tones_name_hint)) },
                )
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    minLines = 3,
                    label = { Text(stringResource(R.string.tones_instruction)) },
                    placeholder = { Text(stringResource(R.string.tones_instruction_new_placeholder)) },
                    isError = normalizedInstruction.isEmpty(),
                    supportingText = {
                        Text(
                            if (normalizedInstruction.isEmpty()) {
                                stringResource(R.string.tones_instruction_empty)
                            } else {
                                stringResource(R.string.tones_instruction_sent)
                            },
                        )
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
            ) { Text(stringResource(R.string.tones_create)) }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = onDismiss,
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
