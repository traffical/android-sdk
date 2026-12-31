package io.traffical.android.internal

import io.traffical.core.internal.isContainable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** One HTTP exchange. Everything about retries, caching and errors is up to the caller. */
internal interface HttpTransport {
    /** Safe to call on any thread. Can be cancelled. @throws IOException if there is no complete response. See [executeSafely]. */
    suspend fun execute(request: HttpRequest): HttpResponse
}

/**
 * Like [HttpTransport.execute], but whatever else can go wrong is an [IOException] as well.
 *
 * Apps and their libraries hook into the HTTP client of the platform, to monitor it for example, so
 * anything can come out of it.
 */
internal suspend fun HttpTransport.executeSafely(request: HttpRequest): HttpResponse =
    try {
        execute(request)
    } catch (e: IOException) {
        throw e
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        if (!isContainable(e)) throw e
        throw IOException("request failed: $e", e)
    }

internal class HttpRequest(
    val url: String,
    val headers: Map<String, String>,
    /** `null` makes it a GET, anything else a POST. */
    val body: ByteArray?,
    /** Limit for the whole exchange. */
    val timeoutMs: Long,
)

internal class HttpResponse(
    val status: Int,
    val body: ByteArray,
    private val headers: Map<String, String>,
) {
    val isSuccessful: Boolean get() = status in 200..299

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}
