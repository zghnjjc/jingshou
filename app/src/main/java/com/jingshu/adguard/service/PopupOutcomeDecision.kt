package com.jingshu.adguard.service

/** Evaluates popup window state after a close dispatch to distinguish obscuring from dismissal. */
internal object PopupOutcomeDecision {
    enum class WindowCheckResult { SAME_ACTIVE_WINDOW, TARGET_WINDOW_GONE, UNAVAILABLE }

    fun evaluateWindowState(
        targetPackage: String,
        targetWindowId: Int,
        activePackage: String?,
        activeWindowId: Int?,
        visibleWindowIds: Set<Int>?
    ): WindowCheckResult = when {
        activePackage != targetPackage || activeWindowId == null -> WindowCheckResult.UNAVAILABLE
        activeWindowId == targetWindowId -> WindowCheckResult.SAME_ACTIVE_WINDOW
        visibleWindowIds != null && targetWindowId !in visibleWindowIds -> WindowCheckResult.TARGET_WINDOW_GONE
        else -> WindowCheckResult.UNAVAILABLE
    }
}
