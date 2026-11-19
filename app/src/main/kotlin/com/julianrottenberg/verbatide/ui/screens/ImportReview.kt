package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.LocalEngine
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SettingsBackup
import com.julianrottenberg.verbatide.ToneManager
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.mainPrefs
import com.julianrottenberg.verbatide.ui.theme.VerbatideThemeExt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shows exactly what a backup would change and applies it only after the user
 * confirms. Server changes and key replacements come first and are called
 * out, because those decide where audio, text and keys go. Nothing is written
 * before "Apply" (SettingsBackup.plan is read-only).
 */
@Composable
fun ImportReviewDialog(
    json: String,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var applying by remember { mutableStateOf(false) }
    val plan by produceState<SettingsBackup.ImportPlan?>(null, json) {
        value = withContext(Dispatchers.IO) { SettingsBackup.plan(app.mainPrefs(), ToneManager.prefs(app), json) }
    }
    val p = plan

    AlertDialog(
        onDismissRequest = { if (!applying) onDismiss() },
        icon = { Icon(AppIcons.FileDownload, contentDescription = null) },
        title = { Text("Review import") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    p == null -> CircularProgressIndicator(Modifier.size(32.dp))
                    p.error != null -> Text("This isn't a Verbatide settings file (${p.error}). Nothing was changed.")
                    p.isEmpty && p.rejected.isEmpty() -> Text("Your settings already match this file. Nothing to change.")
                    else -> PlanDetails(p)
                }
            }
        },
        confirmButton = {
            val n = p?.let { it.changes.size + it.secretSlots.size + it.clearSecrets.size } ?: 0
            if (p != null && p.error == null && !p.isEmpty) {
                TextButton(
                    enabled = !applying,
                    onClick = {
                        applying = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { apply(app, p) }
                            applying = false
                            onMessage(
                                result.fold(
                                    { "Imported $n change${if (n == 1) "" else "s"}" },
                                    { "Import failed: ${it.message}" },
                                ),
                            )
                            onDismiss()
                        }
                    },
                ) { Text("Apply $n change${if (n == 1) "" else "s"}") }
            }
        },
        dismissButton = {
            TextButton(enabled = !applying, onClick = onDismiss) {
                Text(if (p == null || p.error != null || p.isEmpty) "Close" else "Cancel")
            }
        },
    )
}

private fun apply(
    app: Context,
    plan: SettingsBackup.ImportPlan,
): Result<Int> {
    val prefs = app.mainPrefs()
    val modelBefore = prefs.getString("model_name", null)
    val result =
        SettingsBackup.apply(
            plan,
            prefs,
            ToneManager.prefs(app),
            putKey = { k, v -> SecurePrefs.putKey(app, k, v) },
            // putKey with a blank value removes the slot from both stores.
            clearKey = { k -> SecurePrefs.putKey(app, k, "") },
            onDictionary = { DictionaryManager.save(app, DictionaryManager.fromJson(it)) },
        )
    if (prefs.getString("model_name", null) != modelBefore) LocalEngine.reloadAsync(app)
    return result
}

@Composable
private fun PlanDetails(p: SettingsBackup.ImportPlan) {
    val ext = VerbatideThemeExt.colors
    if (p.endpoints.isNotEmpty() || p.clearSecrets.isNotEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(ext.warningContainer, MaterialTheme.shapes.medium)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Warning, contentDescription = null, tint = ext.onWarningContainer, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Different server", style = MaterialTheme.typography.titleSmall, color = ext.onWarningContainer)
            }
            for (e in p.endpoints) {
                Text(
                    "${if (e.key.contains("stt")) "Transcription" else "Cleanup"} (Custom) would send your " +
                        "${if (e.key.contains("stt")) "audio" else "text"} to ${prettyHost(e.newHost)}" +
                        (e.oldHost?.let { " instead of ${prettyHost(it)}" } ?: "") + ".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.onWarningContainer,
                )
            }
            if (p.clearSecrets.isNotEmpty()) {
                Text(
                    "Your saved Custom key will be removed, so it is never sent to the new server. Add a key for it afterwards if you trust it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.onWarningContainer,
                )
            }
        }
    }
    if (p.secretSlots.isNotEmpty()) {
        Section("API keys in this file") {
            p.secretSlots.forEach { Text("Replaces ${slotLabel(it)}", style = MaterialTheme.typography.bodyMedium) }
        }
    }
    val settings = p.changes
    if (settings.isNotEmpty()) {
        Section("Settings (${settings.size})") {
            settings.forEach { c ->
                Text(
                    "${settingLabel(c.key)}: ${display(c.key, c.oldValue)} → ${display(c.key, c.newValue)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    if (p.rejected.isNotEmpty()) {
        Section("Ignored (${p.rejected.size})") {
            p.rejected.forEach {
                Text(
                    "${it.key}: ${it.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Section(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        content()
    }
}

/** "https://example.com:443" -> "example.com"; keeps non-default ports and http. */
internal fun prettyHost(authority: String?): String {
    if (authority == null) return "nowhere"
    val m = Regex("^(\\w+)://([^:]+):(\\d+)$").find(authority) ?: return authority
    val (scheme, host, port) = m.destructured
    val defaultPort = (scheme == "https" && port == "443") || (scheme == "http" && port == "80")
    return (if (scheme == "http") "http://" else "") + host + (if (defaultPort) "" else ":$port")
}

private fun slotLabel(slot: String): String {
    val purpose =
        when {
            slot.startsWith("stt_api_key") -> "transcription"
            slot.startsWith("chat_api_key") -> "cleanup"
            else -> "shared"
        }
    val provider =
        slot
            .substringAfter("api_key", "")
            .removePrefix("_")
            .takeIf { it.isNotEmpty() }
            ?.let { name -> Provider.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.displayName ?: name }
    return if (provider != null) "the $provider $purpose key" else "the $purpose key"
}

private val LABELS =
    mapOf(
        "use_local" to "Transcribe on this phone",
        "use_post_processing" to "Clean up transcripts",
        "stt_chain" to "Transcription providers",
        "chat_chain" to "Cleanup providers",
        "stt_language" to "Language",
        "model_name" to "On-device model",
        "custom_stt_base_url" to "Custom transcription address",
        "custom_stt_model" to "Custom transcription model",
        "custom_chat_base_url" to "Custom cleanup address",
        "custom_chat_model" to "Custom cleanup model",
        "cleanup_level" to "Cleanup level",
        "cleanup_guard" to "Protect my wording",
        "custom_post_processing_prompt" to "Custom prompt",
        "post_processing_prompt" to "Old cleanup prompt",
        "reasoning_effort" to "Reasoning effort",
        "history_enabled" to "Save dictations",
        "history_max_mb" to "History size limit (MB)",
        "history_max_days" to "Keep history (days)",
        "keep_audio" to "Keep recordings",
        "keep_audio_max" to "Keep at most (recordings)",
        "local_cloud_fallback" to "Use the cloud if the on-device model isn't ready",
        "keep_clipboard_copy" to "Keep a copy on the clipboard",
        "bubble_haptics" to "Vibrate on start and stop",
        "usage_check_daily" to "Check usage daily",
        "dictionary" to "Dictionary",
        "dictionary_enabled" to "Dictionary on",
        "voice_commands_enabled" to "Voice commands",
    )

private fun settingLabel(key: String): String =
    LABELS[key]
        ?: when {
            key.startsWith("stt_model_override_") -> "Transcription model for ${key.removePrefix("stt_model_override_")}"
            key.startsWith("chat_model_override_") -> "Cleanup model for ${key.removePrefix("chat_model_override_")}"
            key.startsWith("tone_") || key.contains("tone") || key.contains("mapping") -> "App tones"
            else -> key
        }

private fun display(
    key: String,
    value: String?,
): String {
    if (value == null) return "not set"
    if (key.contains("prompt") || key.contains("tone") || key.contains("mapping") || key.contains("override")) {
        if (key.contains("prompt") || value.length > 40) return "${value.length} characters"
    }
    return when (value) {
        "true" -> "on"
        "false" -> "off"
        else -> if (value.length > 60) value.take(57) + "…" else value
    }
}
