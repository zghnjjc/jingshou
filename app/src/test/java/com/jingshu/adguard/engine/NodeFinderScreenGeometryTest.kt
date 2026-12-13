package com.jingshu.adguard.engine

import com.jingshu.adguard.service.ScreenBounds
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeFinderScreenGeometryTest {
    private val full = ScreenBounds(0, 0, 1440, 3168)

    @Test
    fun `整屏广告阈值使用包含系统栏的真实高度`() {
        assertFalse(NodeFinder.isFullscreenHeight(2678, full.height))
        assertFalse(NodeFinder.isFullscreenHeight(2851, full.height))
        assertTrue(NodeFinder.isFullscreenHeight(2852, full.height))
        assertFalse(NodeFinder.isFullscreenHeight(0, full.height))
    }

    @Test
    fun `角落约束使用完整屏幕且拒绝越界`() {
        assertTrue(cornerMatchesBounds(1250, 1200, 1350, 1240, "top_right", full))
        assertFalse(cornerMatchesBounds(
            1250, 1200, 1350, 1240, "top_right", ScreenBounds(0, 0, 1440, 2976)
        ))
        assertFalse(cornerMatchesBounds(1450, 1200, 1500, 1240, "top_right", full))
        assertFalse(cornerMatchesBounds(1250, 1200, 1350, 1240, "top_right", null))
    }
}
