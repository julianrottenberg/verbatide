package com.julianrottenberg.verbatide.robolectric

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.BubbleOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * On a phone the accessibility connection can be torn down while the service
 * is still in onServiceConnected; the overlay's window token is then gone and
 * addView throws BadTokenException. The emulator run of the instrumented
 * suite hit exactly that once, and it crashed the app.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class BubbleOverlayTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()

    /** A service whose WindowManager refuses windows after [refuseAfter] successful adds. */
    private class Service(
        base: Context,
        private val refuseAfter: Int,
    ) : AccessibilityService() {
        val added = mutableListOf<View>()
        private val real = base.getSystemService(WINDOW_SERVICE) as WindowManager

        init {
            attachBaseContext(base)
        }

        private val wm =
            Proxy.newProxyInstance(WindowManager::class.java.classLoader, arrayOf(WindowManager::class.java)) { _, method, args ->
                when (method.name) {
                    "addView" -> {
                        if (added.size >= refuseAfter) throw WindowManager.BadTokenException("token gone")
                        added += args[0] as View
                        null
                    }
                    "removeView", "removeViewImmediate" -> {
                        require(added.remove(args[0] as View)) { "not attached" }
                        null
                    }
                    else ->
                        try {
                            method.invoke(real, *(args ?: emptyArray()))
                        } catch (e: InvocationTargetException) {
                            throw e.targetException
                        }
                }
            } as WindowManager

        override fun getSystemService(name: String): Any? = if (name == WINDOW_SERVICE) wm else super.getSystemService(name)

        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

        override fun onInterrupt() = Unit
    }

    private fun overlay(service: Service) =
        BubbleOverlay(
            service = service,
            prefs = app.getSharedPreferences("bubble-overlay-test", Context.MODE_PRIVATE),
            onTap = {},
            onDiscard = {},
            canDiscard = { false },
        )

    @Test
    fun `attach adds the bubble and the message window`() {
        val service = Service(app, refuseAfter = Int.MAX_VALUE)
        val overlay = overlay(service)

        assertTrue(overlay.attach())
        assertEquals(2, service.added.size)

        overlay.detach()
        assertEquals(0, service.added.size)
    }

    @Test
    fun `a refused window token does not crash and leaves nothing on screen`() {
        val service = Service(app, refuseAfter = 0)
        val overlay = overlay(service)

        assertFalse(overlay.attach())
        assertEquals(0, service.added.size)
        // Nothing to show on, and nothing throws.
        overlay.showMessage("hello")
        overlay.visible = true
        assertFalse(overlay.visible)
        overlay.detach()
    }

    @Test
    fun `a token lost between the two windows removes the first one again`() {
        val service = Service(app, refuseAfter = 1)
        val overlay = overlay(service)

        assertFalse(overlay.attach())
        assertEquals(0, service.added.size)
    }
}
