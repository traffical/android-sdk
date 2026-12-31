package io.traffical.android.internal

/** A thread-safe map that forgets the entry that has not been used for the longest time. */
internal class BoundedCache<K : Any, V : Any>(
    private val maxSize: Int,
) {
    private val entries =
        object : LinkedHashMap<K, V>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > maxSize
        }

    @Synchronized
    fun get(key: K): V? = entries[key]

    /** Returns the previous value. */
    @Synchronized
    fun put(
        key: K,
        value: V,
    ): V? = entries.put(key, value)

    /** Runs [block] on the entries, least recently used first, while no one else can change them. */
    @Synchronized
    fun <T> withEntries(block: (MutableMap<K, V>) -> T): T = block(entries)

    private companion object {
        const val INITIAL_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
    }
}
