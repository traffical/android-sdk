package io.traffical.core.internal.event

import io.traffical.core.InternalTrafficalApi

/**
 * Formats epoch milliseconds as `2026-01-31T09:05:07.042Z`.
 *
 * `java.time` needs API 26, and `SimpleDateFormat` follows the device locale unless told otherwise,
 * which writes Arabic digits or a Buddhist year on some devices. Neither can happen here.
 */
@InternalTrafficalApi
public object IsoTimestamp {
    private const val MS_PER_DAY = 86_400_000L

    public fun format(epochMs: Long): String {
        val days = epochMs.floorDiv(MS_PER_DAY)
        val msOfDay = epochMs.mod(MS_PER_DAY)

        // Days to a proleptic Gregorian date, counting years from 1 March so that the leap day is
        // the last day of the year. See Howard Hinnant, "chrono-Compatible Low-Level Date Algorithms".
        val shifted = days + 719_468
        val era = shifted.floorDiv(146_097L)
        val dayOfEra = shifted.mod(146_097L)
        val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        val monthFromMarch = (5 * dayOfYear + 2) / 153
        val day = dayOfYear - (153 * monthFromMarch + 2) / 5 + 1
        val month = if (monthFromMarch < 10) monthFromMarch + 3 else monthFromMarch - 9
        val year = yearOfEra + era * 400 + (if (month <= 2) 1 else 0)

        val out = StringBuilder(24)
        appendYear(out, year)
        out.append('-').appendPadded(month, 2)
        out.append('-').appendPadded(day, 2)
        out.append('T').appendPadded(msOfDay / 3_600_000, 2)
        out.append(':').appendPadded(msOfDay / 60_000 % 60, 2)
        out.append(':').appendPadded(msOfDay / 1_000 % 60, 2)
        out.append('.').appendPadded(msOfDay % 1_000, 3)
        return out.append('Z').toString()
    }

    /** Years outside 0…9999 take a sign and six digits, as in ECMA-262. */
    private fun appendYear(
        out: StringBuilder,
        year: Long,
    ) {
        if (year in 0..9_999) {
            out.appendPadded(year, 4)
        } else {
            out.append(if (year < 0) '-' else '+').appendPadded(Math.abs(year), 6)
        }
    }

    private fun StringBuilder.appendPadded(
        value: Long,
        width: Int,
    ) {
        val digits = value.toString()
        repeat(width - digits.length) { append('0') }
        append(digits)
    }
}
