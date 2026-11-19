package com.julianrottenberg.verbatide

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class HttpBodiesTest {
    private fun response(body: String) =
        Response
            .Builder()
            .request(Request.Builder().url("https://example.com/").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody())
            .build()

    @Test fun `small bodies are read whole`() {
        assertEquals("{\"text\":\"hi\"}", HttpBodies.readCapped(response("{\"text\":\"hi\"}")))
    }

    @Test fun `a body at the limit is accepted`() {
        assertEquals(1000, HttpBodies.readCapped(response("x".repeat(1000)), maxBytes = 1000).length)
    }

    @Test(expected = IOException::class)
    fun `a body over the limit is refused`() {
        HttpBodies.readCapped(response("x".repeat(1001)), maxBytes = 1000)
    }
}
