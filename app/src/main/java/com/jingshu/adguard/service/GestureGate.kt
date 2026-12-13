package com.jingshu.adguard.service

/** Requires an active foreground session past the touch-dispatch warmup window before injecting gestures. */
internal object GestureGate {
    const val WARMUP_MS = 300L

    fun allowsGesture(hasForegroundSession: Boolean, elapsedMs: Long): Boolean =
        hasForegroundSession && elapsedMs >= WARMUP_MS
}
