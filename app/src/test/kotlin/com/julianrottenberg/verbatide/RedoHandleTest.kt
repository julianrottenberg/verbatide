package com.julianrottenberg.verbatide

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedoHandleTest {
    @Test fun `cancelling stops a running chain and the on-device decode`() {
        val h = RedoHandle()
        var chainCancelled = false
        h.chain = Cancellable { chainCancelled = true }
        assertTrue(h.wanted)
        h.cancel()
        assertTrue(chainCancelled)
        assertFalse(h.wanted)
    }

    @Test fun `a chain that starts after the cancel is cancelled at once`() {
        val h = RedoHandle()
        h.cancel()
        var chainCancelled = false
        h.chain = Cancellable { chainCancelled = true }
        assertTrue(chainCancelled)
    }
}
