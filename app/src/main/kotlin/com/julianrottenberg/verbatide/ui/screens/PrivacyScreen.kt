package com.julianrottenberg.verbatide.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.CloudBackup
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.RecordingStore
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.SummaryChip
import com.julianrottenberg.verbatide.ui.components.SwitchRow
import com.julianrottenberg.verbatide.ui.components.activeNow
import com.julianrottenberg.verbatide.ui.components.advancedSwitch
import com.julianrottenberg.verbatide.ui.components.rememberShowAdvanced
import com.julianrottenberg.verbatide.ui.components.settingsGroup
import com.julianrottenberg.verbatide.ui.rememberBooleanPref
import com.julianrottenberg.verbatide.ui.rememberIntPref
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Storage(
    val historyCount: Int,
    val recordings: Int,
    val recordingBytes: Long,
    val keysEncrypted: Boolean,
)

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

    var advanced by rememberShowAdvanced()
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

    val summary =
        buildList {
            add(
                SummaryChip(
                    when {
                        !historyOn -> stringResource(R.string.settings_summary_history_off)
                        maxDays == 0 -> stringResource(R.string.summary_history_forever)
                        else -> pluralStringResource(R.plurals.summary_history_days, maxDays, maxDays)
                    },
                    AppIcons.History,
                ),
            )
            add(
                SummaryChip(
                    stringResource(if (keepAudio) R.string.summary_recordings_kept else R.string.summary_recordings_not_kept),
                    AppIcons.Mic,
                ),
            )
            if (keepClip) add(SummaryChip(stringResource(R.string.summary_clipboard_kept), AppIcons.ContentPaste, warning = true))
        }
    ScreenScaffold(
        title = stringResource(R.string.settings_privacy),
        onBack = nav::back,
        snackbarHostState = snackbar,
        // Wide windows: what is kept on the left, keys and backups on the right.
        secondary = {
            val s = storage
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
        if (advanced) cloudBackupGroup(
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
        advancedSwitch(advanced) { advanced = it }
        },
    ) {
        activeNow(summary)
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
                    *advancedOnly(advanced) {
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
                    *advancedOnly(advanced) {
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
    }

    PrivacyDialogs(
        dialog = dialog,
        onDialog = { dialog = it },
        storage = storage,
        maxDays = maxDays,
        onMaxDays = { maxDays = it },
        maxMb = maxMb,
        onMaxMb = { maxMb = it },
        audioCap = audioCap,
        onAudioCap = { audioCap = it },
        onKeepAudio = { keepAudio = it },
        app = app,
        onRefresh = { refresh++ },
        onPendingPassword = { pendingPassword = it },
        exportPlain = exportPlain,
        exportEncrypted = exportEncrypted,
        say = ::say,
        onImportJson = ::startImport,
    )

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

/** A row that only the advanced settings show: nothing when [on] is false. */
private fun advancedOnly(
    on: Boolean,
    row: @Composable () -> Unit,
): Array<@Composable () -> Unit> = if (on) arrayOf(row) else emptyArray()

internal fun mb(bytes: Long?): String = if (bytes == null) "…" else "%.1f MB".format(bytes / 1_048_576.0)

/** What the backup rows show; read off the main thread. */
private data class CloudSetup(
    val server: String = "",
    val passwordSet: Boolean = false,
    val configured: Boolean = false,
    val last: String = "",
)
