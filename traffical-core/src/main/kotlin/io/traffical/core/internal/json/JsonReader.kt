package io.traffical.core.internal.json

import io.traffical.core.InternalTrafficalApi
import java.util.Collections

/** Thrown by [JsonReader] for any input that is not a complete, valid JSON document. */
@InternalTrafficalApi
public class JsonSyntaxException(
    message: String,
) : Exception(message)

/**
 * A strict JSON parser (RFC 8259) that produces plain Kotlin values.
 *
 * Objects become `Map<String, Any?>`, arrays `List<Any?>`, and every number a `Double`. That last
 * part is the reason it exists: the unit-key and targeting rules are defined on IEEE doubles, and
 * the platform parsers return a mix of `Int`, `Long` and `Double`.
 *
 * A literal outside the double range, such as `1e400`, parses to an infinity. Callers decide what
 * to do with it. Maps and lists are read-only.
 */
@InternalTrafficalApi
public class JsonReader private constructor(
    private val text: String,
    private var remainingValues: Int,
) {
    private var position = 0

    private fun parseDocument(): Any? {
        skipWhitespace()
        val value = parseValue(0)
        skipWhitespace()
        if (position != text.length) fail("unexpected trailing content")
        return value
    }

    private fun parseValue(depth: Int): Any? {
        if (depth > MAX_DEPTH) fail("nested too deeply")
        if (--remainingValues < 0) fail("too many values")
        if (position >= text.length) fail("unexpected end of input")
        return when (val char = text[position]) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            else -> if (char == '-' || char in '0'..'9') parseNumber() else fail("unexpected character")
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        position++
        skipWhitespace()
        if (peek() == '}') {
            position++
            return emptyMap()
        }
        val result = LinkedHashMap<String, Any?>()
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected an object key")
            val key = parseString()
            skipWhitespace()
            if (peek() != ':') fail("expected ':'")
            position++
            skipWhitespace()
            result[key] = parseValue(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> position++
                '}' -> {
                    position++
                    return Collections.unmodifiableMap(result)
                }
                else -> fail("expected ',' or '}'")
            }
        }
    }

    private fun parseArray(depth: Int): List<Any?> {
        position++
        skipWhitespace()
        if (peek() == ']') {
            position++
            return emptyList()
        }
        val result = ArrayList<Any?>()
        while (true) {
            skipWhitespace()
            result.add(parseValue(depth + 1))
            skipWhitespace()
            when (peek()) {
                ',' -> position++
                ']' -> {
                    position++
                    return Collections.unmodifiableList(result)
                }
                else -> fail("expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        val start = ++position
        while (true) {
            if (position >= text.length) fail("unterminated string")
            val char = text[position]
            if (char == '"') return text.substring(start, position++)
            if (char == '\\') return parseEscapedString(start)
            if (char < ' ') fail("unescaped control character in string")
            position++
        }
    }

    private fun parseEscapedString(start: Int): String {
        val builder = StringBuilder(text.length.coerceAtMost(position - start + ESCAPE_SLACK))
        builder.append(text, start, position)
        while (true) {
            if (position >= text.length) fail("unterminated string")
            val char = text[position++]
            when {
                char == '"' -> return builder.toString()
                char == '\\' -> builder.append(parseEscape())
                char < ' ' -> fail("unescaped control character in string")
                else -> builder.append(char)
            }
        }
    }

    private fun parseEscape(): Char {
        if (position >= text.length) fail("unterminated escape")
        return when (text[position++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> parseUnicodeEscape()
            else -> fail("invalid escape")
        }
    }

    private fun parseUnicodeEscape(): Char {
        if (position + UNICODE_ESCAPE_LENGTH > text.length) fail("truncated unicode escape")
        var code = 0
        repeat(UNICODE_ESCAPE_LENGTH) {
            val digit =
                when (val char = text[position++]) {
                    in '0'..'9' -> char - '0'
                    in 'a'..'f' -> char - 'a' + HEX_LETTER_OFFSET
                    in 'A'..'F' -> char - 'A' + HEX_LETTER_OFFSET
                    else -> fail("invalid unicode escape")
                }
            code = code * HEX_RADIX + digit
        }
        return code.toChar()
    }

    private fun parseNumber(): Double {
        val start = position
        if (peek() == '-') position++
        when (peek()) {
            '0' -> position++
            in '1'..'9' -> skipDigits()
            else -> fail("invalid number")
        }
        if (peek() == '.') {
            position++
            if (peek() !in '0'..'9') fail("invalid number")
            skipDigits()
        }
        if (peek() == 'e' || peek() == 'E') {
            position++
            if (peek() == '+' || peek() == '-') position++
            if (peek() !in '0'..'9') fail("invalid number")
            skipDigits()
        }
        return text.substring(start, position).toDouble()
    }

    private fun skipDigits() {
        while (peek() in '0'..'9') position++
    }

    private fun <T> parseLiteral(
        literal: String,
        value: T,
    ): T {
        if (!text.startsWith(literal, position)) fail("unexpected character")
        position += literal.length
        return value
    }

    private fun skipWhitespace() {
        while (position < text.length) {
            val char = text[position]
            if (char != ' ' && char != '\n' && char != '\r' && char != '\t') return
            position++
        }
    }

    /** The current character, or NUL at the end of input. NUL never starts a valid token. */
    private fun peek(): Char = if (position < text.length) text[position] else '\u0000'

    private fun fail(reason: String): Nothing = throw JsonSyntaxException("$reason at offset $position")

    public companion object {
        private const val MAX_DEPTH = 256
        private const val ESCAPE_SLACK = 32
        private const val UNICODE_ESCAPE_LENGTH = 4
        private const val HEX_RADIX = 16
        private const val HEX_LETTER_OFFSET = 10

        /** @throws JsonSyntaxException if [text] is not a valid JSON document, or has more than [maxValues] values. */
        public fun parse(
            text: String,
            maxValues: Int = Int.MAX_VALUE,
        ): Any? = JsonReader(text.removePrefix("\uFEFF"), maxValues).parseDocument()
    }
}
