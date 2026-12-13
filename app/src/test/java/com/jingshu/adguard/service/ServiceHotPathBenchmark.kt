package com.jingshu.adguard.service

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.engine.EventFilter
import com.jingshu.adguard.engine.SkipPollPlan
import com.jingshu.adguard.engine.TraversalWorkLimiter
import com.jingshu.adguard.engine.WindowInspectionPolicy
import com.jingshu.adguard.util.MonotonicClock
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 microbenchmark suite for service-layer hot paths.
 *
 * Heavy benchmarks are gated by `-Djingshu.bench=true` so normal unit test runs stay fast.
 */
class ServiceHotPathBenchmark {

    private var clockMs = 10_000L
    private lateinit var originalClock: () -> Long

    @Before
    fun setUp() {
        originalClock = MonotonicClock.now
        clockMs = 10_000L
        MonotonicClock.now = { clockMs }
        EventFilter.reset()
    }

    @After
    fun tearDown() {
        EventFilter.reset()
        MonotonicClock.now = originalClock
    }

    @Test
    fun smoke_service_hot_paths_execute_cleanly() {
        assertTrue(runSkipSessionCycle() > 0)
        assertTrue(runPopupSessionBurst() > 0)
        assertTrue(runGestureSafetyBatch() > 0)
        assertTrue(runGestureSafetyIndexedBatch().first > 0)
        assertTrue(runOutcomeAndGeometryBatch() > 0)
        assertTrue(runEventStormRoutingBatch().first > 0)
        assertTrue(runFastPathEventStormBatch().first > 0)
    }

    @Test
    fun benchmark_skipSessionState_lifecycle_and_unavailable() {
        assumeBenchEnabled()
        runBenchmark(
            name = "service_skip_session_lifecycle",
            warmupRounds = 6,
            measureRounds = 15,
            opsPerRound = 2_000
        ) {
            var sink = 0
            repeat(2_000) { sink += runSkipSessionCycle() }
            sink.toLong()
        }
    }

    @Test
    fun benchmark_popupSessionState_event_storm_and_unavailable() {
        assumeBenchEnabled()
        runBenchmark(
            name = "service_popup_session_storm",
            warmupRounds = 6,
            measureRounds = 15,
            opsPerRound = 2_000
        ) {
            var sink = 0
            repeat(2_000) { sink += runPopupSessionBurst() }
            sink.toLong()
        }
    }

    @Test
    fun benchmark_adGestureSafety_canTap_8_windows() {
        assumeBenchEnabled()
        runBenchmark(
            name = "service_ad_gesture_safety_8win",
            warmupRounds = 6,
            measureRounds = 15,
            opsPerRound = 20_000
        ) {
            var sink = 0
            repeat(20_000) { sink += runGestureSafetyBatch() }
            sink.toLong()
        }
    }

    @Test
    fun benchmark_popupOutcomeDecision_screenBounds_gestureGate() {
        assumeBenchEnabled()
        runBenchmark(
            name = "service_outcome_bounds_gate",
            warmupRounds = 6,
            measureRounds = 15,
            opsPerRound = 20_000
        ) {
            var sink = 0
            repeat(20_000) { sink += runOutcomeAndGeometryBatch() }
            sink.toLong()
        }
    }

    @Test
    fun benchmark_service_event_storm_routing_1000_events() {
        assumeBenchEnabled()
        var lastInspections = 0
        runBenchmark(
            name = "service_event_storm_1000",
            warmupRounds = 5,
            measureRounds = 15,
            opsPerRound = 1_000,
            extraMetrics = { "inspections_per_1k=$lastInspections" }
        ) {
            val (sink, inspections) = runEventStormRoutingBatch()
            lastInspections = inspections
            sink.toLong()
        }
    }

    @Test
    fun benchmark_service_fast_path_event_storm_1000_events() {
        assumeBenchEnabled()
        var lastMainDrops = 0
        var lastInspections = 0
        runBenchmark(
            name = "service_fast_path_storm_1000",
            warmupRounds = 5,
            measureRounds = 15,
            opsPerRound = 1_000,
            extraMetrics = { "main_thread_drops_per_1k=$lastMainDrops|inspections_per_1k=$lastInspections" }
        ) {
            val (sink, drops, inspections) = runFastPathEventStormBatch()
            lastMainDrops = drops
            lastInspections = inspections
            sink.toLong()
        }
    }

    @Test
    fun benchmark_adGestureSafety_canTapIndexed_8_windows() {
        assumeBenchEnabled()
        var lastBoundsReads = 0
        runBenchmark(
            name = "service_ad_gesture_safety_indexed_8win",
            warmupRounds = 6,
            measureRounds = 15,
            opsPerRound = 20_000,
            extraMetrics = { "bounds_reads_per_batch=$lastBoundsReads" }
        ) {
            var sink = 0
            var reads = 0
            repeat(20_000) {
                val (h, r) = runGestureSafetyIndexedBatch()
                sink += h
                reads = r
            }
            lastBoundsReads = reads
            sink.toLong()
        }
    }

    private fun runSkipSessionCycle(): Int {
        val state = SkipSessionState()
        val pkg = "com.example.feedapp"
        var score = 0
        if (state.shouldSeekSkip(pkg)) score++
        val id1 = state.markDispatched(pkg) ?: return score
        if (state.isAwaitingResult(pkg, id1)) score++
        repeat(SkipSessionState.MAX_UNAVAILABLE_RECHECKS + 1) {
            if (state.onObservationUnavailable(pkg, id1) != SkipSessionState.ObservationRecovery.STALE) score++
        }
        val id2 = state.markDispatched(pkg) ?: return score
        if (state.onTargetStillVisible(pkg, id2)) score++
        val id3 = state.markDispatched(pkg) ?: return score
        if (state.onTargetGone(pkg, id3)) score++
        state.onNewForegroundSession()
        if (state.shouldSeekSkip(pkg)) score++
        return score
    }

    private fun runPopupSessionBurst(): Int {
        val state = PopupSessionState()
        val pkg = "com.example.shopapp"
        val baseKey = PopupSessionState.Key(pkg, 42, "node-a")
        val altKey = PopupSessionState.Key(pkg, 42, "node-b")
        var score = 0
        val id1 = state.markDispatched(baseKey) ?: return score
        // Simulate 16 content-change events while WAITING for observation
        repeat(16) {
            if (!state.needsPresenceObservation(altKey)) score++
            if (state.dispatchStatus(altKey) == PopupSessionState.DispatchStatus.WAITING) score++
        }
        // Simulate overlay rechecks and release
        repeat(PopupSessionState.MAX_UNAVAILABLE_CHECKS + 1) {
            if (state.onUnavailable(baseKey, id1) != PopupSessionState.Recovery.STALE) score++
        }
        val id2 = state.markDispatched(altKey) ?: return score
        if (state.onStillVisible(altKey, id2)) score++
        val id3 = state.markDispatched(altKey) ?: return score
        if (!state.onStillVisible(altKey, id3)) score++
        // Presence observations while EXHAUSTED, then disappearance resets
        repeat(4) {
            if (state.needsPresenceObservation(altKey)) {
                state.onWindowObserved(altKey, targetPresent = true)
                score++
            }
        }
        state.onWindowObserved(altKey, targetPresent = false)
        if (state.canDispatch(altKey)) score++
        return score
    }

    private val realisticWindows = listOf(
        AdGestureSafety.Window(1, 1, 0, 0, 1080, 2400),        // wallpaper / base
        AdGestureSafety.Window(2, 2, 0, 0, 1080, 2400),        // host activity
        AdGestureSafety.Window(3, 3, 60, 320, 1020, 1980),     // popup ad window
        AdGestureSafety.Window(4, 4, 0, 0, 1080, 96),          // status bar
        AdGestureSafety.Window(5, 4, 0, 2320, 1080, 2400),     // navigation bar
        AdGestureSafety.Window(6, 5, 840, 1100, 1080, 1340),   // floating bubble
        AdGestureSafety.Window(7, 6, 120, 2000, 960, 2180),    // toast overlay
        AdGestureSafety.Window(8, 2, 0, 0, 1080, 2400)         // background split
    )

    private fun runGestureSafetyBatch(): Int {
        var hits = 0
        // Unobscured close button in popup window
        if (AdGestureSafety.canTap(3, 3, 960, 380, realisticWindows)) hits++
        // Obscured by floating bubble
        if (!AdGestureSafety.canTap(3, 3, 960, 1200, realisticWindows)) hits++
        // Active window mismatch
        if (!AdGestureSafety.canTap(3, 2, 960, 380, realisticWindows)) hits++
        // Outside target bounds
        if (!AdGestureSafety.canTap(3, 3, 1050, 380, realisticWindows)) hits++
        return hits
    }

    private fun runGestureSafetyIndexedBatch(): Pair<Int, Int> {
        var hits = 0
        var boundsReads = 0
        val wins = realisticWindows
        val n = wins.size
        if (AdGestureSafety.canTapIndexed(3, 3, 960, 380, n, { wins[it].id }, { wins[it].layer }, { i, x, y -> boundsReads++; wins[i].contains(x, y) })) hits++
        if (!AdGestureSafety.canTapIndexed(3, 3, 960, 1200, n, { wins[it].id }, { wins[it].layer }, { i, x, y -> boundsReads++; wins[i].contains(x, y) })) hits++
        if (!AdGestureSafety.canTapIndexed(3, 2, 960, 380, n, { wins[it].id }, { wins[it].layer }, { i, x, y -> boundsReads++; wins[i].contains(x, y) })) hits++
        if (!AdGestureSafety.canTapIndexed(3, 3, 1050, 380, n, { wins[it].id }, { wins[it].layer }, { i, x, y -> boundsReads++; wins[i].contains(x, y) })) hits++
        return hits to boundsReads
    }

    private val fullScreen = ScreenBounds(0, 0, 1080, 2400)
    private val visibleWindowIds = setOf(1, 2, 3, 4, 5)

    private fun runOutcomeAndGeometryBatch(): Int {
        var score = 0
        val same = PopupOutcomeDecision.evaluateWindowState("com.example.app", 3, "com.example.app", 3, visibleWindowIds)
        val gone = PopupOutcomeDecision.evaluateWindowState("com.example.app", 9, "com.example.app", 2, visibleWindowIds)
        val obscured = PopupOutcomeDecision.evaluateWindowState("com.example.app", 3, "com.example.app", 6, visibleWindowIds)
        val otherPkg = PopupOutcomeDecision.evaluateWindowState("com.example.app", 3, "com.android.systemui", 4, visibleWindowIds)
        if (same == PopupOutcomeDecision.WindowCheckResult.SAME_ACTIVE_WINDOW) score++
        if (gone == PopupOutcomeDecision.WindowCheckResult.TARGET_WINDOW_GONE) score++
        if (obscured == PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE) score++
        if (otherPkg == PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE) score++
        if (fullScreen.containsRect(880, 140, 1040, 220)) score++
        if (fullScreen.containsCenter(880, 140, 1040, 220)) score++
        if (!fullScreen.containsCenter(-200, 140, -40, 220)) score++
        if (GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = 450L)) score++
        if (!GestureGate.allowsGesture(hasForegroundSession = true, elapsedMs = 150L)) score++
        return score
    }

    private val dynamicProtected = setOf("com.thirdparty.launcher", "com.thirdparty.ime", "com.oem.keyboard")
    private val stormPackages = arrayOf(
        "com.example.reader",
        "com.example.reader",
        "com.example.reader",
        "com.android.systemui",
        "com.thirdparty.ime",
        "com.miui.home",
        "com.example.video",
        "com.android.settings"
    )
    private val stormEventTypes = intArrayOf(
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_SCROLLED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_SCROLLED
    )

    private fun runEventStormRoutingBatch(): Pair<Int, Int> {
        EventFilter.reset()
        val skipSession = SkipSessionState()
        val popupSession = PopupSessionState()
        val limiter = TraversalWorkLimiter(now = { clockMs })
        var sink = 0
        var inspections = 0
        var pollAttempt = 1

        // Seed foreground session
        EventFilter.evaluate("com.example.reader", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)

        for (i in 0 until 1_000) {
            clockMs += 45L
            val pkg = stormPackages[i and 7]
            val type = stormEventTypes[i and 7]
            val decision = EventFilter.evaluate(pkg, type)
            if (!decision.process) continue
            if (decision.startedSession) {
                skipSession.onNewForegroundSession()
                popupSession.reset()
                pollAttempt = 1
            }
            if (!WindowInspectionPolicy.allowsInspection(pkg, settingsReady = true, adClicksEnabled = true, extraForbiddenPackages = dynamicProtected)) {
                continue
            }
            if (!limiter.allowsWork()) continue
            inspections++
            val popupKey = PopupSessionState.Key(pkg, 100 + (i and 3))
            if (popupSession.needsPresenceObservation(popupKey)) {
                popupSession.onWindowObserved(popupKey, targetPresent = false)
            }
            if (skipSession.shouldSeekSkip(pkg) && EventFilter.isSplashWindowActive(pkg)) {
                val interval = SkipPollPlan.intervalForAttempt(pollAttempt)
                if (interval > 0L) {
                    sink += interval.toInt()
                    pollAttempt++
                }
            }
            limiter.record(2L)
            sink++
        }
        return sink to inspections
    }

    private fun runFastPathEventStormBatch(): Triple<Int, Int, Int> {
        EventFilter.reset()
        val fastPath = ServiceFastPath().apply { updateDynamicProtected(dynamicProtected) }
        val skipSession = SkipSessionState()
        val popupSession = PopupSessionState()
        val limiter = TraversalWorkLimiter(now = { clockMs })
        var sink = 0
        var mainDrops = 0
        var inspections = 0
        var pollAttempt = 1

        // Seed foreground session
        EventFilter.evaluate("com.example.reader", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        fastPath.updateForegroundState("com.example.reader", forbidden = false, splashSeekActive = true, waitingPopupPackage = null, waitingPopupWindowId = -1)

        for (i in 0 until 1_000) {
            clockMs += 45L
            val pkg = stormPackages[i and 7]
            val type = stormEventTypes[i and 7]
            val winId = 100 + (i and 3)
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                !fastPath.shouldAcceptNonStateEvent(pkg, type, winId, canClosePopup = true, canSkipSplash = true)
            ) {
                mainDrops++
                continue
            }
            val decision = EventFilter.evaluate(pkg, type)
            if (!decision.process) continue
            if (decision.startedSession) {
                skipSession.onNewForegroundSession()
                popupSession.reset()
                pollAttempt = 1
            }
            val forbidden = fastPath.isPackageForbidden(pkg)
            val splashSeek = !forbidden && skipSession.shouldSeekSkip(pkg) && EventFilter.isSplashWindowActive(pkg)
            if (!ServiceFastPath.isSystemUiPackage(pkg)) {
                fastPath.updateForegroundState(pkg, forbidden, splashSeek, popupSession.waitingPackageOrNull(), popupSession.waitingWindowIdOrNone())
            } else {
                fastPath.onSystemUiOverlay()
            }
            if (forbidden || !limiter.allowsWork()) continue
            inspections++
            if (popupSession.needsPresenceObservation(pkg, winId)) {
                popupSession.onWindowObserved(pkg, winId, targetPresent = false)
            }
            if (splashSeek) {
                val interval = SkipPollPlan.intervalForAttempt(pollAttempt)
                if (interval > 0L) {
                    sink += interval.toInt()
                    pollAttempt++
                }
            }
            limiter.record(2L)
            sink++
        }
        return Triple(sink, mainDrops, inspections)
    }

    private fun assumeBenchEnabled() {
        Assume.assumeTrue("Pass -Djingshu.bench=true to run benchmarks", System.getProperty("jingshu.bench") == "true")
    }

    private fun runBenchmark(
        name: String,
        warmupRounds: Int,
        measureRounds: Int,
        opsPerRound: Int,
        extraMetrics: (() -> String)? = null,
        block: () -> Long
    ) {
        var checksum = 0L
        repeat(warmupRounds) { checksum = checksum xor block() }

        val elapsedNanos = LongArray(measureRounds)
        val allocBytes = LongArray(measureRounds)
        val tracker = threadAllocTracker

        for (r in 0 until measureRounds) {
            val allocBefore = tracker?.invoke() ?: -1L
            val t0 = System.nanoTime()
            checksum = checksum xor block()
            val dt = System.nanoTime() - t0
            val allocAfter = tracker?.invoke() ?: -1L
            elapsedNanos[r] = dt
            allocBytes[r] = if (allocBefore >= 0L && allocAfter >= allocBefore) allocAfter - allocBefore else -1L
        }

        elapsedNanos.sort()
        val medianNs = elapsedNanos[measureRounds / 2]
        val p95Ns = elapsedNanos[((measureRounds - 1) * 95) / 100]
        val medianUsPerOp = (medianNs.toDouble() / opsPerRound) / 1_000.0
        val p95UsPerOp = (p95Ns.toDouble() / opsPerRound) / 1_000.0
        val opsPerSec = if (medianNs > 0L) (opsPerRound.toDouble() * 1_000_000_000.0) / medianNs.toDouble() else 0.0
        val validAllocs = allocBytes.filter { it >= 0L }.sorted()
        val allocPerOp = if (validAllocs.isNotEmpty()) validAllocs[validAllocs.size / 2].toDouble() / opsPerRound else -1.0

        val extra = extraMetrics?.invoke()?.takeIf { it.isNotBlank() }?.let { "|$it" }.orEmpty()
        println(
            String.format(
                Locale.US,
                "BENCH|%s|median_us=%.4f|p95_us=%.4f|ops_per_sec=%.1f|alloc_bytes_per_op=%.2f%s|checksum=%d",
                name, medianUsPerOp, p95UsPerOp, opsPerSec, allocPerOp, extra, checksum
            )
        )
    }

    companion object {
        private val threadAllocTracker: (() -> Long)? = buildThreadAllocTracker()

        private fun buildThreadAllocTracker(): (() -> Long)? = try {
            val mgmt = Class.forName("java.lang.management.ManagementFactory")
            val bean = mgmt.getMethod("getThreadMXBean").invoke(null)
            val iface = Class.forName("com.sun.management.ThreadMXBean")
            if (bean == null || !iface.isInstance(bean)) {
                null
            } else {
                val currentMethod = try { iface.getMethod("getCurrentThreadAllocatedBytes") } catch (_: Throwable) { null }
                if (currentMethod != null && (currentMethod.invoke(bean) as Long) >= 0L) {
                    { currentMethod.invoke(bean) as Long }
                } else {
                    val byId = iface.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
                    val idMethod = try {
                        Thread::class.java.getMethod("threadId")
                    } catch (_: Throwable) {
                        Thread::class.java.getMethod("getId")
                    }
                    val probeId = idMethod.invoke(Thread.currentThread()) as Long
                    if ((byId.invoke(bean, probeId) as Long) >= 0L) {
                        { byId.invoke(bean, idMethod.invoke(Thread.currentThread()) as Long) as Long }
                    } else {
                        null
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }
}
