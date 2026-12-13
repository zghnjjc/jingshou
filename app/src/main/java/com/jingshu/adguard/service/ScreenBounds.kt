package com.jingshu.adguard.service

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/** Full display bounds matching accessibility screen coordinates (including system bars). */
internal data class ScreenBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    private fun positive(l: Int, t: Int, r: Int, b: Int): Boolean = width > 0 && height > 0 && r > l && b > t

    fun containsRect(rectLeft: Int, rectTop: Int, rectRight: Int, rectBottom: Int): Boolean =
        positive(rectLeft, rectTop, rectRight, rectBottom) &&
            rectLeft >= left && rectTop >= top && rectRight <= right && rectBottom <= bottom

    fun containsCenter(rectLeft: Int, rectTop: Int, rectRight: Int, rectBottom: Int): Boolean {
        if (!positive(rectLeft, rectTop, rectRight, rectBottom)) return false
        val cx2 = rectLeft.toLong() + rectRight.toLong()
        val cy2 = rectTop.toLong() + rectBottom.toLong()
        return cx2 >= left.toLong() * 2L && cx2 < right.toLong() * 2L &&
            cy2 >= top.toLong() * 2L && cy2 < bottom.toLong() * 2L
    }

    override fun toString(): String = "${width}x$height @($left,$top)"
}

internal object DeviceScreenBounds {
    fun read(context: Context): ScreenBounds? = runCatching {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds.let { ScreenBounds(it.left, it.top, it.right, it.bottom) }
        } else {
            @Suppress("DEPRECATION")
            DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }.let { ScreenBounds(0, 0, it.widthPixels, it.heightPixels) }
        }
    }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }
}
