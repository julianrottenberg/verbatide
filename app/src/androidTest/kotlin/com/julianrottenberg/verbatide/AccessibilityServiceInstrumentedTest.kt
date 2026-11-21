package com.julianrottenberg.verbatide

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.julianrottenberg.verbatide.testing.DeviceSupport
import com.julianrottenberg.verbatide.testing.FieldsActivity
import com.julianrottenberg.verbatide.testing.FieldsTestBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The accessibility service end to end, against a real window of another
 * window: the service is switched on
 * the way a user would (the Settings keys), the bubble is looked for with
 * UiAutomator by its content description, and the real insertion code
 * ([TextInjector], the class the service builds) writes into the focused node.
 *
 * The instrumentation runs in the app's own process, so
 * [WhisperAccessibilityService.instance] is the live service the system bound,
 * and the [android.view.accessibility.AccessibilityNodeInfo]s it hands out are the same IPC nodes it uses
 * in production. No test hook is involved.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityServiceInstrumentedTest : FieldsTestBase() {

    @Test
    fun serviceIsBound() {
        assertNotNull(WhisperAccessibilityService.instance)
        assertTrue(DeviceSupport.shell("dumpsys accessibility").contains("WhisperAccessibilityService"))
    }

    @Test
    fun bubbleAppearsOnAPlainFieldAndHidesOnAPasswordField() {
        focusPlain()
        assertTrue("bubble shown for a plain text field", device.wait(Until.hasObject(By.desc(bubbleDescription)), SHOW_MS))

        focusPassword()
        assertTrue("bubble hidden for a password field", device.wait(Until.gone(By.desc(bubbleDescription)), SHOW_MS))

        focusPlain()
        assertTrue("bubble back when a plain field is focused again", device.wait(Until.hasObject(By.desc(bubbleDescription)), SHOW_MS))
    }

    @Test
    fun bubbleSizeFollowsTheSetting() {
        val prefs = AppPrefs.of(ctx)
        val hadSize = prefs.contains(BubbleLook.KEY_SIZE)
        val oldSize = prefs.getInt(BubbleLook.KEY_SIZE, BubbleLook.DEF_SIZE)
        val density = ctx.resources.displayMetrics.density
        try {
            focusPlain()
            for (pct in listOf(65, 150, 100)) {
                BubbleLook.setSize(prefs, pct)
                val expected = BubbleView.VIEW_DP * density * pct / 100f
                var width = 0
                DeviceSupport.waitFor("the bubble to be about $expected px wide at $pct %") {
                    width = device.findObject(By.desc(bubbleDescription))?.visibleBounds?.width() ?: 0
                    kotlin.math.abs(width - expected) <= 2f
                }
                assertEquals("bubble width at $pct %", expected, width.toFloat(), 2f)
            }
        } finally {
            if (hadSize) prefs.edit().putInt(BubbleLook.KEY_SIZE, oldSize).apply() else prefs.edit().remove(BubbleLook.KEY_SIZE).apply()
        }
    }

    @Test
    fun capturesThePlainFieldAndNotThePasswordField() {
        focusPlain()
        val injector = TextInjector(service())
        val target = awaitTarget(injector)
        assertEquals(DeviceSupport.APP_PACKAGE, target.packageName)
        assertFalse(injector.isPassword(target))
        assertFalse(injector.passwordFocused())
        assertTrue(TextInjector.isTextInput(target.node))

        focusPassword()
        DeviceSupport.waitFor("the password field to be reported as focused") { injector.passwordFocused() }
        val passwordTarget = injector.captureTarget()
        assertNotNull("a focused password field is reported, so the dictation can be dropped", passwordTarget)
        assertTrue(injector.isPassword(passwordTarget!!))
        assertFalse("a password field is never a text input", TextInjector.isTextInput(passwordTarget.node))
    }

    @Test
    fun insertsAtTheEndWithAWordSpace() {
        focusPlain()
        setCaret(FieldsActivity.INITIAL_TEXT.length)
        val outcome = insert("see you soon")
        assertEquals(TextInjector.Outcome.INSERTED, outcome)
        assertEquals("Hello world see you soon", plainText())
        assertEquals("caret after the inserted text", plainText().length, plainCaret())
    }

    @Test
    fun insertsInTheMiddleWithSpacesOnlyWhereNeeded() {
        focusPlain()
        // "Hello| world": a space is needed in front, not behind.
        setCaret(5)
        assertEquals(TextInjector.Outcome.INSERTED, insert("brave new"))
        assertEquals("Hello brave new world", plainText())
        assertEquals("Hello brave new".length, plainCaret())
    }

    @Test
    fun insertsBetweenWordsWhenTheCaretIsInsideWhitespace() {
        focusPlain()
        // "Hello |world": whitespace in front, a word behind: a space behind only.
        setCaret(6)
        assertEquals(TextInjector.Outcome.INSERTED, insert("big"))
        assertEquals("Hello big world", plainText())
    }

    @Test
    fun insertsAtTheStartWithATrailingSpace() {
        focusPlain()
        setCaret(0)
        assertEquals(TextInjector.Outcome.INSERTED, insert("Well"))
        assertEquals("Well Hello world", plainText())
    }

    @Test
    fun replacesASelection() {
        focusPlain()
        setCaret(6, 11)
        assertEquals(TextInjector.Outcome.INSERTED, insert("there"))
        assertEquals("Hello there", plainText())
    }

    @Test
    fun noSpaceBeforeSentencePunctuation() {
        focusPlain()
        setCaret(FieldsActivity.INITIAL_TEXT.length)
        assertEquals(TextInjector.Outcome.INSERTED, insert(", right?"))
        assertEquals("Hello world, right?", plainText())
    }

    @Test
    fun deleteLastRemovesWhatWasInserted() {
        focusPlain()
        setCaret(FieldsActivity.INITIAL_TEXT.length)
        val injector = TextInjector(service())
        val target = awaitTarget(injector)
        assertEquals(TextInjector.Outcome.INSERTED, injector.insert(target, "again", keepOnClipboard = false))
        assertEquals("Hello world again", plainText())
        assertTrue(injector.deleteLast())
        assertEquals("Hello world", plainText())
        assertFalse("nothing is left to delete", injector.deleteLast())
    }

    @Test
    fun insertionIntoAPasswordFieldIsRefused() {
        focusPassword()
        val injector = TextInjector(service())
        DeviceSupport.waitFor("the password field to be reported as focused") { injector.passwordFocused() }
        val target = injector.captureTarget()
        assertNotNull(target)
        val outcome = injector.insert(target, "my secret dictation", keepOnClipboard = false)
        assertEquals(TextInjector.Outcome.REFUSED, outcome)
        assertEquals("the password field is untouched (accessibility masks it; its length is what it shows)", FieldsActivity.INITIAL_PASSWORD.length, passwordText().length)
        assertEquals("nor was the plain field", FieldsActivity.INITIAL_TEXT, plainText())
    }

    @Test
    fun insertionWithoutAFieldGoesToTheClipboardNotToAnotherField() {
        focusPlain()
        val injector = TextInjector(service())
        // No captured field at all: the text must not be typed anywhere.
        val outcome = injector.insert(null, "orphan text", keepOnClipboard = false)
        assertEquals(TextInjector.Outcome.NO_FIELD, outcome)
        assertEquals(FieldsActivity.INITIAL_TEXT, plainText())
        assertEquals(FieldsActivity.INITIAL_PASSWORD.length, passwordText().length)
    }
}
