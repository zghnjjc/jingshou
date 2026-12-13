package com.jingshu.adguard.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipSessionStateTest {
    @Test
    fun `派发后等待复核而不是认定跳过成功`() {
        val state = SkipSessionState()
        assertTrue(state.shouldSeekSkip("com.example.app"))
        val first = state.markDispatched("com.example.app")!!
        assertFalse(state.shouldSeekSkip("com.example.app"))
        assertTrue(state.onTargetStillVisible("com.example.app", first))
        assertTrue(state.shouldSeekSkip("com.example.app"))
        val second = state.markDispatched("com.example.app")!!
        assertTrue(state.onTargetGone("com.example.app", second))
        assertFalse(state.shouldSeekSkip("com.example.app"))
        state.onNewForegroundSession()
        assertTrue(state.shouldSeekSkip("com.example.app"))
    }

    @Test
    fun `仍可见时重试有上限且旧复核不能改变新会话`() {
        val state = SkipSessionState()
        val stale = state.markDispatched("com.example.app")!!
        state.onNewForegroundSession()
        assertFalse(state.onTargetGone("com.example.app", stale))
        assertTrue(state.shouldSeekSkip("com.example.app"))

        repeat(SkipSessionState.MAX_DISPATCHES - 1) {
            val dispatch = state.markDispatched("com.example.app")!!
            assertTrue(state.onTargetStillVisible("com.example.app", dispatch))
        }
        val last = state.markDispatched("com.example.app")!!
        assertFalse(state.onTargetStillVisible("com.example.app", last))
        assertFalse(state.shouldSeekSkip("com.example.app"))
        assertFalse(state.onTargetGone("com.example.app", last))
    }

    @Test
    fun `点击后通知栏遮挡再返回原应用会恢复查找`() {
        val state = SkipSessionState()
        val dispatch = state.markDispatched("com.example.app")!!
        repeat(SkipSessionState.MAX_UNAVAILABLE_RECHECKS) {
            assertEquals(
                SkipSessionState.ObservationRecovery.RECHECK,
                state.onObservationUnavailable("com.example.app", dispatch)
            )
            assertTrue(state.isAwaitingResult("com.example.app", dispatch))
            assertFalse(state.shouldSeekSkip("com.example.app"))
        }
        assertEquals(
            SkipSessionState.ObservationRecovery.RELEASED,
            state.onObservationUnavailable("com.example.app", dispatch)
        )
        assertTrue(state.shouldSeekSkip("com.example.app"))
        assertFalse(state.isAwaitingResult("com.example.app", dispatch))
        // SystemUI closes without starting a new foreground session.
        val retry = state.markDispatched("com.example.app")!!
        assertTrue(state.isAwaitingResult("com.example.app", retry))
        assertEquals(
            SkipSessionState.ObservationRecovery.STALE,
            state.onObservationUnavailable("com.example.app", dispatch)
        )
    }

    @Test
    fun `短暂遮挡后同一派发编号仍可复核目标`() {
        val state = SkipSessionState()
        val dispatch = state.markDispatched("com.example.app")!!
        assertEquals(
            SkipSessionState.ObservationRecovery.RECHECK,
            state.onObservationUnavailable("com.example.app", dispatch)
        )
        assertTrue(state.onTargetStillVisible("com.example.app", dispatch))
        assertTrue(state.shouldSeekSkip("com.example.app"))
    }
}
