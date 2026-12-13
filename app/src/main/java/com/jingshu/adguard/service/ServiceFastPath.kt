package com.jingshu.adguard.service

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.engine.EventFilter
import com.jingshu.adguard.engine.PackagePolicy

/**
 * Pure-JVM fast-path coordinator shared by [AdGuardAccessibilityService] and unit/benchmark tests:
 * - Zero-alloc Main-thread pre-filtering for non-state-changed events
 * - O(1) bounded per-package forbidden-policy cache
 * - Dynamic `AccessibilityServiceInfo.eventTypes` narrowing
 * - Event-vs-poll freshness deduplication
 */
internal class ServiceFastPath {
    @Volatile private var dynamicProtected: Set<String> = emptySet()
    @Volatile private var selfPackage: String = ""
    @Volatile private var foregroundPackage: String? = null
    @Volatile private var stateFlags: Int = 0
    @Volatile private var waitingPopupPackage: String? = null
    @Volatile private var waitingPopupWindowId: Int = NO_WINDOW_ID

    // Worker-confined 1-slot + bounded cache for PackagePolicy verdicts.
    private var lastPolicyPkg: String? = null
    private var lastPolicyForbidden: Boolean = false
    private val policyCache = HashMap<String, Boolean>(64)

    fun reset() {
        if (selfPackage.isNotEmpty()) selfPackage = ""
        if (foregroundPackage != null) foregroundPackage = null
        if (stateFlags != 0) stateFlags = 0
        if (waitingPopupPackage != null) waitingPopupPackage = null
        if (waitingPopupWindowId != NO_WINDOW_ID) waitingPopupWindowId = NO_WINDOW_ID
        lastPolicyPkg = null
        lastPolicyForbidden = false
        policyCache.clear()
    }

    fun setSelfPackage(packageName: String) {
        selfPackage = packageName
        lastPolicyPkg = null
        lastPolicyForbidden = false
        policyCache.clear()
    }

    fun updateDynamicProtected(packages: Set<String>) {
        dynamicProtected = packages
        lastPolicyPkg = null
        lastPolicyForbidden = false
        policyCache.clear()
    }

    /** Worker-thread O(1) cached check matching [PackagePolicy.isAutoClickForbidden]. */
    fun isPackageForbidden(packageName: String): Boolean {
        val self = selfPackage
        if (self.isNotEmpty() && packageName == self) return true
        val last = lastPolicyPkg
        if (packageName === last || packageName == last) return lastPolicyForbidden
        val cached = policyCache[packageName]
        if (cached != null) {
            lastPolicyPkg = packageName
            lastPolicyForbidden = cached
            return cached
        }
        val computed = PackagePolicy.isAutoClickForbidden(packageName, dynamicProtected)
        if (policyCache.size >= MAX_POLICY_CACHE) policyCache.clear()
        policyCache[packageName] = computed
        lastPolicyPkg = packageName
        lastPolicyForbidden = computed
        return computed
    }

    fun onSystemUiOverlay() {
        val prev = stateFlags
        val next = prev or FLAG_OVERLAY
        if (next != prev) stateFlags = next
    }

    fun clearTransientOverlay() {
        val prev = stateFlags
        val next = prev and FLAG_OVERLAY.inv()
        if (next != prev) stateFlags = next
    }

    fun updateForegroundState(
        packageName: String,
        forbidden: Boolean,
        splashSeekActive: Boolean,
        waitingPopupPackage: String?,
        waitingPopupWindowId: Int
    ) {
        if (foregroundPackage !== packageName && foregroundPackage != packageName) {
            foregroundPackage = packageName
        }
        val prevFlags = stateFlags
        var nextFlags = prevFlags and FLAG_OVERLAY
        if (forbidden) nextFlags = nextFlags or FLAG_FORBIDDEN
        if (splashSeekActive) nextFlags = nextFlags or FLAG_SPLASH_SEEK
        if (nextFlags != prevFlags) stateFlags = nextFlags
        if (this.waitingPopupWindowId != waitingPopupWindowId) {
            this.waitingPopupWindowId = waitingPopupWindowId
        }
        if (this.waitingPopupPackage !== waitingPopupPackage && this.waitingPopupPackage != waitingPopupPackage) {
            this.waitingPopupPackage = waitingPopupPackage
        }
    }

    fun updateSplashSeekActive(active: Boolean) {
        val prev = stateFlags
        val next = if (active) prev or FLAG_SPLASH_SEEK else prev and FLAG_SPLASH_SEEK.inv()
        if (next != prev) stateFlags = next
    }

    fun updateWaitingPopup(packageName: String?, windowId: Int) {
        if (waitingPopupWindowId != windowId) waitingPopupWindowId = windowId
        if (waitingPopupPackage !== packageName && waitingPopupPackage != packageName) {
            waitingPopupPackage = packageName
        }
    }

    /**
     * Thread-safe Main-thread fast-path check for non-[AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED]
     * events. Never allocates strings when rejecting background, forbidden, or idle storms.
     */
    fun shouldAcceptNonStateEvent(
        rawPackageName: CharSequence,
        eventType: Int,
        windowId: Int,
        canClosePopup: Boolean,
        canSkipSplash: Boolean
    ): Boolean {
        val self = selfPackage
        if (self.isNotEmpty() && charSeqEquals(rawPackageName, self)) return false
        if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && !canClosePopup) return false
        if (!EventFilter.canQuickAcceptNonStateEvent(rawPackageName, eventType)) return false
        val flags = stateFlags
        if ((flags and FLAG_OVERLAY) != 0) return true
        if ((flags and FLAG_FORBIDDEN) != 0) return false
        val splashActive = canSkipSplash && (flags and FLAG_SPLASH_SEEK) != 0
        if (!canClosePopup && !splashActive) return false
        val waitWinId = waitingPopupWindowId
        if (waitWinId >= 0 && windowId == waitWinId && !splashActive) {
            val waitPkg = waitingPopupPackage
            if (waitPkg != null && charSeqEquals(rawPackageName, waitPkg)) return false
        }
        return true
    }

    /**
     * Thread-safe Main-thread worker-forwarding gate: `TYPE_WINDOW_STATE_CHANGED` always forwards
     * so [EventFilter] and session state stay synced across transitions (including self-package),
     * while non-state events delegate to zero-alloc [shouldAcceptNonStateEvent].
     */
    fun shouldForwardToWorker(
        rawPackageName: CharSequence,
        eventType: Int,
        windowId: Int,
        canClosePopup: Boolean,
        canSkipSplash: Boolean
    ): Boolean {
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return true
        return shouldAcceptNonStateEvent(
            rawPackageName = rawPackageName,
            eventType = eventType,
            windowId = windowId,
            canClosePopup = canClosePopup,
            canSkipSplash = canSkipSplash
        )
    }

    /**
     * Computes minimal `AccessibilityServiceInfo.eventTypes` mask to push throttling into system_server.
     */
    fun desiredEventTypes(
        isProtecting: Boolean,
        canSkipSplash: Boolean,
        canClosePopup: Boolean
    ): Int {
        if (!isProtecting || !(canSkipSplash || canClosePopup)) return 0
        var mask = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val flags = stateFlags
        val overlay = (flags and FLAG_OVERLAY) != 0
        val forbidden = (flags and FLAG_FORBIDDEN) != 0
        val splashSeekActive = (flags and FLAG_SPLASH_SEEK) != 0
        val hasForeground = foregroundPackage != null
        val allowContent = overlay || !hasForeground || (!forbidden && (canClosePopup || (canSkipSplash && splashSeekActive)))
        if (allowContent) {
            mask = mask or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        }
        if (canClosePopup && (!hasForeground || !forbidden)) {
            mask = mask or AccessibilityEvent.TYPE_VIEW_SCROLLED
        }
        return mask
    }

    companion object {
        const val NO_WINDOW_ID = -1
        private const val MAX_POLICY_CACHE = 64
        const val MIN_POLL_FRESHNESS_GAP_MS = 120L

        private const val FLAG_FORBIDDEN = 1
        private const val FLAG_OVERLAY = 2
        private const val FLAG_SPLASH_SEEK = 4

        fun isSystemUiPackage(packageName: String): Boolean =
            packageName == "com.android.systemui" || packageName.endsWith(".systemui")

        /**
         * Returns remaining defer delay (> 0) if an event-driven splash scan just inspected the same
         * package within [minGapMs], or 0L if polling should inspect immediately.
         */
        fun pollDeferDelayMs(
            nowMs: Long,
            lastInspectedAtMs: Long,
            samePackage: Boolean,
            minGapMs: Long = MIN_POLL_FRESHNESS_GAP_MS
        ): Long {
            if (!samePackage || lastInspectedAtMs <= 0L) return 0L
            val elapsed = nowMs - lastInspectedAtMs
            return if (elapsed in 0L until minGapMs) minGapMs - elapsed else 0L
        }

        fun charSeqEquals(cs: CharSequence?, target: String): Boolean {
            if (cs == null || cs.length != target.length) return false
            if (cs === target) return true
            if (cs is String) return cs == target
            for (i in 0 until target.length) {
                if (cs[i] != target[i]) return false
            }
            return true
        }
    }
}
