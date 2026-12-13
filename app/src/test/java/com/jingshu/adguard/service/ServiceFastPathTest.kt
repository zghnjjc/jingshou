package com.jingshu.adguard.service

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.engine.EventFilter
import com.jingshu.adguard.util.MonotonicClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServiceFastPathTest {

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
    fun `desiredEventTypes returns zero when protection is disabled`() {
        val fastPath = ServiceFastPath()
        assertEquals(0, fastPath.desiredEventTypes(isProtecting = false, canSkipSplash = true, canClosePopup = true))
        assertEquals(0, fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = false, canClosePopup = false))
    }

    @Test
    fun `desiredEventTypes narrows events in splash-only and forbidden modes while preserving SystemUI recovery`() {
        val fastPath = ServiceFastPath()
        // Splash-only while actively seeking splash: STATE + CONTENT, no SCROLL
        fastPath.updateForegroundState("com.example.app", forbidden = false, splashSeekActive = true, waitingPopupPackage = null, waitingPopupWindowId = -1)
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = false)
        )

        // Splash-only after splash seek ends: STATE only (0 content/scroll IPCs)
        fastPath.updateSplashSeekActive(false)
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = false)
        )

        // Forbidden foreground app (Launcher/Settings): STATE only even with popupClose enabled
        fastPath.updateForegroundState("com.android.settings", forbidden = true, splashSeekActive = false, waitingPopupPackage = null, waitingPopupWindowId = -1)
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = true)
        )

        // Transient SystemUI overlay must keep CONTENT_CHANGED so underlying app clears transientOverlay
        fastPath.onSystemUiOverlay()
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = true)
        )
        fastPath.clearTransientOverlay()
    }

    @Test
    fun `shouldAcceptNonStateEvent filters background, forbidden, post-splash, and waiting popup storms`() {
        val fastPath = ServiceFastPath()
        EventFilter.evaluate("com.example.app", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        fastPath.updateForegroundState("com.example.app", forbidden = false, splashSeekActive = true, waitingPopupPackage = null, waitingPopupWindowId = -1)

        // Background package rejected
        assertFalse(fastPath.shouldAcceptNonStateEvent("com.other.bg", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 10, canClosePopup = true, canSkipSplash = true))
        // Pre-popup-phase scroll rejected
        assertFalse(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_VIEW_SCROLLED, 10, canClosePopup = true, canSkipSplash = true))
        // Foreground content accepted during splash
        assertTrue(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 10, canClosePopup = false, canSkipSplash = true))

        // Post-splash in splash-only mode rejected
        fastPath.updateSplashSeekActive(false)
        assertFalse(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 10, canClosePopup = false, canSkipSplash = true))

        // Waiting popup same window rejected (when splash not seeking), different window accepted
        fastPath.updateWaitingPopup("com.example.app", 77)
        assertFalse(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 77, canClosePopup = true, canSkipSplash = true))
        assertTrue(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 78, canClosePopup = true, canSkipSplash = true))

        // Scroll accepted after 2500ms popup phase when canClosePopup = true
        clockMs += 2_600L
        assertTrue(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_VIEW_SCROLLED, 78, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldAcceptNonStateEvent("com.example.app", AccessibilityEvent.TYPE_VIEW_SCROLLED, 78, canClosePopup = false, canSkipSplash = true))
    }

    @Test
    fun `policy cache matches static and dynamic protected packages and invalidates on update`() {
        val fastPath = ServiceFastPath()
        assertTrue(fastPath.isPackageForbidden("com.android.settings"))
        assertFalse(fastPath.isPackageForbidden("com.thirdparty.customhome"))

        fastPath.updateDynamicProtected(setOf("com.thirdparty.customhome"))
        assertTrue(fastPath.isPackageForbidden("com.thirdparty.customhome"))
        assertTrue(fastPath.isPackageForbidden("com.thirdparty.customhome"))
    }

    @Test
    fun `pollDeferDelayMs defers duplicate poll immediately after event inspection`() {
        assertEquals(0L, ServiceFastPath.pollDeferDelayMs(nowMs = 1_000L, lastInspectedAtMs = 0L, samePackage = true))
        assertEquals(90L, ServiceFastPath.pollDeferDelayMs(nowMs = 1_030L, lastInspectedAtMs = 1_000L, samePackage = true, minGapMs = 120L))
        assertEquals(0L, ServiceFastPath.pollDeferDelayMs(nowMs = 1_120L, lastInspectedAtMs = 1_000L, samePackage = true, minGapMs = 120L))
        assertEquals(0L, ServiceFastPath.pollDeferDelayMs(nowMs = 1_030L, lastInspectedAtMs = 1_000L, samePackage = false, minGapMs = 120L))
    }

    @Test
    fun `AdGestureSafety canTapIndexed skips lower-layer bounds reads and matches canTap`() {
        val windows = listOf(
            AdGestureSafety.Window(1, 1, 0, 0, 1080, 2400),
            AdGestureSafety.Window(2, 2, 0, 0, 1080, 2400),
            AdGestureSafety.Window(3, 3, 60, 320, 1020, 1980),
            AdGestureSafety.Window(4, 4, 840, 1100, 1080, 1340)
        )
        var boundsReads = 0
        val ok = AdGestureSafety.canTapIndexed(
            targetWindowId = 3,
            activeWindowId = 3,
            x = 960,
            y = 380,
            count = windows.size,
            idAt = { windows[it].id },
            layerAt = { windows[it].layer },
            containsAt = { idx, x, y ->
                boundsReads++
                windows[idx].contains(x, y)
            }
        )
        assertTrue(ok)
        // Only window 3 (target) and window 4 (layer >= 3) should have bounds read; layers 1 & 2 are skipped!
        assertEquals(2, boundsReads)

        val obscured = AdGestureSafety.canTapIndexed(
            targetWindowId = 3,
            activeWindowId = 3,
            x = 960,
            y = 1200,
            count = windows.size,
            idAt = { windows[it].id },
            layerAt = { windows[it].layer },
            containsAt = { idx, x, y -> windows[idx].contains(x, y) }
        )
        assertFalse(obscured)
    }

    @Test
    fun `PopupSessionState window-id helpers match Key-based waiting and exhausted states`() {
        val state = PopupSessionState()
        val key = PopupSessionState.Key("com.example.app", 55, "node")
        assertNull(state.waitingPackageOrNull())
        assertEquals(-1, state.waitingWindowIdOrNone())

        val id1 = state.markDispatched(key)!!
        assertTrue(state.isWaitingForWindow("com.example.app", 55))
        assertFalse(state.isWaitingForWindow("com.example.app", 56))
        assertEquals("com.example.app", state.waitingPackageOrNull())
        assertEquals(55, state.waitingWindowIdOrNone())
        assertFalse(state.needsPresenceObservation("com.example.app", 55))

        assertTrue(state.onStillVisible(key, id1))
        assertFalse(state.isWaitingForWindow("com.example.app", 55))
        assertTrue(state.needsPresenceObservation("com.example.app", 55))

        val id2 = state.markDispatched(key)!!
        assertTrue(state.onStillVisible(key, id2))
        val id3 = state.markDispatched(key)!!
        assertFalse(state.onStillVisible(key, id3))
        assertTrue(state.isExhaustedForWindow("com.example.app", 55))

        state.onWindowObserved("com.example.app", 55, targetPresent = false)
        assertFalse(state.isExhaustedForWindow("com.example.app", 55))
        assertTrue(state.canDispatch(key))
    }

    @Test
    fun `target to self to target foreground switch resets session and restores splash seek`() {
        val fastPath = ServiceFastPath()
        val skipSession = SkipSessionState()
        val target = "com.jingshu.adhost"
        val self = "com.jingshu.adguard"
        fastPath.setSelfPackage(self)

        // 1. Target enters foreground, dispatches skip, and finishes target-gone.
        val enterTarget1 = EventFilter.evaluate(target, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(enterTarget1.process)
        assertTrue(enterTarget1.startedSession)
        skipSession.onNewForegroundSession()
        assertTrue(skipSession.shouldSeekSkip(target))
        assertTrue(EventFilter.isSplashWindowActive(target))
        fastPath.updateForegroundState(
            packageName = target,
            forbidden = false,
            splashSeekActive = true,
            waitingPopupPackage = null,
            waitingPopupWindowId = ServiceFastPath.NO_WINDOW_ID
        )
        val dispatchId = skipSession.markDispatched(target)!!
        assertTrue(skipSession.onTargetGone(target, dispatchId))
        assertFalse(skipSession.shouldSeekSkip(target))

        // 2. Transient SystemUI overlay followed by switching to self package.
        val enterSystemUi = EventFilter.evaluate("com.android.systemui", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(enterSystemUi.process)
        fastPath.onSystemUiOverlay()
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = true)
        )

        assertTrue(fastPath.shouldForwardToWorker(self, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 20, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldForwardToWorker(self, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 20, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldAcceptNonStateEvent(self, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 20, canClosePopup = true, canSkipSplash = true))

        val enterSelf = EventFilter.evaluate(self, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(enterSelf.process)
        assertTrue(enterSelf.startedSession)
        skipSession.onNewForegroundSession()
        fastPath.clearTransientOverlay()
        assertTrue(fastPath.isPackageForbidden(self))
        fastPath.updateForegroundState(
            packageName = self,
            forbidden = true,
            splashSeekActive = false,
            waitingPopupPackage = null,
            waitingPopupWindowId = ServiceFastPath.NO_WINDOW_ID
        )
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = true)
        )

        // Self non-state events remain rejected even after popup phase delay elapses.
        clockMs += 2_600L
        assertFalse(fastPath.shouldForwardToWorker(self, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 20, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldAcceptNonStateEvent(self, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 20, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldForwardToWorker(self, AccessibilityEvent.TYPE_VIEW_SCROLLED, 20, canClosePopup = true, canSkipSplash = true))
        assertFalse(fastPath.shouldAcceptNonStateEvent(self, AccessibilityEvent.TYPE_VIEW_SCROLLED, 20, canClosePopup = true, canSkipSplash = true))

        // 3. Returning to target starts a new session and restores splash skip seeking.
        clockMs += 50L
        assertTrue(fastPath.shouldForwardToWorker(target, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 10, canClosePopup = true, canSkipSplash = true))
        val enterTarget2 = EventFilter.evaluate(target, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        assertTrue(enterTarget2.process)
        assertTrue(enterTarget2.startedSession)
        assertTrue(EventFilter.isSplashWindowActive(target))
        skipSession.onNewForegroundSession()
        assertTrue(skipSession.shouldSeekSkip(target))
        assertFalse(fastPath.isPackageForbidden(target))
        fastPath.updateForegroundState(
            packageName = target,
            forbidden = false,
            splashSeekActive = true,
            waitingPopupPackage = null,
            waitingPopupWindowId = ServiceFastPath.NO_WINDOW_ID
        )
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED,
            fastPath.desiredEventTypes(isProtecting = true, canSkipSplash = true, canClosePopup = true)
        )
    }
}
