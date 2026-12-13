package com.jingshu.adguard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupCloseDiagnosticsTest {
    @Test fun `textless close ID gets missing ad reason without authorizing a normal page`() {
        val id = "com.example.app:id/iv_close"
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, id, null))
        assertEquals(PopupCloseRejection.NO_AD_EVIDENCE,
            SkipPolicy.popupCloseTextRejection(null, id, null, "普通播放页面", false))
        assertFalse(SkipPolicy.shouldClickPopupClose(null, id, null, "普通播放页面", false))
        assertNull(SkipPolicy.popupCloseTextRejection(null, id, null, "广告", false))
    }

    @Test fun `description only close is diagnosed independently of window text search`() {
        assertEquals(PopupCloseRejection.NO_AD_EVIDENCE,
            SkipPolicy.popupCloseTextRejection(null, null, "Dismiss", "普通页面", false))
        assertNull(SkipPolicy.popupCloseTextRejection(null, null, "Dismiss", "广告", false))
    }

    @Test fun `download beside a real close control stays forbidden even with ad evidence`() {
        assertEquals(PopupCloseRejection.DOWNLOAD_NEARBY,
            SkipPolicy.popupCloseTextRejection("×", null, null, "广告 立即下载", true))
        assertFalse(SkipPolicy.shouldClickPopupClose("×", null, null, "广告 立即下载", true))
    }

    @Test fun `dangerous close looking ID has a reason but is never a click candidate`() {
        val id = "com.example.app:id/close_and_pay"
        assertTrue(SkipPolicy.hasPopupCloseSemantic(null, id, null))
        assertFalse(SkipPolicy.isPopupCloseCandidate(null, id, null))
        assertEquals(PopupCloseRejection.SEMANTIC_MISMATCH,
            SkipPolicy.popupCloseTextRejection(null, id, null, "广告", false))
    }

    @Test fun `ordinary nodes and dangerous content never acquire close authorization`() {
        assertEquals(PopupCloseRejection.NO_CLOSE_SEMANTIC,
            SkipPolicy.popupCloseTextRejection("播放", null, null, "广告", false))
        assertEquals(PopupCloseRejection.SEMANTIC_MISMATCH,
            SkipPolicy.popupCloseTextRejection("下载", "com.example.app:id/iv_close", null, "广告", false))
    }
}
