package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.ProviderHealth
import com.julianrottenberg.verbatide.SecurePrefs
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
) {
    /** Called with a short plain-language message; the screen shows it in a Snackbar. */
    var onMessage: (String) -> Unit = {}

    var dialog by mutableStateOf<ProviderDialog?>(null)
    var keys by mutableStateOf<Map<Provider, KeyInfo>>(emptyMap())
        internal set
    var keysLoaded by mutableStateOf(false)
        internal set
    internal var keyVersion by mutableIntStateOf(0)

    val purposeWord: String get() = if (purpose == Purpose.STT) "transcription" else "cleanup"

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

    fun saveKey(
        p: Provider,
        value: String,
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (purpose == Purpose.STT) {
                    SecurePrefs.putSttApiKey(appContext, value, p)
                } else {
                    SecurePrefs.putChatApiKey(appContext, value, p)
                }
            }
            keyVersion++
            onMessage(if (value.isBlank()) "Removed the ${p.displayName} key" else "Saved the ${p.displayName} key")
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
            title = if (state.purpose == Purpose.STT) "Cloud provider" else "Provider",
            footer = "Pick the provider to use first. Use the key button on a row to set or change its API key.",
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
    val d = ProviderConfig.defaultsFor(p)
    val base =
        if (p == Provider.CUSTOM) {
            val url = if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs)
            val model = if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs)
            val parts = listOf(SettingsLogic.hostOf(url), model.trim()).filter { it.isNotBlank() }
            if (parts.isEmpty()) "Your own endpoint · address not set" else "Your own endpoint · " + parts.joinToString(" · ")
        } else {
            val host = SettingsLogic.hostOf(if (stt) d.sttUrl else d.chatUrl)
            val model = if (stt) d.sttModel else d.chatModel
            listOf(host, model).filter { it.isNotBlank() }.joinToString(" · ")
        }
    val info = state.keyInfo(p)
    val keyText =
        when {
            !state.keysLoaded || info == null -> null
            info.present -> "Key set ${info.masked}".trim()
            else -> "No key"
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
            Icon(AppIcons.Key, contentDescription = "Set ${provider.displayName} key")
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
                title = "Custom endpoint",
                footer = "Needs an https:// address (http:// works only for localhost). Custom is skipped until an address is set.",
                rows =
                    listOf(
                        {
                            SettingsRow(
                                "Address",
                                url.ifBlank { "Not set. For example $example" },
                                icon = AppIcons.Language,
                            ) { state.dialog = ProviderDialog.CustomUrl }
                        },
                        {
                            SettingsRow(
                                "Model name",
                                model.ifBlank { "Not set. For example ${if (stt) "whisper-large-v3" else "llama-3.3-70b-versatile"}" },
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
                    "Default ($default). Tap to use another model"
                } else {
                    "$current. Tap to change (default is $default)"
                }
            PanelGroup(
                title = null,
                rows =
                    listOf(
                        {
                            SettingsRow(
                                "Model for ${primary.displayName}",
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
                    "Add a provider",
                    if (addable.isEmpty()) "Every provider is already in the list" else "Add another one to try if the first fails",
                    icon = AppIcons.Add,
                    enabled = addable.isNotEmpty(),
                ) { state.dialog = ProviderDialog.AddToChain }
            }
        PanelGroup(
            title = "Fallback order",
            footer =
                "If a ${state.purposeWord} request fails, Verbatide tries the next provider down. " +
                    "A provider that has run out of credit is paused for a day and skipped.",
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
            Text(
                "${index + 1}. $name" + if (paused) " (paused: no usage)" else "",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                if (index == 0) "Tried first" else "Tried if the one above fails",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, -1) },
            enabled = index > 0,
        ) { Icon(AppIcons.ArrowUpward, contentDescription = "Move $name up") }
        IconButton(
            onClick = { ProviderConfig.moveInChain(state.prefs, state.purpose, provider, 1) },
            enabled = index < size - 1,
        ) { Icon(AppIcons.ArrowDownward, contentDescription = "Move $name down") }
        IconButton(
            onClick = { ProviderConfig.removeFromChain(state.prefs, state.purpose, provider) },
            enabled = size > 1,
        ) { Icon(AppIcons.Close, contentDescription = "Remove $name from the fallback order") }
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
        Provider.FAL -> "From fal.ai/dashboard/keys"
        else -> "sk-..."
    }

@Composable
fun ProviderSettingsDialogs(state: ProviderSettingsState) {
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
            TextFieldDialog(
                title = "${p.displayName} API key",
                initial = "",
                label = "API key",
                placeholder = keyPlaceholder(p),
                supportingText =
                    (
                        if (info?.present == true) {
                            "Current key: ${info.masked}. Paste a new one to replace it. Used for ${state.purposeWord}."
                        } else {
                            "Used for ${state.purposeWord}. Stored on this phone only."
                        }
                    ) +
                        if (!keysEncrypted) {
                            " Warning: this phone's keystore isn't working, so the key will be stored without encryption."
                        } else {
                            ""
                        },
                secret = true,
                saveLabel = "Save key",
                validate = { v ->
                    when {
                        v.isBlank() -> "Paste your API key"
                        v.any { it.isWhitespace() } -> "An API key has no spaces"
                        else -> null
                    }
                },
                onSave = { state.saveKey(p, it) },
                onDismiss = { state.closeIf(d) },
                extraButton =
                    if (info?.present == true) {
                        {
                            TextButton(onClick = { state.dialog = ProviderDialog.RemoveKey(p) }) {
                                Text("Remove key", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    } else {
                        null
                    },
            )
        }
        is ProviderDialog.RemoveKey ->
            ConfirmDialog(
                title = "Remove the ${d.provider.displayName} key?",
                text = "Verbatide will stop using ${d.provider.displayName} for ${state.purposeWord} until you add a key again.",
                confirmLabel = "Remove key",
                destructive = true,
                onConfirm = { state.saveKey(d.provider, "") },
                onDismiss = { state.closeIf(d) },
            )
        ProviderDialog.CustomUrl ->
            TextFieldDialog(
                title = "Custom ${state.purposeWord} address",
                initial = if (stt) ProviderConfig.customSttUrl(state.prefs) else ProviderConfig.customChatUrl(state.prefs),
                label = "Address",
                placeholder =
                    if (stt) "https://api.example.com/v1/audio/transcriptions" else "https://api.example.com/v1/chat/completions",
                supportingText = "Leave empty to clear. https:// only (http:// works for localhost).",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                validate = { SettingsLogic.validateEndpoint(it) },
                onSave = {
                    if (stt) ProviderConfig.saveCustom(state.prefs, sttUrl = it) else ProviderConfig.saveCustom(state.prefs, chatUrl = it)
                },
                onDismiss = { state.closeIf(d) },
            )
        ProviderDialog.CustomModel ->
            TextFieldDialog(
                title = "Custom ${state.purposeWord} model",
                initial = if (stt) ProviderConfig.customSttModel(state.prefs) else ProviderConfig.customChatModel(state.prefs),
                label = "Model name",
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
                title = "Model for ${primary.displayName}",
                initial = effectiveModel(state, primary),
                label = "Model name",
                placeholder = if (stt) "e.g. voxtral-mini-2602" else "e.g. mistral-small-latest",
                supportingText = "The default is $default.",
                onSave = save,
                onDismiss = { state.closeIf(d) },
                extraButton = {
                    TextButton(
                        onClick = {
                            save("")
                            state.dialog = null
                        },
                    ) { Text("Use the default") }
                },
            )
        }
        ProviderDialog.AddToChain -> {
            val chain = ProviderConfig.chain(state.prefs, state.purpose)
            val options = state.purpose.eligible().filter { it !in chain }
            if (options.isEmpty()) {
                state.onMessage("Every provider is already in the list")
                state.dialog = null
            } else {
                ChoiceDialog(
                    title = "Add a ${state.purposeWord} provider",
                    options = options,
                    selected = null,
                    label = { it.displayName },
                    description = { if (state.hasKey(it)) "Key set" else "No key yet. You will be asked for one." },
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
