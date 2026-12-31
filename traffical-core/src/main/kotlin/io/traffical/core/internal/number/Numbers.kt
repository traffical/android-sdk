package io.traffical.core.internal.number

import io.traffical.core.InternalTrafficalApi

/** Numeric conversions that return `null` for a value out of range, instead of saturating or wrapping. */
@InternalTrafficalApi
public object Numbers {
    /** Largest integer that every SDK can represent exactly (2^53 − 1). */
    public const val MAX_SAFE_INTEGER: Long = 9_007_199_254_740_991L

    public const val MIN_REFRESH_MS: Long = 1_000L
    public const val MAX_REFRESH_MS: Long = 86_400_000L
    public const val MAX_DYNAMIC_ALLOCATIONS: Int = 10_000

    /** Returns [value], which must be normalized, if it is a finite number, otherwise `null`. */
    public fun finiteOrNull(value: Any?): Double? {
        val number = value as? Double ?: return null
        return if (number.isNaN() || number.isInfinite()) null else number
    }

    /** Returns [value] as an integer if it is a whole number within ±[MAX_SAFE_INTEGER]. */
    public fun safeIntegerOrNull(value: Any?): Long? {
        val number = finiteOrNull(value) ?: return null
        if (number != Math.rint(number)) return null
        if (Math.abs(number) > MAX_SAFE_INTEGER.toDouble()) return null
        return number.toLong()
    }

    /** Returns [value] as an `Int`, or `null` if it has a fraction or does not fit. */
    public fun intOrNull(value: Double): Int? = value.toInt().takeIf { it.toDouble() == value }

    /** Returns [value] as a `Long`, or `null` if it has a fraction or does not fit. */
    public fun longOrNull(value: Double): Long? {
        // Long.MAX_VALUE rounds up to 2^63 as a double, which does not fit.
        if (value >= Long.MAX_VALUE.toDouble()) return null
        return value.toLong().takeIf { it.toDouble() == value }
    }

    /** Clamps a server refresh hint to 1 s … 24 h. Non-finite and non-positive hints are ignored. */
    public fun refreshHintMs(value: Double?): Long? {
        if (value == null || value.isNaN() || value.isInfinite() || value <= 0.0) return null
        return value.coerceIn(MIN_REFRESH_MS.toDouble(), MAX_REFRESH_MS.toDouble()).toLong()
    }

    /** Parses and clamps the `X-Suggested-Refresh-Ms` header. */
    public fun refreshHintMs(header: String?): Long? {
        val text = header?.trim().orEmpty()
        // `toDouble` also takes "5000d" and hexadecimal numbers.
        return if (text.all { it in "0123456789.eE+-" }) refreshHintMs(text.toDoubleOrNull()) else null
    }

    /** A per-entity allocation count: a number that, floored, lies within 1…10 000. */
    public fun dynamicAllocationCount(value: Any?): Int? {
        val number = finiteOrNull(value) ?: return null
        val count = Math.floor(number)
        if (count < 1.0 || count > MAX_DYNAMIC_ALLOCATIONS.toDouble()) return null
        return count.toInt()
    }
}
