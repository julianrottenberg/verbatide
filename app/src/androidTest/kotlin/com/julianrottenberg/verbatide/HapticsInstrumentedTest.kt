package com.julianrottenberg.verbatide

import android.content.Context
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.testing.DeviceSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The bubble's buzz with the phone's "Touch feedback" setting off. It used to
 * be View touch feedback, which the system drops then, so on such phones it
 * never came. Each case reads the vibrator service's own record of what it did
 * with the request (`dumpsys vibrator_manager`, Android 14+ line format).
 */
@RunWith(AndroidJUnit4::class)
class HapticsInstrumentedTest {
    private val context: Context get() = DeviceSupport.instrumentation.targetContext
    private val vibrator: Vibrator get() = context.getSystemService(VibratorManager::class.java).defaultVibrator
    private var savedTouch = "null"

    private data class Record(
        val time: String,
        val status: String,
        val usage: String,
    )

    @Before
    fun touchFeedbackOff() {
        assumeTrue("no vibrator on this device", vibrator.hasVibrator())
        savedTouch = DeviceSupport.shell("settings get system haptic_feedback_enabled").trim()
        DeviceSupport.shell("settings put system haptic_feedback_enabled 0")
        // The vibrator service learns of the change through an observer:
        // wait until a touch vibration is really refused.
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (true) {
            val r = request("TOUCH") { vibrator.vibrate(click(), VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)) }
            if (r.status == "ignored_for_settings") break
            check(SystemClock.uptimeMillis() < deadline) { "Touch feedback still on after the setting changed: $r" }
            SystemClock.sleep(200)
        }
    }

    @After
    fun restore() {
        if (savedTouch == "null" || savedTouch.isBlank()) {
            DeviceSupport.shell("settings delete system haptic_feedback_enabled")
        } else {
            DeviceSupport.shell("settings put system haptic_feedback_enabled $savedTouch")
        }
    }

    @Test
    fun aClickWithoutAUsageCountsAsTouchFeedbackAndIsDropped() {
        // Why Haptics sets the usage: the service files a short unmarked
        // click under touch feedback.
        val r = request("TOUCH") { vibrator.vibrate(click()) }

        assertEquals("ignored_for_settings", r.status)
    }

    @Test
    fun theStartAndStopCuePlays() {
        val r = request("MEDIA") { Haptics.play(context, confirm = true) }

        assertFalse("the cue was dropped: $r", r.status.startsWith("ignored"))
    }

    @Test
    fun theDiscardCuePlays() {
        val r = request("MEDIA") { Haptics.play(context, confirm = false) }

        assertFalse("the cue was dropped: $r", r.status.startsWith("ignored"))
    }

    private fun click() = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)

    /** Runs [vibrate] and returns the record the service writes for it once the vibration ends. */
    private fun request(
        usage: String,
        vibrate: () -> Unit,
    ): Record {
        val since = STAMP.format(Instant.now())
        vibrate()
        val deadline = SystemClock.uptimeMillis() + 3_000
        while (true) {
            records().lastOrNull { it.usage == usage && it.time >= since }?.let { return it }
            check(SystemClock.uptimeMillis() < deadline) { "no $usage vibration from this app recorded since $since" }
            SystemClock.sleep(100)
        }
    }

    private fun records(): List<Record> =
        DeviceSupport.shell("dumpsys vibrator_manager").lineSequence().mapNotNull { line ->
            LINE.find(line)?.destructured?.let { (time, status, usage) -> Record(time, status, usage) }
        }.sortedBy { it.time }.toList()

    private companion object {
        /** The service's own time stamp format ("MM-dd HH:mm:ss.SSS", local time). */
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

        /** "<created> | effect | <status> | ... | usage: <USAGE> ... | <package> (uid=...". */
        val LINE =
            Regex(
                """^\s*(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) \|\s*\S+ \|\s*(\S+) \|.*\| usage: (\S+).*\| """ +
                    Regex.escape(DeviceSupport.APP_PACKAGE) + """ \(uid=""",
            )
    }
}
