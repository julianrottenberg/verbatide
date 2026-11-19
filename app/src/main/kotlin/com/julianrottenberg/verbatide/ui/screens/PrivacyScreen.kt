package com.julianrottenberg.verbatide.ui.screens

import com.julianrottenberg.verbatide.AppPrefs
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SettingsBackup
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.mainPrefs
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberIntPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Storage(
    val historyCount: Int,
    val recordings: Int,
    val recordingBytes: Long,
    val keysEncrypted: Boolean,
)

private sealed interface PrivacyDialog {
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

@Composable
fun PrivacyScreen(nav: AppNav) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val app = context.applicationContext
    val prefs = rememberMainPrefs()
    val tick by rememberPrefsTick(prefs)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun say(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
    }

    var historyOn by rememberBooleanPref(HistoryManager.KEY_HISTORY_ENABLED, HistoryManager.DEF_HISTORY_ENABLED)
    var maxDays by rememberIntPref(HistoryManager.KEY_HISTORY_MAX_DAYS, HistoryManager.DEF_MAX_DAYS)
    var maxMb by rememberIntPref(HistoryManager.KEY_HISTORY_MAX_MB, HistoryManager.DEF_MAX_MB)
    var keepAudio by rememberBooleanPref(RecordingStore.KEY_KEEP_AUDIO, RecordingStore.DEF_KEEP_AUDIO)
    var audioCap by rememberIntPref(RecordingStore.KEY_KEEP_MAX, RecordingStore.DEF_KEEP_MAX)
    var keepClip by rememberBooleanPref(AppPrefs.KEY_KEEP_CLIPBOARD, false)
    var dialog by remember { mutableStateOf<PrivacyDialog?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingPassword by remember { mutableStateOf<CharArray?>(null) }
    // A parsed backup waiting for the user to review it in ImportReviewDialog.
    var importJson by remember { mutableStateOf<String?>(null) }

    fun startImport(json: String) {
        importJson = json
    }

    val cloud = rememberCloudBackupState(onMessage = ::say, onRestoreSettings = ::startImport)
    var backupKeys by rememberBooleanPref(CloudBackup.KEY_INCLUDE_KEYS, false)
    var backupHistory by rememberBooleanPref(CloudBackup.KEY_INCLUDE_HISTORY, false)
    var backupAuto by rememberBooleanPref(CloudBackup.KEY_AUTO, false)
    // Reads the Keystore: off the main thread, again after each change.
    val cloudSetup by produceState(CloudSetup(), cloud.version, tick, refresh) {
        value =
            withContext(Dispatchers.IO) {
                CloudSetup(
                    server = serverSummary(app),
                    passwordSet = SecurePrefs.getKey(app, CloudBackup.SLOT_BACKUP_PASSWORD).isNotBlank(),
                    configured = CloudBackup.config(app) != null,
                    last = lastStatusText(app),
                )
            }
    }

    val storage by produceState<Storage?>(null, tick, refresh) {
        value =
            withContext(Dispatchers.IO) {
                Storage(
                    historyCount = HistoryManager.count(app),
                    recordings = RecordingStore.count(app),
                    recordingBytes = RecordingStore.bytesUsed(app),
                    keysEncrypted = SecurePrefs.isEncrypted(app),
                )
            }
    }

    val exportPlain =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { writeText(app, uri, CloudBackup.settingsJson(app)) } }
                    say(if (r.isSuccess) resources.getString(R.string.privacy_exported) else resources.getString(R.string.privacy_export_failed, r.exceptionOrNull()?.message))
                }
            }
        }
    val exportEncrypted =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val pw = pendingPassword
            pendingPassword = null
            if (uri != null && pw != null) {
                scope.launch {
                    val r =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val secrets = CloudBackup.providerKeys(app)
                                val json = CloudBackup.settingsJson(app, secrets)
                                writeText(app, uri, BackupCrypto.encrypt(json, pw))
                                secrets.size
                            }
                        }
                    pw.fill('\u0000')
                    say(
                        r.fold(
                            { resources.getQuantityString(R.plurals.privacy_exported_keys, it, it) },
                            { resources.getString(R.string.privacy_export_failed, it.message) },
                        ),
                    )
                }
            } else {
                pw?.fill('\u0000')
            }
        }
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val text = withContext(Dispatchers.IO) { runCatching { readText(app, uri) }.getOrNull() }
                    when {
                        text == null -> say(resources.getString(R.string.privacy_couldnt_read))
                        BackupCrypto.isEncrypted(text) -> dialog = PrivacyDialog.ImportPassword(text)
                        else -> startImport(text)
                    }
                }
            }
        }

    ScreenScaffold(title = stringResource(R.string.settings_privacy), onBack = nav::back, snackbarHostState = snackbar) {
        val s = storage
        settingsGroup(
            title = resources.getString(R.string.privacy_history_title),
            key = "history",
            footer = resources.getString(R.string.privacy_history_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.privacy_save_dictations),
                            if (historyOn) {
                                stringResource(R.string.privacy_history_on, s?.historyCount?.toString() ?: "…")
                            } else {
                                stringResource(R.string.privacy_history_off)
                            },
                            AppIcons.History,
                            checked = historyOn,
                        ) { historyOn = it }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_keep_for),
                            if (maxDays == 0) {
                                stringResource(R.string.privacy_keep_forever)
                            } else {
                                pluralStringResource(R.plurals.privacy_keep_days, maxDays, maxDays)
                            },
                            AppIcons.Timer,
                            enabled = historyOn,
                        ) { dialog = PrivacyDialog.HistoryDays }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_size_limit),
                            stringResource(R.string.privacy_size_summary, maxMb),
                            AppIcons.Storage,
                            enabled = historyOn,
                        ) {
                            dialog = PrivacyDialog.HistorySize
                        }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_delete_all_history),
                            s?.historyCount?.let {
                                if (it == 0) {
                                    stringResource(R.string.privacy_nothing_saved)
                                } else {
                                    pluralStringResource(R.plurals.privacy_history_count, it, it)
                                }
                            },
                            AppIcons.Delete,
                            destructive = true,
                            enabled = (s?.historyCount ?: 0) > 0,
                        ) { dialog = PrivacyDialog.ClearHistory }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.privacy_recordings_title),
            key = "audio",
            footer = resources.getString(R.string.privacy_recordings_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.privacy_keep_recordings),
                            when {
                                !keepAudio -> stringResource(R.string.privacy_recordings_off)
                                !historyOn -> stringResource(R.string.privacy_recordings_paused)
                                else -> stringResource(R.string.privacy_recordings_on, s?.recordings?.toString() ?: "…", mb(s?.recordingBytes))
                            },
                            AppIcons.Mic,
                            checked = keepAudio,
                        ) { on ->
                            if (!on && (s?.recordings ?: 0) > 0) dialog = PrivacyDialog.StopKeepingAudio else keepAudio = on
                        }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_keep_at_most),
                            pluralStringResource(R.plurals.privacy_recordings_count, audioCap, audioCap),
                            AppIcons.Inventory2,
                            enabled = keepAudio,
                        ) {
                            dialog = PrivacyDialog.AudioCap
                        }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_delete_recordings),
                            if ((s?.recordings ?: 0) == 0) {
                                stringResource(R.string.privacy_none_kept)
                            } else {
                                stringResource(R.string.privacy_recording_files, s?.recordings.toString(), mb(s?.recordingBytes))
                            },
                            AppIcons.Delete,
                            destructive = true,
                            enabled = (s?.recordings ?: 0) > 0,
                        ) { dialog = PrivacyDialog.DeleteRecordings }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.privacy_clipboard_title),
            key = "clipboard",
            footer = resources.getString(R.string.privacy_clipboard_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SwitchRow(
                            stringResource(R.string.privacy_keep_clip_title),
                            if (keepClip) stringResource(R.string.privacy_keep_clip_on) else stringResource(R.string.privacy_keep_clip_off),
                            AppIcons.ContentPaste,
                            checked = keepClip,
                        ) { keepClip = it }
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.privacy_keys_title),
            key = "keys",
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            if (s?.keysEncrypted == false) {
                                stringResource(R.string.privacy_keys_not_encrypted)
                            } else {
                                stringResource(R.string.privacy_keys_encrypted)
                            },
                            if (s?.keysEncrypted == false) {
                                stringResource(R.string.privacy_keys_not_encrypted_body)
                            } else {
                                stringResource(R.string.privacy_keys_encrypted_body)
                            },
                            if (s?.keysEncrypted == false) AppIcons.Warning else AppIcons.Lock,
                            onClick = null,
                        )
                    },
                ),
        )
        settingsGroup(
            title = resources.getString(R.string.privacy_backup_title),
            key = "backup",
            footer = resources.getString(R.string.privacy_backup_footer),
            rows =
                listOf<@Composable () -> Unit>(
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_export),
                            stringResource(R.string.privacy_export_sub),
                            AppIcons.FileUpload,
                        ) {
                            dialog = PrivacyDialog.ExportChoice
                        }
                    },
                    {
                        SettingsRow(
                            stringResource(R.string.privacy_import),
                            stringResource(R.string.privacy_import_sub),
                            AppIcons.FileDownload,
                        ) {
                            importer.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                        }
                    },
                ),
        )
        cloudBackupGroup(
            state = cloud,
            title = resources.getString(R.string.backup_title),
            footer = resources.getString(R.string.backup_footer),
            serverSummary = cloudSetup.server,
            passwordSet = cloudSetup.passwordSet,
            configured = cloudSetup.configured,
            lastStatus = cloudSetup.last,
            includeKeys = backupKeys,
            onIncludeKeys = { backupKeys = it },
            includeHistory = backupHistory,
            onIncludeHistory = { backupHistory = it },
            autoOn = backupAuto,
            onAuto = { backupAuto = it },
        )
    }

    when (val d = dialog) {
        PrivacyDialog.HistoryDays ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_keep_history),
                options = listOf(7, 30, 90, 365, 0),
                selected = maxDays,
                label = {
                    if (it == 0) {
                        resources.getString(R.string.privacy_dialog_until_delete)
                    } else {
                        resources.getQuantityString(R.plurals.privacy_keep_days, it, it)
                    }
                },
                onSelect = { maxDays = it },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.HistorySize ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_history_size),
                options = listOf(10, 25, 50, 100, 250),
                selected = maxMb,
                label = { "$it MB" },
                onSelect = { maxMb = it },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.AudioCap ->
            ChoiceDialog(
                title = stringResource(R.string.privacy_dialog_audio_cap),
                options = listOf(10, 25, 50, 100, 250, RecordingStore.MAX_KEEP),
                selected = audioCap,
                label = { resources.getQuantityString(R.plurals.privacy_recordings_count, it, it) },
                description = { resources.getString(R.string.privacy_dialog_audio_cap_desc, it * 2) },
                onSelect = { audioCap = it },
                onDismiss = { dialog = null },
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
                    keepAudio = false
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) { RecordingStore.clear(app) }
                        refresh++
                        say(resources.getString(if (cleared) R.string.privacy_recordings_deleted else R.string.privacy_recordings_delete_failed))
                    }
                },
                onDismiss = { dialog = null },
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
                        refresh++
                        say(resources.getString(if (cleared) R.string.privacy_recordings_deleted else R.string.privacy_recordings_delete_failed))
                    }
                },
                onDismiss = { dialog = null },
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
                        refresh++
                        say(resources.getString(if (cleared) R.string.privacy_history_deleted else R.string.history_clear_failed))
                    }
                },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.ExportChoice ->
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(stringResource(R.string.privacy_export)) },
                text = {
                    Text(stringResource(R.string.privacy_export_text))
                },
                confirmButton = {
                    TextButton(onClick = { dialog = PrivacyDialog.ExportPassword }) { Text(stringResource(R.string.privacy_export_with_keys)) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        dialog = null
                        exportPlain.launch("verbatide-settings.json")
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
                    dialog = null
                    pendingPassword = pw
                    exportEncrypted.launch("verbatide-settings-with-keys.json")
                },
                onDismiss = { dialog = null },
            )
        is PrivacyDialog.ImportPassword ->
            PasswordDialog(
                title = stringResource(R.string.privacy_backup_password),
                body = stringResource(R.string.privacy_backup_password_body),
                confirm = stringResource(R.string.privacy_unlock),
                confirmTwice = false,
                onDone = { pw ->
                    dialog = null
                    scope.launch {
                        val r = withContext(Dispatchers.Default) { runCatching { BackupCrypto.decrypt(d.envelope, pw) } }
                        pw.fill('\u0000')
                        r.fold({ startImport(it) }, { say(it.message ?: resources.getString(R.string.privacy_couldnt_open_backup)) })
                    }
                },
                onDismiss = { dialog = null },
            )
        null -> Unit
    }
    cloud.Dialogs()
    importJson?.let { json ->
        ImportReviewDialog(
            json = json,
            onMessage = ::say,
            onDismiss = {
                importJson = null
                refresh++
            },
        )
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

private fun mb(bytes: Long?): String = if (bytes == null) "…" else "%.1f MB".format(bytes / 1_048_576.0)

private fun writeText(
    context: Context,
    uri: Uri,
    text: String,
) {
    context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
        ?: throw java.io.IOException(context.getString(R.string.privacy_file_open_failed))
}

private fun readText(
    context: Context,
    uri: Uri,
): String {
    // A settings file is a few KB; refuse anything huge before parsing it.
    val stream = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException(context.getString(R.string.privacy_file_open_failed))
    return stream.use { s ->
        // Bounded read by hand: InputStream.readNBytes needs API 33 and the app
        // runs from API 30, where it would crash.
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BACKUP_BYTES) throw java.io.IOException(context.getString(R.string.privacy_file_too_large))
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }
}

private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024

/** What the backup rows show; read off the main thread. */
private data class CloudSetup(
    val server: String = "",
    val passwordSet: Boolean = false,
    val configured: Boolean = false,
    val last: String = "",
)
