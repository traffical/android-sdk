package io.traffical.android.internal.event

/**
 * How many events go into one request. Fewer after a failure, and more again as requests get
 * through.
 *
 * A timeout says little by itself: the connection can be too slow for that many events, or it was
 * gone for a moment. So a larger size is always tried again, but if it keeps timing out, less and
 * less often.
 */
internal class RequestSize(
    private val max: Int,
) {
    var current = max
        private set

    /** The server refused more than this. */
    private var limit = max

    /** How many requests have to get through before a larger one is tried. */
    private var patience = 1
    private var delivered = 0

    /** Whether nothing of the [current] size got through yet. */
    private var isTrial = false

    /** Call when nothing is left to send. */
    fun reset() {
        current = max
        limit = max
        patience = 1
        delivered = 0
        isTrial = false
    }

    fun onDelivered(size: Int) {
        // There was not more to send. That says nothing about the current size.
        if (size < current) return
        if (isTrial) patience = 1
        isTrial = false
        if (current == limit || ++delivered < patience) return
        delivered = 0
        current = minOf(2 * current, limit)
        isTrial = true
    }

    fun onTimeout(size: Int) {
        if (isTrial) patience = minOf(2 * patience, MAX_PATIENCE)
        shrink(size)
    }

    /** The server failed, maybe on one of the events. */
    fun onServerError(size: Int) = shrink(size)

    /** It would be too large again, so there is no point in trying that many again. */
    fun onTooLarge(size: Int) {
        shrink(size)
        // One event that is too large says nothing about the others.
        limit = if (size == 1) max else current
    }

    private fun shrink(size: Int) {
        current = maxOf(size / 2, 1)
        isTrial = false
    }

    private companion object {
        const val MAX_PATIENCE = 8
    }
}
