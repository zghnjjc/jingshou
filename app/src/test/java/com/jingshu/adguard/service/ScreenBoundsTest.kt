package com.jingshu.adguard.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenBoundsTest {
    @Test
    fun `整屏边界允许导航栏上方的底部安装按钮`() {
        val screen = ScreenBounds(0, 0, 1440, 3168)
        assertTrue(screen.containsRect(192, 2872, 1248, 3056))
        assertTrue(screen.containsCenter(192, 2872, 1248, 3056))
    }

    @Test
    fun `动画中的负坐标及真正越界的目标仍被拒绝`() {
        val screen = ScreenBounds(0, 0, 1440, 3168)
        assertFalse(screen.containsRect(-1319, 2872, -263, 3056))
        assertFalse(screen.containsCenter(-1319, 2872, -263, 3056))
        assertFalse(screen.containsRect(192, 2872, 1248, 3200))
        assertFalse(screen.containsRect(0, 0, 0, 0))
    }
}
