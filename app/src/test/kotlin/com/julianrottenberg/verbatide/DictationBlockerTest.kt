package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.SetupStatus.Companion.Blocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What refuses a dictation before the microphone opens. */
class DictationBlockerTest {
    private fun blocker(
        useLocal: Boolean,
        model: Boolean = false,
        fallback: Boolean = false,
        usable: Int = 0,
        chain: Int = 1,
    ) = SetupStatus.blocker(useLocal, model, fallback, usable, chain)

    @Test fun `on this phone an installed model is enough`() {
        assertNull(blocker(useLocal = true, model = true))
    }

    @Test fun `on this phone without a model only the cloud fallback with a usable provider lets it start`() {
        assertEquals(Blocker.NO_MODEL, blocker(useLocal = true))
        assertEquals(Blocker.NO_MODEL, blocker(useLocal = true, fallback = true, usable = 0))
        assertEquals(Blocker.NO_MODEL, blocker(useLocal = true, fallback = false, usable = 2))
        assertNull(blocker(useLocal = true, fallback = true, usable = 1))
    }

    @Test fun `in the cloud a provider with a key is needed, and the message fits the chain`() {
        assertNull(blocker(useLocal = false, usable = 1))
        assertEquals(Blocker.NO_KEY_SINGLE, blocker(useLocal = false, chain = 1))
        assertEquals(Blocker.NO_KEY_MULTI, blocker(useLocal = false, chain = 3))
        // A downloaded model does not help in cloud mode.
        assertEquals(Blocker.NO_KEY_SINGLE, blocker(useLocal = false, model = true))
    }
}
