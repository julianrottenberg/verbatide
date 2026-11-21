package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences

/**
 * API keys (and the backup credentials) live in [KeystoreStore]: AES-256-GCM
 * under a key the Android Keystore holds. The same store also holds one slot
 * that is not a credential, the local data key ([LocalData.SLOT]); this class
 * never reads, writes or exports it. All other prefs stay in plain SharedPreferences so a
 * keystore failure doesn't brick the app — we fall back gracefully, but the
 * Settings screen says so, because "silently unencrypted" is a bad surprise.
 *
 * Two separate STT / chat keys so users can mix providers with different
 * credentials (e.g. fal.ai for transcription + Together AI for cleanup).
 *
 * Key resolution order for a provider:
 *   1. its own slot (`stt_api_key_mistral`)
 *   2. the shared purpose slot (`stt_api_key`) — only when stamped with that
 *      provider's name. The shared slot used to belong to whichever provider
 *      was selected; without the owner stamp, reordering the chain would send
 *      the old primary's credential to the new one (a guaranteed 401 and a
 *      24 h health block).
 *   3. nothing. Callers skip providers without a key.
 *
 * Migration: legacy `api_key`, purpose keys and per-provider keys are moved out
 * of the plain file on first use, and the legacy global key is folded into the
 * selected providers' slots and then deleted, so a later "clear key" cannot be
 * undone by the legacy fallback.
 */
object SecurePrefs {
    private const val PLAIN_NAME = AppPrefs.NAME
    const val KEY_API_KEY = "api_key"
    const val KEY_STT_API_KEY = "stt_api_key"
    const val KEY_CHAT_API_KEY = "chat_api_key"

    private const val OWNER_SUFFIX = "_owner"

    @Volatile
    private var store: KeystoreStore? = null

    /** Set once when keys from the pre-0.12 store had to be dropped; the app asks for them again. */
    const val KEY_KEYS_NEED_REENTRY = "api_keys_need_reentry"

    @Volatile
    private var legacyChecked = false

    // Failure timestamp: retry the keystore after KEYSTORE_RETRY_MS instead of
    // latching for the whole process — the accessibility service lives for days,
    // and a permanent latch turned one transient keystore failure into
    // plaintext keys for the rest of the run. Surfaced in Settings via isEncrypted().
    @Volatile
    private var encryptedUnavailableAt = 0L

    private const val KEYSTORE_RETRY_MS = 60_000L

    /** Every credential value seen through this class, for redact-by-value. */
    private val seenSecrets: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet()

    private fun rememberKey(
        key: String,
        value: String,
    ): String {
        if (value.length >= 8 && isSecretSlot(key)) seenSecrets.add(value)
        return value
    }

    /** Redact-by-value for a secret held outside the key slots (the local data key). */
    internal fun registerSecret(value: String) {
        if (value.length >= 8) seenSecrets.add(value)
    }

    /** Slots of the encrypted store that are not credentials; no caller may read or write them through the key API. */
    private fun isReservedSlot(key: String): Boolean = key == LocalData.SLOT

    /** API key slots and the backup credentials: kept encrypted, redacted by value. Owner stamps are not secrets. */
    private fun isSecretSlot(key: String): Boolean = (key.contains("api_key") && !key.endsWith(OWNER_SUFFIX)) || key in CloudBackup.SECRET_SLOTS

    fun plainPrefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PLAIN_NAME, Context.MODE_PRIVATE)

    /**
     * The encrypted store, or null if the phone's Keystore does not work right
     * now (retried after [KEYSTORE_RETRY_MS]). Callers then fall back to the
     * plain prefs, for keys only with the user's consent, so dictation still
     * works.
     */
    internal fun storeOrNull(
        ctx: Context,
        retryNow: Boolean = false,
    ): KeystoreStore? {
        store?.let { return it }
        dropLegacyOnce(ctx)
        val failedAt = encryptedUnavailableAt
        if (!retryNow && failedAt != 0L && android.os.SystemClock.elapsedRealtime() - failedAt < KEYSTORE_RETRY_MS) return null
        return try {
            val created = KeystoreStore.open(ctx.applicationContext)
            migrateIfNeeded(ctx, created)
            encryptedUnavailableAt = 0L
            store = created
            created
        } catch (_: Exception) {
            // Keystore unavailable (emulator without secure storage, etc.)
            encryptedUnavailableAt = android.os.SystemClock.elapsedRealtime()
            null
        }
    }

    /**
     * Before 0.12 the keys were in androidx.security-crypto's file, which
     * cannot be read without that deprecated library. It is deleted once, and
     * when it held keys the app says once that they need entering again.
     */
    private fun dropLegacyOnce(ctx: Context) {
        if (legacyChecked) return
        synchronized(this) {
            if (legacyChecked) return
            legacyChecked = true
            if (runCatching { KeystoreStore.dropLegacy(ctx) }.getOrDefault(false)) {
                plainPrefs(ctx).edit().putBoolean(KEY_KEYS_NEED_REENTRY, true).apply()
            }
        }
    }

    /** Tests: use [testStore] as the encrypted store, or null to forget the current one. */
    @androidx.annotation.VisibleForTesting
    internal fun setStoreForTest(testStore: KeystoreStore?) {
        store = testStore
        legacyChecked = true
        encryptedUnavailableAt = 0L
    }

    fun keysNeedReentry(ctx: Context): Boolean = plainPrefs(ctx).getBoolean(KEY_KEYS_NEED_REENTRY, false)

    fun dismissKeysNeedReentry(ctx: Context) {
        plainPrefs(ctx).edit().remove(KEY_KEYS_NEED_REENTRY).apply()
    }

    /** False when keys are being stored in the plain prefs file. Surfaced in Settings. */
    fun isEncrypted(ctx: Context): Boolean = storeOrNull(ctx) != null

    /** The user agreed, for this phone, to keep keys unencrypted while its keystore does not work. */
    private const val KEY_ALLOW_PLAINTEXT = "allow_plaintext_keys"

    fun plaintextAllowed(ctx: Context): Boolean = plainPrefs(ctx).getBoolean(KEY_ALLOW_PLAINTEXT, false)

    fun allowPlaintext(ctx: Context) {
        plainPrefs(ctx).edit().putBoolean(KEY_ALLOW_PLAINTEXT, true).apply()
    }

    /**
     * Whether a new key can be stored now: encrypted (the keystore is retried
     * at once, not after the usual back-off, because the user is saving), or
     * unencrypted with the user's explicit consent. A key is never written to
     * the plain file silently.
     */
    fun canStoreKey(ctx: Context): Boolean = storeOrNull(ctx, retryNow = true) != null || plaintextAllowed(ctx)

    @androidx.annotation.VisibleForTesting
    internal fun migrateIfNeeded(
        ctx: Context,
        encrypted: KeystoreStore,
    ) {
        val plain = plainPrefs(ctx)
        val plainValues = runCatching { plain.all }.getOrDefault(emptyMap())

        // 1. Every *_api_key* value still sitting in the plain file gets moved.
        //    Not just the global one: keys typed while the keystore was broken
        //    would otherwise be stranded there and ignored once it recovers.
        // Owner stamps move too: they belong with their slot.
        // The plain value wins over one already encrypted: a key lands in the
        // plain file only while the keystore is down, so it is the newer one,
        // and this runs when the keystore works again.
        val stolen = plainValues.filterKeys { it.contains("api_key") || it in CloudBackup.SECRET_SLOTS }
        if (stolen.isNotEmpty()) {
            stolen.forEach { (k, v) -> if (v is String && v.isNotBlank()) encrypted.put(k, v) }
            val cleanup = plain.edit()
            stolen.keys.forEach { cleanup.remove(it) }
            cleanup.apply()
        }

        // 2. Fold the legacy single key into the selected providers' slots, then
        //    delete it. Keeping it around meant clearing one provider's key
        //    silently resurrected the old one through the legacy fallback.
        val legacy = runCatching { encrypted.get(KEY_API_KEY) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        fun empty(slot: String) = runCatching { encrypted.get(slot) }.getOrNull().isNullOrBlank()
        ProviderConfig.selectedStt(plain).let { p ->
            val slot = sttKeyFor(p)
            if (!encrypted.contains(slot)) {
                encrypted.put(slot, legacy)
                if (empty(KEY_STT_API_KEY)) {
                    encrypted.put(KEY_STT_API_KEY, legacy)
                    encrypted.put(KEY_STT_API_KEY + OWNER_SUFFIX, p.name)
                }
            }
        }
        ProviderConfig.selectedChat(plain).let { p ->
            val slot = chatKeyFor(p)
            if (!encrypted.contains(slot)) {
                encrypted.put(slot, legacy)
                if (empty(KEY_CHAT_API_KEY)) {
                    encrypted.put(KEY_CHAT_API_KEY, legacy)
                    encrypted.put(KEY_CHAT_API_KEY + OWNER_SUFFIX, p.name)
                }
            }
        }
        encrypted.remove(KEY_API_KEY)
    }

    // Legacy single-key API — kept for tests and any external callers that
    // assumed one key. Reads/writes the shared default slot.
    fun getApiKey(ctx: Context): String = getKey(ctx, KEY_API_KEY)

    fun putApiKey(
        ctx: Context,
        value: String,
    ) = putKey(ctx, KEY_API_KEY, value)

    fun hasApiKey(ctx: Context): Boolean = getApiKey(ctx).isNotBlank()

    /** Reads [key] with the legacy `api_key` fallback for the two purpose slots. */
    fun getKey(
        ctx: Context,
        key: String,
    ): String = rememberKey(key, getKeyRaw(ctx, key))

    private fun getKeyRaw(
        ctx: Context,
        key: String,
    ): String {
        if (isReservedSlot(key)) return ""
        val enc = storeOrNull(ctx)
        if (enc != null) {
            try {
                if (enc.contains(key)) return enc.get(key).orEmpty()
                if ((key == KEY_STT_API_KEY || key == KEY_CHAT_API_KEY) && enc.contains(KEY_API_KEY)) {
                    return enc.get(KEY_API_KEY).orEmpty()
                }
                return ""
            } catch (_: Exception) {
                // An unreadable value (data restored onto another phone, a
                // reset Keystore) is no key: the user enters it again.
                return ""
            }
        }
        val plain = plainPrefs(ctx)
        return try {
            plain.getString(key, "") ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    /** No legacy fallback: "the slot as stored", used internally. */
    private fun getRaw(
        ctx: Context,
        key: String,
    ): String {
        if (isReservedSlot(key)) return ""
        val enc = storeOrNull(ctx)
        if (enc != null) {
            return try {
                enc.get(key).orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
        return try {
            plainPrefs(ctx).getString(key, "") ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Stores (or with a blank [value], removes) one credential slot. Returns
     * false, writing nothing, when a non-blank value cannot be stored
     * encrypted and the user has not agreed to plaintext ([canStoreKey]).
     */
    fun putKey(
        ctx: Context,
        key: String,
        value: String,
    ): Boolean {
        if (isReservedSlot(key)) return false
        val trimmed = value.trim()
        if (trimmed.isNotBlank() && !canStoreKey(ctx)) return false
        if (trimmed.length >= 8 && isSecretSlot(key)) seenSecrets.add(trimmed)
        val enc = storeOrNull(ctx)
        if (enc != null) {
            try {
                enc.put(key, trimmed)
                plainPrefs(ctx).edit().remove(key).apply()
                return true
            } catch (_: Exception) {
                // The Keystore refused the write: drop the handle so the next
                // call opens it again, and fall through to the consent rule.
                store = null
                encryptedUnavailableAt = android.os.SystemClock.elapsedRealtime()
            }
        }
        // Only reached for a removal, or with the user's consent to plaintext.
        if (trimmed.isNotBlank() && !plaintextAllowed(ctx)) return false
        val plain = plainPrefs(ctx)
        if (trimmed.isBlank()) {
            plain.edit().remove(key).apply()
        } else {
            plain.edit().putString(key, trimmed).apply()
        }
        return true
    }

    /**
     * Per-provider key slots, so a fallback provider gets its own credential
     * instead of sharing (and overwriting) the primary's.
     */
    fun sttKeyFor(provider: Provider): String = "stt_api_key_" + provider.name.lowercase()

    fun chatKeyFor(provider: Provider): String = "chat_api_key_" + provider.name.lowercase()

    fun getSttApiKey(
        ctx: Context,
        provider: Provider? = null,
    ): String = getScopedKey(ctx, KEY_STT_API_KEY, provider?.let(::sttKeyFor), provider)

    /** False when the key was not stored (see [putKey]). */
    fun putSttApiKey(
        ctx: Context,
        value: String,
        provider: Provider? = null,
    ): Boolean = putScopedKey(ctx, KEY_STT_API_KEY, provider?.let(::sttKeyFor), provider, value)

    fun getChatApiKey(
        ctx: Context,
        provider: Provider? = null,
    ): String = getScopedKey(ctx, KEY_CHAT_API_KEY, provider?.let(::chatKeyFor), provider)

    /** False when the key was not stored (see [putKey]). */
    fun putChatApiKey(
        ctx: Context,
        value: String,
        provider: Provider? = null,
    ): Boolean = putScopedKey(ctx, KEY_CHAT_API_KEY, provider?.let(::chatKeyFor), provider, value)

    fun hasSttApiKey(
        ctx: Context,
        provider: Provider? = null,
    ): Boolean = getSttApiKey(ctx, provider).isNotBlank()

    fun hasChatApiKey(
        ctx: Context,
        provider: Provider? = null,
    ): Boolean = getChatApiKey(ctx, provider).isNotBlank()

    /** True when this provider can work at all — either stage having a key is enough. */
    fun hasApiKey(
        ctx: Context,
        provider: Provider,
    ): Boolean = hasSttApiKey(ctx, provider) || hasChatApiKey(ctx, provider)

    /** Removes both credentials for a provider, e.g. when the user strips it from a chain. */
    fun forgetProvider(
        ctx: Context,
        provider: Provider,
    ) {
        putSttApiKey(ctx, "", provider)
        putChatApiKey(ctx, "", provider)
    }

    private fun getScopedKey(
        ctx: Context,
        purposeKey: String,
        providerKey: String?,
        provider: Provider?,
    ): String {
        if (provider == null || providerKey == null) return getKey(ctx, purposeKey)
        val scoped = getKey(ctx, providerKey)
        if (scoped.isNotBlank()) return scoped
        // Shared slot is only trusted when stamped with this provider's name.
        val owner = getRaw(ctx, purposeKey + OWNER_SUFFIX)
        if (owner.isNotBlank() && owner.equals(provider.name, ignoreCase = true)) {
            return rememberKey(purposeKey, getRaw(ctx, purposeKey))
        }
        return ""
    }

    private fun putScopedKey(
        ctx: Context,
        purposeKey: String,
        providerKey: String?,
        provider: Provider?,
        value: String,
    ): Boolean {
        if (providerKey == null || provider == null) return putKey(ctx, purposeKey, value)
        if (!putKey(ctx, providerKey, value)) return false
        val owner = getRaw(ctx, purposeKey + OWNER_SUFFIX)
        val ownsSharedSlot = owner.isNotBlank() && owner.equals(provider.name, ignoreCase = true)
        if (value.isBlank()) {
            // A cleared field must actually clear. Leaving the shared slot (or
            // the legacy key) behind meant reads resurrected the credential.
            if (ownsSharedSlot) {
                putKey(ctx, purposeKey, "")
                putKey(ctx, purposeKey + OWNER_SUFFIX, "")
            }
            putKey(ctx, KEY_API_KEY, "")
            return true
        }
        // Mirror into the shared slot only while it is empty, and stamp it so
        // another provider can never inherit this credential.
        if (getRaw(ctx, purposeKey).isBlank() || ownsSharedSlot) {
            putKey(ctx, purposeKey, value)
            putKey(ctx, purposeKey + OWNER_SUFFIX, provider.name)
        }
        return true
    }

    /**
     * Provider errors get persisted (health) and copied into the diagnostic
     * log. Some providers echo request credentials back in the message, so
     * strip anything key-shaped before it lands on disk.
     */
    fun redact(text: String?): String {
        val input = text ?: return ""
        if (input.isBlank()) return ""
        // By value first: covers key shapes the patterns below don't know —
        // Together `tgp_…`, Mistral's bare random string, fal's `keyid:secret`,
        // any custom provider. Values register in [seenSecrets] as soon as a
        // key is read or written through this class.
        var out = input
        for (s in seenSecrets) {
            if (s.length >= 8 && out.contains(s)) out = out.replace(s, "[redacted]")
        }
        return out
            // Prefixed keys: OpenAI/OpenRouter/NanoGPT (sk-…), Groq, xAI,
            // Perplexity, Hugging Face, Together (tgp_…).
            .replace(Regex("""\b(sk|gsk|xai|pplx|hf|tgp)[-_][A-Za-z0-9_\-]{8,}"""), "[redacted]")
            // JWTs (MiniMax).
            .replace(Regex("""eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}"""), "[redacted]")
            // fal.ai: key id (a UUID) and secret.
            .replace(Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}:[0-9a-fA-F]{16,}\b"""), "[redacted]")
            // Anything an echo labels as a credential, whatever its shape
            // (Mistral and Venice keys are bare random strings).
            .replace(
                Regex("""(?i)\b(bearer|api[_-]?key|x-api-key|token|authorization)(["'\s:=]+)(?!\[redacted])[A-Za-z0-9._~+/\-]{16,}"""),
                "$1$2[redacted]",
            )
    }
}
