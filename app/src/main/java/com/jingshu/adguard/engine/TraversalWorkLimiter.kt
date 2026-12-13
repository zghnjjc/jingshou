package com.jingshu.adguard.engine

import com.jingshu.adguard.util.MonotonicClock

private val DEFAULT_LIMITER_CLOCK: () -> Long = { MonotonicClock.elapsedMs() }

/** Cross-event tree traversal work limiter for event-driven paths only. */
internal class TraversalWorkLimiter(
    private val windowMs: Long = WINDOW_MS,
    private val maxWorkMs: Long = MAX_WORK_MS,
    private val now: () -> Long = DEFAULT_LIMITER_CLOCK
) {
    private val useDefaultClock = (now === DEFAULT_LIMITER_CLOCK)
    private var times = LongArray(16)
    private var works = LongArray(16)
    private var head = 0
    private var size = 0
    private var totalWorkMs = 0L

    init {
        require(windowMs > 0) { "windowMs must be positive, was $windowMs" }
        require(maxWorkMs > 0) { "maxWorkMs must be positive, was $maxWorkMs" }
    }

    private fun readNow(): Long = if (useDefaultClock) MonotonicClock.elapsedMs() else now()

    fun allowsWork(): Boolean = spent() < maxWorkMs

    fun record(workMs: Long) {
        val at = readNow()
        evict(at)
        if (workMs <= 0L) return
        if (size == times.size) grow()
        val tail = (head + size) and (times.size - 1)
        times[tail] = at
        works[tail] = workMs
        size++
        totalWorkMs += workMs
    }

    fun spent(): Long {
        evict(readNow())
        return totalWorkMs
    }

    private fun evict(at: Long) {
        val mask = times.size - 1
        while (size > 0 && at - times[head] >= windowMs) {
            totalWorkMs -= works[head]
            head = (head + 1) and mask
            size--
        }
        if (size == 0) totalWorkMs = 0L
    }

    private fun grow() {
        val oldCap = times.size
        val newCap = oldCap * 2
        val newTimes = LongArray(newCap)
        val newWorks = LongArray(newCap)
        val mask = oldCap - 1
        var i = 0
        while (i < size) {
            val idx = (head + i) and mask
            newTimes[i] = times[idx]
            newWorks[i] = works[idx]
            i++
        }
        times = newTimes
        works = newWorks
        head = 0
    }

    companion object {
        const val WINDOW_MS = 1_000L
        const val MAX_WORK_MS = 400L
    }
}
