package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Answers "is a non-password text field focused?" for the bubble, off the
 * main thread.
 *
 * Every lookup is an IPC to the foreground app, whose UI thread has to
 * answer it, so the old approach (a full tree walk of every active window on
 * the service's main thread, on every focus, click and content event) could
 * make the app being typed into stutter. Here checks are debounced on a
 * background thread, and the last focused field is re-checked first: in the
 * common case (still typing in the same field) that is one refresh() instead
 * of a tree walk. [onResult] is delivered on the main thread.
 */
class FocusTracker(
    private val service: AccessibilityService,
    private val onResult: (Boolean) -> Unit,
) {
    private val thread = HandlerThread("verbatide-focus").apply { start() }
    private val background = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var last: AccessibilityNodeInfo? = null

    /** Last answer, for callers that need it synchronously (state changes). */
    @Volatile var focused: Boolean = false
        private set

    private val check =
        Runnable {
            val now = compute()
            focused = now
            main.post { onResult(now) }
        }

    /** Re-checks after [delayMs]; a newer request replaces a pending one. */
    fun schedule(delayMs: Long = 0) {
        background.removeCallbacks(check)
        background.postDelayed(check, delayMs)
    }

    /** Extra checks for windows whose hierarchy fills in after the event. */
    fun scheduleLater(vararg delaysMs: Long) {
        for (d in delaysMs) background.postDelayed({ check.run() }, d)
    }

    fun quit() {
        background.removeCallbacksAndMessages(null)
        thread.quitSafely()
        last = null
    }

    private fun compute(): Boolean {
        last?.let { node ->
            val stillThere =
                runCatching { node.refresh() && node.isFocused && TextInjector.isTextInput(node) }.getOrDefault(false)
            if (stillThere) return true
            last = null
        }
        val roots =
            buildList {
                runCatching { service.rootInActiveWindow }.getOrNull()?.let { add(it) }
                runCatching { service.windows.filter { it.isActive || it.isFocused }.mapNotNull { it.root } }
                    .getOrNull()
                    ?.let { addAll(it) }
            }
        for (root in roots) {
            try {
                val node =
                    root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { TextInjector.isTextInput(it) }
                        ?: TextInjector.findFocusedInput(root)
                if (node != null) {
                    last = node
                    return true
                }
            } catch (_: Exception) {
                // A window that vanished mid-walk; try the next.
            }
        }
        return false
    }
}
