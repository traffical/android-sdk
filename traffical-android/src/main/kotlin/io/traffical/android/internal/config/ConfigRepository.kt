package io.traffical.android.internal.config

import io.traffical.android.ConfigSource
import io.traffical.android.internal.ActiveConfig
import io.traffical.android.internal.ErrorReporter
import io.traffical.core.internal.bundle.BundleParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** How an attempt to get the latest config went. */
internal class RefreshResult(
    /** `null` if the client has the latest config now. */
    val failure: FetchResult.Failed?,
    /** How long the server wants the client to wait before the next refresh. */
    val hintMs: Long? = null,
)

/**
 * Gets configs from disk, from the app and from the network.
 *
 * A config is validated wherever it comes from, and one that fails is never used. The last good one
 * stays in place, on disk as well.
 */
internal class ConfigRepository(
    private val cache: ConfigCache,
    private val localConfig: String?,
    private val fetcher: ConfigFetcher,
    private val errors: ErrorReporter,
    /** For parsing and disk access. */
    private val dispatcher: CoroutineDispatcher,
) {
    /** The config in use, if it came from the network, now or in an earlier run. */
    private var current: Version? = null

    /** The last config, if it could not be stored. */
    private var unstored: StoredConfig? = null

    /** The best config that needs no network: the cached one, else the one the app ships. */
    suspend fun loadStored(): ActiveConfig? =
        withContext(dispatcher) {
            val cached = errors.contain(CACHE, fallback = { null }) { cache.read() }
            val config = cached?.let { parse(it.body, ConfigSource.CACHE) }
            if (config != null) {
                current = Version(cached, config)
                config
            } else {
                // Without this, every start would stumble over the same config again.
                if (cached != null) errors.contain(CACHE) { cache.delete() }
                localConfig?.let { parse(it, ConfigSource.LOCAL) }
            }
        }

    /** Calls [use] if there is a new config. Must not run twice at the same time. */
    suspend fun refresh(use: (ActiveConfig) -> Unit): RefreshResult {
        val result = fetcher.fetch(current?.etag)
        val failure = if (result is FetchResult.Fetched) replace(result.config, use) else result as? FetchResult.Failed
        failure?.let { errors.report("config", it.error) }
        // Such as a device that the user has unlocked by now.
        if (failure == null) unstored?.let { withContext(dispatcher) { store(it) } }
        return RefreshResult(failure, result.refreshHintMs ?: current?.refreshHintMs)
    }

    private suspend fun replace(
        fetched: StoredConfig,
        use: (ActiveConfig) -> Unit,
    ): FetchResult.Failed? {
        val current = current
        if (fetched.hash == current?.hash) {
            // Same content. Replacing it would only throw away the decisions made with it.
            this.current = Version(fetched.hash, fetched.etag, current.refreshHintMs)
            return null
        }
        return withContext(dispatcher) {
            val config = parse(fetched.body, ConfigSource.NETWORK)
            if (config == null) {
                FetchResult.Failed(IllegalStateException("the config is not usable"), isRetryable = true, isOffline = false)
            } else {
                this@ConfigRepository.current = Version(fetched, config)
                use(config)
                store(fetched)
                null
            }
        }
    }

    private fun store(config: StoredConfig) {
        unstored = config
        errors.contain(CACHE) {
            cache.write(config)
            unstored = null
        }
    }

    private class Version(
        val hash: Long,
        val etag: String?,
        val refreshHintMs: Long?,
    ) {
        constructor(stored: StoredConfig, config: ActiveConfig) : this(stored.hash, stored.etag, config.bundle.suggestedRefreshMs)
    }

    private fun parse(
        body: String,
        source: ConfigSource,
    ): ActiveConfig? =
        errors.contain("config.${source.name.lowercase()}", errors.rejectedBundles, { null }) {
            val bundle = BundleParser.parse(body)
            bundle.limitations().forEach(errors::warnOnce)
            ActiveConfig(bundle, source)
        }

    private companion object {
        const val CACHE = "config.cache"
    }
}
