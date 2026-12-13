package com.jingshu.adguard.service

/** Shared bounded-attempt and overlay-recheck gate for skip and popup sessions. */
internal abstract class BoundedAttemptSession(private val maxAttempts: Int, private val maxUnavailable: Int) {
    protected enum class Phase { READY, WAITING, DONE, EXHAUSTED }

    init {
        require(maxAttempts > 0 && maxUnavailable > 0) { "limits must be positive: $maxAttempts, $maxUnavailable" }
    }

    protected var phase: Phase = Phase.READY
    protected var attempts: Int = 0
    protected var pendingId: Long = NO_PENDING_ID
    protected var unavailable: Int = 0
    private var nextId: Long = 0L

    protected fun resetGate() {
        phase = Phase.READY
        attempts = 0
        pendingId = NO_PENDING_ID
        unavailable = 0
    }

    protected fun beginAttempt(): Long {
        val id = ++nextId
        phase = Phase.WAITING
        attempts++
        pendingId = id
        unavailable = 0
        return id
    }

    protected fun isPending(id: Long): Boolean = phase == Phase.WAITING && pendingId == id

    protected fun finishGone(id: Long, terminal: Boolean): Boolean {
        if (!isPending(id)) return false
        if (terminal) {
            phase = Phase.DONE
            pendingId = NO_PENDING_ID
        } else {
            resetGate()
        }
        return true
    }

    protected fun finishVisible(id: Long): Boolean {
        if (!isPending(id)) return false
        val canRetry = attempts < maxAttempts
        phase = if (canRetry) Phase.READY else Phase.EXHAUSTED
        pendingId = NO_PENDING_ID
        return canRetry
    }

    protected fun handleUnavailableCode(id: Long): Int {
        if (!isPending(id)) return RECOVERY_STALE
        if (unavailable < maxUnavailable) {
            unavailable++
            return RECOVERY_RECHECK
        }
        return if (finishVisible(id)) RECOVERY_RELEASED else RECOVERY_EXHAUSTED
    }

    companion object {
        private const val NO_PENDING_ID = 0L
        internal const val RECOVERY_RECHECK = 0
        internal const val RECOVERY_RELEASED = 1
        internal const val RECOVERY_EXHAUSTED = 2
        internal const val RECOVERY_STALE = 3
    }
}

/** One foreground session may dispatch bounded skip attempts, each followed by target observation. */
internal class SkipSessionState(maxDispatches: Int = MAX_DISPATCHES, maxUnavailableRechecks: Int = MAX_UNAVAILABLE_RECHECKS) :
    BoundedAttemptSession(maxDispatches, maxUnavailableRechecks) {
    enum class ObservationRecovery { RECHECK, RELEASED, EXHAUSTED, STALE }
    private var packageName: String? = null

    fun onNewForegroundSession() {
        resetGate()
        packageName = null
    }

    fun shouldSeekSkip(packageName: String): Boolean = this.packageName != packageName || phase == Phase.READY

    fun markDispatched(packageName: String): Long? {
        if (!shouldSeekSkip(packageName)) return null
        if (this.packageName != packageName) {
            resetGate()
            this.packageName = packageName
        }
        return beginAttempt()
    }

    fun isAwaitingResult(packageName: String, dispatchId: Long): Boolean = this.packageName == packageName && isPending(dispatchId)
    fun onTargetGone(packageName: String, dispatchId: Long): Boolean = this.packageName == packageName && finishGone(dispatchId, terminal = true)
    fun onTargetStillVisible(packageName: String, dispatchId: Long): Boolean = this.packageName == packageName && finishVisible(dispatchId)

    fun onObservationUnavailable(packageName: String, dispatchId: Long): ObservationRecovery {
        if (this.packageName != packageName) return ObservationRecovery.STALE
        return when (handleUnavailableCode(dispatchId)) {
            BoundedAttemptSession.RECOVERY_RECHECK -> ObservationRecovery.RECHECK
            BoundedAttemptSession.RECOVERY_RELEASED -> ObservationRecovery.RELEASED
            BoundedAttemptSession.RECOVERY_EXHAUSTED -> ObservationRecovery.EXHAUSTED
            else -> ObservationRecovery.STALE
        }
    }

    companion object {
        const val MAX_DISPATCHES = 3
        const val MAX_UNAVAILABLE_RECHECKS = 4
    }
}
