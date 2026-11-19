package com.julianrottenberg.verbatide.ui.screens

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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.BackupCrypto
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.HistoryManager
import com.julianrottenberg.verbatide.Provider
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
    var keepClip by rememberBooleanPref(WhisperAccessibilityService.KEY_KEEP_CLIPBOARD, false)
    var dialog by remember { mutableStateOf<PrivacyDialog?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingPassword by remember { mutableStateOf<CharArray?>(null) }
    // A parsed backup waiting for the user to review it in ImportReviewDialog.
    var importJson by remember { mutableStateOf<String?>(null) }

    fun startImport(json: String) {
        importJson = json
    }

    val storage by produceState<Storage?>(null, tick, refresh) {
        value =
            withContext(Dispatchers.IO) {
                Storage(
                    historyCount = HistoryManager.load(app).size,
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
                    val r = withContext(Dispatchers.IO) { runCatching { writeText(app, uri, fullExport(app, emptyMap())) } }
                    say(if (r.isSuccess) "Settings exported. API keys are not in the file." else "Export failed: ${r.exceptionOrNull()?.message}")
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
                                val secrets = currentSecrets(app)
                                val json = fullExport(app, secrets)
                                writeText(app, uri, BackupCrypto.encrypt(json, pw))
                                secrets.size
                            }
                        }
                    pw.fill('\u0000')
                    say(
                        r.fold(
                            { "Settings and $it API key(s) exported, protected by your password." },
                            { "Export failed: ${it.message}" },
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
                        text == null -> say("Couldn't read that file")
                        BackupCrypto.isEncrypted(text) -> dialog = PrivacyDialog.ImportPassword(text)
                        else -> startImport(text)
                    }
                }
            }
        }

    ScreenScaffold(title = "Privacy & data", onBack = nav::back, snackbarHostState = snackbar) {
        val s = storage
        settingsGroup(
            title = "History",
            key = "history",
            footer = "History stays on this phone, in Verbatide's private storage. It is never uploaded or included in Android backups.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Save dictations",
                            if (historyOn) "On · ${s?.historyCount ?: "…"} saved" else "Off · nothing new is saved",
                            AppIcons.History,
                            checked = historyOn,
                        ) { historyOn = it }
                    },
                    {
                        SettingsRow(
                            "Keep for",
                            if (maxDays == 0) "Until you delete them" else "$maxDays days",
                            AppIcons.Timer,
                            enabled = historyOn,
                        ) { dialog = PrivacyDialog.HistoryDays }
                    },
                    {
                        SettingsRow("Size limit", "$maxMb MB, oldest removed first", AppIcons.Storage, enabled = historyOn) {
                            dialog = PrivacyDialog.HistorySize
                        }
                    },
                    {
                        SettingsRow(
                            "Delete all history",
                            s?.historyCount?.let { if (it == 0) "Nothing saved" else "$it dictations and their recordings" },
                            AppIcons.Delete,
                            destructive = true,
                            enabled = (s?.historyCount ?: 0) > 0,
                        ) { dialog = PrivacyDialog.ClearHistory }
                    },
                ),
        )
        settingsGroup(
            title = "Recordings",
            key = "audio",
            footer = "Kept recordings let you re-transcribe a dictation with another provider or model. Off by default.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Keep recordings",
                            when {
                                !keepAudio -> "Off · transcripts only"
                                !historyOn -> "Paused while history is off"
                                else -> "On · ${s?.recordings ?: "…"} kept · ${mb(s?.recordingBytes)}"
                            },
                            AppIcons.Mic,
                            checked = keepAudio,
                        ) { on ->
                            if (!on && (s?.recordings ?: 0) > 0) dialog = PrivacyDialog.StopKeepingAudio else keepAudio = on
                        }
                    },
                    {
                        SettingsRow("Keep at most", "$audioCap recordings", AppIcons.Inventory2, enabled = keepAudio) {
                            dialog = PrivacyDialog.AudioCap
                        }
                    },
                    {
                        SettingsRow(
                            "Delete recordings",
                            if ((s?.recordings ?: 0) == 0) "None kept" else "${s?.recordings} files · ${mb(s?.recordingBytes)}",
                            AppIcons.Delete,
                            destructive = true,
                            enabled = (s?.recordings ?: 0) > 0,
                        ) { dialog = PrivacyDialog.DeleteRecordings }
                    },
                ),
        )
        settingsGroup(
            title = "Clipboard",
            key = "clipboard",
            footer =
                "Verbatide types into empty fields directly. Elsewhere it pastes through the clipboard, marks the clip " +
                    "as sensitive so keyboards and previews hide it, and clears it right after. If a field can't take the " +
                    "text, it stays on the clipboard so you can paste it yourself.",
            rows =
                listOf(
                    {
                        SwitchRow(
                            "Keep a copy on the clipboard",
                            if (keepClip) "On · each dictation stays on the clipboard" else "Off · clipboard is cleared after inserting",
                            AppIcons.ContentPaste,
                            checked = keepClip,
                        ) { keepClip = it }
                    },
                ),
        )
        settingsGroup(
            title = "API keys",
            key = "keys",
            rows =
                listOf(
                    {
                        SettingsRow(
                            if (s?.keysEncrypted == false) "Keys are NOT encrypted on this phone" else "Keys are encrypted",
                            if (s?.keysEncrypted == false) {
                                "This phone's keystore isn't available, so keys are stored in app-private storage without encryption."
                            } else {
                                "Stored with Android Keystore encryption. Excluded from Android backups and device transfer."
                            },
                            if (s?.keysEncrypted == false) AppIcons.Warning else AppIcons.Lock,
                            onClick = null,
                        )
                    },
                ),
        )
        settingsGroup(
            title = "Backup",
            key = "backup",
            footer = "An import shows every change it would make, including servers and keys, before anything is applied.",
            rows =
                listOf(
                    {
                        SettingsRow("Export settings", "Providers, cleanup, tones and dictionary to a file", AppIcons.FileUpload) {
                            dialog = PrivacyDialog.ExportChoice
                        }
                    },
                    {
                        SettingsRow("Import settings", "Review and apply a backup file", AppIcons.FileDownload) {
                            importer.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                        }
                    },
                ),
        )
    }

    when (val d = dialog) {
        PrivacyDialog.HistoryDays ->
            ChoiceDialog(
                title = "Keep history for",
                options = listOf(7, 30, 90, 365, 0),
                selected = maxDays,
                label = { if (it == 0) "Until I delete it" else "$it days" },
                onSelect = { maxDays = it },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.HistorySize ->
            ChoiceDialog(
                title = "History size limit",
                options = listOf(10, 25, 50, 100, 250),
                selected = maxMb,
                label = { "$it MB" },
                onSelect = { maxMb = it },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.AudioCap ->
            ChoiceDialog(
                title = "Keep at most",
                options = listOf(10, 25, 50, 100, 250, RecordingStore.MAX_KEEP),
                selected = audioCap,
                label = { "$it recordings" },
                description = { "About ${it * 2} MB for one-minute dictations" },
                onSelect = { audioCap = it },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.StopKeepingAudio ->
            ConfirmDialog(
                title = "Stop keeping recordings?",
                text = "${storage?.recordings} kept recordings (${mb(storage?.recordingBytes)}) will be deleted. Transcripts stay in history.",
                confirmLabel = "Delete recordings",
                destructive = true,
                onConfirm = {
                    keepAudio = false
                    scope.launch {
                        withContext(Dispatchers.IO) { RecordingStore.clear(app) }
                        refresh++
                        say("Recordings deleted")
                    }
                },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.DeleteRecordings ->
            ConfirmDialog(
                title = "Delete all recordings?",
                text = "${storage?.recordings} files (${mb(storage?.recordingBytes)}). Transcripts stay in history, but they can't be re-transcribed afterwards.",
                confirmLabel = "Delete recordings",
                destructive = true,
                onConfirm = {
                    scope.launch {
                        withContext(Dispatchers.IO) { RecordingStore.clear(app) }
                        refresh++
                        say("Recordings deleted")
                    }
                },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.ClearHistory ->
            ConfirmDialog(
                title = "Delete all history?",
                text = "${storage?.historyCount} dictations and their recordings will be deleted from this phone. This can't be undone.",
                confirmLabel = "Delete all",
                destructive = true,
                onConfirm = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            HistoryManager.clear(app)
                            RecordingStore.clear(app)
                        }
                        refresh++
                        say("History deleted")
                    }
                },
                onDismiss = { dialog = null },
            )
        PrivacyDialog.ExportChoice ->
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Export settings") },
                text = {
                    Text(
                        "Without keys, the file is safe to share. With keys, it is encrypted with a password you choose; " +
                            "you need that password to import it.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = { dialog = PrivacyDialog.ExportPassword }) { Text("With keys…") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        dialog = null
                        exportPlain.launch("verbatide-settings.json")
                    }) { Text("Without keys") }
                },
            )
        PrivacyDialog.ExportPassword ->
            PasswordDialog(
                title = "Protect the backup",
                body = "At least ${BackupCrypto.MIN_PASSWORD} characters. There is no way to recover it.",
                confirm = "Choose file",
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
                title = "Backup password",
                body = "This backup contains API keys and is password-protected.",
                confirm = "Unlock",
                confirmTwice = false,
                onDone = { pw ->
                    dialog = null
                    scope.launch {
                        val r = withContext(Dispatchers.Default) { runCatching { BackupCrypto.decrypt(d.envelope, pw) } }
                        pw.fill('\u0000')
                        r.fold({ startImport(it) }, { say(it.message ?: "Couldn't open the backup") })
                    }
                },
                onDismiss = { dialog = null },
            )
        null -> Unit
    }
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
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirmTwice) {
                    OutlinedTextField(
                        value = again,
                        onValueChange = { again = it },
                        label = { Text("Repeat password") },
                        singleLine = true,
                        isError = again.isNotEmpty() && mismatch,
                        supportingText = { if (again.isNotEmpty() && mismatch) Text("Passwords don't match") },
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun mb(bytes: Long?): String = if (bytes == null) "…" else "%.1f MB".format(bytes / 1_048_576.0)

private fun writeText(
    context: Context,
    uri: Uri,
    text: String,
) {
    context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
        ?: throw java.io.IOException("Couldn't open the file")
}

private fun readText(
    context: Context,
    uri: Uri,
): String {
    // A settings file is a few KB; refuse anything huge before parsing it.
    val stream = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Couldn't open the file")
    return stream.use { s ->
        // Bounded read by hand: InputStream.readNBytes needs API 33 and the app
        // runs from API 30, where it would crash.
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_BACKUP_BYTES) throw java.io.IOException("File too large to be a Verbatide backup")
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }
}

private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024

/** Settings, tones and dictionary, each read from where it really lives. */
private fun fullExport(
    context: Context,
    secrets: Map<String, String>,
): String =
    SettingsBackup.export(
        context.mainPrefs(),
        ToneManager.prefs(context),
        DictionaryManager.toJson(DictionaryManager.load(context)),
        secrets,
    )

/** Every stored key, for an encrypted export. Never written unencrypted. */
private fun currentSecrets(context: Context): Map<String, String> {
    // Provider-scoped slots only: the shared legacy slots need an owner stamp
    // to be readable, which an import may not set.
    val out = LinkedHashMap<String, String>()
    for (p in Provider.entries) {
        SecurePrefs.getSttApiKey(context, p).takeIf { it.isNotBlank() }?.let { out[SecurePrefs.sttKeyFor(p)] = it }
        SecurePrefs.getChatApiKey(context, p).takeIf { it.isNotBlank() }?.let { out[SecurePrefs.chatKeyFor(p)] = it }
    }
    return out
}
