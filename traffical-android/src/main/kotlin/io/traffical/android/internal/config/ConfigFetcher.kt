package io.traffical.android.internal.config

import io.traffical.android.TrafficalClientOptions
import io.traffical.android.internal.Backoff
import io.traffical.android.internal.HttpRequest
import io.traffical.android.internal.HttpTransport
import io.traffical.android.internal.executeSafely
import io.traffical.core.internal.number.Numbers
import java.io.IOException
import java.net.URLEncoder

internal sealed class FetchResult {
    /** How long the server wants the client to wait before the next refresh. */
    abstract val refreshHintMs: Long?

    class Fetched(
        val config: StoredConfig,
        override val refreshHintMs: Long?,
    ) : FetchResult()

    class NotModified(
        override val refreshHintMs: Long?,
    ) : FetchResult()

    class Failed(
        val error: Exception,
        /** `false` if the API key was refused. Asking again will not help. */
        val isRetryable: Boolean,
        /** `true` if the server did not answer at all. */
        val isOffline: Boolean,
        val retryAfterMs: Long? = null,
    ) : FetchResult() {
        override val refreshHintMs: Long? get() = null
    }
}

internal class HttpStatusException(
    val status: Int,
    detail: String,
) : IOException("HTTP $status $detail")

internal class ConfigFetcher(
    private val transport: HttpTransport,
    private val options: TrafficalClientOptions,
    private val headers: Map<String, String>,
) {
    private val url = "${options.baseUrl}/v1/config/${encode(options.projectId)}?env=${encode(options.env)}"

    /** [etag] must be the one that came with the config in use. */
    suspend fun fetch(etag: String?): FetchResult {
        val conditional = if (etag == null) headers else headers + ("If-None-Match" to etag)
        val response =
            try {
                transport.executeSafely(HttpRequest(url, conditional, body = null, options.configTimeoutMs))
            } catch (e: IOException) {
                return FetchResult.Failed(e, isRetryable = true, isOffline = true)
            }
        val hint = Numbers.refreshHintMs(response.header("X-Suggested-Refresh-Ms"))
        return when {
            response.status == NOT_MODIFIED && etag != null -> FetchResult.NotModified(hint)
            response.isSuccessful ->
                // The ETag goes back as it came, `W/` prefix included.
                FetchResult.Fetched(StoredConfig(response.body.decodeToString(), response.header("ETag")?.takeIf(::isHeader)), hint)
            else ->
                FetchResult.Failed(
                    HttpStatusException(response.status, "for the config of ${options.projectId}/${options.env}"),
                    isRetryable = response.status != UNAUTHORIZED && response.status != FORBIDDEN,
                    isOffline = false,
                    retryAfterMs = Backoff.retryAfterMs(response.header("Retry-After")),
                )
        }
    }

    private companion object {
        const val NOT_MODIFIED = 304
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403

        /** With anything else in a header, the platform would refuse every request from now on. */
        fun isHeader(value: String): Boolean = value.all { it in ' '..'~' }

        /** For a path segment and for a query value. `URLEncoder` writes a space as `+`. */
        fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
