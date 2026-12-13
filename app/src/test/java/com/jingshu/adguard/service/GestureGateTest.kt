package com.jingshu.adguard.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGateTest {

    @Test fun `an unknown session never authorizes a gesture`() {
        // "没有前台会话"在 EventFilter 里表现为 elapsed 0；未知不能当成已就绪。
        assertFalse(GestureGate.allowsGesture(hasForegroundSession = false, elapsedMs = 0L))
        assertFalse(GestureGate.allowsGesture(hasForegroundSession = false, elapsedMs = 5_000L))
    }

    @Test fun `the first milliseconds of a session are still warming up`() {
        assertFalse(GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = 0L))
        assertFalse(GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = 211L))
        assertFalse(
            GestureGate.allowsGesture(
                hasForegroundSession = true,
                elapsedMs = GestureGate.WARMUP_MS - 1
            )
        )
    }

    @Test fun `a warmed up session authorizes a gesture`() {
        assertTrue(GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = GestureGate.WARMUP_MS))
        assertTrue(GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = 311L))
    }
}
