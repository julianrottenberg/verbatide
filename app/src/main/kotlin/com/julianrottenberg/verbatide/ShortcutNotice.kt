package com.julianrottenberg.verbatide

import android.content.Context

/**
 * Before 0.13 the service asked for the accessibility button. On Android 12+
 * that meant Settings had no on/off switch for it: it was on exactly while an
 * accessibility shortcut was assigned. Someone updating may still have the
 * button assigned to Verbatide, and without the flag a tap on it now turns
 * the service off instead of dictating. Home says so once.
 */
object ShortcutNotice {
    const val KEY_PENDING = "shortcut_changed_notice"

    /**
     * Decided once, at the first app start of this version. Preferences
     * cannot tell an update from a new install here: start-up migrations
     * (CleanupLevel) write the first one on a new install too. Android keeps
     * the first install time across updates, so a later update time means
     * this version was installed over an older one.
     */
    fun migrate(ctx: Context) {
        val prefs = AppPrefs.of(ctx)
        if (prefs.contains(KEY_PENDING)) return
        prefs.edit().putBoolean(KEY_PENDING, wasUpdated(ctx)).apply()
    }

    internal fun wasUpdated(ctx: Context): Boolean =
        runCatching {
            val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            info.lastUpdateTime > info.firstInstallTime
        }.getOrDefault(false)

    fun pending(ctx: Context): Boolean = AppPrefs.of(ctx).getBoolean(KEY_PENDING, false)

    fun dismiss(ctx: Context) {
        AppPrefs.of(ctx).edit().putBoolean(KEY_PENDING, false).apply()
    }
}
