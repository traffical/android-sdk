package io.traffical.android.internal

import io.traffical.android.internal.event.RequestSize
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestSizeTest {
    private val size = RequestSize(100)

    /** The sizes of [count] requests, if none with more than [works] events gets through in time. */
    private fun sizes(
        count: Int,
        works: Int,
    ) = List(count) {
        size.current.also { if (it <= works) size.onDelivered(it) else size.onTimeout(it) }
    }

    @Test
    fun `tries a size that timed out less and less often`() {
        val expected = listOf(100, 50, 100, 50, 50, 100) + List(4) { 50 } + 100 + List(8) { 50 } + 100 + List(8) { 50 } + 100
        assertEquals(expected, sizes(expected.size, works = 50))
    }

    @Test
    fun `is back to normal once the connection is`() {
        sizes(40, works = 50)
        assertEquals(List(3) { 100 }, sizes(12, works = 100).takeLast(3))
        // The patience is gone as well.
        assertEquals(listOf(100, 50, 100), sizes(3, works = 50))
    }

    @Test
    fun `a request that was not full says nothing about the size`() {
        size.onTimeout(100)
        repeat(5) { size.onDelivered(3) }
        assertEquals(50, size.current)
        size.onDelivered(50)
        size.onDelivered(3)
        size.onTimeout(100)
        // It was still a trial, so now it takes two.
        assertEquals(listOf(50, 50, 100), sizes(3, works = 100))
    }

    @Test
    fun `never tries again what the server refused, unless that was a single event`() {
        size.onTooLarge(100)
        assertEquals(List(5) { 50 }, sizes(5, works = 100))
        size.onTimeout(7)
        assertEquals(listOf(3, 6, 12, 24, 48, 50, 50), sizes(7, works = 100))
        size.onTooLarge(1)
        assertEquals(listOf(1, 2, 4, 8, 16, 32, 64, 100), sizes(8, works = 100))
    }

    @Test
    fun `an error of the server does not change the patience`() {
        sizes(3, works = 50)
        size.onServerError(50)
        assertEquals(25, size.current)
        assertEquals(listOf(25, 25, 50, 100), sizes(4, works = 100))
    }

    @Test
    fun `starts over when nothing is left`() {
        size.onTooLarge(8)
        sizes(20, works = 2)
        size.reset()
        assertEquals(listOf(100, 50, 100, 50, 50, 100), sizes(6, works = 50))
    }

    @Test
    fun `never goes below one`() = assertEquals(1, sizes(20, works = 0).last())
}
