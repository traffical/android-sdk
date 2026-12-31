package io.traffical.core.internal

import io.traffical.core.internal.bundle.ABSENT
import io.traffical.core.internal.bundle.Condition
import io.traffical.core.internal.engine.Conditions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** The corners the shared vectors leave out. The parity test covers the rest. */
class ConditionsTest {
    private val context =
        mapOf(
            "n" to 5.0,
            "s" to "5",
            "zero" to -0.0,
            "nan" to Double.NaN,
            "nil" to null,
            "list" to listOf("a", mapOf("b" to 2.0)),
            "a.b" to null,
            "a" to mapOf("b" to 1.0),
        )

    private fun matches(
        field: String,
        operator: String,
        value: Any? = ABSENT,
        values: List<Any?>? = null,
    ) = Conditions.matches(Condition(field, operator, value, values), context)

    @Test
    fun `never converts between types`() {
        assertEquals(false, matches("n", "eq", "5"))
        assertEquals(false, matches("s", "eq", 5.0))
        assertEquals(false, matches("s", "gte", 5.0))
        assertEquals(false, matches("n", "gte", "5"))
        assertEquals(false, matches("n", "contains", "5"))
        assertEquals(false, matches("n", "in", values = listOf("5")))
    }

    @Test
    fun `compares numbers as IEEE doubles`() {
        assertEquals(true, matches("zero", "eq", 0.0))
        assertEquals(false, matches("nan", "eq", Double.NaN))
        assertEquals(true, matches("nan", "neq", Double.NaN))
        assertEquals(false, matches("nan", "lte", Double.NaN))
    }

    @Test
    fun `objects and lists are never equal`() {
        assertEquals(false, matches("list", "eq", context["list"]))
        assertEquals(true, matches("list", "neq", context["list"]))
        assertEquals(true, matches("a", "nin", values = listOf(context["a"])))
    }

    @Test
    fun `tells null apart from a missing field and a missing operand`() {
        assertEquals(true, matches("nil", "eq", null))
        assertEquals(false, matches("gone", "eq", null))
        assertEquals(true, matches("nil", "in", values = listOf(null)))
        assertEquals(false, matches("gone", "in", values = listOf(null)))
        // A condition without an operand is broken. It must not select everyone without the field.
        assertEquals(false, matches("gone", "eq"))
        assertEquals(true, matches("gone", "neq"))
        assertEquals(false, matches("nil", "exists"))
        assertEquals(true, matches("nil", "notExists"))
    }

    @Test
    fun `a missing list of values matches nin only`() {
        assertEquals(false, matches("n", "in"))
        assertEquals(true, matches("n", "nin"))
    }

    @Test
    fun `an invalid or runaway pattern does not match`() {
        assertEquals(false, matches("s", "regex", "("))
        assertEquals(false, matches("s", "regex", 5.0))
        val long = mapOf("text" to "ab".repeat(200_000))
        assertEquals(false, Conditions.matches(Condition("text", "regex", "^(a|b)*c", null), long))
        assertEquals(false, matches("n", "unknown", 5.0))
    }

    @Test
    fun `looks up the literal key before the path`() {
        assertEquals(null, Conditions.lookUp("a.b", context))
        assertEquals(2.0, Conditions.lookUp("list.1.b", context))
        assertEquals(2.0, Conditions.lookUp("list.length", context))
        for (field in listOf("list.01", "list.+1", "list.-1", "list.2", "list.99999999999", "s.length", "a.c", "nil.x", "a.b.c", "", ".")) {
            assertSame(ABSENT, Conditions.lookUp(field, context), field)
        }
    }
}
