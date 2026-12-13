package com.jingshu.adguard.service

import com.jingshu.adguard.data.DiagnosticReasons

/** One popup window gets a bounded sequence of clicks, each followed by observation. */
internal class PopupSessionState(maxAttempts: Int = MAX_ATTEMPTS, maxUnavailableChecks: Int = MAX_UNAVAILABLE_CHECKS) :
    BoundedAttemptSession(maxAttempts, maxUnavailableChecks) {
    data class Key(val packageName: String, val windowId: Int, val target: Any? = null)
    enum class Recovery { RECHECK, RELEASED, EXHAUSTED, STALE }
    enum class DispatchStatus(val reasonCode: String?) {
        READY(null), WAITING(DiagnosticReasons.POPUP_WAITING), EXHAUSTED(DiagnosticReasons.POPUP_EXHAUSTED)
    }

    private var key: Key? = null

    fun reset() {
        resetGate()
        key = null
    }

    fun canDispatch(candidate: Key): Boolean = dispatchStatus(candidate) == DispatchStatus.READY

    /** Attempt budget is scoped to the window so rebuilt buttons cannot bypass the limit. */
    fun dispatchStatus(candidate: Key): DispatchStatus {
        val current = key
        if (current != candidate) {
            if (!sameWindow(current, candidate.packageName, candidate.windowId)) {
                reset()
            } else if (phase == Phase.WAITING) {
                return DispatchStatus.WAITING
            }
            key = candidate
        }
        return when (phase) {
            Phase.WAITING -> DispatchStatus.WAITING
            Phase.EXHAUSTED -> DispatchStatus.EXHAUSTED
            else -> DispatchStatus.READY
        }
    }

    fun markDispatched(candidate: Key): Long? = if (canDispatch(candidate)) beginAttempt() else null
    fun isAwaiting(candidate: Key, id: Long): Boolean = key == candidate && isPending(id)

    fun onWindowObserved(candidate: Key, targetPresent: Boolean) {
        if (needsPresenceObservation(candidate) && !targetPresent) reset()
    }

    fun onWindowObserved(packageName: String, windowId: Int, targetPresent: Boolean) {
        if (needsPresenceObservation(packageName, windowId) && !targetPresent) reset()
    }

    fun needsPresenceObservation(candidate: Key): Boolean =
        phase != Phase.WAITING && sameWindow(key, candidate.packageName, candidate.windowId)

    fun needsPresenceObservation(packageName: String, windowId: Int): Boolean =
        phase != Phase.WAITING && sameWindow(key, packageName, windowId)

    fun isWaitingForWindow(packageName: String, windowId: Int): Boolean =
        phase == Phase.WAITING && sameWindow(key, packageName, windowId)

    fun isExhaustedForWindow(packageName: String, windowId: Int): Boolean =
        phase == Phase.EXHAUSTED && sameWindow(key, packageName, windowId)

    fun hasTrackedPackage(packageName: String): Boolean = key?.packageName == packageName
    fun waitingPackageOrNull(): String? = if (phase == Phase.WAITING) key?.packageName else null
    fun waitingWindowIdOrNone(): Int = if (phase == Phase.WAITING) key?.windowId ?: -1 else -1

    private fun sameWindow(current: Key?, packageName: String, windowId: Int): Boolean =
        current != null && current.windowId == windowId && current.packageName == packageName

    fun onStillVisible(candidate: Key, id: Long): Boolean = key == candidate && finishVisible(id)

    fun onGone(candidate: Key, id: Long): Boolean {
        val done = key == candidate && finishGone(id, terminal = false)
        if (done) key = null
        return done
    }

    fun onUnavailable(candidate: Key, id: Long): Recovery {
        if (key != candidate) return Recovery.STALE
        return when (handleUnavailableCode(id)) {
            BoundedAttemptSession.RECOVERY_RECHECK -> Recovery.RECHECK
            BoundedAttemptSession.RECOVERY_RELEASED -> Recovery.RELEASED
            BoundedAttemptSession.RECOVERY_EXHAUSTED -> Recovery.EXHAUSTED
            else -> Recovery.STALE
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        const val MAX_UNAVAILABLE_CHECKS = 4
    }
}
