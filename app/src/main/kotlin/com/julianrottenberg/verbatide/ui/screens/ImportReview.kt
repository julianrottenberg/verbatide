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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.AdvancedSettings
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.DictionaryManager
import com.julianrottenberg.verbatide.DictionaryNotSaved
import com.julianrottenberg.verbatide.LocalEngine
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.R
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
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var applying by remember { mutableStateOf(false) }
    val plan by produceState<SettingsBackup.ImportPlan?>(null, json) {
        value = withContext(Dispatchers.IO) { SettingsBackup.plan(app.mainPrefs(), ToneManager.prefs(app), json) }
    }
    val p = plan

    AlertDialog(
        onDismissRequest = { if (!applying) onDismiss() },
        icon = { Icon(AppIcons.FileDownload, contentDescription = null) },
        title = { Text(stringResource(R.string.import_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    p == null -> CircularProgressIndicator(Modifier.size(32.dp))
                    p.error != null -> Text(stringResource(R.string.import_invalid, p.error ?: ""))
                    p.isEmpty && p.rejected.isEmpty() -> Text(stringResource(R.string.import_no_changes))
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
                            val applied = withContext(Dispatchers.IO) { apply(app, p) }
                            applying = false
                            val skipped = applied.keysSkipped
                            onMessage(
                                applied.result.fold(
                                    { resources.getQuantityString(R.plurals.import_applied, n, n) },
                                    {
                                        if (it is DictionaryNotSaved) {
                                            resources.getString(R.string.import_dictionary_not_saved)
                                        } else {
                                            resources.getString(R.string.import_failed, it.message)
                                        }
                                    },
                                ) + if (skipped > 0) "\n" + resources.getQuantityString(R.plurals.import_keys_skipped, skipped, skipped) else "",
                            )
                            onDismiss()
                        }
                    },
                ) { Text(pluralStringResource(R.plurals.import_apply, n, n)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !applying, onClick = onDismiss) {
                Text(
                    if (p == null || p.error != null || p.isEmpty) {
                        stringResource(R.string.action_close)
                    } else {
                        stringResource(R.string.action_cancel)
                    },
                )
            }
        },
    )
}

/** Settings applied, and keys that were skipped because they could not be stored encrypted. */
private data class Applied(
    val result: Result<Int>,
    val keysSkipped: Int,
)

private fun apply(
    app: Context,
    plan: SettingsBackup.ImportPlan,
): Applied {
    val prefs = app.mainPrefs()
    val modelBefore = prefs.getString(AppPrefs.KEY_MODEL_NAME, null)
    var skipped = 0
    val result =
        SettingsBackup.apply(
            plan,
            prefs,
            ToneManager.prefs(app),
            // An import never asks for plaintext consent: a key that cannot be
            // encrypted now is skipped and reported, not stored in the clear.
            putKey = { k, v -> if (!SecurePrefs.putKey(app, k, v)) skipped++ },
            // putKey with a blank value removes the slot from both stores.
            clearKey = { k -> SecurePrefs.putKey(app, k, "") },
            onDictionary = { DictionaryManager.save(app, DictionaryManager.fromJson(it)) },
        )
    if (prefs.getString(AppPrefs.KEY_MODEL_NAME, null) != modelBefore) LocalEngine.reloadAsync(app)
    // A restored setup that the basic screens would hide stays visible.
    AdvancedSettings.revealIfConfigured(app)
    return Applied(result, skipped)
}

@Composable
private fun PlanDetails(p: SettingsBackup.ImportPlan) {
    val context = LocalContext.current
    val resources = LocalResources.current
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
                Text(stringResource(R.string.import_different_server), style = MaterialTheme.typography.titleSmall, color = ext.onWarningContainer)
            }
            for (e in p.endpoints) {
                val isStt = e.key.contains("stt")
                val purpose = resources.getString(if (isStt) R.string.import_purpose_transcription else R.string.import_purpose_cleanup)
                val payload = resources.getString(if (isStt) R.string.import_payload_audio else R.string.import_payload_text)
                Text(
                    if (e.oldHost != null) {
                        resources.getString(R.string.import_endpoint_instead, purpose, payload, prettyHost(context, e.newHost), prettyHost(context, e.oldHost))
                    } else {
                        resources.getString(R.string.import_endpoint_row, purpose, payload, prettyHost(context, e.newHost))
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.onWarningContainer,
                )
            }
            if (p.clearSecrets.isNotEmpty()) {
                Text(
                    stringResource(R.string.import_clear_secret),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.onWarningContainer,
                )
            }
        }
    }
    if (p.secretSlots.isNotEmpty()) {
        Section(stringResource(R.string.import_keys_section)) {
            p.secretSlots.forEach { Text(stringResource(R.string.import_replaces, slotLabel(context, it)), style = MaterialTheme.typography.bodyMedium) }
        }
    }
    val settings = p.changes
    if (settings.isNotEmpty()) {
        Section(stringResource(R.string.import_settings_section, settings.size)) {
            settings.forEach { c ->
                Text(
                    stringResource(R.string.import_change, settingLabel(context, c.key), display(context, c.key, c.oldValue), display(context, c.key, c.newValue)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    if (p.rejected.isNotEmpty()) {
        Section(stringResource(R.string.import_ignored_section, p.rejected.size)) {
            p.rejected.forEach {
                Text(
                    stringResource(R.string.import_rejected_line, settingLabel(context, it.key), rejectReason(context, it.reason)),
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
internal fun prettyHost(
    context: Context,
    authority: String?,
): String {
    if (authority == null) return context.getString(R.string.import_pretty_host_nowhere)
    val m = Regex("^(\\w+)://([^:]+):(\\d+)$").find(authority) ?: return authority
    val (scheme, host, port) = m.destructured
    val defaultPort = (scheme == "https" && port == "443") || (scheme == "http" && port == "80")
    return (if (scheme == "http") "http://" else "") + host + (if (defaultPort) "" else ":$port")
}

private fun slotLabel(
    context: Context,
    slot: String,
): String {
    val purpose =
        when {
            slot.startsWith("stt_api_key") -> context.getString(R.string.import_slot_purpose_transcription)
            slot.startsWith("chat_api_key") -> context.getString(R.string.import_slot_purpose_cleanup)
            else -> context.getString(R.string.import_slot_purpose_shared)
        }
    val provider =
        slot
            .substringAfter("api_key", "")
            .removePrefix("_")
            .takeIf { it.isNotEmpty() }
            ?.let { name -> Provider.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.displayName ?: name }
    return if (provider != null) {
        context.getString(R.string.import_slot_key, purpose, provider)
    } else {
        context.getString(R.string.import_slot_key_plain, purpose)
    }
}

private val LABELS =
    mapOf(
        AppPrefs.KEY_USE_LOCAL to R.string.import_setting_use_local,
        AppPrefs.KEY_CLEANUP_ON to R.string.import_setting_use_post_processing,
        "stt_chain" to R.string.import_setting_stt_chain,
        "chat_chain" to R.string.import_setting_chat_chain,
        AppPrefs.KEY_STT_LANGUAGE to R.string.import_setting_stt_language,
        AppPrefs.KEY_MODEL_NAME to R.string.import_setting_model_name,
        "custom_stt_base_url" to R.string.import_setting_custom_stt_base_url,
        "custom_stt_model" to R.string.import_setting_custom_stt_model,
        "custom_chat_base_url" to R.string.import_setting_custom_chat_base_url,
        "custom_chat_model" to R.string.import_setting_custom_chat_model,
        "cleanup_level" to R.string.import_setting_cleanup_level,
        "cleanup_guard" to R.string.import_setting_cleanup_guard,
        "custom_post_processing_prompt" to R.string.import_setting_custom_post_processing_prompt,
        "post_processing_prompt" to R.string.import_setting_post_processing_prompt,
        AppPrefs.KEY_REASONING to R.string.import_setting_reasoning_effort,
        "history_enabled" to R.string.import_setting_history_enabled,
        "history_max_mb" to R.string.import_setting_history_max_mb,
        "history_max_days" to R.string.import_setting_history_max_days,
        "keep_audio" to R.string.import_setting_keep_audio,
        "keep_audio_max" to R.string.import_setting_keep_audio_max,
        "local_cloud_fallback" to R.string.import_setting_local_cloud_fallback,
        "keep_clipboard_copy" to R.string.import_setting_keep_clipboard_copy,
        "bubble_haptics" to R.string.import_setting_bubble_haptics,
        "bubble_size_pct" to R.string.import_setting_bubble_size,
        "bubble_transparency_pct" to R.string.import_setting_bubble_transparency,
        "usage_check_daily" to R.string.import_setting_usage_check_daily,
        "dictionary" to R.string.import_setting_dictionary,
        "dictionary_enabled" to R.string.import_setting_dictionary_enabled,
        "voice_commands_enabled" to R.string.import_setting_voice_commands_enabled,
    )

/**
 * The import's reasons are fixed English notes (they are data, like history
 * failure notes); shown in the user's language. An unknown note is shown as
 * it is rather than hidden.
 */
private fun rejectReason(
    context: Context,
    reason: String,
): String =
    when (reason) {
        "no tone prefs supplied" -> R.string.import_reason_no_tones
        "expected a string" -> R.string.import_reason_string
        "contains an unknown provider name" -> R.string.import_reason_provider
        "not a known on-device model" -> R.string.import_reason_model
        "expected true or false" -> R.string.import_reason_boolean
        "expected a whole number" -> R.string.import_reason_number
        "unknown key", "unknown tone key" -> R.string.import_reason_unknown
        "contains entries without a word or phrase" -> R.string.import_reason_dictionary
        "not a credential slot" -> R.string.import_reason_slot
        "key without a provider; add it under Transcription or Cleanup" -> R.string.import_reason_orphan_key
        "not a valid https endpoint" -> R.string.import_reason_endpoint
        "cleartext http is only allowed for localhost" -> R.string.import_reason_cleartext
        else -> null
    }?.let { context.getString(it) } ?: reason

private fun settingLabel(
    context: Context,
    key: String,
): String =
    LABELS[key]?.let { context.getString(it) }
        ?: when {
            key.startsWith("stt_model_override_") ->
                context.getString(R.string.import_override_stt, key.removePrefix("stt_model_override_"))
            key.startsWith("chat_model_override_") ->
                context.getString(R.string.import_override_chat, key.removePrefix("chat_model_override_"))
            key.startsWith("tone_") || key.contains("tone") || key.contains("mapping") -> context.getString(R.string.import_label_tones)
            else -> key
        }

private fun display(
    context: Context,
    key: String,
    value: String?,
): String {
    if (value == null) return context.getString(R.string.import_display_not_set)
    if (key.contains("prompt") || key.contains("tone") || key.contains("mapping") || key.contains("override")) {
        if (key.contains("prompt") || value.length > 40) return context.getString(R.string.import_display_characters, value.length)
    }
    return when (value) {
        "true" -> context.getString(R.string.import_display_on)
        "false" -> context.getString(R.string.import_display_off)
        else -> if (value.length > 60) value.take(57) + "…" else value
    }
}
