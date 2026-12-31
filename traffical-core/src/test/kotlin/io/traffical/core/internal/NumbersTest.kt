package io.traffical.core.internal

import io.traffical.core.internal.number.Numbers
import io.traffical.core.internal.number.ecmaScriptString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.MathContext
import java.math.RoundingMode
import java.util.Random

class NumbersTest {
    /** Expected values are the output of `String(x)` in Node. */
    @Test
    fun `formats numbers like JavaScript`() {
        val expected =
            mapOf(
                0.0 to "0",
                -0.0 to "0",
                42.0 to "42",
                -7.0 to "-7",
                0.1 to "0.1",
                0.1 + 0.2 to "0.30000000000000004",
                4.35 to "4.35",
                123456789012.0 to "123456789012",
                9007199254740991.0 to "9007199254740991",
                9007199254740992.0 to "9007199254740992",
                9007199254740993.0 to "9007199254740992",
                1e20 to "100000000000000000000",
                123456789012345680000.0 to "123456789012345680000",
                1e21 to "1e+21",
                1.5e300 to "1.5e+300",
                1.0E-6 to "0.000001",
                1.0E-7 to "1e-7",
                1.234e-7 to "1.234e-7",
                Double.MIN_VALUE to "5e-324",
                Double.MAX_VALUE to "1.7976931348623157e+308",
                2.2250738585072014E-308 to "2.2250738585072014e-308",
                // Double.toString gives 2.0E-3 and, before JDK 19, 2.0000000000000004E-3 style noise.
                2e-3 to "0.002",
                2.0E23 to "2e+23",
                // Exactly halfway between ….7 and ….8: the even digit wins.
                -604583462700247.75 to "-604583462700247.8",
                604583462700247.25 to "604583462700247.2",
                // Powers of two, where the interval of round-tripping decimals is lopsided.
                9.007199254740993E15 to "9007199254740992",
                5.764607523034235E17 to "576460752303423500",
                Double.NaN to "NaN",
                Double.POSITIVE_INFINITY to "Infinity",
                Double.NEGATIVE_INFINITY to "-Infinity",
            )
        for ((value, string) in expected) assertEquals(string, ecmaScriptString(value))
    }

    @Test
    fun `every formatted number parses back to itself`() {
        val random = Random(7)
        repeat(20_000) {
            val value = java.lang.Double.longBitsToDouble(random.nextLong())
            if (!value.isNaN() && !value.isInfinite()) assertEquals(value, ecmaScriptString(value).toDouble())
        }
    }

    /** The slow way to find the shortest decimal, which leaves no room for doubt. */
    @Test
    fun `no shorter decimal parses back to the same number`() {
        val random = Random(11)
        val powersOfTwo = (-1074..1023).map { Math.scalb(1.0, it) }
        val neighbours = powersOfTwo.flatMap { listOf(Math.nextUp(it), Math.nextAfter(it, 0.0)) }
        val others = List(20_000) { java.lang.Double.longBitsToDouble(random.nextLong() and Long.MAX_VALUE) }
        for (value in powersOfTwo + neighbours + others) {
            if (value == 0.0 || value.isNaN() || value.isInfinite() || value == Math.rint(value) && value < 9e15) continue
            val digits = ecmaScriptString(value).toBigDecimal().stripTrailingZeros().precision()
            if (digits == 1) continue
            for (rounding in listOf(RoundingMode.DOWN, RoundingMode.UP)) {
                val shorter = value.toBigDecimal().round(MathContext(digits - 1, rounding))
                val exact = java.math.BigDecimal(value).round(MathContext(digits - 1, rounding))
                assertTrue(shorter.toDouble() != value && exact.toDouble() != value, "$value")
            }
        }
    }

    @Test
    fun `safe integers exclude fractions and anything beyond 2^53 - 1`() {
        assertEquals(9007199254740991, Numbers.safeIntegerOrNull(9007199254740991.0))
        assertEquals(-3, Numbers.safeIntegerOrNull(-3.0))
        for (value in listOf(0.5, 9007199254740992.0, 1e300, Double.NaN, Double.POSITIVE_INFINITY, "3", true, null)) {
            assertNull(Numbers.safeIntegerOrNull(value))
        }
    }

    @Test
    fun `integer conversions never change the value`() {
        assertEquals(3, Numbers.intOrNull(3.0))
        assertEquals(0, Numbers.intOrNull(-0.0))
        assertNull(Numbers.intOrNull(3.9))
        assertNull(Numbers.longOrNull(-0.5))
        assertEquals(Int.MAX_VALUE, Numbers.intOrNull(2147483647.0))
        assertEquals(Int.MIN_VALUE, Numbers.intOrNull(-2147483648.0))
        assertNull(Numbers.intOrNull(2147483648.0))
        assertNull(Numbers.intOrNull(Double.NaN))
        assertNull(Numbers.intOrNull(Double.NEGATIVE_INFINITY))
        assertEquals(Long.MIN_VALUE, Numbers.longOrNull(-9.223372036854775808E18))
        assertNull(Numbers.longOrNull(9.223372036854775807E18))
        assertNull(Numbers.longOrNull(Double.NaN))
    }
}
