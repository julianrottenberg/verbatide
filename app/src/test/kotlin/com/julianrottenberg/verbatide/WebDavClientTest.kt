package com.julianrottenberg.verbatide

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The WebDAV calls a backup makes, against a small in-memory DAV server on 127.0.0.1. */
class WebDavClientTest {
    /** Records every request; folders must be created with MKCOL before files go in. */
    private class FakeDav(
        private val user: String = "me",
        private val password: String = "app-password-123",
        private val redirectTo: String? = null,
    ) {
        val files = ConcurrentHashMap<String, String>()
        val folders: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val requests = CopyOnWriteArrayList<String>()
        val server: HttpServer =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { ex ->
                    val path = ex.requestURI.path
                    requests += "${ex.requestMethod} $path"
                    val auth = ex.requestHeaders.getFirst("Authorization")
                    val expected = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())
                    val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    val (code, out) =
                        when {
                            redirectTo != null -> {
                                ex.responseHeaders.add("Location", redirectTo)
                                301 to ""
                            }
                            auth != expected -> 401 to ""
                            ex.requestMethod == "MKCOL" -> if (folders.add(path.trimEnd('/'))) 201 to "" else 405 to ""
                            ex.requestMethod == "PUT" -> {
                                val parent = path.substringBeforeLast('/')
                                if (parent !in folders) {
                                    409 to ""
                                } else {
                                    files[path] = body
                                    201 to ""
                                }
                            }
                            ex.requestMethod == "GET" -> files[path]?.let { 200 to it } ?: (404 to "")
                            else -> 405 to ""
                        }
                    val bytes = out.toByteArray()
                    ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                start()
            }
        val base get() = "http://127.0.0.1:${server.address.port}"

        fun close() = server.stop(0)
    }

    private val servers = mutableListOf<FakeDav>()

    @After fun stop() = servers.forEach { it.close() }

    private fun dav(
        redirectTo: String? = null,
        folderExists: Boolean = true,
    ) = FakeDav(redirectTo = redirectTo).also {
        servers += it
        if (folderExists) it.folders += "/dav/Verbatide"
    }

    private fun client(
        d: FakeDav,
        password: String = "app-password-123",
    ) = WebDavClient(WebDavClient.folderUrl("${d.base}/dav/Verbatide")!!, "me", password)

    @Test fun `a backup is uploaded into the folder with basic auth`() {
        val d = dav()
        assertEquals(WebDavClient.Result.Ok, client(d).put("backup.json", "sealed"))
        assertEquals("sealed", d.files["/dav/Verbatide/backup.json"])
    }

    @Test fun `a missing folder is created once, then the upload goes through`() {
        val d = dav(folderExists = false)
        assertEquals(WebDavClient.Result.Ok, client(d).put("backup.json", "sealed"))
        assertEquals(listOf("PUT /dav/Verbatide/backup.json", "MKCOL /dav/Verbatide/", "PUT /dav/Verbatide/backup.json"), d.requests.toList())
        assertEquals("sealed", d.files["/dav/Verbatide/backup.json"])
    }

    @Test fun `a wrong password is reported as rejected`() {
        val d = dav()
        assertEquals(WebDavClient.Result.Rejected, client(d, password = "wrong").put("backup.json", "x"))
        assertTrue(d.files.isEmpty())
    }

    @Test fun `a redirect is not followed with the password`() {
        val elsewhere = dav()
        val d = dav(redirectTo = "${elsewhere.base}/dav/Verbatide/backup.json")
        val r = client(d).put("backup.json", "sealed")
        assertTrue(r is WebDavClient.Result.Failed && r.reason.contains("redirected"))
        assertTrue("nothing reached the other server", elsewhere.requests.isEmpty())
    }

    @Test fun `a backup is downloaded, and a missing one says so`() {
        val d = dav()
        val c = client(d)
        assertEquals(WebDavClient.Result.NotFound, c.get("backup.json").first)
        c.put("backup.json", "sealed")
        val (r, text) = c.get("backup.json")
        assertEquals(WebDavClient.Result.Ok, r)
        assertEquals("sealed", text)
    }

    @Test fun `only https folders, or plain http to this phone, without credentials in the address`() {
        assertEquals("https://cloud.example.com/remote.php/dav/files/me/Verbatide/", WebDavClient.folderUrl("https://cloud.example.com/remote.php/dav/files/me/Verbatide").toString())
        assertNotNull(WebDavClient.folderUrl("http://127.0.0.1:8080/dav/"))
        assertNull(WebDavClient.folderUrl("http://cloud.example.com/dav/"))
        assertNull(WebDavClient.folderUrl("https://me:secret@cloud.example.com/dav/"))
        assertNull(WebDavClient.folderUrl("https://cloud.example.com:99999/dav/"))
        assertNull(WebDavClient.folderUrl(""))
    }
}
