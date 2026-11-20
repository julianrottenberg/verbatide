package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons

/**
 * Confirmation for anything that deletes or overwrites. The confirm button
 * names the action ("Delete 12 recordings"), never just "OK".
 */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    destructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = null,
    icon: ImageVector? = if (destructive) AppIcons.Delete else null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors =
                    if (destructive) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel ?: stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Single-field text dialog with inline validation. [validate] returns an
 * error message or null; Save is disabled while there is an error.
 * [secret] masks the value with a show/hide toggle (for API keys).
 */
@Composable
fun TextFieldDialog(
    title: String,
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    label: String? = null,
    supportingText: String? = null,
    placeholder: String? = null,
    secret: Boolean = false,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    saveLabel: String? = null,
    validate: (String) -> String? = { null },
    extraButton: (@Composable () -> Unit)? = null,
) {
    // A secret is never put in saved instance state: that bundle is written
    // outside the encrypted key store. After process death the user re-types it.
    var value by if (secret) remember { mutableStateOf(initial) } else rememberSaveable { mutableStateOf(initial) }
    var reveal by remember { mutableStateOf(false) }
    val error = validate(value)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = label?.let { { Text(it) } },
                    placeholder = placeholder?.let { { Text(it) } },
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 4,
                    isError = error != null && value.isNotEmpty(),
                    supportingText = {
                        val msg = if (error != null && value.isNotEmpty()) error else supportingText
                        if (msg != null) Text(msg)
                    },
                    visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = if (secret) KeyboardType.Password else keyboardType,
                            autoCorrectEnabled = !secret,
                        ),
                    trailingIcon =
                        if (secret) {
                            {
                                IconButton(onClick = { reveal = !reveal }) {
                                    Icon(
                                        if (reveal) AppIcons.VisibilityOff else AppIcons.Visibility,
                                        contentDescription = if (reveal) stringResource(R.string.dialog_hide_key) else stringResource(R.string.dialog_show_key),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
                extraButton?.invoke()
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(value.trim())
                    onDismiss()
                },
                enabled = error == null,
            ) { Text(saveLabel ?: stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Single-choice dialog for short option lists (language, reasoning, ...). */
@Composable
fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    description: ((T) -> String?)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn {
                items(options.size) { i ->
                    val o = options[i]
                    RadioRow(
                        title = label(o),
                        subtitle = description?.invoke(o),
                        selected = o == selected,
                        onSelect = {
                            onSelect(o)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}
