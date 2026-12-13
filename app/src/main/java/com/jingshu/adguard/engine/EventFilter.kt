package com.jingshu.adguard.engine

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.model.WindowEventTypes
import com.jingshu.adguard.util.MonotonicClock

/** Filters, deduplicates, and tracks foreground splash/popup session timing. */
object EventFilter {
    internal data class EventDecision(val process: Boolean, val startedSession: Boolean)

    private val IGNORE = EventDecision(process = false, startedSession = false)
    private val PROCESS_EXISTING = EventDecision(process = true, startedSession = false)
    private val PROCESS_STARTED = EventDecision(process = true, startedSession = true)

    private const val DEDUP_WINDOW_MS = 150L
    private const val MAX_RECENT_EVENTS = 64
    private const val HARD_MAX_RECENT_EVENTS = 128
    private const val TABLE_CAPACITY = 256
    private const val TABLE_MASK = TABLE_CAPACITY - 1
    private const val SPLASH_WINDOW_MS = 15_000L
    private const val SPLASH_MAX_WINDOW_CHANGES = 6
    private const val POPUP_PHASE_DELAY_MS = 2500L

    private val dedupLock = Any()
    private val tablePkgs = arrayOfNulls<String>(TABLE_CAPACITY)
    private val tableTypes = IntArray(TABLE_CAPACITY)
    private val tableTimes = LongArray(TABLE_CAPACITY)
    private val scratchPkgs = arrayOfNulls<String>(TABLE_CAPACITY)
    private val scratchTypes = IntArray(TABLE_CAPACITY)
    private val scratchTimes = LongArray(TABLE_CAPACITY)
    private var recentCount = 0

    @Volatile private var lastEventStartedSession = false
    @Volatile private var foregroundPackage: String? = null
    @Volatile private var foregroundSince = 0L
    @Volatile private var windowChangeCount = 0
    @Volatile private var transientOverlayVisible = false

    /** Kept separate from [WindowEventTypes] so [WindowEventContractTest] detects drift. */
    internal val HANDLED_EVENT_TYPES: Set<Int> = setOf(
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        AccessibilityEvent.TYPE_VIEW_SCROLLED
    )

    fun isHandledEventType(eventType: Int): Boolean =
        eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED

    /** Zero-allocation volatile pre-filter for non-state events on the Main thread. */
    fun canQuickAcceptNonStateEvent(packageName: CharSequence, eventType: Int): Boolean {
        val fg = foregroundPackage ?: return false
        if (!contentEquals(packageName, fg)) return false
        return when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> true
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val start = foregroundSince
                !transientOverlayVisible && start != 0L && (MonotonicClock.elapsedMs() - start >= POPUP_PHASE_DELAY_MS)
            }
            else -> false
        }
    }

    fun shouldProcess(event: AccessibilityEvent) = evaluate(event.packageName?.toString(), event.eventType).process

    internal fun evaluate(packageName: String?, eventType: Int): EventDecision {
        lastEventStartedSession = false
        if (packageName.isNullOrEmpty() || !isHandledEventType(eventType)) return IGNORE
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && packageName != foregroundPackage) return IGNORE
        val now = MonotonicClock.elapsedMs()
        if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && !isPopupPhaseAt(packageName, now)) return IGNORE
        val bypassDedup = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            if (isSystemUi(packageName)) !transientOverlayVisible else (packageName != foregroundPackage || transientOverlayVisible)

        synchronized(dedupLock) {
            val prev = getRecentTimestampLocked(packageName, eventType)
            if (!bypassDedup && prev != Long.MIN_VALUE && now - prev < DEDUP_WINDOW_MS) return IGNORE
            if (recentCount > MAX_RECENT_EVENTS) {
                pruneLocked(now - DEDUP_WINDOW_MS * 10L)
                if (recentCount > HARD_MAX_RECENT_EVENTS) clearTableLocked()
            }
            putRecentTimestampLocked(packageName, eventType, now)
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) onWindowStateChanged(packageName, now)
        return if (lastEventStartedSession) PROCESS_STARTED else PROCESS_EXISTING
    }

    fun isSplashWindowActive(packageName: String): Boolean {
        val elapsed = activeElapsedMs(packageName)
        return elapsed >= 0L && elapsed <= SPLASH_WINDOW_MS && windowChangeCount <= SPLASH_MAX_WINDOW_CHANGES
    }

    fun didLastEventStartSession() = lastEventStartedSession
    fun splashWindowElapsedMs(): Long {
        val start = foregroundSince
        return if (start == 0L) 0L else MonotonicClock.elapsedMs() - start
    }
    fun hasForegroundSession() = foregroundSince != 0L
    fun clearTransientOverlay() { transientOverlayVisible = false }
    internal fun recentEventCacheSize(): Int = synchronized(dedupLock) { recentCount }

    fun reset() {
        synchronized(dedupLock) { clearTableLocked() }
        foregroundPackage = null
        foregroundSince = 0L
        windowChangeCount = 0
        transientOverlayVisible = false
        lastEventStartedSession = false
    }

    private fun clearTableLocked() {
        tablePkgs.fill(null)
        recentCount = 0
    }

    private fun getRecentTimestampLocked(pkg: String, eventType: Int): Long {
        var slot = ((pkg.hashCode() * 31) xor eventType) and TABLE_MASK
        while (true) {
            val existing = tablePkgs[slot] ?: return Long.MIN_VALUE
            if (tableTypes[slot] == eventType && existing == pkg) return tableTimes[slot]
            slot = (slot + 1) and TABLE_MASK
        }
    }

    private fun putRecentTimestampLocked(pkg: String, eventType: Int, now: Long) {
        var slot = ((pkg.hashCode() * 31) xor eventType) and TABLE_MASK
        while (true) {
            val existing = tablePkgs[slot]
            if (existing == null) {
                tablePkgs[slot] = pkg
                tableTypes[slot] = eventType
                tableTimes[slot] = now
                recentCount++
                return
            }
            if (tableTypes[slot] == eventType && existing == pkg) {
                tableTimes[slot] = now
                return
            }
            slot = (slot + 1) and TABLE_MASK
        }
    }

    private fun pruneLocked(cutoff: Long) {
        var live = 0
        var i = 0
        while (i < TABLE_CAPACITY) {
            val p = tablePkgs[i]
            if (p != null) {
                val t = tableTimes[i]
                if (t >= cutoff) {
                    scratchPkgs[live] = p
                    scratchTypes[live] = tableTypes[i]
                    scratchTimes[live] = t
                    live++
                }
                tablePkgs[i] = null
            }
            i++
        }
        recentCount = 0
        i = 0
        while (i < live) {
            val p = scratchPkgs[i]!!
            scratchPkgs[i] = null
            putRecentTimestampLocked(p, scratchTypes[i], scratchTimes[i])
            i++
        }
    }

    private fun contentEquals(cs: CharSequence, s: String): Boolean {
        if (cs === s) return true
        val len = s.length
        if (cs.length != len) return false
        var i = 0
        while (i < len) {
            if (cs[i] != s[i]) return false
            i++
        }
        return true
    }

    private fun isSystemUi(packageName: String) = packageName == "com.android.systemui" || packageName.endsWith(".systemui")

    private fun isPopupPhaseAt(packageName: String, now: Long): Boolean {
        val start = foregroundSince
        return packageName == foregroundPackage && !transientOverlayVisible && start != 0L && (now - start >= POPUP_PHASE_DELAY_MS)
    }

    private fun activeElapsedMs(packageName: String): Long {
        val start = foregroundSince
        return if (packageName == foregroundPackage && !transientOverlayVisible && start != 0L) {
            MonotonicClock.elapsedMs() - start
        } else {
            -1L
        }
    }

    private fun onWindowStateChanged(packageName: String, now: Long) {
        if (isSystemUi(packageName)) {
            transientOverlayVisible = true
            return
        }
        transientOverlayVisible = false
        if (packageName != foregroundPackage) {
            foregroundPackage = packageName
            foregroundSince = now
            windowChangeCount = 1
            lastEventStartedSession = true
        } else {
            windowChangeCount++
        }
    }
}
