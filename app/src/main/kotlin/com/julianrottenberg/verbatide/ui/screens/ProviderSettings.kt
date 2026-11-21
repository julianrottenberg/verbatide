package com.julianrottenberg.verbatide.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.platform.LocalContext
import com.julianrottenberg.verbatide.Provider
import com.julianrottenberg.verbatide.ProviderConfig
import com.julianrottenberg.verbatide.ProviderConfig.Purpose
import com.julianrottenberg.verbatide.QuotaChecker
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.SecurePrefs
import com.julianrottenberg.verbatide.SettingsBackup
import com.julianrottenberg.verbatide.ui.rememberMainPrefs
import com.julianrottenberg.verbatide.ui.rememberPrefsTick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
     * Saves the Custom address. When it points at a different server than
     * before, the Custom key is removed: it belongs to the address it was saved
     * for, and sending it to another server is what an import refuses too.
     * The key goes first and the address after it, so a dictation in between
     * still uses the old server; if the key cannot be removed, the address is
     * not changed.
     */
    fun saveCustomUrl(url: String) {
        val stt = purpose == Purpose.STT
        val old = if (stt) ProviderConfig.customSttUrl(prefs) else ProviderConfig.customChatUrl(prefs)
        val writeUrl = { if (stt) ProviderConfig.saveCustom(prefs, sttUrl = url) else ProviderConfig.saveCustom(prefs, chatUrl = url) }
        if (!SettingsBackup.originChanged(old, url)) {
            writeUrl()
            return
        }
        scope.launch {
            // NonCancellable: closing the screen must not stop this between the two writes.
            val result =
                withContext(NonCancellable + Dispatchers.IO) {
                    val had =
                        if (stt) SecurePrefs.getSttApiKey(appContext, Provider.CUSTOM) else SecurePrefs.getChatApiKey(appContext, Provider.CUSTOM)
                    val cleared =
                        had.isBlank() ||
                            if (stt) SecurePrefs.putSttApiKey(appContext, "", Provider.CUSTOM) else SecurePrefs.putChatApiKey(appContext, "", Provider.CUSTOM)
                    if (cleared) writeUrl()
                    when {
                        !cleared -> R.string.providers_custom_url_not_saved
                        had.isNotBlank() -> R.string.providers_custom_key_removed
                        else -> null
                    }
                }
            if (result != null) {
                keyVersion++
                onMessage(appContext.getString(result))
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

/**
 * All provider settings for the purpose, in reading order. Basic: choose the
 * provider and set its key (and the address for Custom). [advanced] adds keys
 * on every row, the model override and the fallback order.
 */
fun LazyListScope.providerSettings(
    state: ProviderSettingsState,
    advanced: Boolean,
) {
    providerPicker(state, advanced)
    customEndpoint(state)
    if (advanced) {
        modelOverride(state)
        fallbackOrder(state)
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
