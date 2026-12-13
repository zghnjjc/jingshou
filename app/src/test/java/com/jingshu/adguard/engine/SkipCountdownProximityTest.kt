package com.jingshu.adguard.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipCountdownProximityTest {
    private val skip = SkipCountdownProximity.Bounds(690, 120, 770, 170)
    private val screenWidth = 874
    private val screenHeight = 1920

    @Test
    fun `同一右上角控件的相邻数字可作为倒计时证据`() {
        assertTrue(SkipCountdownProximity.matches(
            skip, SkipCountdownProximity.Bounds(776, 122, 800, 168),
            screenWidth, screenHeight, 72
        ))
    }

    @Test
    fun `页面其他位置和屏幕外的数字不可作为证据`() {
        assertFalse(SkipCountdownProximity.matches(
            skip, SkipCountdownProximity.Bounds(420, 120, 450, 168),
            screenWidth, screenHeight, 72
        ))
        assertFalse(SkipCountdownProximity.matches(
            skip, SkipCountdownProximity.Bounds(776, 450, 800, 498),
            screenWidth, screenHeight, 72
        ))
        assertFalse(SkipCountdownProximity.matches(
            skip, SkipCountdownProximity.Bounds(880, 122, 905, 168),
            screenWidth, screenHeight, 72
        ))
    }

    @Test
    fun `导航栏裁剪不应改变右上角倒计时资格`() {
        val nearTop = SkipCountdownProximity.Bounds(1180, 590, 1260, 630)
        assertTrue(SkipCountdownProximity.isTopRight(nearTop, 1440, 3168))
        assertFalse(SkipCountdownProximity.isTopRight(nearTop, 1440, 2976))
    }
}
