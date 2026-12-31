package io.traffical.android.internal.event

import io.traffical.android.internal.Backoff
import io.traffical.android.internal.Clock
import io.traffical.android.internal.ErrorReporter
import io.traffical.android.internal.StoredFile
import io.traffical.core.internal.json.JsonWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger

/**
 * Collects events, keeps them on disk, and sends them in batches.
 *
 * Everything apart from [submit] and [size] must run in [scope], whose dispatcher has to run one
 * thing at a time. That takes the place of locks.
 */
internal class EventQueue(
    private val scope: CoroutineScope,
    private val sender: EventSender,
    private val file: StoredFile,
    private val clock: Clock,
    private val errors: ErrorReporter,
    private val batchSize: Int,
    private val flushIntervalMs: Long,
    /** If not, what an earlier run left behind stays where it is. */
    private val isEnabled: Boolean = true,
    private val backoff: Backoff = Backoff(RETRY_BASE_MS, RETRY_MAX_MS),
) {
    private val events = ArrayDeque<QueuedEvent>()
    private var totalSize = 0

    /** `null` if there is no place to store events. */
    private var log: EventLog? = null

    private val isLoaded = CompletableDeferred<Unit>()
    private val sending = Mutex()
    private var timer: Job? = null
    private var isStarted = false

    private val requestSize = RequestSize(MAX_EVENTS_PER_REQUEST)

    /** The events of the request that is under way. */
    private var inFlight: Set<QueuedEvent> = emptySet()

    /** Events that the server took. */
    private var deliveries = 0

    /** Failures in a row, and ever. */
    private var failures = 0
    private var allFailures = 0

    /** When the last request failed because there was no network, or a bad one. */
    private var offlineAt: Long? = null

    /** Not before this time, on the elapsed clock, unless asked explicitly. */
    private var retryAt = 0L

    /** Until when nothing is sent because the server refused the API key, on the elapsed clock. */
    private var refusedUntil = 0L

    /** How many events were passed to [submit], and how many of those are dealt with. */
    private val submitted = AtomicInteger()
    private val processed = AtomicInteger()
    private val queued = AtomicInteger()
    val dropped = AtomicInteger()

    val size: Int get() = queued.get() + submitted.get() - processed.get()

    /** Reads what an earlier run left behind. Events that were submitted before are added after it. */
    fun load() {
        try {
            if (!isEnabled) return
            errors.contain(STORAGE) { log = EventLog.open(file, owner = this) }
            adoptOrphans()
        } finally {
            isLoaded.complete(Unit)
        }
        startTimer()
    }

    /** From now on, events are sent. Until then, they are only collected. */
    fun start() {
        isStarted = true
        startTimer()
    }

    /**
     * Adds an event. [build] runs in the background, and can return `null` for no event. Safe to
     * call on any thread, and never blocks.
     *
     * @param awaited something to wait for before [build]
     */
    fun submit(
        awaited: Job? = null,
        build: () -> Map<String, Any?>?,
    ) {
        if (submitted.get() - processed.get() >= MAX_PENDING) return drop(1, "too many at once")
        submitted.incrementAndGet()
        scope
            .launch {
                isLoaded.await()
                awaited?.join()
                errors.contain("events") { build()?.let(::enqueue) }
            }.invokeOnCompletion { cancellation ->
                if (cancellation != null) drop(1, "the client was closed at the same moment")
                processed.incrementAndGet()
            }
    }

    /** Waits until all events that were submitted before are in the queue. Whatever they wait for must be done. */
    suspend fun awaitSubmitted() {
        isLoaded.await()
        val target = submitted.get()
        while (processed.get() < target) yield()
    }

    /**
     * Sends everything that is queued. If that is happening already, waits for it, and then sends
     * the rest.
     *
     * @param isUrgent also if an earlier failure asks for some patience
     */
    suspend fun flush(isUrgent: Boolean) {
        isLoaded.await()
        val failuresBefore = allFailures
        sending.withLock {
            timer?.cancel()
            if (isUrgent) forgetRefusal()
            // If it failed while this call was waiting for its turn, there is no point in trying again.
            if (allFailures == failuresBefore) sendAll(isUrgent)
            startTimer()
        }
    }

    /** Call when the device gets a network. Only matters if the lack of one made sending fail. */
    fun onNetworkAvailable() {
        // A bad connection comes and goes all the time.
        retryAt = minOf(retryAt, (offlineAt ?: return) + NETWORK_RETRY_MS)
        timer?.cancel()
        timer = null
        startTimer()
    }

    /** Call on every return to the foreground. Someone may have fixed the key on the server. */
    fun onForeground() {
        forgetRefusal()
        // The timer may wait for the end of the refusal.
        timer?.cancel()
        timer = null
        startTimer()
    }

    private fun forgetRefusal() {
        if (refusedUntil != FOREVER) refusedUntil = 0
    }

    /** What could not be sent stays on disk for the next client. */
    fun close() {
        errors.contain(STORAGE) { log?.let { EventLog.close(it, owner = this) } }
    }

    /** Takes over events from an earlier run, or from a client that was closed since. */
    private fun adoptOrphans() {
        val found = errors.contain(STORAGE, fallback = { emptyList() }) { log?.takeOrphans(this).orEmpty() }
        if (found.isEmpty()) return
        val later = events.toList()
        events.clear()
        totalSize = 0
        (found + later).forEach(::add)
    }

    private fun enqueue(event: Map<String, Any?>) {
        if (refusedUntil == FOREVER) return drop(1, "the server refuses the API key")
        val json = serialize(event) ?: return drop(1, "larger than $MAX_EVENT_SIZE characters")
        val item = QueuedEvent(json, clock.nowMs(), isDecision = event["type"] == "decision")
        // To disk first: the more an event has to do with a crash, the more it matters.
        errors.contain(STORAGE) { log?.append(this, item) }
        add(item)
        if (events.size >= batchSize && isStarted && clock.elapsedMs() >= maxOf(retryAt, refusedUntil) && !sending.isLocked) {
            scope.launch { flush(isUrgent = false) }
        } else {
            startTimer()
        }
    }

    /**
     * If an event is too large, leaves out what analysis can do without. Dropping it would hit some
     * allocations more than others: the values of one of them may be what makes it large.
     */
    private fun serialize(event: Map<String, Any?>): String? {
        JsonWriter.writeOrNull(event, MAX_EVENT_SIZE)?.let { return it }
        val smaller = LinkedHashMap(event)
        smaller.remove("requestedParameters")
        smaller.remove("attribution")
        if ("assignments" in smaller) smaller["assignments"] = emptyMap<String, Any?>()
        return JsonWriter.writeOrNull(smaller, MAX_EVENT_SIZE)
    }

    private fun add(event: QueuedEvent) {
        events.addLast(event)
        totalSize += event.size
        val excess = ArrayList<QueuedEvent>()
        while (events.size > MAX_EVENTS || totalSize > MAX_TOTAL_SIZE) {
            // There can be any number of decisions, and later ones say much the same. A purchase is lost for good.
            val gone = events.firstOrNull { it.isDecision && it !in inFlight } ?: events.firstOrNull { it !in inFlight } ?: break
            events.remove(gone)
            totalSize -= gone.size
            excess += gone
        }
        queued.set(events.size)
        if (excess.isEmpty()) return
        log?.forget(this, excess)
        drop(excess.size, "the queue is full")
    }

    private fun startTimer() {
        if (events.isEmpty() || timer?.isActive == true || !isStarted || refusedUntil == FOREVER) return
        val waitMs = maxOf(maxOf(retryAt, refusedUntil) - clock.elapsedMs(), if (failures == 0) flushIntervalMs else 0)
        timer =
            scope.launch {
                delay(waitMs)
                // In a coroutine of its own, because a flush cancels the timer.
                scope.launch { flush(isUrgent = false) }
            }
    }

    private suspend fun sendAll(isUrgent: Boolean) {
        adoptOrphans()
        dropExpired()
        while (events.isNotEmpty() && clock.elapsedMs() >= refusedUntil) {
            if (!isUrgent && clock.elapsedMs() < retryAt) return
            if (!sendBatch()) return
        }
    }

    /** Returns `false` if it makes no sense to go on right now. */
    private suspend fun sendBatch(): Boolean {
        val batch = nextBatch()
        inFlight = batch.toHashSet()
        val result =
            try {
                sender.send(batch)
            } finally {
                inFlight = emptySet()
            }
        when (result) {
            is SendResult.Delivered -> {
                failures = 0
                offlineAt = null
                retryAt = 0
                deliveries += batch.size
                remove(batch)
                if (events.isEmpty()) requestSize.reset() else requestSize.onDelivered(batch.size)
                if (result.refused > 0) drop(result.refused, "refused by the server: ${result.reason}")
            }
            is SendResult.TooLarge -> {
                requestSize.onTooLarge(batch.size)
                if (batch.size == 1) {
                    remove(batch)
                    drop(1, "too large for the server")
                }
            }
            is SendResult.Refused -> {
                remove(batch)
                drop(batch.size, "refused by the server")
                errors.report("events", result.error)
            }
            is SendResult.TryLater -> {
                val now = clock.elapsedMs()
                failures++
                allFailures++
                offlineAt = now.takeIf { result.reason == SendResult.Reason.NO_ANSWER || result.reason == SendResult.Reason.TIMEOUT }
                retryAt = now + backoff.delayMs(failures, result.retryAfterMs)
                errors.report("events", result.error)
                when (result.reason) {
                    SendResult.Reason.TIMEOUT -> requestSize.onTimeout(batch.size)
                    SendResult.Reason.SERVER_ERROR -> onServerError(batch)
                    SendResult.Reason.NO_ANSWER, SendResult.Reason.UNAVAILABLE -> Unit
                }
                return false
            }
            is SendResult.Unauthorized -> {
                // The events stay on disk. The next start tries again, maybe with a valid key.
                allFailures++
                refusedUntil = if (result.isPermanent) FOREVER else clock.elapsedMs() + REFUSAL_RETRY_MS
                errors.report("events", result.error)
                return false
            }
        }
        return true
    }

    /** Maybe it only fails on one of them. */
    private fun onServerError(batch: List<QueuedEvent>) {
        requestSize.onServerError(batch.size)
        if (batch.size == 1) return postpone(batch.single())
        // That one must not hold up all others, which is what it would do at the front: users with
        // short sessions would never get past it.
        moveToEnd(batch.take(batch.size / 2))
    }

    private fun moveToEnd(moved: List<QueuedEvent>) {
        events.removeAll(moved.toHashSet())
        events.addAll(moved)
    }

    /**
     * It is this event, or the server fails on everything. To find out, the others go first, one by
     * one: in a larger request, this one could fail them again, and nothing would ever get through.
     */
    private fun postpone(event: QueuedEvent) {
        if (deliveries > event.deliveriesBefore) {
            event.failures++
            event.deliveriesBefore = deliveries
        }
        if (event.failures >= MAX_FAILURES) {
            remove(listOf(event))
            drop(1, "the server fails on them")
        } else {
            moveToEnd(listOf(event))
        }
    }

    private fun nextBatch(): List<QueuedEvent> {
        var size = 0
        val fitting = events.take(requestSize.current).takeWhile { event ->
            (size + event.size <= MAX_REQUEST_SIZE).also {
                size +=
                    event.size
            }
        }
        return fitting.ifEmpty { listOf(events.first()) }
    }

    private fun dropExpired() {
        val now = clock.nowMs()
        // A device that starts without the right time says 1970. Such events are not old.
        val expired = events.filter { it.queuedAt > EARLIEST_REAL_TIME && now - it.queuedAt >= MAX_AGE_MS }
        if (expired.isEmpty()) return
        remove(expired)
        drop(expired.size, "older than 7 days")
    }

    private fun remove(gone: List<QueuedEvent>) {
        // By identity: the queue can have grown and overflowed while a request was under way.
        val set = gone.toHashSet()
        events.removeAll { it in set }
        totalSize = events.sumOf { it.size }
        queued.set(events.size)
        errors.contain(STORAGE) { log?.remove(this, gone) }
    }

    private fun drop(
        count: Int,
        reason: String,
    ) {
        dropped.addAndGet(count)
        errors.warnOnce("Events were dropped: $reason")
    }

    companion object {
        const val MAX_EVENTS = 1_000
        const val MAX_TOTAL_SIZE = 5_000_000
        private const val MAX_EVENT_SIZE = 64_000
        private const val MAX_EVENTS_PER_REQUEST = 100
        private const val MAX_REQUEST_SIZE = 500_000
        private const val MAX_AGE_MS = 7 * 86_400_000L
        private const val EARLIEST_REAL_TIME = 1_700_000_000_000L

        /**
         * After this many failures with an event, it is given up. See [QueuedEvent.failures]. With
         * fewer, a server that fails at random for a while would cost some events.
         */
        private const val MAX_FAILURES = 5

        /** Events that the background thread has not got to yet. */
        private const val MAX_PENDING = 5_000

        private const val RETRY_BASE_MS = 2_000L
        private const val RETRY_MAX_MS = 300_000L
        private const val NETWORK_RETRY_MS = 5_000L

        private const val FOREVER = Long.MAX_VALUE

        /** Someone may have fixed the key on the server. Not every app gets to the foreground again: a kiosk never leaves it. */
        private const val REFUSAL_RETRY_MS = 3_600_000L

        private const val STORAGE = "events.storage"
    }
}
