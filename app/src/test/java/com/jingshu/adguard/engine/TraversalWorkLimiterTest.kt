package com.jingshu.adguard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TraversalWorkLimiterTest {

    private var now = 0L

    private fun limiter(windowMs: Long = 1_000L, maxWorkMs: Long = 400L) =
        TraversalWorkLimiter(windowMs = windowMs, maxWorkMs = maxWorkMs, now = { now })

    @Test fun `light pages never reach the ceiling`() {
        val limiter = limiter()
        // 150ms 去重窗口下最多约 6.7 次/秒，每次几毫秒。
        repeat(7) {
            assertTrue(limiter.allowsWork())
            limiter.record(3L)
            now += 150L
        }
        assertTrue(limiter.spent() <= 400L)
    }

    @Test fun `a page that keeps burning the per-event budget is throttled`() {
        val limiter = limiter()
        repeat(3) {
            limiter.record(150L)
            now += 150L
        }
        assertEquals(450L, limiter.spent())
        assertFalse("3 x 150ms in 450ms must stop further work", limiter.allowsWork())
    }

    @Test fun `the window slides, so throttling is temporary`() {
        val limiter = limiter()
        repeat(3) { limiter.record(150L); now += 150L }
        assertFalse(limiter.allowsWork())
        now += 1_000L
        assertEquals(0L, limiter.spent())
        assertTrue("work older than the window must not block", limiter.allowsWork())
    }

    @Test fun `skipped events cost nothing and cannot inflate the window`() {
        val limiter = limiter()
        repeat(50) {
            limiter.record(0L)
            now += 10L
        }
        assertEquals(0L, limiter.spent())
        assertTrue(limiter.allowsWork())
    }

    @Test fun `a sample exactly one window old is evicted`() {
        val limiter = limiter(windowMs = 1_000L, maxWorkMs = 400L)
        limiter.record(500L)
        now = 999L
        assertFalse(limiter.allowsWork())
        now = 1_000L
        assertTrue("a sample exactly one window old must be evicted", limiter.allowsWork())
    }

    @Test fun `non positive configuration fails fast`() {
        assertThrows(IllegalArgumentException::class.java) { TraversalWorkLimiter(windowMs = 0) }
        assertThrows(IllegalArgumentException::class.java) { TraversalWorkLimiter(maxWorkMs = 0) }
    }
}
