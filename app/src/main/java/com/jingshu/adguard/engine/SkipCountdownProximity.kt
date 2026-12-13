package com.jingshu.adguard.engine

import kotlin.math.abs

/** A split countdown is evidence only when both labels form one small top-right control. */
internal object SkipCountdownProximity {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
    }

    fun isTopRight(bounds: Bounds, screenWidth: Int, screenHeight: Int): Boolean =
        isTopRight(bounds.left, bounds.top, bounds.right, bounds.bottom, screenWidth, screenHeight)

    fun isTopRight(left: Int, top: Int, right: Int, bottom: Int, screenWidth: Int, screenHeight: Int): Boolean {
        val width = right - left
        val height = bottom - top
        if (screenWidth <= 0 || screenHeight <= 0 || width <= 0 || height <= 0) return false
        if (left < 0 || top < 0 || right > screenWidth || bottom > screenHeight) return false
        val centerX = (left + right) / 2
        val centerY = (top + bottom) / 2
        return centerX * 100 >= screenWidth * 65 && centerY * 100 <= screenHeight * 20
    }

    fun matches(skip: Bounds, number: Bounds, screenWidth: Int, screenHeight: Int, maxGapPx: Int): Boolean =
        matches(
            skip.left, skip.top, skip.right, skip.bottom,
            number.left, number.top, number.right, number.bottom,
            screenWidth, screenHeight, maxGapPx
        )

    fun matches(
        skipLeft: Int, skipTop: Int, skipRight: Int, skipBottom: Int,
        numLeft: Int, numTop: Int, numRight: Int, numBottom: Int,
        screenWidth: Int, screenHeight: Int, maxGapPx: Int
    ): Boolean {
        if (!isTopRight(skipLeft, skipTop, skipRight, skipBottom, screenWidth, screenHeight) ||
            !isTopRight(numLeft, numTop, numRight, numBottom, screenWidth, screenHeight)
        ) return false
        val gap = maxOf(0, maxOf(numLeft - skipRight, skipLeft - numRight))
        val skipCenterY = (skipTop + skipBottom) / 2
        val numCenterY = (numTop + numBottom) / 2
        val maxHeight = maxOf(skipBottom - skipTop, numBottom - numTop)
        return gap <= maxGapPx && abs(numCenterY - skipCenterY) <= maxHeight
    }
}
