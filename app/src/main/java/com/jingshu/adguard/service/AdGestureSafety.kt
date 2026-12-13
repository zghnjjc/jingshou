package com.jingshu.adguard.service

/** Window layers are checked at the actual touch point, not just by package name. */
internal object AdGestureSafety {
    data class Window(val id: Int, val layer: Int, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
    }

    fun canTap(targetWindowId: Int, activeWindowId: Int, x: Int, y: Int, windows: List<Window>): Boolean {
        if (targetWindowId != activeWindowId) return false
        val size = windows.size
        var targetIndex = -1
        for (i in 0 until size) {
            if (windows[i].id == targetWindowId) {
                if (targetIndex >= 0) return false
                targetIndex = i
            }
        }
        if (targetIndex < 0) return false
        val target = windows[targetIndex]
        if (!target.contains(x, y)) return false
        val targetLayer = target.layer
        for (i in 0 until size) {
            if (i == targetIndex) continue
            val w = windows[i]
            if (w.layer >= targetLayer && w.contains(x, y)) return false
        }
        return true
    }

    /**
     * Zero-allocation indexed check that skips reading bounds for lower-layer windows.
     */
    inline fun canTapIndexed(
        targetWindowId: Int,
        activeWindowId: Int,
        x: Int,
        y: Int,
        count: Int,
        idAt: (Int) -> Int,
        layerAt: (Int) -> Int,
        containsAt: (Int, Int, Int) -> Boolean
    ): Boolean {
        if (targetWindowId != activeWindowId || count <= 0) return false
        var targetIndex = -1
        for (i in 0 until count) {
            if (idAt(i) == targetWindowId) {
                if (targetIndex >= 0) return false
                targetIndex = i
            }
        }
        if (targetIndex < 0) return false
        if (!containsAt(targetIndex, x, y)) return false
        val targetLayer = layerAt(targetIndex)
        for (i in 0 until count) {
            if (i == targetIndex) continue
            if (layerAt(i) >= targetLayer && containsAt(i, x, y)) return false
        }
        return true
    }
}
