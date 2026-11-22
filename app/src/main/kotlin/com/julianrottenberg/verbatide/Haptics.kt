package com.julianrottenberg.verbatide

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * The bubble's buzz when a recording starts, stops or is discarded.
 *
 * Not [android.view.View.performHapticFeedback]: that is touch feedback, and
 * from Android 13 the system drops it whenever the phone's "Touch feedback"
 * setting is off, so the cue never came on such phones. A short click sent
 * to the vibrator without a usage is classed as touch feedback too, so the
 * usage is set to media. That leaves the cue to this app's own switch, the
 * phone's main vibration switch and its "Media vibration" setting. Battery
 * Saver still silences it, as it does every vibration but alarms and calls.
 */
internal object Haptics {
    private const val TAG = "Haptics"

    /** Plays one cue: a click to confirm, a double click to reject. False if nothing played. */
    fun play(
        context: Context,
        confirm: Boolean,
    ): Boolean {
        val vibrator = vibrator(context)?.takeIf { it.hasVibrator() } ?: return false
        val effect = VibrationEffect.createPredefined(if (confirm) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_DOUBLE_CLICK)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            }
            true
        } catch (e: RuntimeException) {
            // A vendor vibrator service that refuses the call must not take
            // the accessibility service down with it.
            Log.w(TAG, "Vibration refused: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
}
