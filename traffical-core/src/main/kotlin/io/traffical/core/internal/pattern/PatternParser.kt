package io.traffical.core.internal.pattern

internal sealed class Expression {
    /** Matches one character. */
    class OneOf(
        val chars: CharSet,
    ) : Expression()

    /** Matches a position and no text. */
    class Assertion(
        val holds: (text: String, position: Int) -> Boolean,
    ) : Expression()

    class Sequence(
        val items: List<Expression>,
    ) : Expression()

    class Alternatives(
        val items: List<Expression>,
    ) : Expression()

    /** [max] is `null` if there is none. */
    class Repeat(
        val item: Expression,
        val min: Int,
        val max: Int?,
    ) : Expression()
}

/** A set of characters: pairs of the first and the last one of a range, sorted and not overlapping. */
internal class CharSet private constructor(
    private val bounds: CharArray,
) {
    operator fun contains(char: Char): Boolean {
        for (index in bounds.indices step 2) {
            if (char < bounds[index]) return false
            if (char <= bounds[index + 1]) return true
        }
        return false
    }

    /** The character in the set, if there is exactly one. */
    fun singleOrNull(): Char? = if (bounds.size == 2 && bounds[0] == bounds[1]) bounds[0] else null

    private val ranges: List<CharRange> get() = (bounds.indices step 2).map { bounds[it]..bounds[it + 1] }

    operator fun plus(other: CharSet): CharSet = of(ranges + other.ranges)

    operator fun not(): CharSet {
        val gaps = ArrayList<CharRange>()
        var start = 0
        for (range in ranges) {
            if (range.first.code > start) gaps.add(start.toChar()..range.first - 1)
            start = range.last.code + 1
        }
        if (start <= Char.MAX_VALUE.code) gaps.add(start.toChar()..Char.MAX_VALUE)
        return of(gaps)
    }

    companion object {
        fun of(vararg ranges: CharRange): CharSet = of(ranges.asList())

        fun of(ranges: List<CharRange>): CharSet {
            val merged = ArrayList<CharRange>()
            for (range in ranges.sortedBy { it.first }) {
                val last = merged.lastOrNull()
                if (last != null && range.first.code <= last.last.code + 1) {
                    merged[merged.size - 1] = last.first..maxOf(last.last, range.last)
                } else {
                    merged.add(range)
                }
            }
            return CharSet(merged.flatMap { listOf(it.first, it.last) }.toCharArray())
        }

        val DIGIT = of('0'..'9')
        val WORD = of('a'..'z', 'A'..'Z', '0'..'9', '_'..'_')
        private val LINE_BREAK = of('\n'..'\n', '\r'..'\r', '\u2028'..'\u2029')

        /** What JavaScript calls white space. */
        val SPACE =
            LINE_BREAK +
                of(
                    '\t'..'\r',
                    ' '..' ',
                    '\u00A0'..'\u00A0',
                    '\u1680'..'\u1680',
                    '\u2000'..'\u200A',
                    '\u202F'..'\u202F',
                    '\u205F'..'\u205F',
                    '\u3000'..'\u3000',
                    '\uFEFF'..'\uFEFF',
                )

        val ANY_IN_LINE = !LINE_BREAK
    }
}

/**
 * Reads the syntax that [LinearPattern] covers. Throws [UnsupportedPatternException] for anything
 * else. Where Java and JavaScript differ, JavaScript counts, because that is what most Traffical
 * SDKs and the dashboard use.
 */
internal class PatternParser(
    private val source: String,
) {
    private var position = 0

    fun parse(): Expression {
        val result = parseAlternatives(0)
        if (position < source.length) unsupported()
        return result
    }

    private fun parseAlternatives(depth: Int): Expression {
        if (depth > MAX_DEPTH) unsupported()
        val items = arrayListOf(parseSequence(depth))
        while (skip('|')) items.add(parseSequence(depth))
        return Expression.Alternatives(items)
    }

    private fun parseSequence(depth: Int): Expression {
        val items = ArrayList<Expression>()
        while (position < source.length && source[position] != '|' && source[position] != ')') items.add(parseItem(depth))
        return Expression.Sequence(items)
    }

    private fun parseItem(depth: Int): Expression {
        val item = parseAtom(depth)
        val (min, max) = parseQuantifier() ?: return item
        if (item is Expression.Assertion) unsupported()
        // Whether a quantifier is lazy decides what is matched, not whether anything is.
        skip('?')
        // `a++` is possessive in Java, and `a**` is an error.
        if (parseQuantifier() != null) unsupported()
        return Expression.Repeat(item, min, max)
    }

    private fun parseAtom(depth: Int): Expression =
        when (val char = source[position++]) {
            '(' -> {
                parseGroupStart()
                parseAlternatives(depth + 1).also { if (!skip(')')) unsupported() }
            }
            '[' -> Expression.OneOf(parseClass())
            '.' -> Expression.OneOf(CharSet.ANY_IN_LINE)
            '^' -> Expression.Assertion { _, position -> position == 0 }
            '$' -> Expression.Assertion { text, position -> position == text.length }
            '\\' ->
                when {
                    skip('b') -> Expression.Assertion(::isWordBoundary)
                    skip('B') -> Expression.Assertion { text, position -> !isWordBoundary(text, position) }
                    else -> Expression.OneOf(parseEscape())
                }
            '*', '+', '?' -> unsupported()
            // A count with nothing to repeat. Any other brace is just a brace.
            '{' -> if (countAt(position - 1) != null) unsupported() else literal(char)
            else -> literal(char)
        }

    private fun literal(char: Char): Expression = Expression.OneOf(CharSet.of(char..char))

    /** Which group a match is in does not matter, so all kinds are the same. */
    private fun parseGroupStart() {
        if (!skip('?')) return
        if (skip(':')) return
        // `(?<name>`, but not `(?<=` and `(?<!`.
        if (!skip('<') || position >= source.length || source[position] !in CharSet.WORD || source[position] in CharSet.DIGIT) unsupported()
        while (position < source.length && source[position] in CharSet.WORD) position++
        if (!skip('>')) unsupported()
    }

    private fun parseQuantifier(): Pair<Int, Int?>? =
        when {
            skip('*') -> 0 to null
            skip('+') -> 1 to null
            skip('?') -> 0 to 1
            else -> parseCount()
        }

    /** `{2}`, `{2,}` or `{2,5}`. */
    private fun parseCount(): Pair<Int, Int?>? {
        val match = countAt(position) ?: return null
        position = match.range.last + 1
        val (min, comma, max) = match.destructured
        val from = toCount(min)
        val to = if (max.isNotEmpty()) toCount(max) else from.takeIf { comma.isEmpty() }
        if (to != null && to < from) unsupported()
        return from to to
    }

    private fun countAt(start: Int): MatchResult? =
        if (source.startsWith("{", start)) COUNT.find(source, start)?.takeIf { it.range.first == start } else null

    private fun toCount(digits: String): Int = digits.toIntOrNull()?.takeIf { it <= MAX_COUNT } ?: unsupported()

    private fun parseClass(): CharSet {
        val isNegated = skip('^')
        var result = CharSet.of()
        while (!skip(']')) {
            val start = parseClassItem()
            val isRange = position + 1 < source.length && source[position] == '-' && source[position + 1] != ']'
            result += if (isRange) rangeOf(start, parseClassItem(), parseClassItem()) else start
        }
        return if (isNegated) !result else result
    }

    private fun parseClassItem(): CharSet {
        if (position >= source.length) unsupported()
        val char = source[position++]
        return if (char == '\\') parseEscape() else CharSet.of(char..char)
    }

    private fun rangeOf(
        start: CharSet,
        hyphen: CharSet,
        end: CharSet,
    ): CharSet {
        // In `[\w-.]`, the hyphen is just a hyphen.
        val first = start.singleOrNull() ?: return start + hyphen + end
        val last = end.singleOrNull() ?: return start + hyphen + end
        if (last < first) unsupported()
        return CharSet.of(first..last)
    }

    private fun parseEscape(): CharSet {
        if (position >= source.length) unsupported()
        return when (val char = source[position++]) {
            'd' -> CharSet.DIGIT
            'D' -> !CharSet.DIGIT
            'w' -> CharSet.WORD
            'W' -> !CharSet.WORD
            's' -> CharSet.SPACE
            'S' -> !CharSet.SPACE
            't' -> CharSet.of('\t'..'\t')
            'n' -> CharSet.of('\n'..'\n')
            'r' -> CharSet.of('\r'..'\r')
            'f' -> CharSet.of('\u000C'..'\u000C')
            'x' -> parseHex(2)
            'u' -> parseHex(4)
            // Back references and everything that only one of the languages has.
            in 'a'..'z', in 'A'..'Z', in '0'..'9' -> unsupported()
            else -> CharSet.of(char..char)
        }
    }

    private fun parseHex(length: Int): CharSet {
        if (position + length > source.length) unsupported()
        val digits = source.substring(position, position + length)
        if (digits.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) unsupported()
        position += length
        val char = digits.toInt(HEX_RADIX).toChar()
        return CharSet.of(char..char)
    }

    private fun skip(char: Char): Boolean = (position < source.length && source[position] == char).also { if (it) position++ }

    private fun unsupported(): Nothing = throw UnsupportedPatternException()

    private companion object {
        const val MAX_DEPTH = 100
        const val MAX_COUNT = 1_000
        const val HEX_RADIX = 16
        val COUNT = Regex("\\{([0-9]+)(,?)([0-9]*)\\}")

        fun isWordBoundary(
            text: String,
            position: Int,
        ): Boolean {
            val isWordBefore = position > 0 && text[position - 1] in CharSet.WORD
            val isWordAfter = position < text.length && text[position] in CharSet.WORD
            return isWordBefore != isWordAfter
        }
    }
}
