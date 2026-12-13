package com.jingshu.adguard.util

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DayWindowTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val newYork = TimeZone.getTimeZone("America/New_York")

    private fun instant(
        timeZone: TimeZone,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0
    ): Long = Calendar.getInstance(timeZone).apply {
        clear()
        set(year, month - 1, day, hour, minute, 0)
    }.timeInMillis

    @Test
    fun `span runs from local midnight to the next local midnight`() {
        val span = DayWindow.of(instant(utc, 2026, 12, 9, 10, 30), utc)
        assertEquals(instant(utc, 2026, 12, 9, 0), span.start)
        assertEquals(instant(utc, 2026, 12, 10, 0), span.end)
    }

    @Test
    fun `span includes the first millisecond and excludes the next midnight`() {
        val span = DayWindow.of(instant(utc, 2026, 12, 9, 10, 30), utc)
        assertTrue(span.start in span)
        assertTrue(span.end - 1 in span)
        assertFalse(span.end in span)
        assertFalse(span.start - 1 in span)
    }

    /** 未来时间戳的行（时钟被前跳时写入）不属于今天，否则会被永久计入今日。 */
    @Test
    fun `timestamp beyond the span is not today`() {
        val now = instant(utc, 2026, 12, 9, 10, 30)
        val span = DayWindow.of(now, utc)
        assertFalse(now + 365L * 24 * 60 * 60 * 1000 in span)
    }

    @Test
    fun `spring forward day is 23 hours`() {
        val span = DayWindow.of(instant(newYork, 2026, 3, 8, 12), newYork)
        assertEquals(23 * 3_600_000L, span.end - span.start)
    }

    @Test
    fun `fall back day is 25 hours`() {
        val span = DayWindow.of(instant(newYork, 2026, 11, 1, 12), newYork)
        assertEquals(25 * 3_600_000L, span.end - span.start)
    }

    @Test
    fun `shifting across a DST change keeps the local midnight`() {
        val span = DayWindow.of(instant(newYork, 2026, 11, 1, 12), newYork)
        assertEquals(
            instant(newYork, 2026, 10, 26, 0),
            DayWindow.shiftDays(span.start, -6, newYork)
        )
    }

    @Test
    fun `cached same-day lookup and timezone switches match Calendar exactly`() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        val t1 = instant(shanghai, 2026, 12, 9, 8, 15)
        val t2 = instant(shanghai, 2026, 12, 9, 23, 59)
        val first = DayWindow.of(t1, shanghai)
        val second = DayWindow.of(t2, shanghai)
        assertEquals(first, second)
        assertEquals(instant(shanghai, 2026, 12, 9, 0), first.start)
        assertEquals(instant(shanghai, 2026, 12, 10, 0), first.end)

        val utcSpan = DayWindow.of(t1, utc)
        assertEquals(instant(utc, 2026, 12, 9, 0), utcSpan.start)
        assertEquals(instant(shanghai, 2026, 12, 3, 0), DayWindow.shiftDays(first.start, -6, shanghai))
    }
}
