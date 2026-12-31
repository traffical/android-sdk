package io.traffical.core.internal.engine

import io.traffical.core.internal.bundle.ABSENT
import io.traffical.core.internal.bundle.Condition

/** Targeting conditions. Comparisons never convert types, and nothing here throws. */
internal object Conditions {
    fun matchesAll(
        conditions: List<Condition>,
        context: Map<String, Any?>,
    ): Boolean = conditions.all { matches(it, context) }

    fun matches(
        condition: Condition,
        context: Map<String, Any?>,
    ): Boolean {
        val actual = lookUp(condition.field, context)
        val expected = condition.value
        return when (condition.operator) {
            "eq" -> isIdentical(actual, expected)
            "neq" -> !isIdentical(actual, expected)
            "in" -> condition.values != null && condition.values.any { isIdentical(actual, it) }
            "nin" -> condition.values == null || condition.values.none { isIdentical(actual, it) }
            "gt" -> compareNumbers(actual, expected) { a, b -> a > b }
            "gte" -> compareNumbers(actual, expected) { a, b -> a >= b }
            "lt" -> compareNumbers(actual, expected) { a, b -> a < b }
            "lte" -> compareNumbers(actual, expected) { a, b -> a <= b }
            "contains" -> compareStrings(actual, expected) { a, b -> a.contains(b) }
            "startsWith" -> compareStrings(actual, expected) { a, b -> a.startsWith(b) }
            "endsWith" -> compareStrings(actual, expected) { a, b -> a.endsWith(b) }
            "regex" -> actual is String && condition.pattern?.isFoundIn(actual) == true
            "exists" -> isPresent(actual)
            "notExists" -> !isPresent(actual)
            else -> false
        }
    }

    /**
     * Finds [field] in [context], or returns [ABSENT].
     *
     * A key that equals the whole field name wins, dots included, even if its value is `null`.
     * Otherwise the name is a path: object keys, array indices, and `length` on an array.
     */
    fun lookUp(
        field: String,
        context: Map<String, Any?>,
    ): Any? {
        if (context.containsKey(field)) return context[field]
        if ('.' !in field) return ABSENT
        var current: Any? = context
        for (segment in field.split('.')) {
            current =
                when (current) {
                    is Map<*, *> -> if (current.containsKey(segment)) current[segment] else return ABSENT
                    is List<*> -> itemAt(current, segment)
                    else -> return ABSENT
                }
        }
        return current
    }

    private fun itemAt(
        list: List<*>,
        segment: String,
    ): Any? {
        if (segment == "length") return list.size.toDouble()
        // "01" and "+1" are not array indices.
        val index = segment.toIntOrNull()?.takeIf { it.toString() == segment } ?: return ABSENT
        return if (index in list.indices) list[index] else ABSENT
    }

    /** JavaScript's `===`: same type and same value. Two objects or arrays are never identical. */
    private fun isIdentical(
        actual: Any?,
        expected: Any?,
    ): Boolean =
        when {
            actual === ABSENT || expected === ABSENT -> false
            actual == null -> expected == null
            actual is Double -> expected is Double && isSameNumber(actual, expected)
            actual is String || actual is Boolean -> actual == expected
            else -> false
        }

    /** On primitives, unlike `Any.equals`: -0 equals 0 and NaN does not equal itself. */
    private fun isSameNumber(
        a: Double,
        b: Double,
    ): Boolean = a == b

    private fun isPresent(value: Any?): Boolean = value != null && value !== ABSENT

    private inline fun compareNumbers(
        actual: Any?,
        expected: Any?,
        compare: (Double, Double) -> Boolean,
    ): Boolean = actual is Double && expected is Double && compare(actual, expected)

    private inline fun compareStrings(
        actual: Any?,
        expected: Any?,
        compare: (String, String) -> Boolean,
    ): Boolean = actual is String && expected is String && compare(actual, expected)
}
