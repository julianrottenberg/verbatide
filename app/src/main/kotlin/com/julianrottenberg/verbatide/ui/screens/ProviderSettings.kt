package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.ProviderHealth
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SettingsBackup
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.components.ChoiceDialog
import com.julianrottenberg.verbatide.ui.components.ConfirmDialog
import com.julianrottenberg.verbatide.ui.components.RadioRow
import com.julianrottenberg.verbatide.ui.components.SectionHeader
import com.julianrottenberg.verbatide.ui.components.SettingsPanel
import com.julianrottenberg.verbatide.ui.components.SettingsRow
import com.julianrottenberg.verbatide.ui.components.TextFieldDialog
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Reusable provider settings, parameterised by Purpose (STT or CHAT) so the
 * Transcription and Cleanup screens share one implementation.
 *
 * Usage inside a screen:
 *
 *   val providers = rememberProviderSettingsState(Purpose.STT, onMessage)
 *   ProviderSettingsDialogs(providers)               // once, outside the list
 *   ScreenScaffold(...) { providerSettings(providers) }
 *
 * Every row recomputes from the main prefs tick, so subtitles cannot go stale.
 * API keys live in SecurePrefs (a different file), so they are read off the main
 * thread into [ProviderSettingsState.keys] and reloaded after each save/remove.
 */

/** What we know about a stored key. Only the masked form is ever kept in memory for display. */
data class KeyInfo(
    val present: Boolean,
    val masked: String,
)

sealed interface ProviderDialog {
    data class Key(
        val provider: Provider,
    ) : ProviderDialog

    data class RemoveKey(
        val provider: Provider,
    ) : ProviderDialog

    /** The keystore failed: storing [value] needs the user's consent to plaintext. */
    data class PlaintextConsent(
        val provider: Provider,
        val value: String,
    ) : ProviderDialog {
        override fun toString() = "PlaintextConsent(${provider.name})"
    }

    data object CustomUrl : ProviderDialog

    data object CustomModel : ProviderDialog

    data object ModelOverride : ProviderDialog

    data object AddToChain : ProviderDialog
}

@Stable
class ProviderSettingsState internal constructor(
    val purpose: Purpose,
    internal val appContext: Context,
    val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    internal val prefsTick: State<Int>,
    // Checks a key right after it is saved (one tiny request); tests answer without the network.
    private val keyChecker: (SharedPreferences, Provider, String) -> QuotaChecker.KeyCheck = QuotaChecker::checkKey,
) {
    /** Called with a short plain-language message; the screen shows it in a Snackbar. */
    var onMessage: (String) -> Unit = {}

    /** Called once a newly saved key has been checked (also after the plaintext-consent retry). */
    var onKeyChecked: ((Provider, QuotaChecker.KeyCheck) -> Unit)? = null

    var dialog by mutableStateOf<ProviderDialog?>(null)
    var keys by mutableStateOf<Map<Provider, KeyInfo>>(emptyMap())
        internal set
    var keysLoaded by mutableStateOf(false)
        internal set
    internal var keyVersion by mutableIntStateOf(0)

    val purposeWord: String
        get() =
            appContext.getString(if (purpose == Purpose.STT) R.string.purpose_transcription else R.string.purpose_cleanup)

    fun keyInfo(p: Provider): KeyInfo? = keys[p]

    fun hasKey(p: Provider): Boolean = keys[p]?.present == true

    /** Closes the dialog only if it is still [expected]; a confirm that opened a follow-up keeps it. */
    internal fun closeIf(expected: ProviderDialog?) {
        if (dialog == expected) dialog = null
    }

    internal fun closeIfAddToChain() {
        if (dialog is ProviderDialog.AddToChain) dialog = null
    }

    internal fun readKey(p: Provider): String =
        if (purpose == Purpose.STT) SecurePrefs.getSttApiKey(appContext, p) else SecurePrefs.getChatApiKey(appContext, p)

    internal suspend fun loadKeys() {
        val loaded =
            withContext(Dispatchers.IO) {
                (if (purpose == Purpose.STT) ProviderConfig.sttProviders else ProviderConfig.chatProviders).associateWith { p ->
                    val k = readKey(p)
                    KeyInfo(k.isNotBlank(), SettingsLogic.maskKey(k))
                }
            }
        keys = loaded
        keysLoaded = true
    }

    /**
     * Saves the Custom address. When it now points at another server, the
     * Custom key stays behind: it was given to the old server, and sending it
     * to the new one is exactly what an import refuses too.
     */
    fun saveCustomUrl(url: String) {
        val stt = purpose == Purpose.STT
        val old = if (stt) ProviderConfig.customSttUrl(prefs) else ProviderConfig.customChatUrl(prefs)
        if (stt) ProviderConfig.saveCustom(prefs, sttUrl = url) else ProviderConfig.saveCustom(prefs, chatUrl = url)
        if (!SettingsBackup.originChanged(old, url)) return
        scope.launch {
            val removed =
                withContext(Dispatchers.IO) {
                    val had =
                        if (stt) SecurePrefs.getSttApiKey(appContext, Provider.CUSTOM) else SecurePrefs.getChatApiKey(appContext, Provider.CUSTOM)
                    if (had.isNotBlank()) {
                        if (stt) SecurePrefs.putSttApiKey(appContext, "", Provider.CUSTOM) else SecurePrefs.putChatApiKey(appContext, "", Provider.CUSTOM)
                    }
                    had.isNotBlank()
                }
            if (removed) {
                keyVersion++
                onMessage(appContext.getString(R.string.providers_custom_key_removed))
            }
        }
    }

    fun saveKey(
        p: Provider,
        value: String,
    ) {
        scope.launch {
            val stored =
                withContext(Dispatchers.IO) {
                    if (purpose == Purpose.STT) {
                        SecurePrefs.putSttApiKey(appContext, value, p)
                    } else {
                        SecurePrefs.putChatApiKey(appContext, value, p)
                    }
                }
            if (!stored) {
                // Nothing was written: the keystore failed and the user has
                // not agreed to unencrypted keys on this phone. Ask.
                dialog = ProviderDialog.PlaintextConsent(p, value)
                return@launch
            }
            keyVersion++
            if (value.isBlank()) {
                onMessage(appContext.getString(R.string.providers_msg_removed, p.displayName))
                return@launch
            }
            // Check the key right away, so a typo shows up now and not as a
            // failed dictation later.
            onMessage(appContext.getString(R.string.providers_msg_checking, p.displayName))
            val check = withContext(Dispatchers.IO) { keyChecker(prefs, p, value) }
            val msg =
                when (check) {
                    QuotaChecker.KeyCheck.WORKS -> R.string.providers_msg_key_works
                    QuotaChecker.KeyCheck.REJECTED -> R.string.providers_msg_key_rejected
                    QuotaChecker.KeyCheck.NO_CREDIT -> R.string.providers_msg_key_no_credit
                    QuotaChecker.KeyCheck.UNREACHABLE -> R.string.providers_msg_key_unchecked
                    QuotaChecker.KeyCheck.NOT_CHECKABLE -> R.string.providers_msg_saved
                }
            onMessage(appContext.getString(msg, p.displayName))
            onKeyChecked?.invoke(p, check)
        }
    }
}

@Composable
fun rememberProviderSettingsState(
    purpose: Purpose,
    onMessage: (String) -> Unit,
): ProviderSettingsState {
    val appContext = LocalContext.current.applicationContext
    val prefs = rememberMainPrefs()
    val tick = rememberPrefsTick(prefs)
    val scope = rememberCoroutineScope()
    val state = remember(purpose, prefs) { ProviderSettingsState(purpose, appContext, prefs, scope, tick) }
    state.onMessage = onMessage
    LaunchedEffect(state, state.keyVersion) { state.loadKeys() }
    return state
}

/** All provider settings for the purpose, in reading order. */
fun LazyListScope.providerSettings(state: ProviderSettingsState) {
    providerPicker(state)
    customEndpoint(state)
    modelOverride(state)
    fallbackOrder(state)
}

// ---------------------------------------------------------------------------
// Layout helper: same look as settingsGroup, but usable inside an item so its
// content can be conditional on live state.
// ---------------------------------------------------------------------------

@Composable
private fun PanelGroup(
    title: String?,
    footer: String? = null,
    rows: List<@Composable () -> Unit>,
) {
    Column {
        if (title != null) SectionHeader(title)
        SettingsPanel {
            rows.forEachIndexed { i, row ->
                if (i > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = 56.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                }
                row()
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Provider picker
// ---------------------------------------------------------------------------

private fun LazyListScope.providerPicker(state: ProviderSettingsState) {
    item(key = "providers-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val providers = if (state.purpose == Purpose.STT) ProviderConfig.sttProviders else ProviderConfig.chatProviders
        val selected = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) }
        PanelGroup(
            title = stringResource(if (state.purpose == Purpose.STT) R.string.providers_cloud_title else R.string.providers_pick_title),
            footer = stringResource(R.string.providers_picker_footer),
            rows =
                providers.map { p ->
                    {
                        ProviderRow(
                            state = state,
                            provider = p,
                            selected = p == selected,
                            subtitle = providerSubtitle(state, p, tick),
                        )
                    }
                },
        )
    }
}

internal fun providerSubtitle(
    state: ProviderSettingsState,
    p: Provider,
    @Suppress("UNUSED_PARAMETER") tick: Int,
): String {
    val stt = state.purpose == Purpose.STT
    val context = state.appContext
    val d = ProviderConfig.defaultsFor(p)
    val base =
        if (p == Provider.CUSTOM) {
            val url = if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs)
            val model = if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs)
            val parts = listOf(SettingsLogic.hostOf(url), model.trim()).filter { it.isNotBlank() }
            if (parts.isEmpty()) {
                context.getString(R.string.providers_custom_empty)
            } else {
                context.getString(R.string.providers_custom_set, parts.joinToString(" · "))
            }
        } else {
            val host = SettingsLogic.hostOf(if (stt) d.sttUrl else d.chatUrl)
            // The model actually used: an override set below wins over the default.
            val model = effectiveModel(state, p)
            listOf(host, model).filter { it.isNotBlank() }.joinToString(" · ")
        }
    val info = state.keyInfo(p)
    val keyText =
        when {
            !state.keysLoaded || info == null -> null
            info.present -> context.getString(R.string.providers_key_set, info.masked).trim()
            else -> context.getString(R.string.providers_no_key)
        }
    return listOfNotNull(base, keyText).joinToString(" · ")
}

@Composable
private fun ProviderRow(
    state: ProviderSettingsState,
    provider: Provider,
    selected: Boolean,
    subtitle: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            RadioRow(
                title = provider.displayName,
                subtitle = subtitle,
                selected = selected,
                onSelect = { ProviderConfig.select(state.prefs, state.purpose, provider) },
            )
        }
        IconButton(onClick = { state.dialog = ProviderDialog.Key(provider) }) {
            Icon(AppIcons.Key, contentDescription = stringResource(R.string.providers_set_key_cd, provider.displayName))
        }
    }
}

// ---------------------------------------------------------------------------
// Custom endpoint (only while Custom is the first choice)
// ---------------------------------------------------------------------------

private fun LazyListScope.customEndpoint(state: ProviderSettingsState) {
    item(key = "custom-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val stt = state.purpose == Purpose.STT
        val isCustom = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) == Provider.CUSTOM }
        if (isCustom) {
            val url = remember(tick) { if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs) }
            val model = remember(tick) { if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs) }
            val example = if (stt) "https://api.example.com/v1/audio/transcriptions" else "https://api.example.com/v1/chat/completions"
            PanelGroup(
                title = stringResource(R.string.providers_custom_title),
                footer = stringResource(R.string.providers_custom_footer),
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SettingsRow(
                                stringResource(R.string.providers_address),
                                url.ifBlank { stringResource(R.string.providers_address_unset, example) },
                                icon = AppIcons.Language,
                            ) { state.dialog = ProviderDialog.CustomUrl }
                        },
                        {
                            SettingsRow(
                                stringResource(R.string.providers_model_name),
                                model.ifBlank { stringResource(R.string.providers_address_unset, if (stt) "whisper-large-v3" else "llama-3.3-70b-versatile") },
                                icon = AppIcons.Tune,
                            ) { state.dialog = ProviderDialog.CustomModel }
                        },
                    ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Model override (D10 / D11)
// ---------------------------------------------------------------------------

internal fun defaultModel(
    state: ProviderSettingsState,
    p: Provider,
): String = ProviderConfig.defaultsFor(p).let { if (state.purpose == Purpose.STT) it.sttModel else it.chatModel }

internal fun effectiveModel(
    state: ProviderSettingsState,
    p: Provider,
): String =
    if (state.purpose == Purpose.STT) ProviderConfig.sttModelFor(state.prefs, p) else ProviderConfig.chatModelFor(state.prefs, p)

private fun LazyListScope.modelOverride(state: ProviderSettingsState) {
    item(key = "model-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val primary = remember(tick) { ProviderConfig.primary(state.prefs, state.purpose) }
        // Custom has its own model field; fal.ai's model is fixed.
        if (primary != Provider.CUSTOM && !(primary == Provider.FAL && state.purpose == Purpose.STT)) {
            val current = remember(tick) { effectiveModel(state, primary) }
            val default = defaultModel(state, primary)
            val subtitle =
                if (current == default) {
                    stringResource(R.string.providers_model_default, default)
                } else {
                    stringResource(R.string.providers_model_current, current, default)
                }
            PanelGroup(
                title = null,
                rows =
                    listOf<@Composable () -> Unit>(
                        {
                            SettingsRow(
                                stringResource(R.string.providers_model_row, primary.displayName),
                                subtitle,
                                icon = AppIcons.Tune,
                            ) { state.dialog = ProviderDialog.ModelOverride }
                        },
                    ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Fallback order (D14 / D15 / D16)
// ---------------------------------------------------------------------------

private fun LazyListScope.fallbackOrder(state: ProviderSettingsState) {
    item(key = "fallback-${state.purpose.name}") {
        val tick = state.prefsTick.value
        val chain = remember(tick) { ProviderConfig.chain(state.prefs, state.purpose) }
        val paused = remember(tick) { chain.filter { ProviderHealth.isBlocked(state.prefs, it, state.purpose) }.toSet() }
        val addable = remember(tick) { state.purpose.eligible().filter { it !in chain } }
        val rows = ArrayList<@Composable () -> Unit>()
        chain.forEachIndexed { i, p ->
            rows +=
                {
                    ChainEntryRow(state, i, p, chain.size, p in paused)
                }
        }
        rows +=
            {
                SettingsRow(
                    stringResource(R.string.providers_add),
                    if (addable.isEmpty()) {
                        stringResource(R.string.providers_add_all_present)
                    } else {
                        stringResource(R.string.providers_add_hint)
                    },
                    icon = AppIcons.Add,
                    enabled = addable.isNotEmpty(),
                ) { state.dialog = ProviderDialog.AddToChain }
            }
        PanelGroup(
            title = stringResource(R.string.providers_fallback_title),
            footer = stringResource(R.string.providers_fallback_footer, state.purposeWord),
            rows = rows,
        )
    }
}

@Composable
private fun ChainEntryRow(
    state: ProviderSettingsState,
    index: Int,
    provider: Provider,
    size: Int,
    paused: Boolean,
) {
    val name = provider.displayName
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            val entry = stringResource(R.string.providers_chain_entry, index + 1, name)
            Text(
                if (paused) stringResource(R.string.providers_chain_paused, entry) else entry,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                if (index == 0) stringResource(R.string.providers_chain_first) else stringResource(R.string.providers_chain_next),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (paused) {
                // Topped up the account or fixed the key elsewhere: no need to
                // wait out the day.
                TextButton(
                    onClick = { com.julianrottenberg.verbatide.ProviderHealth.clear(state.prefs, provider, state.purpose) },
                    contentPadding = PaddingValues(horizontal = 0.dp),
                ) { Text(stringResource(R.string.providers_chain_retry)) }
            }
        }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, -1) },
            enabled = index > 0,
        ) { Icon(AppIcons.ArrowUpward, contentDescription = stringResource(R.string.providers_move_up_cd, name)) }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, 1) },
            enabled = index < size - 1,
        ) { Icon(AppIcons.ArrowDownward, contentDescription = stringResource(R.string.providers_move_down_cd, name)) }
        IconButton(
            onClick = { ProviderConfig.removeFromChain(state.prefs, state.purpose, provider) },
            enabled = size > 1,
        ) { Icon(AppIcons.Close, contentDescription = stringResource(R.string.providers_remove_cd, name)) }
    }
}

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
        androidx.compose.runtime.produceState(true, state.dialog) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SecurePrefs.isEncrypted(state.appContext) }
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
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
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
