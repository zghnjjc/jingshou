package com.jingshu.adguard.engine

/** Fast discovery at launch, then lower-frequency checks for late-loading ads. */
internal object SkipPollPlan {
    const val FAST_TRIES = 16
    const val MAX_TRIES = 26
    private const val FAST_INTERVAL_MS = 300L
    private const val SLOW_INTERVAL_MS = 1_000L

    fun intervalForAttempt(attemptNumber: Int): Long = when (attemptNumber) {
        in 1..FAST_TRIES -> FAST_INTERVAL_MS
        in (FAST_TRIES + 1)..MAX_TRIES -> SLOW_INTERVAL_MS
        else -> 0L
    }
}
