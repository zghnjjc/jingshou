package com.jingshu.adguard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipPollPlanTest {
    @Test
    fun `轮询能覆盖延迟广告且不超过开屏时间窗`() {
        val intervals = (1..SkipPollPlan.MAX_TRIES).map(SkipPollPlan::intervalForAttempt)
        assertEquals(300L, intervals.first())
        assertEquals(1_000L, intervals[SkipPollPlan.FAST_TRIES])
        assertTrue(intervals.take(SkipPollPlan.FAST_TRIES).sum() < 5_000L)
        assertTrue(intervals.sum() <= 15_000L)
        assertTrue(intervals.sum() >= 14_000L)
    }
}
