package io.traffical.devicetests

import io.traffical.core.internal.json.JsonReader
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Plays the backend, inside the app. */
internal class TestServer(
    private val config: String,
    port: Int = 0,
) : AutoCloseable {
    class Request(
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private val socket = ServerSocket(port)
    val url = "http://127.0.0.1:${socket.localPort}"
    val requests = CopyOnWriteArrayList<Request>()

    /** How many requests with events it still refuses before it accepts them. */
    @Volatile
    var failures = 0

    val events: List<Map<*, *>>
        get() =
            requests
                .filter { it.path == "/v1/events/batch" }
                .flatMap { (JsonReader.parse(it.body) as Map<*, *>)["events"] as List<*> }
                .map { it as Map<*, *> }

    init {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val connection = socket.accept()
                    thread(isDaemon = true) { serve(connection) }
                }
            } catch (_: IOException) {
                // Closed.
            }
        }
    }

    override fun close() = socket.close()

    private fun serve(connection: Socket) =
        try {
            connection.use {
                val input = it.getInputStream().buffered()
                while (true) {
                    val request = read(input) ?: break
                    it.getOutputStream().write(answer(request).toByteArray())
                }
            }
        } catch (_: IOException) {
            // The client went away.
        }

    private fun answer(request: Request): String {
        if (request.path.startsWith("/v1/config/")) {
            requests += request
            if (request.headers["if-none-match"] == ETAG) return "HTTP/1.1 304 Not Modified\r\nETag: $ETAG\r\n\r\n"
            return "HTTP/1.1 200 OK\r\nETag: $ETAG\r\nContent-Length: ${config.toByteArray().size}\r\n\r\n$config"
        }
        if (failures > 0) {
            failures--
            return "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n"
        }
        requests += request
        return "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}"
    }

    private fun read(input: InputStream): Request? {
        val start = readLine(input)?.takeIf { it.isNotEmpty() } ?: return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input)?.takeIf { it.isNotEmpty() } ?: break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var count = 0
        while (count < body.size) count += input.read(body, count, body.size - count).also { if (it < 0) return null }
        return Request(start.split(' ')[1].substringBefore('?'), headers, body.decodeToString())
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            when (val next = input.read()) {
                -1 -> return null
                '\n'.code -> return line.toString().trimEnd('\r')
                else -> line.append(next.toChar())
            }
        }
    }

    private companion object {
        const val ETAG = "W/\"1\""
    }
}
