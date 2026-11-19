package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Answers "is a non-password text field focused?" for the bubble, off the
 * main thread.
 *
 * Every lookup is an IPC to the foreground app, whose UI thread has to
 * answer it, so a full tree walk on every event would make the app being
 * typed into stutter. Checks are debounced on a background thread, and the
 * last focused field is re-checked first: in the common case (still typing
 * in the same field) that is one refresh() instead
 * of a tree walk. A walk happens only after focus, click and window events,
 * never for content changes (a scrolling feed sends those continuously), and
 * stops after [TextInjector.MAX_WALK_NODES] nodes. [onResult] is delivered on
 * the main thread.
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

    // When the first still-pending request was made; 0 when none is pending.
    @Volatile private var pendingSince = 0L

    // Whether any pending request may walk the tree.
    @Volatile private var pendingWalk = false

    private val check =
        Runnable {
            pendingSince = 0L
            val walk = pendingWalk
            pendingWalk = false
            val now = compute(walk)
            focused = now
            main.post { onResult(now) }
        }

    /**
     * Re-checks after [delayMs]; a newer request replaces a pending one, so a
     * burst of events costs one check. A steady stream of events (a chat that
     * redraws every 100 ms) cannot postpone the check for more than
     * [MAX_WAIT_MS]: after that the pending one is left to run.
     */
    fun schedule(
        delayMs: Long = 0,
        walk: Boolean = true,
    ) {
        if (walk) pendingWalk = true
        val now = SystemClock.uptimeMillis()
        val since = pendingSince
        if (since != 0L && now - since >= MAX_WAIT_MS) return
        if (since == 0L) pendingSince = now
        background.removeCallbacks(check)
        background.postDelayed(check, delayMs)
    }

    /** Extra checks for windows whose hierarchy fills in after the event. */
    fun scheduleLater(vararg delaysMs: Long) {
        for (d in delaysMs) {
            background.postDelayed({
                pendingWalk = true
                check.run()
            }, d)
        }
    }

    fun quit() {
        background.removeCallbacksAndMessages(null)
        thread.quitSafely()
        last = null
    }

    private fun compute(walk: Boolean): Boolean {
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
                val node = TextInjector.focusedInput(root, walk)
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

    private companion object {
        const val MAX_WAIT_MS = 600L
    }
}
