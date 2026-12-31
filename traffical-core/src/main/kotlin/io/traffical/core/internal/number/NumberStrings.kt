package io.traffical.core.internal.number

import io.traffical.core.InternalTrafficalApi
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Largest magnitude below which every integer has an exact double (2^53). */
private const val MAX_EXACT_INTEGER = 9_007_199_254_740_992.0

/** A double never needs more significant digits than this to round-trip. */
private const val MAX_DIGITS = 17

/** Every decimal with this many digits is still told apart by a double. */
private const val MAX_UNIQUE_DIGITS = 15

/** Below this, doubles have fewer digits. */
private const val MIN_NORMAL = 2.2250738585072014E-308

private const val DECIMAL_EXPONENT_MAX = 21
private const val DECIMAL_EXPONENT_MIN = -6

/**
 * Formats a double the way JavaScript's `String(number)` does (ECMA-262 `Number::toString`).
 *
 * Every Traffical SDK hashes a numeric unit key through this exact format, so one digit of
 * difference moves the unit to another bucket. `Double.toString` cannot be used: it switches to
 * exponent form at other thresholds, and before JDK 19 (and on older Android releases) it does
 * not always return the shortest digits.
 */
@InternalTrafficalApi
public fun ecmaScriptString(value: Double): String {
    if (value.isNaN()) return "NaN"
    if (value == Double.POSITIVE_INFINITY) return "Infinity"
    if (value == Double.NEGATIVE_INFINITY) return "-Infinity"
    if (value == 0.0) return "0"

    val magnitude = Math.abs(value)
    if (magnitude < MAX_EXACT_INTEGER && value == Math.rint(value)) return value.toLong().toString()

    val sign = if (value < 0) "-" else ""
    val shortest = shortestDecimal(magnitude)
    val digits = shortest.unscaledValue().toString()
    // value = 0.d1d2…dk × 10^n in the notation of the specification.
    val k = digits.length
    val n = k - shortest.scale()

    return when {
        n in k..DECIMAL_EXPONENT_MAX -> sign + digits + "0".repeat(n - k)
        n in 1..DECIMAL_EXPONENT_MAX -> sign + digits.substring(0, n) + "." + digits.substring(n)
        n in (DECIMAL_EXPONENT_MIN + 1)..0 -> sign + "0." + "0".repeat(-n) + digits
        else -> {
            val exponent = n - 1
            val mantissa = if (k == 1) digits else digits.substring(0, 1) + "." + digits.substring(1)
            val exponentSign = if (exponent < 0) "-" else "+"
            sign + mantissa + "e" + exponentSign + Math.abs(exponent)
        }
    }
}

/**
 * The decimal with the fewest digits that parses back to [value]. If there are several, the closest
 * one to [value], and of two equally close ones the one with an even last digit.
 *
 * Rounding both down and up at each precision matters at powers of two, where the interval of
 * decimals that round-trip is not symmetric: the nearest candidate can fail where the one on the
 * other side succeeds.
 */
private fun shortestDecimal(value: Double): BigDecimal {
    // Up to 15 digits, no two decimals stand for the same double. So if the platform finds one that
    // short, there is no other. This is 100 times faster on old devices.
    if (value >= MIN_NORMAL) {
        val decimal = BigDecimal(value.toString()).stripTrailingZeros()
        if (decimal.precision() <= MAX_UNIQUE_DIGITS) return decimal
    }
    val exact = BigDecimal(value)
    // If some number of digits is enough, any larger one is too.
    var tooFew = 0
    var enough = MAX_DIGITS
    var shortest = exact.round(MathContext(MAX_DIGITS, RoundingMode.HALF_EVEN))
    while (enough - tooFew > 1) {
        val precision = (tooFew + enough) / 2
        val decimal = roundTrip(exact, value, precision)
        if (decimal == null) {
            tooFew = precision
        } else {
            enough = precision
            shortest = decimal
        }
    }
    return shortest.stripTrailingZeros()
}

/** A decimal with [precision] digits that parses back to [value], or `null` if there is none. */
private fun roundTrip(
    exact: BigDecimal,
    value: Double,
    precision: Int,
): BigDecimal? {
    val below = exact.round(MathContext(precision, RoundingMode.DOWN))
    val above = exact.round(MathContext(precision, RoundingMode.UP))
    val belowMatches = below.toDouble() == value
    val aboveMatches = above.toDouble() == value
    return when {
        belowMatches && aboveMatches -> exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
        belowMatches -> below
        aboveMatches -> above
        else -> null
    }
}
