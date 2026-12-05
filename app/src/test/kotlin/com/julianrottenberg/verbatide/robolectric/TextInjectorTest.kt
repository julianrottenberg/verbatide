package com.julianrottenberg.verbatide.robolectric

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.julianrottenberg.verbatide.TextInjector
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

class TestA11yService : AccessibilityService() {
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}

    override fun onInterrupt() {}
}

/** A service that gets no clipboard, standing in for a system that refuses the write. */
class NoClipboardA11yService : AccessibilityService() {
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun getSystemService(name: String): Any? = if (name == CLIPBOARD_SERVICE) null else super.getSystemService(name)
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TextInjectorTest {
    private lateinit var service: TestA11yService
    private lateinit var injector: TextInjector
    private lateinit var clipboard: ClipboardManager

    @Before
    fun setUp() {
        service = Robolectric.setupService(TestA11yService::class.java)
        injector = TextInjector(service)
        clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
    }

    @Test
    fun `empty field inserts directly and leaves the clipboard untouched`() {
        val node = field(text = "")
        val actions = recordActions(node)
        makeLive(node)
        putSentinelClip()

        val outcome = injector.insert(target(node), "hello", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.INSERTED, outcome)
        assertEquals(listOf("hello"), actions.setTextValues())
        assertEquals("sentinel", clipboard.primaryClipText())
    }

    @Test
    fun `plain non-empty field inserts at the caret and restores the selection`() {
        val node = field(text = "Dear Ann, thanks", selectionStart = 9, selectionEnd = 9)
        val actions = recordActions(node)
        makeLive(node)
        putSentinelClip()

        val outcome = injector.insert(target(node), " see you", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.INSERTED, outcome)
        assertEquals(listOf("Dear Ann, see you thanks"), actions.setTextValues())
        assertEquals(
            listOf(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                AccessibilityNodeInfo.ACTION_SET_SELECTION,
            ),
            actions.map { it.id },
        )
        val selection = actions.last().args
        assertNotNull(selection)
        assertEquals(17, selection!!.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT))
        assertEquals(17, selection.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT))
        assertEquals("sentinel", clipboard.primaryClipText())
    }

    @Test
    fun `dictation after existing text gets a space so words do not run together`() {
        val node = field(text = "Thanks,", selectionStart = 7, selectionEnd = 7)
        val actions = recordActions(node)
        makeLive(node)

        assertEquals(TextInjector.Outcome.INSERTED, injector.insert(target(node), "see you", keepOnClipboard = false))
        assertEquals(listOf("Thanks, see you"), actions.setTextValues())
    }

    @Test
    fun `a placeholder the app reports as text does not end up in front of the dictation`() {
        // WhatsApp's empty message box: the placeholder as its text, not flagged
        // as a hint, no hint text, no caret. With the clipboard empty (the last
        // dictation's clip is cleared), Android lists no Paste action.
        val node = field(text = "Nachricht", paste = false)
        val actions = recordActions(node)
        makeLive(node)

        val outcome = injector.insert(target(node), "Bin gleich da.", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.PASTED, outcome)
        assertTrue("never rewritten with the placeholder in it", actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertTrue(actions.any { it.id == AccessibilityNodeInfo.ACTION_PASTE })
        // No space in front either: the field is empty.
        assertEquals("Bin gleich da.", clipboard.primaryClipText())
    }

    @Test
    fun `a placeholder field pastes without a space in front when something is on the clipboard`() {
        val node = field(text = "Nachricht")
        val actions = recordActions(node)
        makeLive(node)
        putSentinelClip()

        val outcome = injector.insert(target(node), "Bin gleich da.", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.PASTED, outcome)
        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("Bin gleich da.", clipboard.primaryClipText())
    }

    @Test
    fun `a placeholder field that refuses the paste keeps the dictation on the clipboard`() {
        val node = field(text = "Nachricht", paste = false)
        val actions = recordActions(node, refuse = setOf(AccessibilityNodeInfo.ACTION_PASTE))
        makeLive(node)

        val outcome = injector.insert(target(node), "Bin gleich da.", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.COPIED, outcome)
        assertTrue("never rewritten with the placeholder in it", actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("Bin gleich da.", clipboard.primaryClipText())
    }

    @Test
    fun `a set-text the field reports as failed is not sent again`() {
        // An editor may report failure and still have taken the text; a second
        // set-text would then put the dictation in twice.
        val node = field(text = "abc", selectionStart = 3, selectionEnd = 3)
        val actions =
            recordActions(node, refuse = setOf(AccessibilityNodeInfo.ACTION_SET_TEXT, AccessibilityNodeInfo.ACTION_PASTE))
        makeLive(node)

        val outcome = injector.insert(target(node), "xyz", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.COPIED, outcome)
        assertEquals(1, actions.count { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("xyz", clipboard.primaryClipText())
    }

    @Test
    fun `a field reporting its hint as text without the flag is filled directly`() {
        val node = field(text = "Nachricht", hint = "Nachricht", paste = false)
        val actions = recordActions(node)
        makeLive(node)
        putSentinelClip()

        val outcome = injector.insert(target(node), "Bin gleich da.", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.INSERTED, outcome)
        assertEquals(listOf("Bin gleich da."), actions.setTextValues())
        assertEquals("sentinel", clipboard.primaryClipText())
    }

    @Test
    fun `selected text is replaced by direct insertion`() {
        val node = field(text = "abc def", selectionStart = 4, selectionEnd = 7)
        val actions = recordActions(node)
        makeLive(node)

        val outcome = injector.insert(target(node), "xyz", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.INSERTED, outcome)
        assertEquals(listOf("abc xyz"), actions.setTextValues())
    }

    @Test
    fun `field with a span pastes sensitive text and clears the clip after the delay`() {
        val text = SpannableString(" Dear Ann")
        text.setSpan(URLSpan("https://example.com"), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val node = field(text = text, selectionStart = text.length, selectionEnd = text.length)
        assertTrue("Robolectric must preserve spans for this test", node.text is Spanned)
        assertEquals(1, (node.text as Spanned).getSpans(0, node.text.length, URLSpan::class.java).size)
        val actions = recordActions(node)
        makeLive(node)

        val outcome = injector.insert(target(node), "hello", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.PASTED, outcome)
        assertTrue(actions.any { it.id == AccessibilityNodeInfo.ACTION_PASTE })
        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals(" hello", clipboard.primaryClipText())  // after "Dear Ann": spaced
        assertTrue(clipboard.primaryClipDescription!!.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))

        assertNull(clipboard.primaryClip)
    }

    @Test
    fun `a clip the user copies right after a paste is not cleared`() {
        val text = SpannableString(" Dear Ann")
        text.setSpan(URLSpan("https://example.com"), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val node = field(text = text, selectionStart = text.length, selectionEnd = text.length)
        makeLive(node)

        assertEquals(TextInjector.Outcome.PASTED, injector.insert(target(node), "hello", keepOnClipboard = false))
        clipboard.setPrimaryClip(ClipData.newPlainText("user", "copied by the user"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))

        assertEquals("copied by the user", clipboard.primaryClipText())
    }

    @Test
    fun `web content uses paste instead of replacing all text`() {
        val parent = node(className = "android.webkit.WebView")
        val child = field(text = "existing", selectionStart = 8, selectionEnd = 8)
        shadowOf(parent).addChild(child)
        val actions = recordActions(child)
        makeLive(child, root = parent)

        val outcome = injector.insert(target(child), " more", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.PASTED, outcome)
        assertTrue(actions.any { it.id == AccessibilityNodeInfo.ACTION_PASTE })
        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
    }

    @Test
    fun `keepOnClipboard preserves the clip on the paste path`() {
        val parent = node(className = "android.webkit.WebView")
        val child = field(text = "existing", selectionStart = 8, selectionEnd = 8)
        shadowOf(parent).addChild(child)
        recordActions(child)
        makeLive(child, root = parent)

        val outcome = injector.insert(target(child), "more", keepOnClipboard = true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))

        assertEquals(TextInjector.Outcome.PASTED, outcome)
        assertEquals(" more", clipboard.primaryClipText())  // after "existing": spaced
        assertTrue(clipboard.primaryClipDescription!!.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    @Test
    fun `password node is refused without actions or clipboard changes`() {
        val node = field(text = "", password = true)
        val actions = recordActions(node)
        makeLive(node)
        putSentinelClip()

        val outcome = injector.insert(target(node), "hello", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.REFUSED, outcome)
        assertTrue(actions.isEmpty())
        assertEquals("sentinel", clipboard.primaryClipText())
    }

    @Test
    fun `missing target copies the dictated text`() {
        val outcome = injector.insert(null, "hello", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.NO_FIELD, outcome)
        assertEquals("hello", clipboard.primaryClipText())
    }

    @Test
    fun `a refused clipboard never pastes the clip that was there before`() {
        clipboard.setPrimaryClip(ClipData.newPlainText("user", "the user's own clip"))
        val noClipboard = Robolectric.setupService(NoClipboardA11yService::class.java)
        val text = SpannableString(" Dear Ann")
        text.setSpan(URLSpan("https://example.com"), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val node = field(text = text, selectionStart = text.length, selectionEnd = text.length)
        val actions = recordActions(node)
        makeLive(node, service = noClipboard)

        val outcome = TextInjector(noClipboard).insert(target(node), "hello", keepOnClipboard = false)

        // A formatted field may not be rewritten, and pasting would insert the
        // user's own clip: nothing goes in, and the result says so.
        assertEquals(TextInjector.Outcome.NOT_DELIVERED, outcome)
        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_PASTE })
        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("the user's own clip", clipboard.primaryClipText())
    }

    @Test
    fun `a refused clipboard with no field is not reported as copied`() {
        val noClipboard = Robolectric.setupService(NoClipboardA11yService::class.java)

        assertEquals(TextInjector.Outcome.NOT_DELIVERED, TextInjector(noClipboard).insert(null, "hello", keepOnClipboard = false))
    }

    @Test
    fun `field that is no longer visible copies the dictated text`() {
        val node = field(text = "", visible = false)
        val actions = recordActions(node)
        makeLive(node)

        val outcome = injector.insert(target(node), "hello", keepOnClipboard = false)

        assertEquals(TextInjector.Outcome.COPIED, outcome)
        assertTrue(actions.isEmpty())
        assertEquals("hello", clipboard.primaryClipText())
    }

    @Test
    fun `deleteLast removes the inserted text when the caret still follows it`() {
        val root = node(className = "android.widget.FrameLayout")
        val field = field(text = "Dear Ann, thanks", selectionStart = 9, selectionEnd = 9)
        shadowOf(root).addChild(field)
        val actions = recordActions(field)
        makeLive(field, root = root)
        assertEquals(
            TextInjector.Outcome.INSERTED,
            injector.insert(target(field), " see you", keepOnClipboard = false),
        )

        assertTrue(injector.deleteLast())

        assertEquals("Dear Ann, thanks", actions.setTextValues().last())
        assertEquals("Dear Ann, thanks", field.text.toString())
        assertEquals(9, field.textSelectionStart)
        assertEquals(9, field.textSelectionEnd)
    }

    @Test
    fun `deleteLast refuses when the caret moved elsewhere`() {
        val root = node(className = "android.widget.FrameLayout")
        val field = field(text = "Dear Ann, thanks", selectionStart = 9, selectionEnd = 9)
        shadowOf(root).addChild(field)
        val actions = recordActions(field)
        makeLive(field, root = root)
        assertEquals(
            TextInjector.Outcome.INSERTED,
            injector.insert(target(field), " see you", keepOnClipboard = false),
        )
        mutateSnapshot(field) { field.setTextSelection(0, 0) }
        actions.clear()

        assertFalse(injector.deleteLast())

        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("Dear Ann, see you thanks", field.text.toString())
    }

    /** A formatted field where "hello" was pasted at the end, as the editor would show it afterwards. */
    private fun formattedFieldAfterPaste(withCut: Boolean): Pair<AccessibilityNodeInfo, MutableList<PerformedAction>> {
        val root = node(className = "android.widget.FrameLayout")
        val base = SpannableString("Dear Ann")
        base.setSpan(URLSpan("https://example.com"), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val field = field(text = base, selectionStart = base.length, selectionEnd = base.length)
        if (withCut) field.addAction(AccessibilityNodeInfo.ACTION_CUT)
        shadowOf(root).addChild(field)
        val actions = recordActions(field)
        makeLive(field, root = root)
        assertEquals(TextInjector.Outcome.PASTED, injector.insert(target(field), " hello", keepOnClipboard = false))
        // The editor's view after the paste: same link span, the text appended,
        // the caret right after it.
        mutateSnapshot(field) {
            val after = SpannableString("Dear Ann hello")
            after.setSpan(URLSpan("https://example.com"), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            field.text = after
            field.setTextSelection(after.length, after.length)
        }
        actions.clear()
        return field to actions
    }

    @Test
    fun `deleteLast in a formatted field selects and cuts the dictation, never rewriting the field`() {
        val (_, actions) = formattedFieldAfterPaste(withCut = true)

        assertTrue(injector.deleteLast())

        assertTrue("no full-field rewrite", actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        val select = actions.first { it.id == AccessibilityNodeInfo.ACTION_SET_SELECTION }.args!!
        assertEquals(8, select.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT))
        assertEquals(14, select.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT))
        assertTrue(actions.any { it.id == AccessibilityNodeInfo.ACTION_CUT })
    }

    @Test
    fun `deleteLast in a formatted field without cut does nothing rather than rewrite it`() {
        val (field, actions) = formattedFieldAfterPaste(withCut = false)

        assertFalse(injector.deleteLast())

        assertTrue(actions.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT })
        assertEquals("Dear Ann hello", field.text.toString())
    }

    @Test
    fun `captureTarget returns the focused editable node in the active window`() {
        val root = node(className = "android.widget.FrameLayout")
        val field = field(text = "hello")
        shadowOf(root).addChild(field)
        makeLive(field, root = root)

        val captured = injector.captureTarget()

        assertNotNull(captured)
        assertEquals(field, captured!!.node)
        assertEquals(TEST_PACKAGE, captured.packageName)
    }

    @Test
    fun `captureTarget reports a focused password node as one, so the dictation is dropped`() {
        val root = node(className = "android.widget.FrameLayout")
        val field = field(text = "secret", password = true)
        shadowOf(root).addChild(field)
        makeLive(field, root = root)

        val captured = injector.captureTarget()
        assertNotNull("a password field is not the same as no field", captured)
        assertTrue(injector.isPassword(captured!!))
        assertEquals(TextInjector.Outcome.REFUSED, injector.insert(captured, "hunter2", keepOnClipboard = false))
    }

    private fun target(node: AccessibilityNodeInfo): TextInjector.Target =
        TextInjector.Target(node, TEST_PACKAGE, WINDOW_ID)

    private fun node(className: String): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            this.className = className
            packageName = TEST_PACKAGE
            isVisibleToUser = true
            shadowOf(this).setRefreshReturnValue(true)
        }

    private fun field(
        text: CharSequence,
        selectionStart: Int = -1,
        selectionEnd: Int = -1,
        visible: Boolean = true,
        password: Boolean = false,
        hint: CharSequence? = null,
        // A TextView lists Paste only while the clipboard holds something.
        paste: Boolean = true,
    ): AccessibilityNodeInfo =
        node(className = "android.widget.EditText").apply {
            isEditable = true
            isFocused = true
            isVisibleToUser = visible
            isPassword = password
            this.text = text
            hintText = hint
            setTextSelection(selectionStart, selectionEnd)
            addAction(AccessibilityNodeInfo.ACTION_SET_TEXT)
            addAction(AccessibilityNodeInfo.ACTION_SET_SELECTION)
            if (paste) addAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

    private fun makeLive(
        node: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo = node,
        service: AccessibilityService = this.service,
    ) {
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).apply {
            setId(WINDOW_ID)
            setActive(true)
            setRoot(root)
        }
        shadowOf(service).apply {
            setWindows(listOf(window))
            setRootInActiveWindow(root)
        }
        // Real accessibility-service nodes are sealed. Robolectric leaves obtain()
        // nodes open, but findFocus() rejects them before TextInjector's DFS fallback.
        sealTree(root)
    }

    private fun sealTree(root: AccessibilityNodeInfo) {
        for (i in 0 until root.childCount) {
            sealTree(root.getChild(i))
        }
        setSealed(root, true)
    }

    private fun setSealed(
        node: AccessibilityNodeInfo,
        sealed: Boolean,
    ) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            node,
            "setSealed",
            ClassParameter.from(Boolean::class.javaPrimitiveType!!, sealed),
        )
    }

    private inline fun mutateSnapshot(
        node: AccessibilityNodeInfo,
        mutation: () -> Unit,
    ) {
        setSealed(node, false)
        try {
            mutation()
        } finally {
            setSealed(node, true)
        }
    }

    /** Records every action on [node]; those in [refuse] fail, as an editor that will not take them. */
    private fun recordActions(
        node: AccessibilityNodeInfo,
        refuse: Set<Int> = emptySet(),
    ): MutableList<PerformedAction> {
        val actions = mutableListOf<PerformedAction>()
        shadowOf(node).setOnPerformActionListener { id, args ->
            actions += PerformedAction(id, args)
            if (id in refuse) return@setOnPerformActionListener false
            when (id) {
                AccessibilityNodeInfo.ACTION_SET_TEXT -> {
                    val text = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                    // A sealed service node models a snapshot. Temporarily open it
                    // while simulating the target app's response to the action.
                    mutateSnapshot(node) { node.text = text }
                }
                AccessibilityNodeInfo.ACTION_SET_SELECTION -> {
                    if (args != null) {
                        mutateSnapshot(node) {
                            node.setTextSelection(
                                args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT),
                                args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT),
                            )
                        }
                    }
                }
            }
            true
        }
        return actions
    }

    private fun putSentinelClip() {
        clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "sentinel"))
    }

    private fun ClipboardManager.primaryClipText(): String? =
        primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    private data class PerformedAction(val id: Int, val args: Bundle?)

    private fun List<PerformedAction>.setTextValues(): List<String?> =
        filter { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            .map { it.args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)?.toString() }

    private companion object {
        const val TEST_PACKAGE = "com.example.editor"
        const val WINDOW_ID = 42
    }
}
