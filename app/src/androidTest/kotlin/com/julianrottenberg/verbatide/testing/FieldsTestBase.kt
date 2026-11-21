package com.julianrottenberg.verbatide.testing

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.TextInjector
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.BeforeClass

/**
 * Switches Verbatide's accessibility service on for the class (and back to
 * what it was afterwards) and shows [FieldsActivity] for every test.
 *
 * The activity runs in its own process, so everything the tests do to its
 * fields goes through accessibility, as it does for the service in production:
 * the fields are found by content description, focused and given a caret with
 * accessibility actions on the service's nodes, and read back with UiAutomator.
 */
abstract class FieldsTestBase {
    protected val ctx: Context = ApplicationProvider.getApplicationContext()
    protected val device: UiDevice get() = DeviceSupport.device

    protected val bubbleDescription get() = ctx.getString(R.string.bubble_cd_idle)

    @Before
    fun launch() {
        DeviceSupport.unlockScreen()
        ctx.startActivity(
            Intent(ctx, FieldsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        check(device.wait(Until.hasObject(By.desc(FieldsActivity.PLAIN_DESC)), 15_000)) { "FieldsActivity did not appear" }
    }

    @After
    fun close() {
        device.pressBack()
        device.wait(Until.gone(By.desc(FieldsActivity.PLAIN_DESC)), 5_000)
    }

    protected fun service(): WhisperAccessibilityService {
        val s = WhisperAccessibilityService.instance
        assertNotNull("the accessibility service is not bound", s)
        return s!!
    }

    /** The service's node for the field with this content description. */
    private fun fieldNode(description: String): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = null
        DeviceSupport.waitFor("the '$description' node") {
            node = service().rootInActiveWindow?.findAccessibilityNodeInfosByText(description)?.firstOrNull { it.isEditable }
            node != null
        }
        return node!!
    }

    protected fun focusPlain() {
        fieldNode(FieldsActivity.PLAIN_DESC).performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        awaitInputFocus(password = false)
    }

    protected fun focusPassword() {
        fieldNode(FieldsActivity.PASSWORD_DESC).performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        awaitInputFocus(password = true)
    }

    /** Waits until the accessibility layer reports the expected field as the input focus. */
    private fun awaitInputFocus(password: Boolean) {
        DeviceSupport.waitFor("input focus on the ${if (password) "password" else "plain"} field") {
            val node = service().rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            node != null && node.isPassword == password
        }
    }

    protected fun awaitTarget(injector: TextInjector): TextInjector.Target {
        var target: TextInjector.Target? = null
        DeviceSupport.waitFor("a captured target") {
            target = injector.captureTarget()
            target != null
        }
        return target!!
    }

    /** Captures the focused field and inserts [text], the way the pipeline does at the end of a dictation. */
    protected fun insert(text: String): TextInjector.Outcome {
        val injector = TextInjector(service())
        return injector.insert(awaitTarget(injector), text, keepOnClipboard = false)
    }

    /** Puts the caret in the plain field (a selection when [end] is given). */
    protected fun setCaret(
        start: Int,
        end: Int = start,
    ) {
        fieldNode(FieldsActivity.PLAIN_DESC).let { if (it.textSelectionStart == start && it.textSelectionEnd == end) return }
        val args =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            }
        check(fieldNode(FieldsActivity.PLAIN_DESC).performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)) { "caret not set" }
        DeviceSupport.waitFor("the caret to move") { fieldNode(FieldsActivity.PLAIN_DESC).textSelectionStart == start }
    }

    protected fun plainText(): String = textOf(FieldsActivity.PLAIN_DESC)

    /** What accessibility shows of the password field: masked, so only its length means anything. */
    protected fun passwordText(): String = textOf(FieldsActivity.PASSWORD_DESC)

    protected fun plainCaret(): Int = fieldNode(FieldsActivity.PLAIN_DESC).textSelectionStart

    private fun textOf(description: String): String = device.findObject(By.desc(description))?.text.orEmpty()

    companion object {
        const val SHOW_MS = 8_000L
        private var savedServices = "null"
        private var savedEnabled = "null"

        @BeforeClass
        @JvmStatic
        fun enableService() {
            savedServices = DeviceSupport.secure("enabled_accessibility_services")
            savedEnabled = DeviceSupport.secure("accessibility_enabled")
            DeviceSupport.enableService()
        }

        @AfterClass
        @JvmStatic
        fun restoreSettings() {
            DeviceSupport.restoreServices(savedServices, savedEnabled)
        }
    }
}
