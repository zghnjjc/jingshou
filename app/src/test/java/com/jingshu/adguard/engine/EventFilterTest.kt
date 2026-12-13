package com.jingshu.adguard.engine

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.util.MonotonicClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EventFilterTest {

    private var clockMs = 1_000L
    private lateinit var originalClock: () -> Long

    @Before
    fun setUp() {
        originalClock = MonotonicClock.now
        clockMs = 1_000L
        MonotonicClock.now = { clockMs }
        EventFilter.reset()
    }

    @After
    fun tearDown() {
        EventFilter.reset()
        MonotonicClock.now = originalClock
    }

    @Test
    fun `rapid A to B to A package switches within 150ms are never swallowed`() {
        val openA = EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(openA.process)
        assertTrue(openA.startedSession)

        clockMs += 40L
        val openB = EventFilter.evaluate("com.example.b", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(openB.process)
        assertTrue(openB.startedSession)

        clockMs += 40L
        val backToA = EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(backToA.process)
        assertTrue(backToA.startedSession)
        assertTrue(EventFilter.isSplashWindowActive("com.example.a"))
    }

    @Test
    fun `same foreground package window state burst within 150ms is deduped`() {
        assertTrue(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
        clockMs += 50L
        assertFalse(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
        clockMs += 110L
        assertTrue(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
    }

    @Test
    fun `systemui overlay pauses splash and returning to same app resumes without resetting timer`() {
        assertTrue(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
        clockMs += 2_000L
        assertTrue(EventFilter.isSplashWindowActive("com.example.a"))

        // Rapid pull-down of SystemUI within 150ms of last event must not be deduped
        clockMs += 20L
        assertTrue(EventFilter.evaluate("com.android.systemui", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
        assertFalse(EventFilter.isSplashWindowActive("com.example.a"))

        // Returning to app within 150ms must resume without starting a new session
        clockMs += 30L
        val resumed = EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(resumed.process)
        assertFalse(resumed.startedSession)
        assertTrue(EventFilter.isSplashWindowActive("com.example.a"))
        assertEquals(2_050L, EventFilter.splashWindowElapsedMs())
    }

    @Test
    fun `splash window expires after 15s and after 6 window changes`() {
        EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(EventFilter.isSplashWindowActive("com.example.a"))

        clockMs += 15_001L
        assertFalse(EventFilter.isSplashWindowActive("com.example.a"))

        EventFilter.reset()
        clockMs = 1_000L
        EventFilter.evaluate("com.example.b", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        repeat(5) {
            clockMs += 200L
            EventFilter.evaluate("com.example.b", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        }
        assertTrue(EventFilter.isSplashWindowActive("com.example.b"))
        clockMs += 200L
        EventFilter.evaluate("com.example.b", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertFalse(EventFilter.isSplashWindowActive("com.example.b"))
    }

    @Test
    fun `scroll events require popup phase delay of 2500ms`() {
        EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        clockMs += 2_499L
        assertFalse(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_VIEW_SCROLLED).process)
        clockMs += 1L
        assertTrue(EventFilter.evaluate("com.example.a", AccessibilityEvent.TYPE_VIEW_SCROLLED).process)
    }

    @Test
    fun `recent events cache stays bounded across many distinct packages`() {
        for (i in 1..150) {
            clockMs += 200L
            EventFilter.evaluate("com.example.app$i", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        }
        assertTrue(EventFilter.recentEventCacheSize() <= 65)
    }
}
