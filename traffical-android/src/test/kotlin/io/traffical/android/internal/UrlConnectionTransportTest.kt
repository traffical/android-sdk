package io.traffical.android.internal

import io.traffical.android.internal.platform.UrlConnectionTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Against real sockets, because misbehaving servers are the point. */
class UrlConnectionTransportTest {
    private val server = ServerSocket(0)
    private val requests = CopyOnWriteArrayList<String>()
    private val transport = UrlConnectionTransport(Dispatchers.IO)

    @After
    fun stop() = server.close()

    private fun serve(answer: (Socket) -> Unit) {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket =
                    try {
                        server.accept()
                    } catch (_: IOException) {
                        return@thread
                    }
                thread(isDaemon = true) {
                    try {
                        requests += readRequest(socket)
                        socket.use(answer)
                    } catch (_: IOException) {
                        // The client went away.
                    }
                }
            }
        }
    }

    private fun readRequest(socket: Socket): String {
        val input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0) throw IOException("no complete request")
            head.append(byte.toChar())
        }
        val length = Regex("(?i)content-length: (\\d+)")
            .find(head)
            ?.groupValues
            ?.get(1)
            ?.toInt() ?: 0
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(body, read, length - read)
            if (count < 0) throw IOException("no complete request")
            read += count
        }
        return head.toString() + body.decodeToString()
    }

    private fun Socket.send(text: String) {
        getOutputStream().write(text.toByteArray())
        getOutputStream().flush()
    }

    private fun request(
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 5_000,
    ) = HttpRequest("http://127.0.0.1:${server.localPort}/path?a=b", headers, body?.toByteArray(), timeoutMs)

    private fun assertFails(
        request: HttpRequest = request(),
        withinMs: Long = 4_000,
    ) {
        val start = System.nanoTime()
        try {
            runBlocking { transport.executeSafely(request) }
            fail("no exception")
        } catch (_: IOException) {
            assertTrue((System.nanoTime() - start) / 1_000_000 < withinMs)
        }
    }

    @Test
    fun `sends headers and body, and returns those of the response`() {
        serve { it.send("HTTP/1.1 200 OK\r\nETag: W/\"1\"\r\nContent-Length: 4\r\n\r\nhäi") }
        val response = runBlocking { transport.execute(request("höllo", mapOf("X-Test" to "1", "Content-Type" to "application/json"))) }
        assertEquals(200, response.status)
        assertEquals("W/\"1\"", response.header("etag"))
        assertNull(response.header("X-Other"))
        assertEquals("häi", response.body.decodeToString())
        assertTrue(requests.single().startsWith("POST /path?a=b HTTP/1.1"))
        assertTrue(requests.single().contains("X-Test: 1"))
        assertTrue(requests.single().endsWith("höllo"))
    }

    @Test
    fun `returns error responses with their body`() {
        serve { it.send("HTTP/1.1 503 Busy\r\nRetry-After: 5\r\nContent-Length: 2\r\n\r\nno") }
        val response = runBlocking { transport.execute(request()) }
        assertEquals(503, response.status)
        assertEquals("no", response.body.decodeToString())
        assertEquals("5", response.header("Retry-After"))
        assertTrue(requests.single().startsWith("GET "))
    }

    @Test
    fun `does not follow redirects`() {
        serve { it.send("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${server.localPort}/login\r\nContent-Length: 0\r\n\r\n") }
        assertEquals(302, runBlocking { transport.execute(request()) }.status)
        assertEquals(1, requests.size)
    }

    @Test
    fun `handles a 304 without a body`() {
        serve { it.send("HTTP/1.1 304 Not Modified\r\nContent-Length: 500\r\nETag: \"1\"\r\n\r\n") }
        val response = runBlocking { transport.execute(request()) }
        assertEquals(304, response.status)
        assertEquals(0, response.body.size)
    }

    @Test
    fun `gives up on a server that never answers`() {
        serve { Thread.sleep(20_000) }
        assertFails(request(timeoutMs = 300))
    }

    @Test
    fun `gives up on a server that sends one byte at a time`() {
        serve { socket ->
            socket.send("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n")
            repeat(1_000) {
                socket.send("x")
                Thread.sleep(50)
            }
        }
        assertFails(request(timeoutMs = 500))
    }

    @Test
    fun `gives up on a response that never ends`() {
        serve { socket ->
            socket.send("HTTP/1.1 200 OK\r\n\r\n")
            val chunk = ByteArray(1_000_000)
            while (true) socket.getOutputStream().write(chunk)
        }
        assertFails(request(timeoutMs = 30_000), withinMs = 20_000)
    }

    @Test
    fun `a response that is cut off is an error`() {
        serve { it.send("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nhalf") }
        assertFails()
    }

    @Test
    fun `anything that is wrong is an IOException`() {
        server.close()
        assertFails()
        assertFails(HttpRequest("not a url", emptyMap(), null, 1_000))
        assertFails(HttpRequest("ftp://127.0.0.1/", emptyMap(), null, 1_000))
        assertFails(HttpRequest("http://127.0.0.1:99999/", emptyMap(), null, 1_000))
        assertFails(request(headers = mapOf("Authorization" to "Bearer a\nb")))
        assertFails(HttpRequest("", emptyMap(), null, 1_000))
    }

    @Test
    fun `can be cancelled`() {
        serve { Thread.sleep(20_000) }
        runBlocking {
            val call = launch { transport.execute(request(timeoutMs = 20_000)) }
            while (requests.isEmpty()) delay(10)
            val start = System.nanoTime()
            call.cancelAndJoin()
            assertTrue((System.nanoTime() - start) / 1_000_000 < 1_000)
        }
    }
}
