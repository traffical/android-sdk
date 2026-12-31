package io.traffical.android.internal

import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import java.io.IOException

/**
 * Remembers which exposures were tracked, for one session.
 *
 * It is kept on disk because Android stops apps in the background all the time. Without that, a
 * user who switches between two apps would count as exposed again on every return.
 */
internal class SeenExposures(
    private val file: StoredFile,
    private val ttlMs: Long,
    private val clock: Clock,
) {
    private val seenAt = BoundedCache<String, Long>(MAX_ENTRIES)

    @Volatile
    private var hasUnsavedChanges = false

    /** `true` the first time a key is passed within the session. */
    fun markIfNew(key: String): Boolean {
        val now = clock.nowMs()
        return seenAt.withEntries { entries ->
            val isSeen = entries[key]?.let { isCurrent(it, now) } ?: false
            if (!isSeen) {
                entries[key] = now
                hasUnsavedChanges = true
            }
            !isSeen
        }
    }

    /** Starts a new session. */
    fun clear() =
        seenAt.withEntries { entries ->
            hasUnsavedChanges = true
            entries.clear()
        }

    /** Blocks. A damaged file counts as empty. */
    fun load() {
        val stored = file.read()?.let { JsonReader.parse(it.decodeToString()) } as? Map<*, *> ?: return
        val now = clock.nowMs()
        seenAt.withEntries { entries ->
            for ((key, value) in stored) {
                val time = (value as? Double)?.toLong() ?: continue
                if (key is String && key !in entries && isCurrent(time, now)) entries[key] = time
            }
        }
    }

    /** Blocks. */
    fun save() {
        if (!hasUnsavedChanges) return
        hasUnsavedChanges = false
        val now = clock.nowMs()
        val content = seenAt.withEntries { entries -> entries.filterValues { isCurrent(it, now) } }
        try {
            file.write(JsonWriter.write(content).toByteArray())
        } catch (e: IOException) {
            hasUnsavedChanges = true
            throw e
        }
    }

    /** A time in the future means the user has changed the clock. */
    private fun isCurrent(
        time: Long,
        now: Long,
    ): Boolean = now - time in 0 until ttlMs

    private companion object {
        const val MAX_ENTRIES = 1_000
    }
}
