package io.traffical.android.internal

import kotlin.random.Random

/** Exponential backoff. Half of each delay is random, so that clients do not retry in step. */
internal class Backoff(
    private val baseMs: Long,
    private val maxMs: Long,
    private val random: Random = Random.Default,
) {
    /** The delay after [failures] failures in a row, or what the server asked for if that is longer. */
    fun delayMs(
        failures: Int,
        retryAfterMs: Long? = null,
    ): Long {
        val doublings = (failures - 1).coerceIn(0, MAX_DOUBLINGS)
        val ceiling = (baseMs shl doublings).coerceAtMost(maxMs)
        val delay = ceiling / 2 + random.nextLong(ceiling / 2 + 1)
        return maxOf(delay, (retryAfterMs ?: 0).coerceAtMost(MAX_RETRY_AFTER_MS))
    }

    companion object {
        /** Enough to reach any maximum, and too few to overflow. */
        private const val MAX_DOUBLINGS = 20

        private const val MAX_RETRY_AFTER_MS = 3_600_000L

        /** Reads a `Retry-After` header in seconds. The date form is not used by our servers. */
        fun retryAfterMs(header: String?): Long? =
            header
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it in 0..MAX_RETRY_AFTER_MS }
                ?.times(1_000)
    }
}
