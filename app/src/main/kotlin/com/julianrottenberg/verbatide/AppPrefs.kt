package com.julianrottenberg.verbatide

import android.content.Context
import android.content.SharedPreferences

/**
 * The app's main settings file. The name predates the rename to Verbatide
 * and is kept so upgrades find their settings; use [AppPrefs.of] instead of
 * spelling it out.
 */
object AppPrefs {
    const val NAME = "phonewhisper"

    // Keys read in several places. Settings that belong to one feature keep
    // their key next to that feature (CleanupLevel.KEY_LEVEL,
    // RecordingStore.KEY_KEEP_AUDIO, ...).

    /** True: on-device transcription; false: the cloud chain. */
    const val KEY_USE_LOCAL = "use_local"

    /** The notification permission was asked for once, at the first model download (Android 13+). */
    const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"

    /** Directory name of the chosen on-device model; see [LocalTranscriber.resolveModel]. */
    const val KEY_MODEL_NAME = "model_name"

    /** Spoken language: "auto" or an ISO 639-1 code. */
    const val KEY_STT_LANGUAGE = "stt_language"

    /** Cleanup on or off. The historic name predates "cleanup". */
    const val KEY_CLEANUP_ON = "use_post_processing"

    /** [PostProcessor.Reasoning] key. */
    const val KEY_REASONING = "reasoning_effort"

    /** On-device mode may use the cloud chain while no model is loaded. Off by default. */
    const val KEY_LOCAL_CLOUD_FALLBACK = "local_cloud_fallback"

    /** Keep each pasted dictation on the clipboard instead of clearing it. */
    const val KEY_KEEP_CLIPBOARD = "keep_clipboard_copy"

    /** Vibrate when recording starts and stops. */
    const val KEY_HAPTICS = "bubble_haptics"

    fun of(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
