package com.julianrottenberg.verbatide

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

/**
 * Export/import of user settings as JSON.
 *
 * API keys are excluded unless the caller passes them explicitly. They come
 * from EncryptedSharedPreferences and must not land in a plaintext file by
 * accident, so the default export stays shareable and the key path is opt-in
 * (and then encrypted with a password, see [BackupCrypto]).
 *
 * Settings are not all in one file: per-app tones live in `app_tones`, model
 * overrides are dynamic keys in `phonewhisper`, and the dictionary is a JSON
 * file. Every store is exported and restored from the place it really lives in;
 * a key exported from the wrong prefs file round-trips as "missing", which is
 * how tones were silently lost.
 *
 * Key names come from the constants of the code that owns each pref, so a
 * rename there cannot silently drop a setting from backups.
 */
object SettingsBackup {
    const val BACKUP_VERSION = 4

    private val MAIN_STRING_KEYS =
        listOf(
            ProviderConfig.KEY_PROVIDER,
            ProviderConfig.KEY_STT_PROVIDER,
            ProviderConfig.KEY_CHAT_PROVIDER,
            // Ordered failover chains — v2 exported only the primaries, so a
            // restore silently forgot every fallback provider.
            ProviderConfig.KEY_STT_CHAIN,
            ProviderConfig.KEY_CHAT_CHAIN,
            ProviderConfig.KEY_BACKUP_PROVIDER,
            AppPrefs.KEY_MODEL_NAME,
            ProviderConfig.KEY_CUSTOM_STT_URL,
            ProviderConfig.KEY_CUSTOM_STT_MODEL,
            ProviderConfig.KEY_CUSTOM_CHAT_URL,
            ProviderConfig.KEY_CUSTOM_CHAT_MODEL,
            CleanupLevel.KEY_ACTIVE_PROMPT,
            CleanupLevel.KEY_CUSTOM_PROMPT,
            AppPrefs.KEY_REASONING,
            AppPrefs.KEY_STT_LANGUAGE,
            CleanupLevel.KEY,
        )

    /** Stored in `app_tones` (see [ToneManager.prefs]), not in `phonewhisper`. */
    private val TONE_KEYS =
        listOf(
            ToneManager.KEY_MAPPINGS,
            ToneManager.KEY_CUSTOM_TONES,
            ToneManager.KEY_OVERRIDES,
        )

    private val URL_KEYS = listOf(ProviderConfig.KEY_CUSTOM_STT_URL, ProviderConfig.KEY_CUSTOM_CHAT_URL)

    private val BOOL_KEYS =
        listOf(
            AppPrefs.KEY_USE_LOCAL,
            AppPrefs.KEY_CLEANUP_ON,
            DictionaryManager.KEY_DICT_ENABLED,
            VoiceCommands.KEY_ENABLED,
            // History and audio retention. Without these an import silently
            // re-enabled history (or kept the old cap) on a device that had it
            // switched off, which is a privacy surprise, not a setting.
            HistoryManager.KEY_HISTORY_ENABLED,
            RecordingStore.KEY_KEEP_AUDIO,
            CleanupLevel.KEY_GUARD,
            // Privacy-relevant: an import that turns these on shows up in the
            // review like every other change.
            AppPrefs.KEY_LOCAL_CLOUD_FALLBACK,
            AppPrefs.KEY_KEEP_CLIPBOARD,
            AppPrefs.KEY_HAPTICS,
            QuotaChecker.KEY_DAILY_CHECK,
        )

    private val INT_KEYS =
        listOf(
            HistoryManager.KEY_HISTORY_MAX_MB,
            HistoryManager.KEY_HISTORY_MAX_DAYS,
            RecordingStore.KEY_KEEP_MAX,
            BubbleLook.KEY_SIZE,
            BubbleLook.KEY_TRANSPARENCY,
        )

    private val IDENTITY_KEYS =
        listOf(ProviderConfig.KEY_PROVIDER, ProviderConfig.KEY_STT_PROVIDER, ProviderConfig.KEY_CHAT_PROVIDER, ProviderConfig.KEY_STT_CHAIN, ProviderConfig.KEY_CHAT_CHAIN, ProviderConfig.KEY_BACKUP_PROVIDER)

    /** Per-provider overrides. The pre-0.9.23 global keys are deliberately not touched. */
    private val MODEL_OVERRIDE = Regex("^(stt|chat)_model_override_[a-z0-9_]+$")

    private val ENVELOPE_KEYS = setOf("app", "backup_version", "values", "tones", "dictionary", "secrets")

    // ---------- export ----------

    fun export(
        prefs: SharedPreferences,
        tones: SharedPreferences? = null,
        dictionaryJson: String? = null,
        secrets: Map<String, String> = emptyMap(),
    ): String {
        val values = JSONObject()
        for (k in MAIN_STRING_KEYS) prefs.getString(k, null)?.let { values.put(k, it) }
        // Dynamic keys: one model override per provider.
        for (k in prefs.all.keys) {
            if (!MODEL_OVERRIDE.matches(k)) continue
            prefs.getString(k, null)?.let { values.put(k, it) }
        }
        for (k in BOOL_KEYS) if (prefs.contains(k)) values.put(k, prefs.getBoolean(k, false))
        for (k in INT_KEYS) if (prefs.contains(k)) values.put(k, prefs.getInt(k, 0))
        val root =
            JSONObject()
                .put("app", "phone-whisper")
                .put("backup_version", BACKUP_VERSION)
                .put("values", values)

        val toneValues = JSONObject()
        if (tones != null) {
            for (k in TONE_KEYS) tones.getString(k, null)?.let { toneValues.put(k, it) }
        }
        if (toneValues.length() > 0) root.put("tones", toneValues)

        if (!dictionaryJson.isNullOrBlank()) {
            runCatching { root.put("dictionary", JSONArray(dictionaryJson)) }
        }
        if (secrets.isNotEmpty()) {
            val keys = JSONObject()
            for ((k, v) in secrets) if (v.isNotBlank()) keys.put(k, v)
            root.put("secrets", keys)
        }
        return root.toString(2)
    }

    /** Old call shape: export(prefs, secrets). */
    fun export(
        prefs: SharedPreferences,
        secrets: Map<String, String>,
    ): String = export(prefs, null, null, secrets)

    /**
     * Key names an export may contain, so import can refuse anything else.
     *
     * Provider slots only. The `_owner` stamps are deliberately excluded: they
     * decide *which* provider may read the shared slot, so an imported
     * `stt_api_key_owner` plus `stt_chain=custom` would route an existing key to
     * an attacker-chosen endpoint. Imports must not move credentials around.
     */
    fun isSecretKey(key: String): Boolean =
        key.matches(Regex("^(api_key|stt_api_key|chat_api_key)(_[a-z0-9_]+)?$")) && !key.endsWith("_owner")

    /** Legacy unscoped key slots; never exported, refused on import. */
    private val SHARED_SLOTS = setOf("api_key", "stt_api_key", "chat_api_key")

    // ---------- plan / apply ----------

    /** A setting the file would change. Values are display strings, never secrets. */
    data class Change(
        val key: String,
        val oldValue: String?,
        val newValue: String?,
    )

    /** A Custom endpoint whose host (not just its path) would change. */
    data class EndpointChange(
        val key: String,
        val oldHost: String?,
        val newHost: String?,
    )

    /** An entry the importer will not apply. [key] is a name; values stay out. */
    data class Rejected(
        val key: String,
        val reason: String,
    )

    /**
     * What an import would do, computed without touching a single preference.
     *
     * The actual values to write are attached outside the data class on purpose:
     * [toString] (and any UI that prints a plan) can never leak an API key.
     * Use the plan returned by [plan] with [apply]; a manually built plan can
     * only carry what its public fields describe.
     */
    data class ImportPlan(
        val version: Int,
        val changes: List<Change>,
        val endpoints: List<EndpointChange>,
        val secretSlots: List<String>,
        val clearSecrets: List<String>,
        val rejected: List<Rejected>,
        val error: String? = null,
        val dictionaryEntries: Int = 0,
    ) {
        internal val rawValues = LinkedHashMap<String, Any>()
        internal val rawTones = LinkedHashMap<String, String>()
        internal val rawSecrets = LinkedHashMap<String, String>()
        internal var rawDictionary: String? = null

        /** True when the plan contains nothing to write. */
        val isEmpty: Boolean
            get() = error == null && rawValues.isEmpty() && rawTones.isEmpty() && rawDictionary == null &&
                rawSecrets.isEmpty() && clearSecrets.isEmpty()
    }

    /**
     * Parses [json] and describes the result. Never writes prefs and never
     * throws: a malformed file comes back as a plan with [ImportPlan.error].
     */
    fun plan(
        prefs: SharedPreferences,
        tones: SharedPreferences? = null,
        json: String,
    ): ImportPlan {
        val root =
            try {
                JSONObject(json)
            } catch (e: Exception) {
                return ImportPlan(
                    version = 0,
                    changes = emptyList(),
                    endpoints = emptyList(),
                    secretSlots = emptyList(),
                    clearSecrets = emptyList(),
                    rejected = emptyList(),
                    error = "not valid JSON: ${e.message}",
                )
            }

        val version = root.optInt("backup_version", 0)
        val wrapped = root.optJSONObject("values")
        val values = wrapped ?: root
        val changes = LinkedHashMap<String, Change>()
        val endpoints = ArrayList<EndpointChange>()
        val rejected = ArrayList<Rejected>()
        val secretSlots = ArrayList<String>()
        val clearSecrets = ArrayList<String>()
        val rawValues = LinkedHashMap<String, Any>()
        val rawTones = LinkedHashMap<String, String>()
        val rawSecrets = LinkedHashMap<String, String>()

        fun oldString(key: String): String? = prefs.getString(key, null)

        fun oldDisplay(key: String): String? =
            when {
                // The size in effect, which may still come from the old switch.
                key == BubbleLook.KEY_SIZE -> BubbleLook.sizePct(prefs).toString()
                BOOL_KEYS.contains(key) -> if (prefs.contains(key)) prefs.getBoolean(key, false).toString() else null
                INT_KEYS.contains(key) -> if (prefs.contains(key)) prefs.getInt(key, 0).toString() else null
                else -> oldString(key)
            }

        fun acceptMain(
            key: String,
            value: Any,
        ) {
            val old = oldDisplay(key)
            if (old == value.toString()) return
            changes[key] = Change(key, old, value.toString())
            rawValues[key] = value
        }

        fun acceptTone(
            key: String,
            value: String,
        ) {
            if (tones == null) {
                rejected += Rejected(key, "no tone prefs supplied")
                return
            }
            val old = tones.getString(key, null)
            rawTones[key] = value
            if (old != value) changes[key] = Change(key, old, value)
        }

        // The values object. For a bare {key: value} file, skip envelope fields.
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (wrapped == null && key in ENVELOPE_KEYS) continue
            if (TONE_KEYS.contains(key)) {
                val v = values.get(key)
                if (v !is String) rejected += Rejected(key, "expected a string") else acceptTone(key, v)
                continue
            }
            if (URL_KEYS.contains(key)) {
                val v = values.get(key)
                if (v !is String) {
                    rejected += Rejected(key, "expected a string")
                    continue
                }
                val why = urlProblem(v)
                if (why != null) {
                    rejected += Rejected(key, why)
                    continue
                }
                acceptMain(key, v.trim())
                continue
            }
            if (MODEL_OVERRIDE.matches(key)) {
                val v = values.get(key)
                if (v !is String) rejected += Rejected(key, "expected a string") else acceptMain(key, v)
                continue
            }
            if (MAIN_STRING_KEYS.contains(key)) {
                val v = values.get(key)
                when {
                    v !is String -> rejected += Rejected(key, "expected a string")
                    IDENTITY_KEYS.contains(key) && !providerNamesValid(v) ->
                        rejected += Rejected(key, "contains an unknown provider name")
                    // Only a model the app knows how to download; anything else
                    // would name a directory the engine then tries to load.
                    key == AppPrefs.KEY_MODEL_NAME && v.isNotEmpty() && MODEL_CATALOG.none { it.archive == v } ->
                        rejected += Rejected(key, "not a known on-device model")
                    else -> acceptMain(key, v)
                }
                continue
            }
            if (key == BubbleLook.KEY_LEGACY_LARGE) {
                // A backup from before 0.13: its "Larger bubble" switch becomes
                // a size, unless the same file also carries one.
                val v = values.get(key)
                when {
                    v !is Boolean -> rejected += Rejected(key, "expected true or false")
                    !values.has(BubbleLook.KEY_SIZE) ->
                        acceptMain(BubbleLook.KEY_SIZE, if (v) BubbleLook.LEGACY_LARGE_SIZE else BubbleLook.DEF_SIZE)
                }
                continue
            }
            if (BOOL_KEYS.contains(key)) {
                val v = values.get(key)
                if (v !is Boolean) rejected += Rejected(key, "expected true or false") else acceptMain(key, v)
                continue
            }
            if (INT_KEYS.contains(key)) {
                val v = values.get(key)
                val i =
                    when (v) {
                        is Int -> v
                        is Long -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else null
                        else -> null
                    }
                if (i == null) rejected += Rejected(key, "expected a whole number") else acceptMain(key, i)
                continue
            }
            rejected += Rejected(key, "unknown key")
        }

        // v4 keeps tones in their own object; v3 files put them into values.
        root.optJSONObject("tones")?.let { toneObj ->
            val toneKeys = toneObj.keys()
            while (toneKeys.hasNext()) {
                val key = toneKeys.next()
                if (!TONE_KEYS.contains(key)) {
                    rejected += Rejected(key, "unknown tone key")
                    continue
                }
                val v = toneObj.get(key)
                if (v !is String) rejected += Rejected(key, "expected a string") else acceptTone(key, v)
            }
        }

        var dictionaryJson: String? = null
        var dictionaryEntries = 0
        root.optJSONArray("dictionary")?.let { arr ->
            // Every element must be a usable entry. A malformed section would
            // parse to an empty list on apply and silently wipe the user's
            // dictionary, so it is refused here, before Apply is offered.
            val valid =
                (0 until arr.length()).all { i ->
                    val o = arr.optJSONObject(i)
                    o != null && o.opt("pattern") is String && o.optString("pattern").isNotBlank()
                }
            if (!valid) {
                rejected += Rejected("dictionary", "contains entries without a word or phrase")
            } else {
                dictionaryJson = arr.toString()
                dictionaryEntries = arr.length()
                changes["dictionary"] = Change("dictionary", null, "$dictionaryEntries entries")
            }
        }

        root.optJSONObject("secrets")?.let { secretObj ->
            val secretKeys = secretObj.keys()
            while (secretKeys.hasNext()) {
                val key = secretKeys.next()
                if (!isSecretKey(key)) {
                    rejected += Rejected(key, "not a credential slot")
                    continue
                }
                if (key in SHARED_SLOTS) {
                    // A shared slot is only readable together with an owner
                    // stamp, which imports may never set (see isSecretKey).
                    // Storing it would report success for a key no provider
                    // can use.
                    rejected += Rejected(key, "key without a provider; add it under Transcription or Cleanup")
                    continue
                }
                val v = secretObj.optString(key, "")
                if (v.isBlank()) continue
                secretSlots += key
                rawSecrets[key] = v
            }
        }

        // A Custom endpoint that changes host would otherwise route the stored
        // Custom key (and the audio and text sent with it) to a new owner.
        for (urlKey in URL_KEYS) {
            val newUrl = rawValues[urlKey] as? String ?: continue
            val oldHost = hostOf(oldString(urlKey))
            val newHost = hostOf(newUrl) ?: continue
            if (newHost == oldHost) continue
            endpoints += EndpointChange(urlKey, oldHost, newHost)
            for (slot in customSecretSlots(urlKey)) {
                if (slot !in rawSecrets && slot !in clearSecrets) clearSecrets += slot
            }
        }

        return ImportPlan(
            version = version,
            changes = changes.values.toList(),
            endpoints = endpoints,
            secretSlots = secretSlots,
            clearSecrets = clearSecrets,
            rejected = rejected,
            dictionaryEntries = dictionaryEntries,
        ).also { plan ->
            plan.rawValues.putAll(rawValues)
            plan.rawTones.putAll(rawTones)
            plan.rawDictionary = dictionaryJson
            plan.rawSecrets.putAll(rawSecrets)
        }
    }

    /** Plan for callers that have no tones prefs, e.g. the old import path. */
    fun plan(
        prefs: SharedPreferences,
        json: String,
    ): ImportPlan = plan(prefs, null, json)

    /**
     * Applies exactly [plan]. Secrets go through [putKey] (same contract as the
     * old import) and a host change clears the Custom slot unless the file
     * supplied a new key for it — [clearKey] does that removal.
     */
    fun apply(
        plan: ImportPlan,
        prefs: SharedPreferences,
        tones: SharedPreferences? = null,
        putKey: ((String, String) -> Unit)? = null,
        clearKey: ((String) -> Unit)? = null,
        onDictionary: ((String) -> Boolean)? = null,
    ): Result<Int> {
        if (plan.error != null) return Result.failure(IllegalArgumentException(plan.error))
        var count = 0

        // The dictionary first: it is the one part whose write can fail (a
        // file, not preferences). If it does, nothing else has been changed
        // yet, so a failed import leaves the old settings whole instead of
        // half replaced.
        plan.rawDictionary?.let { json ->
            if (onDictionary != null) {
                if (!onDictionary(json)) return Result.failure(DictionaryNotSaved())
                count++
            }
        }

        // Keys move in two steps around the address change, so no request in
        // between can pair a key with an address it was not saved for: first
        // the Custom slots whose endpoint changes are emptied (also the ones
        // this file refills), then the settings with the new address are
        // written, then the file's keys go in.
        val refilled = plan.endpoints.flatMap { customSecretSlots(it.key) }.filter { it in plan.rawSecrets }
        if (clearKey != null || putKey != null) {
            for (slot in (plan.clearSecrets + refilled).distinct()) {
                if (clearKey != null) clearKey(slot) else putKey?.invoke(slot, "")
                if (slot !in plan.rawSecrets) count++
            }
        }

        if (plan.rawValues.isNotEmpty()) {
            val editor = prefs.edit()
            for ((k, v) in plan.rawValues) {
                when (v) {
                    is String -> editor.putString(k, v)
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    else -> continue
                }
                count++
            }
            editor.apply()
        }

        if (plan.rawTones.isNotEmpty() && tones != null) {
            val editor = tones.edit()
            for ((k, v) in plan.rawTones) {
                editor.putString(k, v)
                count++
            }
            editor.apply()
        }

        if (putKey != null) {
            for ((k, v) in plan.rawSecrets) {
                putKey(k, v)
                count++
            }
        }
        return Result.success(count)
    }

    /** Returns the number of settings applied, or a failure with the parse error. */
    fun import(
        prefs: SharedPreferences,
        json: String,
        onSecret: ((String, String) -> Unit)? = null,
    ): Result<Int> = apply(plan(prefs, null, json), prefs, null, onSecret)

    /** Full import used by the Settings UI. */
    fun import(
        prefs: SharedPreferences,
        tones: SharedPreferences?,
        json: String,
        putKey: ((String, String) -> Unit)? = null,
        clearKey: ((String) -> Unit)? = null,
        onDictionary: ((String) -> Boolean)? = null,
    ): Result<Int> = apply(plan(prefs, tones, json), prefs, tones, putKey, clearKey, onDictionary)

    // ---------- helpers ----------

    private fun providerNamesValid(raw: String): Boolean {
        val entries =
            raw
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        return entries.all { name -> Provider.entries.any { it.name.equals(name, ignoreCase = true) } }
    }

    /** Null when usable, otherwise why the import refuses this endpoint. */
    private fun urlProblem(raw: String): String? {
        val url = raw.trim()
        if (!ProviderConfig.isValidCustomUrl(url)) return "not a valid https endpoint"
        // java.net.URL lowercases the scheme, so "HTTP://" is plain http too.
        val cleartext = runCatching { java.net.URL(url).protocol == "http" }.getOrDefault(false)
        if (cleartext && !ProviderConfig.isLoopbackHttp(url)) {
            return "cleartext http is only allowed for localhost"
        }
        return null
    }

    /**
     * Who receives the key: scheme, host and port. A different port on the same
     * host can be a different server (localhost:8080 vs localhost:9000), and
     * http vs https changes who can read the traffic.
     */
    /**
     * True when [newUrl] points at a different server than [oldUrl]: scheme,
     * host or effective port. A Custom key must not follow such a move, from
     * an import or from the settings screen. No old address is no move.
     */
    fun originChanged(
        oldUrl: String?,
        newUrl: String,
    ): Boolean {
        val old = hostOf(oldUrl) ?: return false
        val new = hostOf(newUrl) ?: return false
        return old != new
    }

    private fun hostOf(url: String?): String? {
        val raw = url?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val u = URL(raw)
            val port = if (u.port == -1) u.defaultPort else u.port
            "${u.protocol.lowercase()}://${u.host.lowercase()}:$port"
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The credential slots that belong to the Custom endpoint. The shared slot
     * and its owner stamp are included so a key that was mirrored there cannot
     * survive a host change; per-provider keys of other providers stay intact.
     */
    private fun customSecretSlots(urlKey: String): List<String> =
        if (urlKey == ProviderConfig.KEY_CUSTOM_STT_URL) {
            listOf(
                SecurePrefs.sttKeyFor(Provider.CUSTOM),
                SecurePrefs.KEY_STT_API_KEY,
                SecurePrefs.KEY_STT_API_KEY + "_owner",
            )
        } else {
            listOf(
                SecurePrefs.chatKeyFor(Provider.CUSTOM),
                SecurePrefs.KEY_CHAT_API_KEY,
                SecurePrefs.KEY_CHAT_API_KEY + "_owner",
            )
        }
}

/** The import's dictionary could not be written (storage full, I/O error). */
class DictionaryNotSaved : java.io.IOException("the dictionary could not be saved")
