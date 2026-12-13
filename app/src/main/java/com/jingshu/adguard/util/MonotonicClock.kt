package com.jingshu.adguard.util

import android.os.SystemClock

/** Short-lived sessions use elapsed time, including sleep, rather than editable calendar time. */
internal object MonotonicClock {
    private val defaultClock: () -> Long = { SystemClock.elapsedRealtime() }

    @Volatile
    private var overrideClock: (() -> Long)? = null

    var now: () -> Long = defaultClock
        internal set(value) {
            field = value
            overrideClock = if (value === defaultClock) null else value
        }

    fun elapsedMs(): Long = overrideClock?.invoke() ?: SystemClock.elapsedRealtime()
}
