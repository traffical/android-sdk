package io.traffical.core.internal.json

import io.traffical.core.InternalTrafficalApi
import io.traffical.core.internal.number.ecmaScriptString

/**
 * Serializes the values that [JsonReader] and [JsonValues] produce, and `Int` and `Long`.
 *
 * NaN and the infinities become `null`, exactly as JavaScript's `JSON.stringify` writes them, and so
 * does a value of any other type. Collections from the app must go through [JsonValues] first.
 */
@InternalTrafficalApi
public class JsonWriter private constructor(
    private val maxLength: Int,
) {
    private val out = StringBuilder()

    private fun append(
        value: Any?,
        depth: Int,
    ) {
        when {
            // Too long already, so the result will not be used.
            out.length > maxLength -> return
            value == null || depth > MAX_DEPTH -> out.append("null")
            value is String -> appendString(value)
            value is Boolean -> out.append(value.toString())
            value is Double -> appendDouble(value)
            value is Int || value is Long -> out.append(value.toString())
            value is Map<*, *> -> appendObject(value, depth)
            value is List<*> -> appendArray(value, depth)
            else -> out.append("null")
        }
    }

    private fun appendDouble(value: Double) {
        out.append(if (value.isNaN() || value.isInfinite()) "null" else ecmaScriptString(value))
    }

    private fun appendObject(
        value: Map<*, *>,
        depth: Int,
    ) {
        out.append('{')
        var first = true
        for ((key, item) in value) {
            if (key !is String) continue
            if (!first) out.append(',')
            first = false
            appendString(key)
            out.append(':')
            append(item, depth + 1)
        }
        out.append('}')
    }

    private fun appendArray(
        value: List<*>,
        depth: Int,
    ) {
        out.append('[')
        var first = true
        for (item in value) {
            if (!first) out.append(',')
            first = false
            append(item, depth + 1)
        }
        out.append(']')
    }

    private fun appendString(value: String) {
        out.append('"')
        for (index in value.indices) {
            when (val char = value[index]) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (char < ' ' || isLoneSurrogate(value, index)) appendEscape(char) else out.append(char)
            }
        }
        out.append('"')
    }

    /** Lone surrogates have no UTF-8 encoding, so they are escaped, as `JSON.stringify` does. */
    private fun isLoneSurrogate(
        value: String,
        index: Int,
    ): Boolean {
        val char = value[index]
        return when {
            char.isHighSurrogate() -> index + 1 >= value.length || !value[index + 1].isLowSurrogate()
            char.isLowSurrogate() -> index == 0 || !value[index - 1].isHighSurrogate()
            else -> false
        }
    }

    private fun appendEscape(char: Char) {
        out.append("\\u")
        for (shift in intArrayOf(12, 8, 4, 0)) out.append(HEX_DIGITS[(char.code shr shift) and 0xF])
    }

    public companion object {
        private const val MAX_DEPTH = 256
        private const val HEX_DIGITS = "0123456789abcdef"

        public fun write(value: Any?): String = checkNotNull(writeOrNull(value, Int.MAX_VALUE))

        /** Returns `null` if the result is longer than [maxLength] characters. */
        public fun writeOrNull(
            value: Any?,
            maxLength: Int,
        ): String? {
            val writer = JsonWriter(maxLength)
            writer.append(value, 0)
            return if (writer.out.length > maxLength) null else writer.out.toString()
        }
    }
}
