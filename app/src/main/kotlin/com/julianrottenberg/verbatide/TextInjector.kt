package com.julianrottenberg.verbatide

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Finds the field the user is dictating into and puts text there.
 *
 * Rules:
 *  - The target is captured when recording STOPS ([captureTarget]) and text
 *    only ever goes into that node, and only while its app is still in front.
 *    Searching the windows again when the result arrives, seconds later,
 *    could put the text into another app or another field.
 *  - Password fields are never a target and never show the bubble.
 *  - A field's hint is not its content, also where the app reports it as
 *    the text without saying so (WhatsApp's "Message"): a field whose text
 *    may be a placeholder is pasted into, never rewritten with it
 *    ([InsertionRules.fieldText]).
 *  - The clipboard is not touched when the field can take the text directly
 *    (ACTION_SET_TEXT into an empty or plain field, see
 *    [InsertionRules.canFillDirectly]). When a paste is needed, the clip is
 *    flagged sensitive (hidden from clipboard previews and keyboard history
 *    that honor the flag) and cleared again right after the paste, unless the
 *    user asked to keep a copy. That paste replaces whatever the user had
 *    copied before: Android does not let a background service read the
 *    clipboard, so the previous clip cannot be restored. If nothing could be
 *    inserted, the text stays on the clipboard and the caller tells the user
 *    to paste it.
 */
class TextInjector(
    private val service: AccessibilityService,
) : FieldWriter<TextInjector.Target> {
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

        /** The field became a password field: nothing inserted, nothing copied. */
        REFUSED,

        /** Neither the field nor the clipboard took the text; only History has it, if it is on. */
        NOT_DELIVERED,
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clipboard get() = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    // Last text inserted, so "delete that" can remove it. Scoped to the app and
    // a time window, because the field may have been edited since. Written and
    // read on the pipeline's worker threads.
    @Volatile private var lastText = ""
    @Volatile private var lastPackage = ""
    @Volatile private var lastAt = 0L

    /**
     * The focused, text-capable node in the active window, or null. A focused
     * password field is returned too, so the pipeline can tell it apart from
     * "no field" and drop the dictation instead of copying it ([isPassword]).
     */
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
        fun targetOf(
            node: AccessibilityNodeInfo,
            root: AccessibilityNodeInfo,
        ) = Target(node, node.packageName?.toString() ?: root.packageName?.toString().orEmpty(), node.windowId)
        for (root in roots) {
            val input = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            if (input?.isPassword == true) return targetOf(input, root)
            val node =
                try {
                    focusedInput(root, walk = true)
                } catch (_: Exception) {
                    null
                } ?: continue
            return targetOf(node, root)
        }
        // No text field. A focused password field is still reported, as one,
        // so the dictation is dropped rather than copied to the clipboard.
        for (root in roots) {
            val password = runCatching { findFocused(root) { it.isPassword } }.getOrNull() ?: continue
            return targetOf(password, root)
        }
        return null
    }

    override fun packageOf(target: Target): String = target.packageName

    override fun isPassword(target: Target): Boolean = runCatching { target.node.isPassword }.getOrDefault(true)

    /**
     * Whether the input focus in the active window is a password field. One
     * IPC, cheap enough for the main thread when a dictation starts, so the
     * microphone is never opened for a password. [captureTarget] checks again
     * when recording stops.
     */
    fun passwordFocused(): Boolean =
        runCatching { service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true }.getOrDefault(false)

    /**
     * Inserts [text] into [target]. Never moves focus to another node. Called
     * on a worker thread: accessibility actions and the clipboard are IPC, and
     * the delayed clipboard clear is posted to the main thread.
     */
    override fun insert(
        target: Target?,
        text: String,
        keepOnClipboard: Boolean,
    ): Outcome {
        if (target == null || !stillThere(target)) {
            return when {
                !copy(text) -> Outcome.NOT_DELIVERED
                target == null -> Outcome.NO_FIELD
                else -> Outcome.COPIED
            }
        }
        val node = target.node
        if (node.isPassword) {
            // Never paste dictation into a password field, not even via clipboard.
            return Outcome.REFUSED
        }
        // What the field holds, or null when its text may be a placeholder
        // (InsertionRules.fieldText). A space where the dictation would
        // otherwise run into the text around the caret; none next to a
        // placeholder (InsertionRules.spacedForCaret).
        val current = fieldText(node)
        val spaced = InsertionRules.spacedForCaret(current.orEmpty(), node.textSelectionStart, node.textSelectionEnd, text)
        val outcome =
            when {
                tryDirect(node, spaced, current) -> Outcome.INSERTED
                tryPaste(node, spaced, keepOnClipboard) -> Outcome.PASTED
                copy(text) -> Outcome.COPIED
                else -> Outcome.NOT_DELIVERED
            }
        if (outcome == Outcome.INSERTED || outcome == Outcome.PASTED) {
            // "Delete that" removes what went in, the added space included.
            lastText = spaced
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
     * existing content: an empty field (or one showing its hint), or a plain
     * native field (no exposed spans, a known caret, not inside a WebView);
     * see [InsertionRules.canFillDirectly]. ACTION_SET_TEXT rewrites the whole
     * text, so a field with formatting (mentions, links) or a web editor gets
     * a paste instead.
     */
    private fun tryDirect(
        node: AccessibilityNodeInfo,
        text: String,
        current: String?,
    ): Boolean {
        // Text that may be a placeholder is never rewritten: it would stay in.
        if (current == null) return false
        val canSet = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        // Spans that survive into the accessibility node (links, clickable
        // mentions) mean the field has formatting a full rewrite would lose.
        val formatted = hasFormatting(node)
        val empty = current.isEmpty()
        val caretKnown = node.textSelectionStart >= 0
        // Walking up the tree costs a few binder calls, so only for non-empty fields.
        val web = !empty && canSet && !formatted && caretKnown && isInWebContent(node)
        if (!InsertionRules.canFillDirectly(canSet, node.isShowingHintText, current, formatted, caretKnown, web)) return false
        // Insert at the caret (replacing a selection), keeping the rest of the
        // field as it is.
        return setTextAtCaret(node, text, current)
    }

    private fun fieldText(node: AccessibilityNodeInfo): String? =
        InsertionRules.fieldText(node.text, node.hintText, node.isShowingHintText, node.textSelectionStart, node.textSelectionEnd)

    /** True when [node] sits inside a WebView (a browser or an in-app web page). */
    private fun isInWebContent(node: AccessibilityNodeInfo): Boolean {
        var p: AccessibilityNodeInfo? = node.parent
        var depth = 0
        while (p != null && depth < 40) {
            if (p.className?.toString()?.contains("WebView") == true) return true
            p = p.parent
            depth++
        }
        return false
    }

    /** Spans the accessibility layer exposes (links, mentions): a full rewrite would drop them. */
    private fun hasFormatting(node: AccessibilityNodeInfo): Boolean {
        val current = node.text
        return current is android.text.Spanned && current.getSpans(0, current.length, Any::class.java).isNotEmpty()
    }

    /**
     * Whether ACTION_SET_TEXT, which replaces the whole field, keeps everything
     * in it: a native field without exposed formatting. "Delete that" asks
     * this before rewriting.
     */
    private fun rewriteIsSafe(node: AccessibilityNodeInfo): Boolean = !hasFormatting(node) && !isInWebContent(node)

    private fun tryPaste(
        node: AccessibilityNodeInfo,
        text: String,
        keepOnClipboard: Boolean,
    ): Boolean {
        // Paste only what was just copied: after a failed write the clipboard
        // still holds the user's previous clip, which must not land in the field.
        if (!copy(text)) return false
        // A TextView offers Paste only while the clipboard holds something, and
        // this node was read before the copy, usually with the clipboard empty
        // (the last dictation's clip is cleared). So no Paste action in it does
        // not mean the editor cannot paste: read it again, and try ACTION_PASTE
        // either way. An editor that cannot paste refuses the action.
        if (customPasteAction(node) == null && node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_PASTE }) {
            runCatching { node.refresh() }
        }
        val custom = customPasteAction(node)
        // No ACTION_SET_TEXT after a refused paste: where it could go in,
        // tryDirect has already tried it, and an editor that reported a failed
        // set-text may still have taken the text.
        val ok =
            (custom != null && node.performAction(custom.id)) ||
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (ok && !keepOnClipboard) {
            // Clear shortly after so the transcript does not linger in the
            // clipboard. The delay covers editors that read the clipboard
            // asynchronously (WebView). Users who prefer to keep clips can
            // turn on "Keep a copy on the clipboard".
            clearLaterIfStill(text)
        }
        return ok
    }

    /** Rewrites the field as [current] with [text] at the caret; [current] is what the field holds, its hint left out. */
    private fun setTextAtCaret(
        node: AccessibilityNodeInfo,
        text: String,
        current: String,
    ): Boolean {
        if (node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return false
        val (updated, caret) = InsertionRules.insertAtCaret(current, node.textSelectionStart, node.textSelectionEnd, text)
        val args =
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val sel =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        return true
    }

    /** Puts [text] on the clipboard flagged as sensitive. */
    fun copy(text: String): Boolean = SensitiveClip.copy(service, text)

    /**
     * Removes the last inserted text from the focused field of the same app.
     * False when there is nothing safe to remove.
     */
    override fun deleteLast(): Boolean {
        val needle = lastText
        if (needle.isBlank() || System.currentTimeMillis() - lastAt > DELETE_WINDOW_MS) return false
        val target = captureTarget() ?: return false
        if (isPassword(target) || target.packageName != lastPackage) return false
        val node = target.node
        val current = node.text?.toString().orEmpty()
        // Only when the inserted text is still where we put it relative to the
        // caret; otherwise a different, user-typed copy could be removed.
        val range = InsertionRules.deletionRange(current, needle, node.textSelectionEnd) ?: return false
        val idx = range.first
        val removed =
            if (rewriteIsSafe(node)) {
                val updated = current.removeRange(range)
                val args =
                    Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                    }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } else {
                // A formatted or web field: rewriting it would strip links and
                // mentions everywhere else in it. Select exactly the inserted
                // text and cut it instead; without those actions, nothing.
                cutRange(node, range)
            }
        if (!removed) return false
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

    /** Selects [range] and cuts it; the cut text is cleared from the clipboard right after. */
    private fun cutRange(
        node: AccessibilityNodeInfo,
        range: IntRange,
    ): Boolean {
        val actions = node.actionList.map { it.id }
        if (AccessibilityNodeInfo.ACTION_SET_SELECTION !in actions || AccessibilityNodeInfo.ACTION_CUT !in actions) return false
        val select =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, range.first)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, range.last + 1)
            }
        val cut = node.text?.toString()?.let { t -> if (range.last < t.length) t.substring(range.first, range.last + 1) else null }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, select)) return false
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CUT)) return false
        // The editor put the deleted dictation on the clipboard; it is not
        // something the user asked to copy.
        if (cut != null) clearLaterIfStill(cut) else handler.postDelayed({ runCatching { clipboard.clearPrimaryClip() } }, CLEAR_DELAY_MS)
        return true
    }

    /**
     * Clears the clipboard [CLEAR_DELAY_MS] from now if it still holds [text].
     * Where Android lets the service read the clipboard, a clip the user made
     * in the meantime is left alone. Where it does not (Android 10+ for a
     * background service, on most phones), the clip is unreadable and is
     * cleared as before: the window is 600 ms.
     */
    private fun clearLaterIfStill(text: String) {
        handler.postDelayed({
            val current =
                runCatching {
                    clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                }.getOrNull()
            if (current == null || current == text) runCatching { clipboard.clearPrimaryClip() }
        }, CLEAR_DELAY_MS)
    }

    companion object {
        private const val TAG = "TextInjector"
        private const val CLEAR_DELAY_MS = 600L
        private const val DELETE_WINDOW_MS = 15 * 60 * 1000L

        /** "Can take text" — shared with the bubble's visibility check. Passwords excluded. */
        fun isTextInput(node: AccessibilityNodeInfo): Boolean =
            InsertionRules.isTextInput(
                isPassword = node.isPassword,
                isEditable = node.isEditable,
                className = node.className?.toString().orEmpty(),
                hasSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT },
                hasPasteAction = customPasteAction(node) != null,
            )

        fun customPasteAction(node: AccessibilityNodeInfo): AccessibilityNodeInfo.AccessibilityAction? =
            node.actionList.firstOrNull { action ->
                action.id != AccessibilityNodeInfo.ACTION_PASTE &&
                    action.label?.toString()?.contains("paste", ignoreCase = true) == true
            }

        /** Nodes a fallback walk may visit; every visit is an IPC into the foreground app. */
        const val MAX_WALK_NODES = 500

        /**
         * The text field focused under [root], or null. Input focus is the
         * answer when the app reports one: a focused node that takes no text
         * means no field is focused, without looking further. Then
         * accessibility focus (TalkBack users move it onto a field without
         * input focus). Only when neither says anything, and [walk] allows
         * it, a walk of at most [MAX_WALK_NODES] nodes for editors that
         * report focus only on the node itself.
         */
        fun focusedInput(
            root: AccessibilityNodeInfo,
            walk: Boolean,
        ): AccessibilityNodeInfo? {
            val input = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (input != null && isTextInput(input)) return input
            val a11y = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            if (a11y != null && isTextInput(a11y)) return a11y
            if (input != null || !walk) return null
            return findFocusedInput(root)
        }

        /** Bounded pre-order walk for a focused text-capable node. */
        fun findFocusedInput(
            root: AccessibilityNodeInfo,
            maxNodes: Int = MAX_WALK_NODES,
        ): AccessibilityNodeInfo? = findFocused(root, maxNodes, ::isTextInput)

        /** Bounded pre-order walk for a focused node that [accept]s. */
        fun findFocused(
            root: AccessibilityNodeInfo,
            maxNodes: Int = MAX_WALK_NODES,
            accept: (AccessibilityNodeInfo) -> Boolean,
        ): AccessibilityNodeInfo? {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < maxNodes) {
                val node = stack.removeLast()
                visited++
                if ((node.isFocused || node.isAccessibilityFocused) && accept(node)) return node
                for (i in node.childCount - 1 downTo 0) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { stack.addLast(it) }
                }
            }
            return null
        }
    }
}
