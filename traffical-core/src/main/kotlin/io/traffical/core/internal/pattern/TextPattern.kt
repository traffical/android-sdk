package io.traffical.core.internal.pattern

import java.util.regex.Pattern

/** The operand of a `regex` condition, ready to use. */
internal interface TextPattern {
    /** Whether any part of [text] matches. */
    fun isFoundIn(text: String): Boolean

    companion object {
        /**
         * Returns `null` if [source] is not valid, or cannot be matched safely.
         *
         * The regex engine of Android has no time limit. A common way to check e-mail addresses
         * keeps it busy for 20 seconds on a text of 22 characters, and this runs on the main
         * thread. So [LinearPattern] does the work where it can. It also gives the same results as
         * JavaScript, on every version of Android. Only the rest, such as look-ahead, goes to the
         * platform, as far as [PlatformPattern] can tell that it is harmless.
         */
        fun compile(source: String): TextPattern? = LinearPattern.compile(source) ?: PlatformPattern.compile(source)
    }
}

/** A pattern that the platform matches, by trying one alternative after the other. */
internal class PlatformPattern private constructor(
    private val pattern: Pattern,
    private val maxTextLength: Int,
) : TextPattern {
    override fun isFoundIn(text: String): Boolean {
        if (text.length > maxTextLength) return false
        return try {
            pattern.matcher(text).find()
        } catch (_: RuntimeException) {
            // Some versions of the JDK throw a NullPointerException on odd patterns.
            false
        } catch (_: StackOverflowError) {
            false
        }
    }

    companion object {
        /**
         * The longest text to match, by the number of quantifiers without a low limit. Each of them
         * can make the time grow by another power of the length.
         */
        private val MAX_TEXT_LENGTHS = intArrayOf(5_000, 5_000, 500, 150)

        fun compile(source: String): PlatformPattern? {
            val maxTextLength = MAX_TEXT_LENGTHS.getOrNull(PatternCost(source).countQuantifiers() ?: return null) ?: return null
            return try {
                PlatformPattern(Pattern.compile(source), maxTextLength)
            } catch (_: RuntimeException) {
                null
            } catch (_: StackOverflowError) {
                null
            }
        }
    }
}

/**
 * Estimates how much work a pattern can cause, for an engine that tries one way after the other.
 *
 * It only looks at the characters, and errs on the safe side.
 */
private class PatternCost(
    private val source: String,
) {
    private class Group {
        /** Something in it can match the same text in more than one way. */
        var isAmbiguous = false
    }

    private val open = arrayListOf(Group())
    private var lastClosed: Group? = null
    private var quantifiers = 0
    private var optionals = 0

    /**
     * Counts the quantifiers that can repeat something often. Returns `null` if the time can double
     * with every character. That is the case for a repeated group that has another quantifier or
     * alternatives in it, as in `(a+)+` and `(a|a)*`, and for many optional parts in a row.
     */
    fun countQuantifiers(): Int? {
        // Quoted text and comments would need a parser of their own.
        if ("\\Q" in source || INLINE_FLAG_X.containsMatchIn(source)) return null
        var position = 0
        while (position < source.length) {
            val closed = lastClosed
            lastClosed = null
            when (source[position]) {
                '\\' -> position++
                '[' -> position = endOfClass(position)
                '(' -> {
                    open.add(Group())
                    if (source.startsWith("?", position + 1)) position++
                }
                ')' -> if (!closeGroup()) return null
                '|' -> open.last().isAmbiguous = true
                '?' -> optionals++
                '*', '+', '{' -> {
                    if (closed?.isAmbiguous == true) return null
                    quantifiers++
                    open.last().isAmbiguous = true
                }
            }
            position++
        }
        return quantifiers.takeIf { optionals <= MAX_OPTIONALS }
    }

    private fun closeGroup(): Boolean {
        if (open.size == 1) return false
        val group = open.removeAt(open.size - 1)
        if (group.isAmbiguous) open.last().isAmbiguous = true
        lastClosed = group
        return true
    }

    /** Position of the first `]`. If the class goes on after it, that part is taken for quantifiers, which is safe. */
    private fun endOfClass(start: Int): Int {
        var position = start + 1
        while (position < source.length && source[position] != ']') position += if (source[position] == '\\') 2 else 1
        return position
    }

    private companion object {
        const val MAX_OPTIONALS = 10
        val INLINE_FLAG_X = Regex("\\(\\?[a-zA-Z-]*x")
    }
}
