package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional backup to the user's own WebDAV server (Nextcloud, ownCloud, a
 * NAS…). Off until the user sets it up; nothing goes to a server of ours.
 *
 * What goes up is one file, encrypted on the phone with [BackupCrypto]
 * (PBKDF2 + AES-256-GCM) under a backup password the server never sees: the
 * settings, tones and dictionary always; the API keys and the newest history
 * only when the user turns those on. Recordings never. Restoring downloads
 * the file, decrypts it, and goes through the same import review as a file
 * import; history entries are added to the ones on the phone.
 *
 * The server password and the backup password are kept in [SecurePrefs]
 * (the Keystore-backed store), because a daily backup has to run unattended.
 */
object CloudBackup {
    const val KEY_URL = "webdav_url"
    const val KEY_USER = "webdav_user"
    const val KEY_AUTO = "webdav_auto"
    const val KEY_INCLUDE_KEYS = "webdav_include_keys"
    const val KEY_INCLUDE_HISTORY = "webdav_include_history"
    private const val KEY_LAST_AT = "webdav_last_at"
    private const val KEY_LAST_OK = "webdav_last_ok"
    private const val KEY_LAST_REASON = "webdav_last_reason"

    /** Credential slots in [SecurePrefs]; never exported, never logged. */
    const val SLOT_SERVER_PASSWORD = "webdav_server_password"
    const val SLOT_BACKUP_PASSWORD = "webdav_backup_password"
    val SECRET_SLOTS = setOf(SLOT_SERVER_PASSWORD, SLOT_BACKUP_PASSWORD)

    const val FILE_NAME = "verbatide-backup.enc.json"
    private const val FORMAT = "verbatide-cloud-backup"
    private const val VERSION = 1

    /** The newest history that fits in this many bytes goes into a backup. */
    const val HISTORY_CAP_BYTES = 8L * 1024 * 1024
    const val DAY_MS = 24L * 60 * 60 * 1000

    data class Config(
        val folder: HttpUrl,
        val user: String,
        val serverPassword: String,
        val backupPassword: String,
    )

    /** The setup, or null while any part is missing. */
    fun config(ctx: Context): Config? {
        val prefs = AppPrefs.of(ctx)
        val folder = WebDavClient.folderUrl(prefs.getString(KEY_URL, "").orEmpty()) ?: return null
        val user = prefs.getString(KEY_USER, "").orEmpty().trim()
        val server = SecurePrefs.getKey(ctx, SLOT_SERVER_PASSWORD)
        val backup = SecurePrefs.getKey(ctx, SLOT_BACKUP_PASSWORD)
        if (user.isEmpty() || server.isEmpty() || backup.length < BackupCrypto.MIN_PASSWORD) return null
        return Config(folder, user, server, backup)
    }

    sealed interface Outcome {
        data class Done(
            val at: Long,
            val historyEntries: Int,
            val withKeys: Boolean,
        ) : Outcome

        data object NotConfigured : Outcome

        /** The server turned the user name or password down. */
        data object Rejected : Outcome

        /** No backup on the server yet. */
        data object Missing : Outcome

        /** The backup password does not open the file (or the file was changed). */
        data object WrongPassword : Outcome

        data class Failed(
            val reason: String,
        ) : Outcome
    }

    /** A decrypted backup, ready to restore. */
    data class Payload(
        val created: Long,
        val settingsJson: String,
        val history: List<HistoryEntry>,
        val withKeys: Boolean,
    )

    // ---------- the file format (pure, tested on the JVM) ----------

    internal fun buildPayload(
        settingsJson: String,
        history: List<HistoryEntry>,
        withKeys: Boolean,
        now: Long,
    ): String =
        JSONObject()
            .put("format", FORMAT)
            .put("v", VERSION)
            .put("created", now)
            .put("with_keys", withKeys)
            .put("settings", JSONObject(settingsJson))
            .put("history", HistoryManager.toBackupJson(history))
            .toString()

    /** @throws IllegalArgumentException when [json] is not a backup this version can read. */
    internal fun parsePayload(json: String): Payload {
        val o = JSONObject(json)
        require(o.optString("format") == FORMAT) { "not a Verbatide backup" }
        require(o.optInt("v") == VERSION) { "made by a newer Verbatide" }
        return Payload(
            created = o.optLong("created"),
            settingsJson = o.getJSONObject("settings").toString(),
            history = HistoryManager.fromBackupJson(o.optJSONArray("history") ?: JSONArray()),
            withKeys = o.optBoolean("with_keys"),
        )
    }

    /** The newest entries (given newest first) whose JSON fits in [capBytes]; recordings are not backed up. */
    internal fun historyForBackup(
        newestFirst: List<HistoryEntry>,
        capBytes: Long = HISTORY_CAP_BYTES,
    ): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>()
        var used = 0L
        for (e in newestFirst) {
            val entry = e.copy(recording = "", durMs = 0)
            val size = HistoryManager.toBackupJson(listOf(entry)).toString().toByteArray(Charsets.UTF_8).size
            if (used + size > capBytes) break
            used += size
            out += entry
        }
        return out
    }

    // ---------- backing up and fetching (blocking: worker threads) ----------

    private val running = AtomicBoolean(false)

    /** Builds, encrypts and uploads a backup now. Records the result for the settings row. */
    fun backupNow(
        ctx: Context,
        now: Long = System.currentTimeMillis(),
    ): Outcome {
        val app = ctx.applicationContext
        val cfg = config(app) ?: return Outcome.NotConfigured
        if (!running.compareAndSet(false, true)) return Outcome.Failed("a backup is already running")
        try {
            val prefs = AppPrefs.of(app)
            val withKeys = prefs.getBoolean(KEY_INCLUDE_KEYS, false)
            val history =
                if (prefs.getBoolean(KEY_INCLUDE_HISTORY, false)) {
                    historyForBackup(HistoryManager.loadOrNull(app) ?: return record(prefs, now, Outcome.Failed("history could not be read")))
                } else {
                    emptyList()
                }
            val settings = settingsJson(app, if (withKeys) providerKeys(app) else emptyMap())
            val sealed = BackupCrypto.encrypt(buildPayload(settings, history, withKeys, now), cfg.backupPassword.toCharArray())
            val outcome =
                when (val r = WebDavClient(cfg.folder, cfg.user, cfg.serverPassword).put(FILE_NAME, sealed)) {
                    WebDavClient.Result.Ok -> Outcome.Done(now, history.size, withKeys)
                    WebDavClient.Result.Rejected -> Outcome.Rejected
                    WebDavClient.Result.NotFound -> Outcome.Failed("the folder was not found")
                    is WebDavClient.Result.Failed -> Outcome.Failed(r.reason)
                }
            return record(prefs, now, outcome)
        } catch (e: Exception) {
            return record(AppPrefs.of(app), now, Outcome.Failed(e.javaClass.simpleName))
        } finally {
            running.set(false)
        }
    }

    /** Downloads and decrypts the backup on the server. [password] overrides the stored backup password. */
    fun fetch(
        ctx: Context,
        password: String? = null,
    ): Pair<Outcome, Payload?> {
        val cfg = config(ctx.applicationContext) ?: return Outcome.NotConfigured to null
        val (r, text) = WebDavClient(cfg.folder, cfg.user, cfg.serverPassword).get(FILE_NAME)
        when (r) {
            WebDavClient.Result.Ok -> Unit
            WebDavClient.Result.NotFound -> return Outcome.Missing to null
            WebDavClient.Result.Rejected -> return Outcome.Rejected to null
            is WebDavClient.Result.Failed -> return Outcome.Failed(r.reason) to null
        }
        return try {
            val json = BackupCrypto.decrypt(text.orEmpty(), (password ?: cfg.backupPassword).toCharArray())
            val payload = parsePayload(json)
            Outcome.Done(payload.created, payload.history.size, payload.withKeys) to payload
        } catch (_: BackupCrypto.WrongPassword) {
            Outcome.WrongPassword to null
        } catch (e: Exception) {
            Outcome.Failed(e.message ?: e.javaClass.simpleName) to null
        }
    }

    /**
     * The daily backup, when the user turned it on: at most once a day, only
     * on an unmetered network, on a worker thread. Cheap to call often (a
     * prefs read when nothing is due).
     */
    fun maybeAutoBackup(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = AppPrefs.of(app)
        if (!dueForAuto(prefs, System.currentTimeMillis())) return
        if (!unmetered(app)) return
        Workers.run("verbatide-backup") {
            if (config(app) != null) backupNow(app)
        }
    }

    internal fun dueForAuto(
        prefs: SharedPreferences,
        now: Long,
    ): Boolean {
        if (!prefs.getBoolean(KEY_AUTO, false)) return false
        val last = prefs.getLong(KEY_LAST_AT, 0L)
        // After a failure, try again the next day too, not on every dictation.
        return last <= 0L || now - last >= DAY_MS
    }

    private fun unmetered(ctx: Context): Boolean =
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)

    /** Settings, tones and dictionary, each read from where it lives, plus [secrets]. Shared with the file export. */
    fun settingsJson(
        ctx: Context,
        secrets: Map<String, String> = emptyMap(),
    ): String =
        SettingsBackup.export(
            AppPrefs.of(ctx),
            ToneManager.prefs(ctx),
            DictionaryManager.toJson(DictionaryManager.load(ctx)),
            secrets,
        )

    /** Every provider-scoped API key; the shared legacy slots need an owner stamp an import may not set. */
    fun providerKeys(ctx: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (p in Provider.entries) {
            SecurePrefs.getSttApiKey(ctx, p).takeIf { it.isNotBlank() }?.let { out[SecurePrefs.sttKeyFor(p)] = it }
            SecurePrefs.getChatApiKey(ctx, p).takeIf { it.isNotBlank() }?.let { out[SecurePrefs.chatKeyFor(p)] = it }
        }
        return out
    }

    // ---------- the settings row's status ----------

    data class Status(
        val at: Long,
        val ok: Boolean,
        val reason: String,
    )

    fun lastStatus(prefs: SharedPreferences): Status? {
        val at = prefs.getLong(KEY_LAST_AT, 0L)
        if (at <= 0L) return null
        return Status(at, prefs.getBoolean(KEY_LAST_OK, false), prefs.getString(KEY_LAST_REASON, "").orEmpty())
    }

    private fun record(
        prefs: SharedPreferences,
        now: Long,
        outcome: Outcome,
    ): Outcome {
        val reason =
            when (outcome) {
                is Outcome.Done -> ""
                Outcome.Rejected -> "rejected"
                is Outcome.Failed -> outcome.reason
                else -> outcome.javaClass.simpleName
            }
        prefs
            .edit()
            .putLong(KEY_LAST_AT, now)
            .putBoolean(KEY_LAST_OK, outcome is Outcome.Done)
            .putString(KEY_LAST_REASON, reason.take(120))
            .apply()
        LogStore.add("backup", if (outcome is Outcome.Done) "Backed up to the WebDAV server" else "Backup failed: ${reason.take(120)}")
        return outcome
    }
}
