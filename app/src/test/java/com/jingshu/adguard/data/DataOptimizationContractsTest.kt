package com.jingshu.adguard.data

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.model.WindowEventTypes
import com.jingshu.adguard.data.seed.DefaultRules
import com.jingshu.adguard.ui.DeviceCheckReader
import com.jingshu.adguard.util.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DataOptimizationContractsTest {

    @Test
    fun `window event resolveEventType and matches stay consistent with BY_NAME`() {
        for ((name, type) in WindowEventTypes.BY_NAME) {
            assertEquals(type, WindowEventTypes.resolveEventType(name))
            assertTrue(WindowEventTypes.matches(name, type))
            assertFalse(WindowEventTypes.matches(name, type + 1))
        }
        assertEquals(0, WindowEventTypes.resolveEventType("UNKNOWN_EVENT"))
        assertTrue(WindowEventTypes.matches("UNKNOWN_EVENT", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
    }

    @Test
    fun `monotonic clock elapsedMs respects test override and restores cleanly`() {
        val original = MonotonicClock.now
        var tick = 42_000L
        MonotonicClock.now = { tick }
        try {
            assertEquals(42_000L, MonotonicClock.elapsedMs())
            tick = 99_500L
            assertEquals(99_500L, MonotonicClock.elapsedMs())
        } finally {
            MonotonicClock.now = original
        }
    }

    @Test
    fun `default rules returns cached singleton matching DEFAULT_RULE_COUNT`() {
        val first = DefaultRules.getDefaultRules()
        val second = DefaultRules.getDefaultRules()
        assertSame(first, second)
        assertEquals(DefaultRules.DEFAULT_RULE_COUNT, first.size)
        assertEquals(DefaultRules.defaultRuleIds, first.map { it.ruleId }.toSet())
    }

    @Test
    fun `device check reader colon scanner matches full and short component names`() {
        val full = "com.jingshu.adguard/com.jingshu.adguard.service.AdGuardAccessibilityService"
        val short = "com.jingshu.adguard/.service.AdGuardAccessibilityService"
        assertTrue(DeviceCheckReader.containsComponent(full, full, short))
        assertTrue(DeviceCheckReader.containsComponent("com.other/.Svc : $short : com.third/.Svc", full, short))
        assertTrue(DeviceCheckReader.containsComponent(short.uppercase(), full, short))
        assertFalse(DeviceCheckReader.containsComponent("", full, short))
        assertFalse(DeviceCheckReader.containsComponent("com.other/.Svc:${short}Extra", full, short))
        assertFalse(DeviceCheckReader.containsComponent("prefix$short", full, short))
    }
}
