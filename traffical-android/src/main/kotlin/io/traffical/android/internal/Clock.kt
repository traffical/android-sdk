package io.traffical.android.internal

import io.traffical.core.internal.event.IsoTimestamp

/** Time, replaceable in tests. */
internal interface Clock {
    /** Wall-clock time. The user can change it, so it only goes into events and files. */
    fun nowMs(): Long

    /** Time since boot, sleep included. For measuring how long ago something was. */
    fun elapsedMs(): Long
}

/** The current time in ISO 8601, as events carry it. */
internal fun Clock.isoNow(): String = IsoTimestamp.format(nowMs())
