package com.jingshu.adguard.util

import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

/** 本地时间的一天，半开区间 `[start, end)`。 */
internal data class DaySpan(val start: Long, val end: Long) {
    operator fun contains(timestamp: Long): Boolean = timestamp >= start && timestamp < end
}

internal object DayWindow {
    private const val DAY_MS = 86_400_000L

    private class ZoneCache(
        val tz: TimeZone,
        val tzId: String,
        val rawOffset: Int,
        val dstSavings: Int,
        val zone: ZoneId,
        val hasFutureDst: Boolean,
        val finalTransitionMs: Long,
        val steadyOffsetMs: Long
    )

    private class CachedDay(
        val tz: TimeZone,
        val tzId: String,
        val rawOffset: Int,
        val dstSavings: Int,
        val span: DaySpan
    )

    @Volatile
    private var lastZone: ZoneCache? = null

    @Volatile
    private var lastDay: CachedDay? = null

    private fun resolveZone(tz: TimeZone): ZoneCache {
        val cached = lastZone
        if (cached != null) {
            if (cached.tz === tz && cached.rawOffset == tz.rawOffset) {
                return cached
            }
            val id = tz.id
            if ((cached.tzId === id || cached.tzId == id) &&
                cached.rawOffset == tz.rawOffset &&
                cached.dstSavings == tz.dstSavings
            ) {
                return cached
            }
        }
        val id = tz.id
        val rawOffset = tz.rawOffset
        val dstSavings = tz.dstSavings
        val zone = tz.toZoneId()
        val rules = zone.rules
        val hasFutureDst = !rules.isFixedOffset && rules.transitionRules.isNotEmpty()
        val finalTransitionMs = if (hasFutureDst || rules.isFixedOffset) {
            Long.MIN_VALUE
        } else {
            val transitions = rules.transitions
            if (transitions.isEmpty()) Long.MIN_VALUE else transitions[transitions.size - 1].instant.toEpochMilli()
        }
        val steadyOffsetMs = if (hasFutureDst) {
            0L
        } else {
            val probeInstant = if (finalTransitionMs == Long.MIN_VALUE) Instant.EPOCH else Instant.ofEpochMilli(finalTransitionMs + 1L)
            rules.getOffset(probeInstant).totalSeconds * 1_000L
        }
        val resolved = ZoneCache(tz, id, rawOffset, dstSavings, zone, hasFutureDst, finalTransitionMs, steadyOffsetMs)
        lastZone = resolved
        return resolved
    }

    fun of(now: Long = System.currentTimeMillis(), timeZone: TimeZone = TimeZone.getDefault()): DaySpan {
        val cached = lastDay
        if (cached != null && now >= cached.span.start && now < cached.span.end) {
            if (cached.tz === timeZone && cached.rawOffset == timeZone.rawOffset) {
                return cached.span
            }
            val id = timeZone.id
            if ((cached.tzId === id || cached.tzId == id) &&
                cached.rawOffset == timeZone.rawOffset &&
                cached.dstSavings == timeZone.dstSavings
            ) {
                return cached.span
            }
        }
        val zc = resolveZone(timeZone)
        val span = if (!zc.hasFutureDst && now > zc.finalTransitionMs) {
            val offsetMs = zc.steadyOffsetMs
            val start = Math.floorDiv(now + offsetMs, DAY_MS) * DAY_MS - offsetMs
            if (start > zc.finalTransitionMs) {
                DaySpan(start, start + DAY_MS)
            } else {
                computeViaZone(now, zc.zone)
            }
        } else {
            computeViaZone(now, zc.zone)
        }
        lastDay = CachedDay(timeZone, zc.tzId, zc.rawOffset, zc.dstSavings, span)
        return span
    }

    fun shiftDays(instant: Long, days: Int, timeZone: TimeZone = TimeZone.getDefault()): Long {
        if (days == 0) return instant
        val zc = resolveZone(timeZone)
        if (!zc.hasFutureDst && instant > zc.finalTransitionMs) {
            val shifted = instant + days.toLong() * DAY_MS
            if (shifted > zc.finalTransitionMs) return shifted
        }
        return Instant.ofEpochMilli(instant)
            .atZone(zc.zone)
            .plusDays(days.toLong())
            .toInstant()
            .toEpochMilli()
    }

    private fun computeViaZone(now: Long, zone: ZoneId): DaySpan {
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return DaySpan(start, end)
    }
}
