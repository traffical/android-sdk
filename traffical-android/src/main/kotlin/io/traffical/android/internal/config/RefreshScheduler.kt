package io.traffical.android.internal.config

import io.traffical.android.internal.Backoff
import io.traffical.android.internal.Clock
import io.traffical.android.internal.awaitUnlessCancelled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Decides when the config is refreshed. How that works is up to [refresh].
 *
 * It refreshes at an interval, with some jitter so that a fleet of devices spreads out, and only
 * while the app is in the foreground. After a failure it backs off instead.
 */
internal class RefreshScheduler(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val intervalMs: Long,
    private val isInForeground: () -> Boolean,
    private val random: Random = Random.Default,
    private val refresh: suspend () -> RefreshResult,
) {
    private val backoff = Backoff(RETRY_BASE_MS, maxOf(intervalMs, RETRY_MAX_MS), random)
    private val lock = Any()
    private var isStarted = false
    private var running: Deferred<RefreshResult>? = null
    private var loop: Job? = null

    /** When the next refresh is due, on the elapsed clock. `null` means now. */
    private var dueAt: Long? = null
    private var failures = 0

    /** When the last refresh failed because there was no network. */
    private var offlineAt: Long? = null

    /** The server refused the API key. */
    private var isRefused = false

    /**
     * Refreshes now. If a refresh is running already, waits for that one.
     *
     * @return `false` if it failed, or if the client was closed meanwhile.
     */
    suspend fun refreshNow(): Boolean {
        val current = synchronized(lock) { running?.takeIf { it.isActive } ?: scope.async { refreshOnce() }.also { running = it } }
        val result = current.awaitUnlessCancelled()
        return result != null && result.failure == null
    }

    /** Starts refreshing at the interval, if the app is in the foreground. */
    fun start() {
        synchronized(lock) { isStarted = true }
        restartLoop()
    }

    /** Call on every return to the foreground. */
    fun resume() {
        synchronized(lock) {
            // Someone may have fixed the key on the server.
            if (isRefused) dueAt = null
        }
        restartLoop()
    }

    fun pause() {
        synchronized(lock) {
            loop?.cancel()
            loop = null
        }
    }

    /** Call when the device gets a network. Only matters if the lack of one made a refresh fail. */
    fun onNetworkAvailable() {
        synchronized(lock) {
            // A bad connection comes and goes all the time.
            val retryAt = (offlineAt ?: return) + NETWORK_RETRY_MS
            dueAt = minOf(dueAt ?: retryAt, retryAt)
        }
        restartLoop()
    }

    private fun restartLoop() {
        synchronized(lock) {
            if (!isStarted) return
            loop?.cancel()
            loop =
                scope.launch {
                    while (isActive && isInForeground()) {
                        val waitMs = remainingMs()
                        // After the wait, look again: a refresh in between moves the time.
                        if (waitMs > 0) delay(waitMs) else refreshNow()
                    }
                }
        }
    }

    private fun remainingMs(): Long = synchronized(lock) { dueAt?.let { (it - clock.elapsedMs()).coerceAtLeast(0) } ?: 0 }

    private suspend fun refreshOnce(): RefreshResult {
        val result = refresh()
        val isAcceptedAgain =
            synchronized(lock) {
                val now = clock.elapsedMs()
                val wasRefused = isRefused
                val failure = result.failure
                failures = if (failure == null) 0 else failures + 1
                offlineAt = if (failure?.isOffline == true) now else null
                isRefused = failure?.isRetryable == false
                dueAt = now +
                    when {
                        failure == null -> jittered(result.hintMs ?: intervalMs)
                        isRefused -> jittered(maxOf(REFUSAL_RETRY_MS, intervalMs))
                        else -> backoff.delayMs(failures, failure.retryAfterMs)
                    }
                wasRefused && !isRefused
            }
        // The loop is waiting for much longer than it has to now.
        if (isAcceptedAgain) restartLoop()
        return result
    }

    private fun jittered(intervalMs: Long): Long = (intervalMs * (1 - JITTER + 2 * JITTER * random.nextDouble())).toLong()

    private companion object {
        const val JITTER = 0.1
        const val RETRY_BASE_MS = 2_000L
        const val RETRY_MAX_MS = 300_000L
        const val NETWORK_RETRY_MS = 5_000L

        /** Not every app gets to the foreground again: a kiosk never leaves it. */
        const val REFUSAL_RETRY_MS = 3_600_000L
    }
}
