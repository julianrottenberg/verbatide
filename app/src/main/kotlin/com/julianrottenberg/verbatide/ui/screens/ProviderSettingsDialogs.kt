package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.TextFieldDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------
// Dialogs
// ---------------------------------------------------------------------------

private fun keyPlaceholder(p: Provider): String =
    when (p) {
        Provider.MINIMAX -> "JWT from platform.minimax.io"
        Provider.GROQ -> "gsk_..."
        Provider.OPENROUTER -> "sk-or-..."
        Provider.TOGETHER -> "tgp_..."
        Provider.FAL -> "fal.ai/dashboard/keys"
        else -> "sk-..."
    }

@Composable
fun ProviderSettingsDialogs(state: ProviderSettingsState) {
    val resources = LocalResources.current
    // Checked when a dialog is open; SecurePrefs caches the keystore handle.
    val keysEncrypted =
        produceState(true, state.dialog) {
            value = withContext(Dispatchers.IO) { SecurePrefs.isEncrypted(state.appContext) }
        }.value
    val stt = state.purpose == Purpose.STT
    when (val d = state.dialog) {
        null -> Unit
        is ProviderDialog.Key -> {
            val p = d.provider
            val info = state.keyInfo(p)
            val usedFor = state.purposeWord
            val support =
                when {
                    info != null && info.present && !keysEncrypted ->
                        stringResource(R.string.providers_key_current_warn, info.masked, usedFor)
                    info != null && info.present -> stringResource(R.string.providers_key_current, info.masked, usedFor)
                    !keysEncrypted -> stringResource(R.string.providers_key_used_for_warn, usedFor)
                    else -> stringResource(R.string.providers_key_used_for, usedFor)
                } +
                    // fal.ai needs each recording uploaded to its storage first,
                    // and Verbatide has no way to delete that copy afterwards.
                    if (p == Provider.FAL && stt) "\n\n" + stringResource(R.string.providers_fal_storage_note) else ""
            val keyBlank = stringResource(R.string.providers_key_blank)
            val keySpaces = stringResource(R.string.providers_key_spaces)
            TextFieldDialog(
                title = stringResource(R.string.providers_key_title, p.displayName),
                initial = "",
                label = stringResource(R.string.providers_api_key),
                placeholder = keyPlaceholder(p),
                supportingText = support,
                secret = true,
                saveLabel = stringResource(R.string.providers_save_key),
                validate = { v ->
                    when {
                        v.isBlank() -> keyBlank
                        v.any { it.isWhitespace() } -> keySpaces
                        else -> null
                    }
                },
                onSave = { state.saveKey(p, it) },
                onDismiss = { state.closeIf(d) },
                extraButton =
                    if (info?.present == true) {
                        {
                            TextButton(onClick = { state.dialog = ProviderDialog.RemoveKey(p) }) {
                                Text(stringResource(R.string.providers_remove_key), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    } else {
                        null
                    },
            )
        }
        is ProviderDialog.PlaintextConsent ->
            ConfirmDialog(
                title = stringResource(R.string.providers_plaintext_title),
                text = stringResource(R.string.providers_plaintext_text, d.provider.displayName),
                confirmLabel = stringResource(R.string.providers_plaintext_confirm),
                destructive = true,
                onConfirm = {
                    SecurePrefs.allowPlaintext(state.appContext)
                    state.saveKey(d.provider, d.value)
                },
                onDismiss = { state.closeIf(d) },
            )
        is ProviderDialog.RemoveKey ->
            ConfirmDialog(
                title = stringResource(R.string.providers_remove_key_title, d.provider.displayName),
                text = stringResource(R.string.providers_remove_key_text, d.provider.displayName, state.purposeWord),
                confirmLabel = stringResource(R.string.providers_remove_key),
                destructive = true,
                onConfirm = { state.saveKey(d.provider, "") },
                onDismiss = { state.closeIf(d) },
            )
        ProviderDialog.CustomUrl ->
            TextFieldDialog(
                title = stringResource(R.string.providers_custom_url_title, state.purposeWord),
                initial = if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs),
                label = stringResource(R.string.providers_address),
                placeholder =
                    if (stt) "https://api.example.com/v1/audio/transcriptions" else "https://api.example.com/v1/chat/completions",
                supportingText = stringResource(R.string.providers_custom_url_support),
                keyboardType = KeyboardType.Uri,
                validate = { v -> SettingsLogic.validateEndpoint(v)?.let { resources.getString(it.messageRes) } },
                onSave = { state.saveCustomUrl(it) },
                onDismiss = { state.closeIf(d) },
            )
        ProviderDialog.CustomModel ->
            TextFieldDialog(
                title = stringResource(R.string.providers_custom_model_title, state.purposeWord),
                initial = if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs),
                label = stringResource(R.string.providers_model_name),
                placeholder = if (stt) "whisper-large-v3" else "llama-3.3-70b-versatile",
                onSave = {
                    if (stt) ProviderConfig.saveCustom(state.prefs, sttModel = it) else ProviderConfig.saveCustom(state.prefs, chatModel = it)
                },
                onDismiss = { state.closeIf(d) },
            )
        ProviderDialog.ModelOverride -> {
            val primary = ProviderConfig.primary(state.prefs, state.purpose)
            val default = defaultModel(state, primary)
            val save: (String) -> Unit = { v ->
                // The default and blank both mean "no override", so the setting can follow a changed default.
                val value = if (v == default) "" else v
                if (stt) ProviderConfig.saveSttModelOverride(state.prefs, value) else ProviderConfig.saveChatModelOverride(state.prefs, value)
            }
            TextFieldDialog(
                title = stringResource(R.string.providers_model_row, primary.displayName),
                initial = effectiveModel(state, primary),
                label = stringResource(R.string.providers_model_name),
                placeholder =
                    stringResource(
                        if (stt) R.string.providers_model_placeholder_stt else R.string.providers_model_placeholder_chat,
                    ),
                supportingText = stringResource(R.string.providers_default_is, default),
                onSave = save,
                onDismiss = { state.closeIf(d) },
                extraButton = {
                    TextButton(
                        onClick = {
                            save("")
                            state.dialog = null
                        },
                    ) { Text(stringResource(R.string.providers_use_default)) }
                },
            )
        }
        ProviderDialog.AddToChain -> {
            val chain = ProviderConfig.chain(state.prefs, state.purpose)
            val options = state.purpose.eligible().filter { it !in chain }
            if (options.isEmpty()) {
                state.onMessage(state.appContext.getString(R.string.providers_add_all_present))
                state.dialog = null
            } else {
                ChoiceDialog(
                    title = stringResource(R.string.providers_add_dialog_title, state.purposeWord),
                    options = options,
                    selected = null,
                    label = { it.displayName },
                    description = {
                        if (state.hasKey(it)) {
                            state.appContext.getString(R.string.providers_key_set_desc)
                        } else {
                            state.appContext.getString(R.string.providers_no_key_yet)
                        }
                    },
                    onSelect = { p ->
                        ProviderConfig.appendToChain(state.prefs, state.purpose, p)
                        // Without a key the entry could never work: ask for it straight away.
                        state.dialog = if (!state.hasKey(p)) ProviderDialog.Key(p) else null
                    },
                    onDismiss = { state.closeIfAddToChain() },
                )
            }
        }
    }
}
