package com.julianrottenberg.verbatide

import com.julianrottenberg.verbatide.ui.screens.ModelDownloadFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tap becomes a download only when it should: never silently on a metered connection. */
class ModelDownloadFlowTest {
    private val model = MODEL_CATALOG.first()

    @Test fun `on an unmetered connection a tap from Home starts the download at once`() {
        val started = mutableListOf<Model>()
        val flow = ModelDownloadFlow(start = { started += it }, metered = { false })
        flow.request(model, alwaysAsk = false)
        assertEquals(listOf(model), started)
        assertNull(flow.pending)
    }

    @Test fun `on a metered connection it asks first and starts only when confirmed`() {
        val started = mutableListOf<Model>()
        val flow = ModelDownloadFlow(start = { started += it }, metered = { true })
        flow.request(model, alwaysAsk = false)
        assertTrue(started.isEmpty())
        assertEquals(model, flow.pending)
        flow.dismiss()
        assertTrue("dismissing starts nothing", started.isEmpty())
        flow.request(model, alwaysAsk = false)
        flow.confirm(model)
        assertEquals(listOf(model), started)
    }

    @Test fun `the model list always asks, metered or not`() {
        val started = mutableListOf<Model>()
        val flow = ModelDownloadFlow(start = { started += it }, metered = { false })
        flow.request(model, alwaysAsk = true)
        assertTrue(started.isEmpty())
        assertEquals(model, flow.pending)
    }
}
