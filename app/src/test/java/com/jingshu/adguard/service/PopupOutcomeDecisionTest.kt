package com.jingshu.adguard.service

import org.junit.Assert.assertEquals
import org.junit.Test

class PopupOutcomeDecisionTest {

    @Test
    fun `same package and same window id inspects active window`() {
        val result = PopupOutcomeDecision.evaluateWindowState(
            targetPackage = "com.example.app",
            targetWindowId = 200,
            activePackage = "com.example.app",
            activeWindowId = 200,
            visibleWindowIds = setOf(100, 200)
        )
        assertEquals(PopupOutcomeDecision.WindowCheckResult.SAME_ACTIVE_WINDOW, result)
    }

    @Test
    fun `focus returned to host activity and popup window disappeared marks target gone`() {
        val result = PopupOutcomeDecision.evaluateWindowState(
            targetPackage = "com.example.app",
            targetWindowId = 200,
            activePackage = "com.example.app",
            activeWindowId = 100,
            visibleWindowIds = setOf(100)
        )
        assertEquals(PopupOutcomeDecision.WindowCheckResult.TARGET_WINDOW_GONE, result)
    }

    @Test
    fun `popup window still present behind another window of same app stays unavailable`() {
        val result = PopupOutcomeDecision.evaluateWindowState(
            targetPackage = "com.example.app",
            targetWindowId = 200,
            activePackage = "com.example.app",
            activeWindowId = 201,
            visibleWindowIds = setOf(100, 200, 201)
        )
        assertEquals(PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE, result)
    }

    @Test
    fun `unreadable window list or different active package stays unavailable`() {
        assertEquals(
            PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE,
            PopupOutcomeDecision.evaluateWindowState(
                targetPackage = "com.example.app",
                targetWindowId = 200,
                activePackage = "com.example.app",
                activeWindowId = 100,
                visibleWindowIds = null
            )
        )
        assertEquals(
            PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE,
            PopupOutcomeDecision.evaluateWindowState(
                targetPackage = "com.example.app",
                targetWindowId = 200,
                activePackage = "com.android.systemui",
                activeWindowId = 300,
                visibleWindowIds = setOf(300)
            )
        )
    }
}
