package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.WebDavClient
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Privacy & data › Backup to your server: the optional WebDAV backup
 * (CloudBackup). Off until set up; everything is encrypted on the phone with
 * the user's backup password before it is uploaded.
 */

private sealed interface BackupDialog {
    data object Server : BackupDialog

    data object Password : BackupDialog

    /** The stored backup password did not open the file: ask for the one it was made with. */
    data object RestorePassword : BackupDialog

    data class ConfirmRestore(
        val payload: CloudBackup.Payload,
    ) : BackupDialog
}

@Stable
internal class CloudBackupState(
    val context: Context,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
    private val onRestoreSettings: (String) -> Unit,
) {
    private var dialog by mutableStateOf<BackupDialog?>(null)
    var busy by mutableStateOf(false)
        private set

    // Bumped after every change, so rows re-read the setup.
    var version by mutableIntStateOf(0)
        private set

    private fun str(
        id: Int,
        vararg args: Any,
    ) = context.getString(id, *args)

    fun configured(): Boolean = CloudBackup.config(context) != null

    fun backupNow() {
        if (busy) return
        busy = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { CloudBackup.backupNow(context) }
            busy = false
            version++
            onMessage(describe(outcome))
        }
    }

    fun restore(password: String? = null) {
        if (busy) return
        busy = true
        scope.launch {
            val (outcome, payload) = withContext(Dispatchers.IO) { CloudBackup.fetch(context, password) }
            busy = false
            when {
                payload != null -> dialog = BackupDialog.ConfirmRestore(payload)
                outcome == CloudBackup.Outcome.WrongPassword && password == null -> dialog = BackupDialog.RestorePassword
                else -> onMessage(describe(outcome))
            }
        }
    }

    private fun applyRestore(payload: CloudBackup.Payload) {
        scope.launch {
            val added = withContext(Dispatchers.IO) { if (payload.history.isEmpty()) 0 else HistoryManager.mergeRestored(context, payload.history) }
            if (payload.history.isNotEmpty()) {
                onMessage(
                    if (added == null) {
                        str(R.string.backup_restore_history_off)
                    } else {
                        context.resources.getQuantityString(R.plurals.backup_restore_history_added, added, added)
                    },
                )
            }
            // Settings go through the same review as a file import.
            onRestoreSettings(payload.settingsJson)
        }
    }

    fun describe(outcome: CloudBackup.Outcome): String =
        when (outcome) {
            is CloudBackup.Outcome.Done -> str(R.string.backup_done)
            CloudBackup.Outcome.NotConfigured -> str(R.string.backup_not_configured)
            CloudBackup.Outcome.Rejected -> str(R.string.backup_rejected)
            CloudBackup.Outcome.Missing -> str(R.string.backup_missing)
            CloudBackup.Outcome.WrongPassword -> str(R.string.backup_wrong_password)
            is CloudBackup.Outcome.Failed -> str(R.string.backup_failed, outcome.reason)
        }

    @Composable
    fun Dialogs() {
        when (val d = dialog) {
            null -> Unit
            BackupDialog.Server -> ServerDialog(onDismiss = { dialog = null }) { url, user, password ->
                saveServer(url, user, password)
            }
            BackupDialog.Password ->
                BackupPasswordDialog(
                    title = stringResource(R.string.backup_password_title),
                    body = pluralStringResource(R.plurals.backup_password_body, BackupCrypto.MIN_PASSWORD, BackupCrypto.MIN_PASSWORD),
                    onDismiss = { dialog = null },
                ) { pw ->
                    dialog = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { SecurePrefs.putKey(context, CloudBackup.SLOT_BACKUP_PASSWORD, pw) }
                        version++
                        onMessage(str(if (ok) R.string.backup_password_saved else R.string.backup_secret_not_stored))
                    }
                }
            BackupDialog.RestorePassword ->
                BackupPasswordDialog(
                    title = stringResource(R.string.backup_restore_password_title),
                    body = stringResource(R.string.backup_restore_password_body),
                    onDismiss = { dialog = null },
                    confirmLabel = stringResource(R.string.backup_restore_open),
                ) { pw ->
                    dialog = null
                    restore(pw)
                }
            is BackupDialog.ConfirmRestore -> {
                val p = d.payload
                val date = DateUtils.formatDateTime(context, p.created, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
                val parts =
                    listOfNotNull(
                        str(R.string.backup_contains_settings),
                        if (p.withKeys) str(R.string.backup_contains_keys) else null,
                        if (p.history.isNotEmpty()) context.resources.getQuantityString(R.plurals.backup_contains_history, p.history.size, p.history.size) else null,
                    )
                ConfirmDialog(
                    title = stringResource(R.string.backup_restore_title),
                    text = stringResource(R.string.backup_restore_text, date, parts.joinToString(", ")),
                    confirmLabel = stringResource(R.string.backup_restore_confirm),
                    destructive = false,
                    onConfirm = {
                        dialog = null
                        applyRestore(p)
                    },
                    onDismiss = { dialog = null },
                )
            }
        }
    }

    fun openServer() {
        dialog = BackupDialog.Server
    }

    fun openPassword() {
        dialog = BackupDialog.Password
    }

    private fun saveServer(
        url: String,
        user: String,
        password: String,
    ) {
        dialog = null
        scope.launch {
            val ok =
                withContext(Dispatchers.IO) {
                    AppPrefs.of(context).edit().putString(CloudBackup.KEY_URL, url.trim()).putString(CloudBackup.KEY_USER, user.trim()).apply()
                    // An empty password field keeps the stored one.
                    password.isEmpty() || SecurePrefs.putKey(context, CloudBackup.SLOT_SERVER_PASSWORD, password)
                }
            version++
            onMessage(str(if (ok) R.string.backup_server_saved else R.string.backup_secret_not_stored))
        }
    }
}

@Composable
internal fun rememberCloudBackupState(
    onMessage: (String) -> Unit,
    onRestoreSettings: (String) -> Unit,
): CloudBackupState {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember { CloudBackupState(context, scope, onMessage, onRestoreSettings) }
}

/** The rows; [autoOn] and friends are the screen's pref-backed states. */
internal fun LazyListScope.cloudBackupGroup(
    state: CloudBackupState,
    title: String,
    footer: String,
    serverSummary: String,
    passwordSet: Boolean,
    configured: Boolean,
    lastStatus: String,
    includeKeys: Boolean,
    onIncludeKeys: (Boolean) -> Unit,
    includeHistory: Boolean,
    onIncludeHistory: (Boolean) -> Unit,
    autoOn: Boolean,
    onAuto: (Boolean) -> Unit,
) {
    settingsGroup(
        title = title,
        key = "cloud-backup",
        footer = footer,
        rows =
            listOf<@Composable () -> Unit>(
                { SettingsRow(stringResource(R.string.backup_server), serverSummary, AppIcons.Cloud) { state.openServer() } },
                {
                    SettingsRow(
                        stringResource(R.string.backup_password),
                        stringResource(if (passwordSet) R.string.backup_password_set else R.string.backup_password_unset),
                        AppIcons.Lock,
                    ) { state.openPassword() }
                },
                {
                    SwitchRow(
                        stringResource(R.string.backup_include_keys),
                        stringResource(R.string.backup_include_keys_sub),
                        AppIcons.Key,
                        checked = includeKeys,
                        onCheckedChange = onIncludeKeys,
                    )
                },
                {
                    SwitchRow(
                        stringResource(R.string.backup_include_history),
                        stringResource(R.string.backup_include_history_sub),
                        AppIcons.History,
                        checked = includeHistory,
                        onCheckedChange = onIncludeHistory,
                    )
                },
                {
                    SwitchRow(
                        stringResource(R.string.backup_auto),
                        stringResource(R.string.backup_auto_sub),
                        AppIcons.Timer,
                        checked = autoOn && configured,
                        enabled = configured,
                        onCheckedChange = onAuto,
                    )
                },
                {
                    SettingsRow(
                        stringResource(R.string.backup_now),
                        if (state.busy) stringResource(R.string.backup_working) else lastStatus,
                        AppIcons.FileUpload,
                        enabled = configured && !state.busy,
                    ) { state.backupNow() }
                },
                {
                    SettingsRow(
                        stringResource(R.string.backup_restore),
                        stringResource(R.string.backup_restore_sub),
                        AppIcons.FileDownload,
                        enabled = configured && !state.busy,
                    ) { state.restore() }
                },
            ),
    )
}

/** "nextcloud.example.com · julian", or "Not set up". */
internal fun serverSummary(context: Context): String {
    val prefs = AppPrefs.of(context)
    val url = WebDavClient.folderUrl(prefs.getString(CloudBackup.KEY_URL, "").orEmpty())
    val user = prefs.getString(CloudBackup.KEY_USER, "").orEmpty()
    return if (url == null) context.getString(R.string.backup_server_unset) else listOf(url.host, user).filter { it.isNotBlank() }.joinToString(" · ")
}

internal fun lastStatusText(context: Context): String {
    val s = CloudBackup.lastStatus(AppPrefs.of(context)) ?: return context.getString(R.string.backup_never)
    val ago = DateUtils.getRelativeTimeSpanString(s.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    return if (s.ok) context.getString(R.string.backup_last_ok, ago) else context.getString(R.string.backup_last_failed, ago, s.reason)
}

@Composable
private fun ServerDialog(
    onDismiss: () -> Unit,
    onSave: (url: String, user: String, password: String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { AppPrefs.of(context) }
    var url by remember { mutableStateOf(prefs.getString(CloudBackup.KEY_URL, "").orEmpty()) }
    var user by remember { mutableStateOf(prefs.getString(CloudBackup.KEY_USER, "").orEmpty()) }
    // A secret is never put in saved instance state; it is typed again after process death.
    var password by remember { mutableStateOf("") }
    val urlOk = url.isBlank() || WebDavClient.folderUrl(url) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_server_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_server_body), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.backup_server_url)) },
                    placeholder = { Text("https://cloud.example.com/remote.php/dav/files/me/Verbatide/") },
                    singleLine = true,
                    isError = !urlOk,
                    supportingText = { if (!urlOk) Text(stringResource(R.string.backup_server_url_invalid)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text(stringResource(R.string.backup_server_user)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.backup_server_password)) },
                    supportingText = { Text(stringResource(R.string.backup_server_password_hint)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(url, user, password) }, enabled = urlOk && url.isNotBlank() && user.isNotBlank()) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun BackupPasswordDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    confirmLabel: String = stringResource(R.string.action_save),
    onSave: (String) -> Unit,
) {
    var pw by remember { mutableStateOf("") }
    val ok = pw.length >= BackupCrypto.MIN_PASSWORD
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text(stringResource(R.string.backup_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(pw) }, enabled = ok) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
