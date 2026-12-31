package io.traffical.android.internal.platform

import io.traffical.android.internal.HttpRequest
import io.traffical.android.internal.HttpResponse
import io.traffical.android.internal.HttpTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/**
 * [HttpTransport] on the HTTP client that is part of Android, so that apps get no extra dependency.
 *
 * It can throw more than an [IOException], such as a `SecurityException` if the app has removed the
 * INTERNET permission, and an `IllegalArgumentException` for an API key that cannot be a header.
 */
internal class UrlConnectionTransport(
    /** Must allow blocking. */
    private val dispatcher: CoroutineDispatcher,
    /** Runs the exchange it is given, on the same thread. */
    private val around: (exchange: () -> HttpResponse) -> HttpResponse = { it() },
) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse =
        // The timeouts of the connection apply to single steps. A server that sends one byte a
        // second would never hit them.
        withTimeoutOrNull(request.timeoutMs) { exchange(request) }
            ?: throw SocketTimeoutException("no complete response within ${request.timeoutMs} ms")

    private suspend fun exchange(request: HttpRequest): HttpResponse =
        suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<HttpURLConnection>()
            continuation.invokeOnCancellation {
                // Closing a socket counts as network access, which the main thread must not do.
                dispatcher.dispatch(continuation.context, Runnable { active.get()?.disconnect() })
            }
            val exchange =
                Runnable {
                    if (continuation.isActive) continuation.resumeWith(runCatching { around { exchange(request, active) } })
                }
            dispatcher.dispatch(continuation.context, exchange)
        }

    private fun exchange(
        request: HttpRequest,
        active: AtomicReference<HttpURLConnection>,
    ): HttpResponse {
        var isComplete = false
        try {
            val connection = URL(request.url).openConnection() as HttpURLConnection
            active.set(connection)
            configure(connection, request)
            if (request.body != null) connection.outputStream.use { it.write(request.body) }
            val status = connection.responseCode
            val stream = if (status >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream
            val body = stream?.use(::readLimited) ?: ByteArray(0)
            requireComplete(connection, status, body)
            val headers = connection.headerFields
                .orEmpty()
                .filterKeys { it != null }
                .mapValues { it.value.last() }
            isComplete = true
            return HttpResponse(status, body, headers)
        } finally {
            // A connection that was read to its end is reused. Any other one is not worth keeping.
            if (!isComplete) active.get()?.disconnect()
        }
    }

    private fun configure(
        connection: HttpURLConnection,
        request: HttpRequest,
    ) {
        connection.connectTimeout = request.timeoutMs.toInt()
        connection.readTimeout = request.timeoutMs.toInt()
        // Our endpoints do not redirect. Login pages of public networks do.
        connection.instanceFollowRedirects = false
        // The app may have installed a cache for the whole process.
        connection.useCaches = false
        for ((name, value) in request.headers) connection.setRequestProperty(name, value)
        if (request.body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
        }
    }

    /** Not every version of the platform reports a connection that broke in the middle of a response. */
    private fun requireComplete(
        connection: HttpURLConnection,
        status: Int,
        body: ByteArray,
    ) {
        // The length describes the body that a 304 leaves out. The platform removes it if it unpacks the body.
        if (status == HttpURLConnection.HTTP_NOT_MODIFIED || connection.contentEncoding != null) return
        val length = connection.contentLength
        if (length >= 0 && length != body.size) throw IOException("got ${body.size} of $length bytes")
    }

    private fun readLimited(stream: InputStream): ByteArray {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) return result.toByteArray()
            result.write(buffer, 0, count)
            if (result.size() > MAX_BODY_SIZE) throw IOException("the response is larger than $MAX_BODY_SIZE bytes")
        }
    }

    private companion object {
        const val BUFFER_SIZE = 16_384
        const val MAX_BODY_SIZE = 10_000_000
    }
}
