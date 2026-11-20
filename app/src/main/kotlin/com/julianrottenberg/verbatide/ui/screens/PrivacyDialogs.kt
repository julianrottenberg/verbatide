package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface PrivacyDialog {
    data object HistoryDays : PrivacyDialog

    data object HistorySize : PrivacyDialog

    data object AudioCap : PrivacyDialog

    data object StopKeepingAudio : PrivacyDialog

    data object DeleteRecordings : PrivacyDialog

    data object ClearHistory : PrivacyDialog

    data object ExportChoice : PrivacyDialog

    data object ExportPassword : PrivacyDialog

    data class ImportPassword(
        val envelope: String,
    ) : PrivacyDialog
}

/**
 * What the Privacy dialogs read and change, in one place: the dialog that is
 * open, the limits they edit, and the few things the screen does for them
 * (opening the file pickers, importing, refreshing what the screen counts).
 */
@Stable
internal class PrivacyDialogState(
    val app: Context,
    val maxDays: MutableState<Int>,
    val maxMb: MutableState<Int>,
    val audioCap: MutableState<Int>,
    val keepAudio: MutableState<Boolean>,
    val say: (String) -> Unit,
) {
    var dialog by mutableStateOf<PrivacyDialog?>(null)

    /** Bumped when stored data changed, so the screen counts it again. */
    var refresh by mutableIntStateOf(0)

    /** The password chosen for an encrypted export, kept until the file picker answers. */
    var pendingPassword: CharArray? = null

    // Set by the screen, which owns the file pickers and the import review.
    var launchExportPlain: () -> Unit = {}
    var launchExportEncrypted: () -> Unit = {}
    var onImportJson: (String) -> Unit = {}

    fun show(d: PrivacyDialog) {
        dialog = d
    }

    fun dismiss() {
        dialog = null
    }
}

@Composable
internal fun PrivacyDialogs(
    state: PrivacyDialogState,
    storage: Storage?,
) {
    val app = state.app
    val say = state.say
    val dialog = state.dialog
    val onDialog: (PrivacyDialog?) -> Unit = { state.dialog = it }
    val onRefresh = { state.refresh++ }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    when (val d = dialog) {
        PrivacyDialog.HistoryDays ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_keep_history),
                options = listOf(7, 30, 90, 365, 0),
                selected = state.maxDays.value,
                label = {
                    if (it == 0) {
                        resources.getString(R.string.privacy_dialog_until_delete)
                    } else {
                        resources.getQuantityString(R.plurals.privacy_keep_days, it, it)
                    }
                },
                onSelect = { state.maxDays.value = it },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.HistorySize ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_history_size),
                options = listOf(10, 25, 50, 100, 250),
                selected = state.maxMb.value,
                label = { "$it MB" },
                onSelect = { state.maxMb.value = it },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.AudioCap ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_audio_cap),
                options = listOf(10, 25, 50, 100, 250, RecordingStore.MAX_KEEP),
                selected = state.audioCap.value,
                label = { resources.getQuantityString(R.plurals.privacy_recordings_count, it, it) },
                description = { resources.getString(R.string.privacy_dialog_audio_cap_desc, it * 2) },
                onSelect = { state.audioCap.value = it },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.StopKeepingAudio ->
            ConfirmDialog(
                title = stringResource(R.string.privacy_confirm_stop_audio_title),
                text =
                    stringResource(
                        R.string.privacy_confirm_stop_audio_text,
                        storage?.recordings.toString(),
                        mb(storage?.recordingBytes),
                    ),
                confirmLabel = stringResource(R.string.privacy_delete_recordings),
                destructive = true,
                onConfirm = {
                    state.keepAudio.value = false
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) { RecordingStore.clear(app) }
                        onRefresh()
                        say(resources.getString(if (cleared) R.string.privacy_recordings_deleted else R.string.privacy_recordings_delete_failed))
                    }
                },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.DeleteRecordings ->
            ConfirmDialog(
                title = stringResource(R.string.privacy_confirm_delete_recordings_title),
                text = stringResource(R.string.privacy_confirm_delete_recordings_text, storage?.recordings.toString(), mb(storage?.recordingBytes)),
                confirmLabel = stringResource(R.string.privacy_delete_recordings),
                destructive = true,
                onConfirm = {
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) { RecordingStore.clear(app) }
                        onRefresh()
                        say(resources.getString(if (cleared) R.string.privacy_recordings_deleted else R.string.privacy_recordings_delete_failed))
                    }
                },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.ClearHistory ->
            ConfirmDialog(
                title = stringResource(R.string.privacy_confirm_clear_history_title),
                text = stringResource(R.string.privacy_confirm_clear_history_text, storage?.historyCount.toString()),
                confirmLabel = stringResource(R.string.privacy_delete_all),
                destructive = true,
                onConfirm = {
                    scope.launch {
                        // Deletes the kept recordings too.
                        val cleared = withContext(Dispatchers.IO) { HistoryManager.clear(app) }
                        onRefresh()
                        say(resources.getString(if (cleared) R.string.privacy_history_deleted else R.string.history_clear_failed))
                    }
                },
                onDismiss = { onDialog(null) },
            )
        PrivacyDialog.ExportChoice ->
            AlertDialog(
                onDismissRequest = { onDialog(null) },
                title = { Text(stringResource(R.string.privacy_export)) },
                text = {
                    Text(stringResource(R.string.privacy_export_text))
                },
                confirmButton = {
                    TextButton(onClick = { onDialog(PrivacyDialog.ExportPassword) }) { Text(stringResource(R.string.privacy_export_with_keys)) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        onDialog(null)
                        state.launchExportPlain()
                    }) { Text(stringResource(R.string.privacy_export_without_keys)) }
                },
            )
        PrivacyDialog.ExportPassword ->
            PasswordDialog(
                title = stringResource(R.string.privacy_protect_backup),
                body = stringResource(R.string.privacy_password_min, BackupCrypto.MIN_PASSWORD),
                confirm = stringResource(R.string.privacy_choose_file),
                confirmTwice = true,
                onDone = { pw ->
                    onDialog(null)
                    state.pendingPassword = pw
                    state.launchExportEncrypted()
                },
                onDismiss = { onDialog(null) },
            )
        is PrivacyDialog.ImportPassword ->
            PasswordDialog(
                title = stringResource(R.string.privacy_backup_password),
                body = stringResource(R.string.privacy_backup_password_body),
                confirm = stringResource(R.string.privacy_unlock),
                confirmTwice = false,
                onDone = { pw ->
                    onDialog(null)
                    scope.launch {
                        val r = withContext(Dispatchers.Default) { runCatching { BackupCrypto.decrypt(d.envelope, pw) } }
                        pw.fill('\u0000')
                        r.fold({ state.onImportJson(it) }, { say(it.message ?: resources.getString(R.string.privacy_couldnt_open_backup)) })
                    }
                },
                onDismiss = { onDialog(null) },
            )
        null -> Unit
    }
}

@Composable
private fun PasswordDialog(
    title: String,
    body: String,
    confirm: String,
    confirmTwice: Boolean,
    onDone: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val tooShort = pw.length < BackupCrypto.MIN_PASSWORD
    val mismatch = confirmTwice && again != pw
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text(stringResource(R.string.privacy_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirmTwice) {
                    OutlinedTextField(
                        value = again,
                        onValueChange = { again = it },
                        label = { Text(stringResource(R.string.privacy_repeat_password)) },
                        singleLine = true,
                        isError = again.isNotEmpty() && mismatch,
                        supportingText = {
                            if (again.isNotEmpty() && mismatch) Text(stringResource(R.string.privacy_passwords_dont_match))
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !tooShort && !mismatch, onClick = { onDone(pw.toCharArray()) }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
