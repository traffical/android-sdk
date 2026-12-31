package io.traffical.android.internal.event

import io.traffical.android.internal.StoredFile
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonSyntaxException
import java.io.FileOutputStream
import java.io.IOException

/** An event that waits to be sent, serialized. */
internal class QueuedEvent(
    val json: String,
    /** Wall-clock time. */
    val queuedAt: Long,
    val isDecision: Boolean,
) {
    /** In bytes. */
    val size: Int = json.toByteArray().size

    /**
     * How often the server failed on a request that had only this event in it. Failures in a row
     * count as one: they say something about the event only if the server takes others in between.
     */
    var failures = 0

    /** How many events the server had taken at the last one of them. */
    var deliveriesBefore = 0
}

/**
 * The waiting events on disk, so that a crash or the system stopping the app loses none.
 *
 * One event per line: the time it was queued, a space, and its JSON, which never has a line break.
 * Appending is all it takes to add one, and that survives a crash of the process right after.
 *
 * All clients of a process that use the same file share one log, because an app can have two of them
 * for a moment, or for good. Each event belongs to one client, or to nobody once that is closed.
 *
 * All functions can be called on any thread. They block, and throw [IOException].
 */
internal class EventLog private constructor(
    private val file: StoredFile,
) {
    private var output: FileOutputStream? = null

    /** The events of each client. */
    private val events = LinkedHashMap<Any, ArrayList<QueuedEvent>>()

    /** What an earlier run or a closed client left behind. */
    private var orphans: List<QueuedEvent> = emptyList()

    /** Whether [orphans] has what was in the file at the start. Nothing is written to the file before that. */
    private var isRead = false

    /** Size of the file. It has more than the waiting events, until the next [write]. */
    private var size = 0L

    /** The [size] at which the file is written anew. */
    private var maxSize = MAX_SIZE.toLong()

    /** The file may end in the middle of a line. */
    private var isCutOff = false

    /** The file has events that were dropped since. */
    private var isOutdated = false

    /** The file has events that were sent since, because writing it failed. */
    private var hasSentEvents = false

    /** Events that the file lacks, because writing them failed. */
    private val unwritten = LinkedHashSet<QueuedEvent>()

    /** Returns the events that belong to nobody. They belong to [owner] from now on. */
    @Synchronized
    fun takeOrphans(owner: Any): List<QueuedEvent> {
        ensureRead()
        val taken = orphans
        orphans = emptyList()
        eventsOf(owner).addAll(0, taken)
        return taken
    }

    /** Adds [event] to those of [owner]. */
    @Synchronized
    fun append(
        owner: Any,
        event: QueuedEvent,
    ) {
        eventsOf(owner).add(event)
        unwritten.add(event)
        // Events that are only in the file must not get lost, so it has to be readable first.
        ensureRead()
        if (size >= maxSize) return write()
        try {
            // One by one, so that none can end up in the file twice.
            for (next in unwritten.toList()) {
                appendLine(next)
                unwritten.remove(next)
            }
        } catch (e: IOException) {
            // Such as a full disk. The next attempt opens the file again.
            closeOutput()
            throw e
        }
        if (hasSentEvents) write()
    }

    private fun appendLine(event: QueuedEvent) {
        val content = ((if (isCutOff) "\n" else "") + line(event)).toByteArray()
        isCutOff = true
        (output ?: file.openForAppending().also { output = it }).write(content)
        isCutOff = false
        size += content.size
    }

    /** Removes [sent] from the events of [owner], and from the file. */
    @Synchronized
    fun remove(
        owner: Any,
        sent: Collection<QueuedEvent>,
    ) {
        forget(owner, sent)
        hasSentEvents = true
        write()
    }

    /** Like [remove], but leaves them in the file for now. Costs next to nothing. */
    @Synchronized
    fun forget(
        owner: Any,
        dropped: Collection<QueuedEvent>,
    ) {
        val gone = dropped.toHashSet()
        eventsOf(owner).removeAll(gone)
        unwritten.removeAll(gone)
        isOutdated = true
    }

    private fun eventsOf(owner: Any): MutableList<QueuedEvent> = events.getOrPut(owner) { ArrayList() }

    private fun leave(owner: Any) {
        try {
            if (isOutdated || unwritten.isNotEmpty()) write()
        } finally {
            orphans = orphans + events[owner].orEmpty()
            events.remove(owner)
            if (events.isEmpty()) closeOutput()
        }
    }

    private fun ensureRead() {
        if (isRead) return
        orphans = read() + orphans
        isRead = true
    }

    private fun read(): List<QueuedEvent> {
        val content = file.readEnd(MAX_SIZE) ?: ByteArray(0)
        size = file.file.length()
        isCutOff = content.isNotEmpty() && content.last() != '\n'.code.toByte()
        // Line by line, because all of it in one string would take several times the memory.
        return content.inputStream().bufferedReader().useLines { it.mapNotNull(::parseLine).toList() }
    }

    private fun write() {
        // See `append`.
        ensureRead()
        val waiting = orphans + events.values.flatten()
        closeOutput()
        val content = waiting.joinToString("", transform = ::line).toByteArray()
        isCutOff = true
        try {
            if (waiting.isEmpty()) file.delete() else file.write(content)
        } catch (_: IOException) {
            // No space for a second file, or no permission to create one. In place then: what was
            // sent already must not be sent again on the next start.
            file.overwrite(content)
        }
        size = content.size.toLong()
        maxSize = maxOf(MAX_SIZE.toLong(), 2 * size)
        isCutOff = false
        isOutdated = false
        hasSentEvents = false
        unwritten.clear()
    }

    private fun closeOutput() {
        try {
            output?.close()
        } catch (_: IOException) {
            // Every event was written on its own. There is nothing left to flush.
        }
        output = null
    }

    private fun line(event: QueuedEvent): String = "${event.queuedAt} ${event.json}\n"

    private fun parseLine(line: String): QueuedEvent? {
        val queuedAt = line.substringBefore(' ').toLongOrNull() ?: return null
        val json = line.substringAfter(' ')
        val event =
            try {
                JsonReader.parse(json) as? Map<*, *>
            } catch (_: JsonSyntaxException) {
                null
            }
        // One broken event would make the server refuse all of the request it is in.
        return event?.let { QueuedEvent(json, queuedAt, isDecision = it["type"] == "decision") }
    }

    companion object {
        /** Twice what a queue holds. Beyond that, most of it is events that were sent or dropped. */
        private const val MAX_SIZE = 2 * EventQueue.MAX_TOTAL_SIZE

        private val logs = HashMap<String, EventLog>()

        /** Joins [owner] to the log for [file]. */
        fun open(
            file: StoredFile,
            owner: Any,
        ): EventLog =
            synchronized(logs) {
                val log = logs.getOrPut(file.file.path) { EventLog(file) }
                synchronized(log) { log.eventsOf(owner) }
                log
            }

        /** Leaves the events of [owner] in [log] to the next client. */
        fun close(
            log: EventLog,
            owner: Any,
        ) = synchronized(logs) {
            synchronized(log) {
                try {
                    log.leave(owner)
                } finally {
                    if (log.events.isEmpty()) logs.remove(log.file.file.path)
                }
            }
        }
    }
}
