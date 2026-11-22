package com.julianrottenberg.verbatide.robolectric

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.VibrationAttributes
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.AppPrefs
import com.julianrottenberg.verbatide.BubbleOverlay
import com.julianrottenberg.verbatide.Haptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The start/stop buzz goes to the vibrator as a media vibration. It used to be
 * View touch feedback, which Android 13+ drops when the phone's "Touch
 * feedback" setting is off, so on such phones it never came.
 *
 * Robolectric records the attributes of the last vibration but, on API 35,
 * not which predefined effect it was (its effect id stays 0, which is also
 * EFFECT_CLICK), so the tests check the usage and that something played.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HapticsTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val vibrator: Vibrator get() = app.getSystemService(VibratorManager::class.java).defaultVibrator
    private val prefs get() = app.getSharedPreferences("haptics-test", Context.MODE_PRIVATE)

    private class Service(
        base: Context,
    ) : AccessibilityService() {
        init {
            attachBaseContext(base)
        }

        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

        override fun onInterrupt() = Unit
    }

    private fun overlay() =
        BubbleOverlay(
            service = Service(app),
            prefs = prefs,
            onTap = {},
            onDiscard = {},
            canDiscard = { false },
        )

    private fun lastUsage(): Int = (shadowOf(vibrator).vibrationAttributesFromLastVibration as VibrationAttributes).usage

    @Before
    fun setUp() {
        shadowOf(vibrator).setHasVibrator(true)
        prefs.edit().clear().commit()
    }

    @Test
    fun `a confirm is marked as media, not touch feedback`() {
        assertTrue(Haptics.play(app, confirm = true))

        assertTrue(shadowOf(vibrator).isVibrating)
        assertEquals(VibrationAttributes.USAGE_MEDIA, lastUsage())
    }

    @Test
    fun `a reject is marked as media too`() {
        assertTrue(Haptics.play(app, confirm = false))

        assertTrue(shadowOf(vibrator).isVibrating)
        assertEquals(VibrationAttributes.USAGE_MEDIA, lastUsage())
    }

    @Test
    fun `a phone without a vibrator gets nothing and no error`() {
        shadowOf(vibrator).setHasVibrator(false)

        assertFalse(Haptics.play(app, confirm = true))
        assertFalse(shadowOf(vibrator).isVibrating)
    }

    @Test
    fun `the bubble buzzes through the vibrator by default`() {
        overlay().haptic(confirm = true)

        assertTrue(shadowOf(vibrator).isVibrating)
        assertEquals(VibrationAttributes.USAGE_MEDIA, lastUsage())
    }

    @Test
    fun `the app's switch turns the buzz off`() {
        prefs.edit().putBoolean(AppPrefs.KEY_HAPTICS, false).commit()

        overlay().haptic(confirm = true)

        assertFalse(shadowOf(vibrator).isVibrating)
        assertEquals(null, shadowOf(vibrator).vibrationAttributesFromLastVibration)
    }
}
