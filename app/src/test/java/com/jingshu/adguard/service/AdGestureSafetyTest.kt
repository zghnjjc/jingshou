package com.jingshu.adguard.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdGestureSafetyTest {
    private val ad = AdGestureSafety.Window(1, 1, 0, 0, 1000, 2000)

    @Test fun `same package dialog over touch point blocks gesture`() {
        val dialog = AdGestureSafety.Window(2, 2, 600, 0, 1000, 500)
        assertFalse(AdGestureSafety.canTap(1, 2, 800, 200, listOf(ad, dialog)))
        assertFalse(AdGestureSafety.canTap(1, 1, 800, 200, listOf(ad, dialog)))
        assertTrue(AdGestureSafety.canTap(1, 1, 400, 200, listOf(ad, dialog)))
    }

    @Test fun `missing window and out of window coordinates fail closed`() {
        assertFalse(AdGestureSafety.canTap(1, 1, 200, 200, emptyList()))
        assertFalse(AdGestureSafety.canTap(1, 1, 1200, 200, listOf(ad)))
    }
}
