package com.jingshu.adguard.engine

import com.jingshu.adguard.data.DiagnosticReasons
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.PositionConstraint
import com.jingshu.adguard.service.ScreenBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeEngineTest {

    private val screen = ScreenBounds(0, 0, 1080, 2400)
    private val density = 3.0f

    private class TreeBuilder {
        private val nodes = mutableListOf<UiNode>()

        fun add(
            parentIndex: Int = -1,
            text: String = "",
            description: String = "",
            viewId: String? = null,
            isVisible: Boolean = true,
            isEnabled: Boolean = true,
            isClickable: Boolean = false,
            bounds: UiRect = UiRect(0, 0, 1080, 2400)
        ): Int {
            val index = nodes.size
            nodes.add(
                UiNode(
                    index = index,
                    parentIndex = parentIndex,
                    text = text,
                    description = description,
                    viewId = viewId,
                    isVisible = isVisible,
                    isEnabled = isEnabled,
                    isClickable = isClickable,
                    bounds = bounds
                )
            )
            return index
        }

        fun build(): UiTreeSnapshot {
            val text = nodes.joinToString(" ") { "${it.text} ${it.description}" }
            return UiTreeSnapshot(nodes, text)
        }
    }

    @Test
    fun `disabled skip semantic node reports no_skip_semantic_node instead of unsafe_skip_bounds`() {
        val tree = TreeBuilder().apply {
            val root = add()
            add(
                parentIndex = root,
                text = "跳过 5s",
                isVisible = true,
                isEnabled = false,
                bounds = UiRect(900, 100, 1040, 160)
            )
        }.build()

        val result = UiTreeEngine.inspectSplashSkip(tree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertNull(result.targetIndex)
        assertEquals(DiagnosticReasons.NO_SKIP_SEMANTIC_NODE, result.rejectionReason)
    }

    @Test
    fun `oversized skip node without valid candidate reports unsafe_skip_bounds`() {
        val tree = TreeBuilder().apply {
            val root = add()
            add(
                parentIndex = root,
                text = "跳过 5s",
                bounds = UiRect(0, 0, 900, 300) // 300dp > 200dp
            )
        }.build()

        val result = UiTreeEngine.inspectSplashSkip(tree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertNull(result.targetIndex)
        assertEquals(DiagnosticReasons.UNSAFE_SKIP_BOUNDS, result.rejectionReason)
    }

    @Test
    fun `skip node without independent ad evidence reports no_ad_evidence`() {
        val tree = TreeBuilder().apply {
            val root = add()
            add(
                parentIndex = root,
                text = "跳过",
                bounds = UiRect(900, 100, 1020, 160)
            )
        }.build()

        val result = UiTreeEngine.inspectSplashSkip(tree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertNull(result.targetIndex)
        assertEquals(DiagnosticReasons.NO_AD_EVIDENCE, result.rejectionReason)
    }

    @Test
    fun `multi-candidate splash skip prefers explicit top-right ad-skip over plain skip`() {
        val tree = TreeBuilder().apply {
            val root = add()
            // First in DFS: plain skip with nearby badge in bottom-left
            add(
                parentIndex = root,
                text = "跳过",
                bounds = UiRect(40, 2100, 160, 2160)
            )
            add(
                parentIndex = root,
                text = "广告",
                isClickable = false,
                bounds = UiRect(170, 2100, 250, 2150)
            )
            // Second in DFS: explicit countdown + top-right
            add(
                parentIndex = root,
                text = "跳过广告 3s",
                bounds = UiRect(860, 100, 1040, 160)
            )
        }.build()

        val result = UiTreeEngine.inspectSplashSkip(tree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertEquals(3, result.targetIndex)
        assertNull(result.rejectionReason)
    }

    @Test
    fun `split countdown and nearby ad badge authorize top-right skip`() {
        val splitTree = TreeBuilder().apply {
            val root = add()
            add(parentIndex = root, text = "跳过", bounds = UiRect(880, 100, 960, 150))
            add(parentIndex = root, text = "3s", bounds = UiRect(970, 100, 1030, 150))
        }.build()
        val splitResult = UiTreeEngine.inspectSplashSkip(splitTree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertEquals(1, splitResult.targetIndex)

        val farBadgeTree = TreeBuilder().apply {
            val root = add()
            add(parentIndex = root, text = "跳过", bounds = UiRect(880, 100, 1020, 150))
            // Gap > 48dp * 3 = 144px
            add(parentIndex = root, text = "广告", isClickable = false, bounds = UiRect(880, 400, 960, 450))
        }.build()
        val farResult = UiTreeEngine.inspectSplashSkip(farBadgeTree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertNull(farResult.targetIndex)
        assertEquals(DiagnosticReasons.NO_AD_EVIDENCE, farResult.rejectionReason)
    }

    @Test
    fun `dangerous ancestor rejects skip target even with countdown`() {
        val tree = TreeBuilder().apply {
            val root = add()
            val container = add(parentIndex = root, text = "立即下载", bounds = UiRect(840, 80, 1050, 200))
            add(parentIndex = container, text = "跳过 5s", bounds = UiRect(860, 100, 1030, 160))
        }.build()

        val result = UiTreeEngine.inspectSplashSkip(tree, screen, density, badgeMaxDp = 160, badgeGapDp = 48)
        assertNull(result.targetIndex)
    }

    @Test
    fun `clickable ancestor honors 4x area cap and rejects dangerous parent`() {
        val tree = TreeBuilder().apply {
            val root = add()
            val smallParent = add(parentIndex = root, isClickable = true, bounds = UiRect(860, 90, 1040, 190))
            add(parentIndex = smallParent, isClickable = false, text = "跳过 3s", bounds = UiRect(880, 100, 1000, 150))

            val hugeCard = add(parentIndex = root, isClickable = true, bounds = UiRect(0, 0, 1080, 1800))
            add(parentIndex = hugeCard, isClickable = false, text = "跳过 3s", bounds = UiRect(880, 100, 1000, 150))

            val dangerousParent = add(
                parentIndex = root,
                isClickable = true,
                text = "确认支付",
                bounds = UiRect(860, 290, 1040, 390)
            )
            add(parentIndex = dangerousParent, isClickable = false, text = "跳过 3s", bounds = UiRect(880, 300, 1000, 350))
        }.build()

        assertEquals(1, UiTreeEngine.clickableAncestorIndex(tree, 2))
        assertNull(UiTreeEngine.clickableAncestorIndex(tree, 4))
        assertNull(UiTreeEngine.clickableAncestorIndex(tree, 6))
    }

    @Test
    fun `popup close fails closed when root geometry is missing`() {
        val tree = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 0, 0))
            add(parentIndex = root, text = "×", viewId = "com.foo:id/ad_close", bounds = UiRect(900, 400, 980, 480))
            add(parentIndex = root, text = "广告", bounds = UiRect(100, 400, 200, 450))
        }.build()

        val rejection = UiTreeEngine.popupCloseRejection(
            snapshot = tree,
            nodeIndex = 1,
            screen = screen,
            density = density,
            popupCloseMaxDp = 96
        )
        assertEquals(PopupCloseRejection.DOWNLOAD_NEARBY, rejection)
    }

    @Test
    fun `popup close rejects fake close inside download inducement and allows clean compact popup`() {
        val fakeCloseTree = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 1080, 2400))
            val card = add(parentIndex = root, bounds = UiRect(100, 600, 980, 1700))
            add(parentIndex = card, text = "×", bounds = UiRect(900, 620, 960, 680))
            add(parentIndex = card, text = "广告", bounds = UiRect(140, 630, 220, 670))
            add(parentIndex = card, text = "立即下载", bounds = UiRect(200, 1400, 880, 1540))
        }.build()
        val fakeDecision = UiTreeEngine.inspectPopupClose(fakeCloseTree, screen, density, popupCloseMaxDp = 96)
        assertNull(fakeDecision.targetIndex)
        assertTrue(PopupCloseRejection.DOWNLOAD_NEARBY in fakeDecision.rejections)

        val cleanCompactTree = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 1080, 2400))
            val card = add(parentIndex = root, bounds = UiRect(100, 600, 980, 1500))
            add(parentIndex = card, text = "×", bounds = UiRect(900, 620, 960, 680))
            add(parentIndex = card, text = "广告 · 推广", bounds = UiRect(140, 630, 320, 670))
        }.build()
        val cleanDecision = UiTreeEngine.inspectPopupClose(cleanCompactTree, screen, density, popupCloseMaxDp = 96)
        assertEquals(2, cleanDecision.targetIndex)
    }

    @Test
    fun `standalone compact dialog rejects same-root download inducement while unrelated outer download does not block clean card`() {
        val compactDialogTree = TreeBuilder().apply {
            val root = add(bounds = UiRect(140, 700, 940, 1500)) // 800x800 <= 60% of 1080x2400
            add(parentIndex = root, text = "×", bounds = UiRect(860, 720, 920, 780))
            add(parentIndex = root, text = "广告", bounds = UiRect(180, 730, 260, 770))
            add(parentIndex = root, text = "立即下载", bounds = UiRect(240, 1300, 840, 1440))
        }.build()
        val dialogDecision = UiTreeEngine.inspectPopupClose(compactDialogTree, screen, density, popupCloseMaxDp = 96)
        assertNull(dialogDecision.targetIndex)
        assertTrue(PopupCloseRejection.DOWNLOAD_NEARBY in dialogDecision.rejections)

        val cleanCardWithOuterDownload = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 1080, 2400))
            add(parentIndex = root, text = "立即下载", bounds = UiRect(100, 2100, 980, 2240))
            val card = add(parentIndex = root, bounds = UiRect(100, 600, 980, 1400))
            add(parentIndex = card, text = "×", bounds = UiRect(900, 620, 960, 680))
            add(parentIndex = card, text = "广告 · 推广", bounds = UiRect(140, 630, 320, 670))
        }.build()
        val cleanDecision = UiTreeEngine.inspectPopupClose(cleanCardWithOuterDownload, screen, density, popupCloseMaxDp = 96)
        assertEquals(3, cleanDecision.targetIndex)
    }

    @Test
    fun `popup close honors large bottom sheet and rejects un-scoped page comments`() {
        val bottomSheetTree = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 873, 1920))
            val sheet = add(parentIndex = root, bounds = UiRect(0, 584, 873, 1920))
            add(parentIndex = sheet, text = "×", bounds = UiRect(790, 640, 840, 690))
            add(parentIndex = sheet, text = "广告", isClickable = false, bounds = UiRect(40, 1340, 120, 1390))
        }.build()
        val sheetDecision = UiTreeEngine.inspectPopupClose(
            bottomSheetTree,
            ScreenBounds(0, 0, 873, 1920),
            density,
            popupCloseMaxDp = 96
        )
        assertEquals(2, sheetDecision.targetIndex)

        val reviewPageTree = TreeBuilder().apply {
            val root = add(bounds = UiRect(0, 0, 873, 1920))
            val header = add(parentIndex = root, bounds = UiRect(0, 0, 873, 200))
            add(parentIndex = header, viewId = "com.qidian:id/iv_close", bounds = UiRect(30, 60, 90, 120))
            val feed = add(parentIndex = root, bounds = UiRect(0, 220, 873, 1920))
            add(parentIndex = feed, text = "广告", isClickable = false, bounds = UiRect(40, 1340, 120, 1390))
        }.build()
        val reviewDecision = UiTreeEngine.inspectPopupClose(
            reviewPageTree,
            ScreenBounds(0, 0, 873, 1920),
            density,
            popupCloseMaxDp = 96
        )
        assertNull(reviewDecision.targetIndex)
        assertTrue(PopupCloseRejection.EVIDENCE_NOT_SCOPED in reviewDecision.rejections)
    }

    @Test
    fun `rule matching returns all matching candidates in DFS order without stopping at first`() {
        val tree = TreeBuilder().apply {
            val root = add()
            add(parentIndex = root, text = "跳过", bounds = UiRect(100, 100, 220, 160))
            add(parentIndex = root, text = "确认跳过", bounds = UiRect(300, 100, 420, 160)) // dangerous "确认"
            add(parentIndex = root, text = "跳过广告", bounds = UiRect(900, 100, 1040, 160))
        }.build()

        val conditions = MatchConditions(textPatterns = listOf("跳过"))
        val indices = UiTreeEngine.findMatchingRuleTargetIndices(tree, conditions, screen, density)
        assertEquals(listOf(1, 3), indices)

        val topRightOnly = MatchConditions(
            textPatterns = listOf("跳过"),
            positionConstraint = PositionConstraint(areaMaxDp = 60, corner = "top_right")
        )
        assertEquals(
            listOf(3),
            UiTreeEngine.findMatchingRuleTargetIndices(tree, topRightOnly, screen, density)
        )
    }
}
