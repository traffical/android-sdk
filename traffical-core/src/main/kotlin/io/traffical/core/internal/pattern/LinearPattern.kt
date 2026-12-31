package io.traffical.core.internal.pattern

/**
 * A regular expression that is matched in a time proportional to the length of the text.
 *
 * It runs all alternatives side by side (Thompson's algorithm, as in RE2 and Go) instead of trying
 * one after the other. It covers the common part of JavaScript's syntax, with JavaScript's meaning:
 * literals, `.`, classes, groups, alternatives, quantifiers, `^`, `$`, `\b`, `\d`, `\w`, `\s`.
 */
internal class LinearPattern private constructor(
    private val program: Array<Instruction>,
) : TextPattern {
    override fun isFoundIn(text: String): Boolean {
        if (text.length.toLong() * program.size > MAX_WORK) return false
        val run = Run(program, text)
        for (position in 0..text.length) {
            // A match can begin anywhere.
            if (run.follow(0, position)) return true
            if (position < text.length && run.step(position)) return true
        }
        return false
    }

    /** The states that are possible at the current position, and those at the next one. */
    private class Run(
        private val program: Array<Instruction>,
        private val text: String,
    ) {
        private var current = StateSet(program.size)
        private var next = StateSet(program.size)
        private val open = IntArray(program.size + 1)

        /** Adds [start], and all that can be reached from it without reading text. `true` if that is the end. */
        fun follow(
            start: Int,
            position: Int,
        ): Boolean = follow(current, start, position)

        /** Reads one character. `true` if the end of the pattern is reached. */
        fun step(position: Int): Boolean {
            next.clear()
            for (index in 0 until current.size) {
                val state = current[index]
                val instruction = program[state]
                if (instruction is Read && text[position] in instruction.chars && follow(next, state + 1, position + 1)) return true
            }
            current = next.also { next = current }
            return false
        }

        private fun follow(
            states: StateSet,
            start: Int,
            position: Int,
        ): Boolean {
            var count = 0
            if (states.add(start)) open[count++] = start
            while (count > 0) {
                val state = open[--count]
                when (val instruction = program[state]) {
                    is Read -> Unit
                    is Match -> return true
                    is Check -> if (instruction.holds(text, position) && states.add(state + 1)) open[count++] = state + 1
                    is Jump -> for (target in instruction.targets) if (states.add(target)) open[count++] = target
                }
            }
            return false
        }
    }

    /** A set of small numbers that can be emptied at once. */
    private class StateSet(
        capacity: Int,
    ) {
        private val items = IntArray(capacity)
        private val positions = IntArray(capacity)
        var size = 0
            private set

        operator fun get(index: Int): Int = items[index]

        fun add(state: Int): Boolean {
            val position = positions[state]
            if (position < size && items[position] == state) return false
            positions[state] = size
            items[size++] = state
            return true
        }

        fun clear() {
            size = 0
        }
    }

    companion object {
        /** Steps. Takes some 100 ms on an old phone, and no text that makes sense gets there. */
        private const val MAX_WORK = 5_000_000L

        /** Returns `null` if [source] uses syntax that is not covered, or is not valid. */
        fun compile(source: String): LinearPattern? =
            try {
                LinearPattern(ProgramBuilder().build(PatternParser(source).parse()))
            } catch (_: UnsupportedPatternException) {
                null
            }
    }
}

internal class UnsupportedPatternException : Exception()

internal sealed class Instruction

/** Reads one character, then goes on with the next instruction. */
internal class Read(
    val chars: CharSet,
) : Instruction()

/** Goes on with the next instruction if a condition on the position holds. */
internal class Check(
    val holds: (text: String, position: Int) -> Boolean,
) : Instruction()

/** Goes on with all of [targets]. */
internal class Jump(
    vararg val targets: Int,
) : Instruction()

internal object Match : Instruction()

/** Turns a parsed pattern into a program. */
private class ProgramBuilder {
    private val program = ArrayList<Instruction>()

    fun build(root: Expression): Array<Instruction> {
        emit(root)
        add(Match)
        return program.toTypedArray()
    }

    private fun add(instruction: Instruction): Int {
        // Nested counts, as in `((a{99}){99}){99}`, multiply.
        if (program.size >= MAX_SIZE) throw UnsupportedPatternException()
        program.add(instruction)
        return program.size - 1
    }

    private fun emit(expression: Expression) {
        when (expression) {
            is Expression.OneOf -> add(Read(expression.chars))
            is Expression.Assertion -> add(Check(expression.holds))
            is Expression.Sequence -> expression.items.forEach(::emit)
            is Expression.Alternatives -> emitAlternatives(expression.items)
            is Expression.Repeat -> emitRepeat(expression)
        }
    }

    private fun emitAlternatives(items: List<Expression>) {
        if (items.size == 1) return emit(items.single())
        val fork = add(Match)
        val starts = ArrayList<Int>()
        val exits = ArrayList<Int>()
        for (item in items) {
            starts.add(program.size)
            emit(item)
            exits.add(add(Match))
        }
        program[fork] = Jump(*starts.toIntArray())
        for (exit in exits) program[exit] = Jump(program.size)
    }

    private fun emitRepeat(expression: Expression.Repeat) {
        repeat(expression.min) { emit(expression.item) }
        if (expression.max == null) {
            val fork = add(Match)
            emit(expression.item)
            add(Jump(fork))
            program[fork] = Jump(fork + 1, program.size)
        } else {
            val forks = List(expression.max - expression.min) { add(Match).also { emit(expression.item) } }
            for (fork in forks) program[fork] = Jump(fork + 1, program.size)
        }
    }

    private companion object {
        const val MAX_SIZE = 5_000
    }
}
