package io.traffical.android.internal.event

import io.traffical.android.TrafficalClientOptions
import io.traffical.android.internal.Backoff
import io.traffical.android.internal.HttpRequest
import io.traffical.android.internal.HttpResponse
import io.traffical.android.internal.HttpTransport
import io.traffical.android.internal.config.HttpStatusException
import io.traffical.android.internal.executeSafely
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonSyntaxException
import java.io.IOException
import java.net.SocketTimeoutException

internal sealed class SendResult {
    /** The server took the request. [refused] events in it were not valid, and are lost. */
    class Delivered(
        val refused: Int,
        val reason: String?,
    ) : SendResult()

    /** Nothing was taken, but it may work later. */
    class TryLater(
        val error: Exception,
        val reason: Reason,
        val retryAfterMs: Long? = null,
    ) : SendResult()

    enum class Reason {
        NO_ANSWER,

        /** The server did not answer in time, or the connection is too slow for the request. */
        TIMEOUT,

        /** The server failed on this request, and maybe on this one only. */
        SERVER_ERROR,

        /** The server takes no requests for the time being. */
        UNAVAILABLE,
    }

    /** The request is too large. */
    object TooLarge : SendResult()

    /** The server will never take this request. */
    class Refused(
        val error: Exception,
    ) : SendResult()

    /** The server does not accept the API key, so sending anything is pointless. */
    class Unauthorized(
        val error: Exception,
        /** `false` if the key can become valid again. */
        val isPermanent: Boolean,
    ) : SendResult()
}

internal class EventSender(
    private val transport: HttpTransport,
    private val options: TrafficalClientOptions,
    private val headers: Map<String, String>,
) {
    private val url = "${options.baseUrl}/v1/events/batch"

    suspend fun send(events: List<QueuedEvent>): SendResult {
        val body = events.joinToString(",", prefix = "{\"events\":[", postfix = "]}") { it.json }
        val response =
            try {
                transport.executeSafely(HttpRequest(url, headers, body.toByteArray(), options.eventsTimeoutMs))
            } catch (e: SocketTimeoutException) {
                return SendResult.TryLater(e, SendResult.Reason.TIMEOUT)
            } catch (e: IOException) {
                return SendResult.TryLater(e, SendResult.Reason.NO_ANSWER)
            }
        val error = HttpStatusException(response.status, "for events")
        return when (response.status) {
            in 200..299 -> delivered(response.body)
            401, 403 -> SendResult.Unauthorized(error, isPermanent = response.status == 401)
            413 -> SendResult.TooLarge
            500 -> SendResult.TryLater(error, SendResult.Reason.SERVER_ERROR, retryAfterMs(response))
            // A redirect most likely comes from a login page of the network, not from the server.
            in 300..399, 408, 429, in 501..599 -> SendResult.TryLater(error, SendResult.Reason.UNAVAILABLE, retryAfterMs(response))
            else -> SendResult.Refused(error)
        }
    }

    private fun retryAfterMs(response: HttpResponse): Long? = Backoff.retryAfterMs(response.header("Retry-After"))

    /** The server answers 200 even if some of the events are not valid, and lists those. */
    private fun delivered(body: ByteArray): SendResult {
        val response =
            try {
                JsonReader.parse(body.decodeToString()) as? Map<*, *>
            } catch (_: JsonSyntaxException) {
                null
            }
        val refused = (response?.get("validationErrors") as? List<*>).orEmpty()
        return SendResult.Delivered(refused.size, (refused.firstOrNull() as? Map<*, *>)?.get("error")?.toString())
    }
}
