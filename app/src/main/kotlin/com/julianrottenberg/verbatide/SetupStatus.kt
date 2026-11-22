package com.julianrottenberg.verbatide

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Everything the first-run checklist needs, computed in one place so the
 * Home screen can say exactly what is missing instead of "Setup required".
 */
data class SetupStatus(
    val micGranted: Boolean,
    val serviceOn: Boolean,
    val useLocal: Boolean,
    val modelInstalled: Boolean,
    val modelName: String?,
    val cloudReady: Boolean,
    val cloudSummary: String,
    val cleanupOn: Boolean,
    val cleanupReady: Boolean,
    val cleanupLevel: CleanupLevel,
    val sideloaded: Boolean,
    /** Keys from before 0.12 could not be carried into the new key store. */
    val keysNeedReentry: Boolean = false,
    /** Stored history could not be read on this phone (its key was lost) and was set aside; said once. */
    val historyLocked: Boolean = false,
    /** Whether dictations are saved to History, and for how many days (0: until deleted). Shown on Home so the default is seen before the first dictation. */
    val historyOn: Boolean = HistoryManager.DEF_HISTORY_ENABLED,
    val historyDays: Int = HistoryManager.DEF_MAX_DAYS,
    /** This phone can keep History only unencrypted, and the user has not said yes or no; Home asks. */
    val historyNeedsConsent: Boolean = false,
    /** Updated from before 0.13 with the service on: see [ShortcutNotice]. */
    val shortcutChanged: Boolean = false,
) {
    val engineReady: Boolean get() = if (useLocal) modelInstalled else cloudReady

    /** Ready to dictate. Cleanup without a key is not blocking: raw text is used. */
    val ready: Boolean get() = micGranted && serviceOn && engineReady

    /** Engine line for the Home screen; needs a context for the localized wording. */
    fun engineSummary(context: Context): String =
        if (useLocal) {
            if (modelInstalled) {
                context.getString(R.string.engine_local_model, modelName ?: context.getString(R.string.engine_model_placeholder))
            } else {
                context.getString(R.string.engine_local_no_model)
            }
        } else {
            if (cloudReady) cloudSummary else context.getString(R.string.engine_cloud_no_key)
        }

    companion object {
        fun read(context: Context): SetupStatus {
            val prefs = AppPrefs.of(context)
            val useLocal = prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true)
            val resolved = LocalTranscriber.resolveModel(context)
            val active = MODEL_CATALOG.firstOrNull { it.archive == resolved }
            val sttUsable =
                ProviderHealth
                    .sttChain(prefs)
                    .filter { SecurePrefs.getSttApiKey(context, it).isNotBlank() }
                    .filter { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.STT, it) }
            val chatUsable =
                ProviderHealth
                    .chatChain(prefs)
                    .filter { SecurePrefs.getChatApiKey(context, it).isNotBlank() }
                    .filter { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.CHAT, it) }
            val serviceOn = WhisperAccessibilityService.instance != null || isServiceEnabled(context)
            return SetupStatus(
                micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                serviceOn = serviceOn,
                useLocal = useLocal,
                modelInstalled = resolved.isNotEmpty(),
                modelName = active?.name ?: resolved.takeIf { it.isNotEmpty() },
                cloudReady = sttUsable.isNotEmpty(),
                cloudSummary = context.getString(R.string.engine_cloud_ready, sttUsable.joinToString(" → ") { it.displayName }),
                cleanupOn = prefs.getBoolean(AppPrefs.KEY_CLEANUP_ON, false),
                cleanupReady = chatUsable.isNotEmpty(),
                cleanupLevel = CleanupLevel.current(prefs),
                sideloaded = isSideloaded(context),
                // After the key reads above, which drop the old store once.
                keysNeedReentry = SecurePrefs.keysNeedReentry(context),
                // Opening the data key is what finds a lost one, so do that first.
                historyLocked = run {
                    LocalData.access(context)
                    LocalData.lockedNoticePending(context)
                },
                historyNeedsConsent = HistoryManager.enabled(prefs) && LocalData.plainRefused(context),
                shortcutChanged = serviceOn && ShortcutNotice.pending(context),
                historyOn = HistoryManager.enabled(prefs),
                historyDays = prefs.getInt(HistoryManager.KEY_HISTORY_MAX_DAYS, HistoryManager.DEF_MAX_DAYS),
            )
        }

        /** Why a dictation could not be transcribed if it started now. */
        enum class Blocker { NO_MODEL, NO_KEY_SINGLE, NO_KEY_MULTI }

        /**
         * Checked before the microphone opens, so nobody speaks for a minute
         * into a dictation that can only end in "no model" or "no key". On
         * this phone: an installed model is enough (one still loading is
         * waited for); without one, only the cloud fallback with a usable
         * provider. In the cloud: a provider in the chain with a key.
         */
        fun blocker(
            useLocal: Boolean,
            modelInstalled: Boolean,
            cloudFallbackOn: Boolean,
            usableCloudProviders: Int,
            chainSize: Int,
        ): Blocker? =
            when {
                useLocal && modelInstalled -> null
                useLocal && cloudFallbackOn && usableCloudProviders > 0 -> null
                useLocal -> Blocker.NO_MODEL
                usableCloudProviders > 0 -> null
                chainSize > 1 -> Blocker.NO_KEY_MULTI
                else -> Blocker.NO_KEY_SINGLE
            }

        /** [blocker] for the current settings. Reads key slots: call it when a dictation starts, not per frame. */
        fun blocker(context: Context): Blocker? {
            val prefs = AppPrefs.of(context)
            val useLocal = prefs.getBoolean(AppPrefs.KEY_USE_LOCAL, true)
            val modelInstalled = LocalTranscriber.resolveModel(context).isNotEmpty()
            if (useLocal && modelInstalled) return null
            val chain = ProviderHealth.sttChain(prefs)
            val usable =
                chain
                    .filter { SecurePrefs.getSttApiKey(context, it).isNotBlank() }
                    .count { ProviderConfig.isReady(prefs, ProviderConfig.Purpose.STT, it) }
            return blocker(useLocal, modelInstalled, prefs.getBoolean(AppPrefs.KEY_LOCAL_CLOUD_FALLBACK, false), usable, chain.size)
        }

        private fun component(context: Context) = ComponentName(context, WhisperAccessibilityService::class.java)

        /** Enabled in system settings (the service may not have connected yet). */
        fun isServiceEnabled(context: Context): Boolean {
            val enabled =
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = component(context)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        /**
         * Installed from a browser or file manager rather than a store. On
         * Android 13+ such apps hit the "restricted setting" block when the
         * user tries to enable the accessibility service.
         */
        fun isSideloaded(context: Context): Boolean {
            val installer =
                runCatching { context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName }
                    .getOrNull()
            return installer !in STORE_INSTALLERS
        }

        private val STORE_INSTALLERS =
            setOf("com.android.vending", "org.fdroid.fdroid", "com.aurora.store", "dev.imranr.obtainium", "com.looker.droidify")

        val restrictedSettingsApply: Boolean get() = Build.VERSION.SDK_INT >= 33

        /**
         * Opens this service's own page in accessibility settings where the
         * platform supports it, otherwise the accessibility list.
         */
        fun accessibilitySettingsIntent(context: Context): Intent {
            val name = component(context).flattenToString()
            val details =
                Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                    .putExtra(Intent.EXTRA_COMPONENT_NAME, name)
            if (details.resolveActivity(context.packageManager) != null) return details
            return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                // Highlights the row on Pixel and most AOSP-based settings apps.
                .putExtra(":settings:fragment_args_key", name)
                .putExtra(":settings:show_fragment_args", android.os.Bundle().apply { putString(":settings:fragment_args_key", name) })
        }

        fun appDetailsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    }
}
