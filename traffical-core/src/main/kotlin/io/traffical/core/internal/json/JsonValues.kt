package io.traffical.core.internal.json

import io.traffical.core.InternalTrafficalApi
import io.traffical.core.internal.isContainable
import java.util.Collections
import java.util.UUID

/**
 * Turns values the host app passes in into the closed set the SDK works with: `null`, `Boolean`,
 * `Double`, `String`, read-only `Map<String, Any?>` and read-only `List<Any?>`.
 *
 * The result is a deep copy, so the app can keep mutating its own collections. A value that has no
 * JSON counterpart, is nested too deeply, is too large, or fails while it is read, is unsupported
 * as a whole. Half of it could be worse than nothing.
 */
@InternalTrafficalApi
public object JsonValues {
    /** Returned for a value that is not supported. */
    public val UNSUPPORTED: Any = object {
        override fun toString(): String = "UNSUPPORTED"
    }

    private const val MAX_DEPTH = 32
    private const val MAX_VALUES = 10_000
    private const val MAX_STRING_LENGTH = 100_000

    /**
     * Normalizes a single value, or returns [UNSUPPORTED]. [convert] gets each value of a type that
     * is not known here, and can turn it into one that is.
     */
    public fun normalize(
        value: Any?,
        convert: (Any) -> Any? = { it },
    ): Any? =
        try {
            Normalizer(convert).normalize(value, 0)
        } catch (_: UnsupportedValueException) {
            UNSUPPORTED
        } catch (e: Throwable) {
            // From a `toString` of the app, or from a collection that another thread is changing.
            if (!isContainable(e)) throw e
            UNSUPPORTED
        }

    /**
     * Normalizes each entry on its own, so one bad value does no harm to the others. Calls
     * [onUnsupported] for an entry with an unsupported value. That returns the value to use
     * instead, or [UNSUPPORTED] to leave the entry out.
     */
    public fun normalizeMap(
        values: Map<String, Any?>?,
        convert: (Any) -> Any? = { it },
        onUnsupported: (key: String, value: Any?) -> Any? = { _, _ -> UNSUPPORTED },
    ): Map<String, Any?> {
        if (values.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, Any?>()
        var remaining = MAX_VALUES
        // Java callers can pass null keys, whatever the declared type says.
        for ((key, value) in values as Map<*, *>) {
            if (--remaining < 0) break
            if (key !is String) continue
            var normalized = normalize(value, convert)
            if (normalized === UNSUPPORTED) normalized = onUnsupported(key, value)
            if (normalized !== UNSUPPORTED) result[key] = normalized
        }
        return Collections.unmodifiableMap(result)
    }

    private class UnsupportedValueException : Exception()

    private class Normalizer(
        private val convert: (Any) -> Any?,
    ) {
        private var remaining = MAX_VALUES

        /** Returns [UNSUPPORTED] if just this value is, and throws if the whole of it has to go. */
        fun normalize(
            value: Any?,
            depth: Int,
        ): Any? {
            if (depth > MAX_DEPTH) throw UnsupportedValueException()
            return when (value) {
                null, is Boolean, is Double -> value
                is String -> limited(value)
                // Through the decimal form, so that 0.1f means 0.1 and not 0.10000000149011612.
                is Float -> value.toString().toDouble()
                is Number -> value.toDouble()
                is UInt -> value.toDouble()
                is ULong -> value.toDouble()
                is UShort -> value.toInt().toDouble()
                is UByte -> value.toInt().toDouble()
                is CharSequence, is Char, is UUID -> limited(value.toString())
                is Enum<*> -> value.name
                is Map<*, *> -> normalizeObject(value, depth)
                is Iterable<*> -> normalizeItems(value.iterator(), depth)
                else -> arrayIterator(value)?.let { normalizeItems(it, depth) } ?: normalizeUnknown(value, depth)
            }
        }

        private fun normalizeUnknown(
            value: Any,
            depth: Int,
        ): Any? {
            val converted = convert(value)
            return if (converted === value) UNSUPPORTED else normalize(converted, depth + 1)
        }

        private fun normalizeObject(
            value: Map<*, *>,
            depth: Int,
        ): Map<String, Any?> {
            val result = LinkedHashMap<String, Any?>()
            for ((key, item) in value) {
                countValue()
                val name = keyName(key) ?: continue
                val normalized = normalize(item, depth + 1)
                if (normalized !== UNSUPPORTED) result[name] = normalized
            }
            return Collections.unmodifiableMap(result)
        }

        private fun normalizeItems(
            items: Iterator<Any?>,
            depth: Int,
        ): List<Any?> {
            val result = ArrayList<Any?>()
            while (items.hasNext()) {
                countValue()
                // Keeps the position of the items around an unsupported one.
                result.add(normalize(items.next(), depth + 1).takeIf { it !== UNSUPPORTED })
            }
            return Collections.unmodifiableList(result)
        }

        private fun countValue() {
            if (--remaining < 0) throw UnsupportedValueException()
        }

        private fun limited(text: String): String = if (text.length <= MAX_STRING_LENGTH) text else throw UnsupportedValueException()

        private fun keyName(key: Any?): String? =
            when (key) {
                is CharSequence, is Number, is Boolean, is Char, is UUID -> limited(key.toString())
                is Enum<*> -> key.name
                else -> null
            }

        private fun arrayIterator(value: Any): Iterator<Any?>? =
            when (value) {
                is Array<*> -> value.iterator()
                is IntArray -> value.iterator()
                is LongArray -> value.iterator()
                is DoubleArray -> value.iterator()
                is FloatArray -> value.iterator()
                is BooleanArray -> value.iterator()
                is ShortArray -> value.iterator()
                is ByteArray -> value.iterator()
                is CharArray -> value.iterator()
                else -> null
            }
    }
}
