package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Finds the field the user is dictating into and puts text there.
 *
 * Rules, each one fixing an audit finding:
 *  - The target is captured when recording STOPS ([captureTarget]) and text
 *    only ever goes into that node, and only while its app is still in front.
 *    The old code searched every window when the result arrived, seconds
 *    later, and walked through every EditText calling ACTION_FOCUS + paste
 *    until one accepted, so text could land in another app or another field.
 *  - Password fields are never a target and never show the bubble.
 *  - The clipboard is not touched when the field can take the text directly
 *    (empty field via ACTION_SET_TEXT). When a paste is needed, the clip is
 *    flagged sensitive (hidden from clipboard previews and keyboard history
 *    that honor the flag) and cleared again right after the paste, unless the
 *    user asked to keep a copy. If nothing could be inserted, the text stays
 *    on the clipboard and the caller tells the user to paste it.
 */
class TextInjector(
    private val service: AccessibilityService,
) {
    data class Target(
        val node: AccessibilityNodeInfo,
        val packageName: String,
        val windowId: Int,
    )

    enum class Outcome {
        /** Typed into the field without the clipboard. */
        INSERTED,

        /** Pasted into the field; the temporary clip was cleared afterwards. */
        PASTED,

        /** The field went away or refused the text; it is on the clipboard. */
        COPIED,

        /** No field was captured at all; the text is on the clipboard. */
        NO_FIELD,
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clipboard get() = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    // Last text inserted, so "delete that" can remove it. Scoped to the app and
    // a time window, because the field may have been edited since.
    private var lastText = ""
    private var lastPackage = ""
    private var lastAt = 0L

    /** The focused, text-capable, non-password node in the active window, or null. */
    fun captureTarget(): Target? {
        // The active window first, then other active/focused windows: some
        // editors (WebView, Flutter, split screen) only appear in the windows
        // list. Same search as the bubble's visibility check, so if the bubble
        // was shown there is a target.
        val roots =
            buildList {
                runCatching { service.rootInActiveWindow }.getOrNull()?.let { add(it) }
                runCatching {
                    service.windows
                        .filter { it.isActive || it.isFocused }
                        .mapNotNull { it.root }
                }.getOrNull()?.let { addAll(it) }
            }
        for (root in roots) {
            val node =
                try {
                    root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { isTextInput(it) }
                        ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.takeIf { it.isFocused && isTextInput(it) }
                        ?: findFocusedInput(root)
                } catch (_: Exception) {
                    null
                } ?: continue
            if (node.isPassword) return null
            val pkg = node.packageName?.toString() ?: root.packageName?.toString().orEmpty()
            return Target(node, pkg, node.windowId)
        }
        return null
    }

    /**
     * Inserts [text] into [target]. Never moves focus to another node. Must
     * run on the main thread (accessibility actions and the clipboard).
     */
    fun insert(
        target: Target?,
        text: String,
        keepOnClipboard: Boolean,
    ): Outcome {
        if (target == null || !stillThere(target)) {
            copy(text)
            return if (target == null) Outcome.NO_FIELD else Outcome.COPIED
        }
        val node = target.node
        if (node.isPassword) {
            // Never paste dictation into a password field, not even via clipboard.
            return Outcome.NO_FIELD
        }
        val outcome =
            when {
                tryDirect(node, text) -> Outcome.INSERTED
                tryPaste(node, text, keepOnClipboard) -> Outcome.PASTED
                else -> {
                    copy(text)
                    Outcome.COPIED
                }
            }
        if (outcome == Outcome.INSERTED || outcome == Outcome.PASTED) {
            lastText = text
            lastPackage = target.packageName
            lastAt = System.currentTimeMillis()
            if (keepOnClipboard && outcome == Outcome.INSERTED) copy(text)
        }
        Log.i(TAG, "insert into ${target.packageName}: $outcome")
        return outcome
    }

    /** True when the captured node still exists and its app is still the active window. */
    private fun stillThere(target: Target): Boolean {
        if (!target.node.refresh()) return false
        if (!target.node.isVisibleToUser) return false
        val windowLive =
            runCatching {
                service.windows.any { it.id == target.windowId && (it.isActive || it.isFocused) }
            }.getOrDefault(false)
        if (windowLive) return true
        val activePkg = runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return activePkg == target.packageName
    }

    /**
     * Direct insertion without the clipboard, used only when it cannot damage
     * existing content: a field that is empty (or only shows its hint). Into a
     * non-empty field ACTION_SET_TEXT would rewrite the whole text and drop
     * the app's formatting (mentions, links), so those get a paste.
     */
    private fun tryDirect(
        node: AccessibilityNodeInfo,
        text: String,
    ): Boolean {
        val canSet = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        if (!canSet) return false
        val empty = node.isShowingHintText || node.text.isNullOrEmpty()
        if (!empty) return false
        val args =
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val sel =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
            }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    private fun tryPaste(
        node: AccessibilityNodeInfo,
        text: String,
        keepOnClipboard: Boolean,
    ): Boolean {
        val custom = customPasteAction(node)
        val canPaste = custom != null || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_PASTE }
        if (!canPaste) {
            // Some editors only expose SET_TEXT; insert at the caret then.
            return setTextAtCaret(node, text)
        }
        copy(text)
        val ok =
            (custom != null && node.performAction(custom.id)) ||
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE) ||
                setTextAtCaret(node, text)
        if (ok && !keepOnClipboard) {
            // Clear shortly after so the transcript does not linger in the
            // clipboard. The delay covers editors that read the clipboard
            // asynchronously (WebView). Known trade-off: Android 10+ does not
            // let a background service read the clipboard, so this cannot check
            // that the clip is still ours; a clip the user copies within these
            // 600 ms would be cleared too. Users who prefer to keep clips can
            // turn on "Keep a copy on the clipboard".
            handler.postDelayed({ runCatching { clipboard.clearPrimaryClip() } }, CLEAR_DELAY_MS)
        }
        return ok
    }

    private fun setTextAtCaret(
        node: AccessibilityNodeInfo,
        text: String,
    ): Boolean {
        if (node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return false
        val current = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val start = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
        val end = node.textSelectionEnd.takeIf { it in 0..current.length } ?: start
        val updated = current.replaceRange(minOf(start, end), maxOf(start, end), text)
        val args =
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val caret = minOf(start, end) + text.length
        val sel =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    /** Puts [text] on the clipboard flagged as sensitive. */
    fun copy(text: String) {
        val clip = ClipData.newPlainText("Verbatide dictation", text)
        clip.description.extras =
            PersistableBundle().apply {
                // Same key on every API level; the constant only exists from 33.
                putBoolean(
                    if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE",
                    true,
                )
            }
        runCatching { clipboard.setPrimaryClip(clip) }
    }

    /**
     * Removes the last inserted text from the focused field of the same app.
     * False when there is nothing safe to remove.
     */
    fun deleteLast(): Boolean {
        val needle = lastText
        if (needle.isBlank() || System.currentTimeMillis() - lastAt > DELETE_WINDOW_MS) return false
        val target = captureTarget() ?: return false
        if (target.packageName != lastPackage) return false
        val node = target.node
        val current = node.text?.toString().orEmpty()
        val idx = current.lastIndexOf(needle)
        if (idx < 0) return false
        // Only when the inserted text is still where we put it relative to the
        // caret; otherwise a different, user-typed copy could be removed.
        val caret = node.textSelectionEnd
        if (caret >= 0 && caret != idx + needle.length) return false
        val updated = current.removeRange(idx, idx + needle.length)
        val args =
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val sel =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, idx)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, idx)
            }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        lastText = ""
        lastPackage = ""
        lastAt = 0L
        return true
    }

    companion object {
        private const val TAG = "TextInjector"
        private const val CLEAR_DELAY_MS = 600L
        private const val DELETE_WINDOW_MS = 15 * 60 * 1000L

        /** "Can take text" — shared with the bubble's visibility check. Passwords excluded. */
        fun isTextInput(node: AccessibilityNodeInfo): Boolean {
            if (node.isPassword) return false
            val className = node.className?.toString().orEmpty()
            if (node.isEditable) return true
            if (className.contains("EditText")) return true
            if (className.contains("TerminalView")) return true
            if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return true
            return customPasteAction(node) != null
        }

        fun customPasteAction(node: AccessibilityNodeInfo): AccessibilityNodeInfo.AccessibilityAction? =
            node.actionList.firstOrNull { action ->
                action.id != AccessibilityNodeInfo.ACTION_PASTE &&
                    action.label?.toString()?.contains("paste", ignoreCase = true) == true
            }

        /** DFS for a focused text-capable node. */
        fun findFocusedInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if ((root.isFocused || root.isAccessibilityFocused) && isTextInput(root)) return root
            for (i in 0 until root.childCount) {
                val child =
                    try {
                        root.getChild(i)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                findFocusedInput(child)?.let { return it }
            }
            return null
        }
    }
}
