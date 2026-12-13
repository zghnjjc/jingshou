package com.jingshu.adguard.engine

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.PositionConstraint
import com.jingshu.adguard.service.ScreenBounds
import com.jingshu.adguard.util.MonotonicClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Method
import java.util.Locale

/**
 * Pure-JVM microbenchmarks for the engine hot paths.
 *
 * Gated behind `-Djingshu.bench=true` so normal `:app:testDebugUnitTest` runs stay fast.
 * Each tree benchmark constructs a fresh [UiTreeSnapshot] per operation to mirror real
 * per-event tree captures and prevent cross-iteration caching distortion.
 */
class EnginePerformanceBenchmark {

    companion object {
        @Volatile
        private var blackhole: Long = 0L

        private val screen = ScreenBounds(0, 0, 1080, 2400)
        private const val DENSITY = 3.0f
        private const val BADGE_MAX_DP = 160
        private const val BADGE_GAP_DP = 48
        private const val POPUP_CLOSE_MAX_DP = 96

        private val allocBean: Any?
        private val allocMethod: Method?

        init {
            val bean = runCatching {
                Class.forName("java.lang.management.ManagementFactory")
                    .getMethod("getThreadMXBean")
                    .invoke(null)
            }.getOrNull()
            val method = bean?.let {
                runCatching {
                    val iface = Class.forName("com.sun.management.ThreadMXBean")
                    if (iface.isInstance(it)) iface.getMethod("getCurrentThreadAllocatedBytes") else null
                }.getOrNull()
            }
            allocBean = if (method != null) bean else null
            allocMethod = method
        }

        private fun currentThreadAllocatedBytes(): Long {
            val bean = allocBean ?: return -1L
            val method = allocMethod ?: return -1L
            return runCatching { (method.invoke(bean) as? Long) ?: -1L }.getOrDefault(-1L)
        }
    }

    private lateinit var originalClock: () -> Long
    private var fakeClockMs = 10_000L

    @Before
    fun setUp() {
        Assume.assumeTrue(
            "Skipped unless -Djingshu.bench=true",
            System.getProperty("jingshu.bench") == "true"
        )
        originalClock = MonotonicClock.now
        fakeClockMs = 10_000L
        MonotonicClock.now = { fakeClockMs }
        EventFilter.reset()
        RuleEngine.getInstance().loadBundledRules()
    }

    @After
    fun tearDown() {
        if (::originalClock.isInitialized) {
            EventFilter.reset()
            MonotonicClock.now = originalClock
            RuleEngine.getInstance().loadBundledRules()
        }
    }

    private fun runBench(
        name: String,
        warmupTrials: Int = 5,
        measuredTrials: Int = 11,
        opsPerTrial: Int = 200,
        extra: String = "",
        op: () -> Long
    ) {
        var sink = 0L
        repeat(warmupTrials) {
            var i = 0
            while (i < opsPerTrial) {
                sink = sink xor op()
                i++
            }
        }
        val trialUsPerOp = DoubleArray(measuredTrials)
        val trialAllocPerOp = LongArray(measuredTrials)
        for (t in 0 until measuredTrials) {
            val allocBefore = currentThreadAllocatedBytes()
            val startNs = System.nanoTime()
            var i = 0
            while (i < opsPerTrial) {
                sink = sink xor op()
                i++
            }
            val elapsedNs = System.nanoTime() - startNs
            val allocAfter = currentThreadAllocatedBytes()
            trialUsPerOp[t] = (elapsedNs.toDouble() / opsPerTrial) / 1_000.0
            trialAllocPerOp[t] = if (allocBefore >= 0L && allocAfter >= allocBefore) {
                (allocAfter - allocBefore) / opsPerTrial
            } else {
                -1L
            }
        }
        blackhole = blackhole xor sink
        trialUsPerOp.sort()
        trialAllocPerOp.sort()
        val medianUs = trialUsPerOp[measuredTrials / 2]
        val p95Index = ((measuredTrials - 1) * 95) / 100
        val p95Us = trialUsPerOp[p95Index]
        val opsPerSec = if (medianUs > 0.0) 1_000_000.0 / medianUs else 0.0
        val medianAlloc = trialAllocPerOp[measuredTrials / 2]
        val suffix = if (extra.isEmpty()) "" else "|$extra"
        println(
            String.format(
                Locale.US,
                "BENCH|%s|median_us=%.3f|p95_us=%.3f|ops_per_sec=%.1f|alloc_bytes_per_op=%d%s",
                name, medianUs, p95Us, opsPerSec, medianAlloc, suffix
            )
        )
    }

    private data class TreeFixture(val nodes: List<UiNode>, val windowText: String)

    private class SyntheticNode(
        val text: String = "",
        val description: String = "",
        val viewId: String? = null,
        val isVisible: Boolean = true,
        val isEnabled: Boolean = true,
        val isClickable: Boolean = false,
        val bounds: UiRect = UiRect(0, 0, 1080, 2400),
        val children: MutableList<SyntheticNode> = mutableListOf()
    )

    private class CountingReader : NodeTreeReader<SyntheticNode> {
        var childCountCalls = 0L
        var childCalls = 0L
        var textCalls = 0L
        var descCalls = 0L

        override fun childCount(node: SyntheticNode): Int {
            childCountCalls++
            return node.children.size
        }

        override fun child(node: SyntheticNode, index: Int): SyntheticNode? {
            childCalls++
            return node.children[index]
        }

        override fun text(node: SyntheticNode): CharSequence {
            textCalls++
            return node.text
        }

        override fun description(node: SyntheticNode): CharSequence {
            descCalls++
            return node.description
        }
    }

    private fun buildOrdinaryTreeNodes(
        targetCount: Int,
        extraNodes: (MutableList<UiNode>, Int) -> Unit = { _, _ -> }
    ): TreeFixture {
        val nodes = ArrayList<UiNode>(targetCount + 16)
        nodes.add(
            UiNode(0, -1, "", "", "com.example.app:id/root_layout", true, true, false, UiRect(0, 0, 1080, 2400))
        )
        val containerCount = 12
        for (c in 1..containerCount) {
            val top = (c - 1) * 190
            nodes.add(
                UiNode(
                    index = nodes.size,
                    parentIndex = 0,
                    text = "",
                    description = "",
                    viewId = "com.example.app:id/section_container_$c",
                    isVisible = true,
                    isEnabled = true,
                    isClickable = false,
                    bounds = UiRect(0, top, 1080, minOf(2400, top + 190))
                )
            )
        }
        val sampleTexts = arrayOf(
            "首页", "推荐", "关注", "热点新闻", "评论 128", "点赞 99+", "分享", "收藏",
            "09:42", "视频播放中", "书架", "分类", "我的", "搜索感兴趣的内容", "第 42 章", "设置"
        )
        val sampleIds = arrayOf(
            "com.example.app:id/tv_title",
            "com.example.app:id/iv_avatar",
            "com.example.app:id/item_card_wrapper",
            "com.example.app:id/tv_subtitle",
            "com.example.app:id/btn_like",
            "com.example.app:id/tv_timestamp",
            null,
            null
        )
        extraNodes(nodes, containerCount)
        var i = 0
        while (nodes.size < targetCount) {
            val parent = 1 + (i % containerCount)
            val isLeaf = (i % 5) != 0
            val text = if (isLeaf && (i % 3 != 0)) sampleTexts[i % sampleTexts.size] else ""
            val desc = if (isLeaf && (i % 7 == 0)) "item description $i" else ""
            val id = sampleIds[i % sampleIds.size]
            val left = (i % 4) * 260 + 16
            val top = ((parent - 1) * 190) + ((i % 3) * 50) + 10
            nodes.add(
                UiNode(
                    index = nodes.size,
                    parentIndex = parent,
                    text = text,
                    description = desc,
                    viewId = id,
                    isVisible = (i % 9 != 0),
                    isEnabled = true,
                    isClickable = (i % 4 == 0),
                    bounds = UiRect(left, top, minOf(1070, left + 220), minOf(2390, top + 48))
                )
            )
            i++
        }
        val windowText = nodes.joinToString(" ") { "${it.text} ${it.description}" }
        return TreeFixture(nodes, windowText)
    }

    private fun buildPopupWorstCaseFixture(nodeCount: Int): TreeFixture = buildOrdinaryTreeNodes(nodeCount) { nodes, _ ->
        // 5 close-like buttons across feed cards / headers (none in a valid ad popup)
        val closeSpecs = listOf(
            Triple("×", "", "com.example.app:id/iv_close_1"),
            Triple("关闭", "", "com.example.app:id/btn_close_2"),
            Triple("", "close button", null),
            Triple("", "dismiss", "com.example.app:id/card_close_3"),
            Triple("✕", "", "com.example.app:id/header_close_4")
        )
        for ((idx, spec) in closeSpecs.withIndex()) {
            val cardTop = 100 + idx * 360
            val cardIdx = nodes.size
            nodes.add(
                UiNode(cardIdx, 0, "", "", "com.example.app:id/feed_card_$idx", true, true, false, UiRect(0, cardTop, 1080, cardTop + 340))
            )
            nodes.add(
                UiNode(nodes.size, cardIdx, spec.first, spec.second, spec.third, true, true, true, UiRect(980, cardTop + 16, 1040, cardTop + 76))
            )
        }
        // 10 download-inducement labels elsewhere in the page
        val downloadLabels = listOf("立即下载", "免费领", "点击查看", "安装", "立即抢购", "Download", "立即领取", "立即参与", "下载", "Install")
        for ((idx, dl) in downloadLabels.withIndex()) {
            val y = 200 + idx * 180
            nodes.add(
                UiNode(nodes.size, 1 + (idx % 10), dl, "", "com.example.app:id/cta_$idx", true, true, true, UiRect(80, y, 400, y + 60))
            )
        }
        // 3 comment nodes mentioning "广告" + 2 out-of-scope standalone "广告" badges in feed
        nodes.add(UiNode(nodes.size, 2, "打广告呢？这个评论太长了", "", null, true, true, false, UiRect(40, 400, 900, 460)))
        nodes.add(UiNode(nodes.size, 3, "评论里的广告讨论不算独立角标", "", null, true, true, false, UiRect(40, 600, 900, 660)))
        nodes.add(UiNode(nodes.size, 4, "广告", "", null, true, true, false, UiRect(40, 1200, 130, 1245)))
        nodes.add(UiNode(nodes.size, 5, "推广", "", null, true, true, false, UiRect(40, 1500, 130, 1545)))
    }

    private fun buildPopupBottomSheetHitFixture(nodeCount: Int): TreeFixture = buildOrdinaryTreeNodes(nodeCount) { nodes, _ ->
        val sheetIdx = nodes.size
        nodes.add(
            UiNode(sheetIdx, 0, "", "", "com.example.app:id/ad_bottom_sheet", true, true, false, UiRect(0, 720, 1080, 2400))
        )
        // Top-right close icon inside bottom sheet
        nodes.add(
            UiNode(nodes.size, sheetIdx, "×", "", "com.example.app:id/sheet_close", true, true, true, UiRect(960, 760, 1030, 830))
        )
        // Standalone ad badge below close icon inside bottom sheet
        nodes.add(
            UiNode(nodes.size, sheetIdx, "广告", "", "com.example.app:id/ad_badge", true, true, false, UiRect(40, 1600, 140, 1650))
        )
    }

    private fun buildSplashSplitCountdownHitFixture(nodeCount: Int): TreeFixture = buildOrdinaryTreeNodes(nodeCount) { nodes, _ ->
        val containerIdx = nodes.size
        nodes.add(
            UiNode(containerIdx, 0, "", "", "com.example.app:id/splash_overlay", true, true, false, UiRect(820, 80, 1050, 170))
        )
        nodes.add(
            UiNode(nodes.size, containerIdx, "跳过", "", "com.example.app:id/tv_skip", true, true, true, UiRect(840, 95, 950, 155))
        )
        nodes.add(
            UiNode(nodes.size, containerIdx, "3s", "", "com.example.app:id/tv_countdown", true, true, false, UiRect(960, 95, 1030, 155))
        )
    }

    private fun buildSplashExplicitHitFixture(nodeCount: Int): TreeFixture = buildOrdinaryTreeNodes(nodeCount) { nodes, _ ->
        // Decoy plain skip in bottom-left with nearby badge
        nodes.add(UiNode(nodes.size, 0, "跳过", "", null, true, true, true, UiRect(40, 2100, 160, 2160)))
        nodes.add(UiNode(nodes.size, 0, "广告", "", null, true, true, false, UiRect(170, 2100, 250, 2150)))
        // Real top-right explicit countdown skip
        nodes.add(
            UiNode(nodes.size, 0, "跳过广告 5s", "", "com.example.app:id/tt_splash_skip_btn", true, true, true, UiRect(840, 95, 1040, 160))
        )
    }

    private fun buildSyntheticHierarchy(totalNodes: Int): SyntheticNode {
        val root = SyntheticNode(viewId = "com.example.app:id/root", bounds = UiRect(0, 0, 1080, 2400))
        val sections = 10
        val sectionNodes = Array(sections) { s ->
            SyntheticNode(
                viewId = "com.example.app:id/section_$s",
                bounds = UiRect(0, s * 220, 1080, (s + 1) * 220)
            ).also { root.children.add(it) }
        }
        var created = 1 + sections
        var idx = 0
        val labels = arrayOf("首页", "推荐", "视频", "热门", "评论", "关注", "我的", "设置", "", "")
        while (created < totalNodes) {
            val section = sectionNodes[idx % sections]
            val group = SyntheticNode(
                viewId = "com.example.app:id/group_$idx",
                bounds = UiRect(16, (idx % 10) * 200, 1064, (idx % 10) * 200 + 180)
            )
            section.children.add(group)
            created++
            var c = 0
            while (c < 4 && created < totalNodes) {
                val txt = labels[(idx + c) % labels.size]
                val desc = if ((idx + c) % 7 == 0) "desc_${idx}_$c" else ""
                group.children.add(
                    SyntheticNode(
                        text = txt,
                        description = desc,
                        viewId = if (c % 2 == 0) "com.example.app:id/item_${idx}_$c" else null,
                        isClickable = (c == 0),
                        bounds = UiRect(24 + c * 220, (idx % 10) * 200 + 20, 220 + c * 220, (idx % 10) * 200 + 80)
                    )
                )
                created++
                c++
            }
            idx++
        }
        return root
    }

    @Test
    fun bench_popup_close_500_nodes_worst_case() {
        val fixture = buildPopupWorstCaseFixture(500)
        val verify = UiTreeEngine.inspectPopupClose(
            UiTreeSnapshot(fixture.nodes, fixture.windowText), screen, DENSITY, POPUP_CLOSE_MAX_DP
        )
        assertNull(verify.targetIndex)
        assertTrue(verify.rejections.isNotEmpty())

        runBench("popup_close_500_worst_case", opsPerTrial = 50) {
            val snap = UiTreeSnapshot(fixture.nodes, fixture.windowText)
            val res = UiTreeEngine.inspectPopupClose(snap, screen, DENSITY, POPUP_CLOSE_MAX_DP)
            res.rejections.size.toLong()
        }
    }

    @Test
    fun bench_popup_close_500_nodes_ordinary_miss() {
        val fixture = buildOrdinaryTreeNodes(500)
        val verify = UiTreeEngine.inspectPopupClose(
            UiTreeSnapshot(fixture.nodes, fixture.windowText), screen, DENSITY, POPUP_CLOSE_MAX_DP
        )
        assertNull(verify.targetIndex)

        runBench("popup_close_500_ordinary_miss", opsPerTrial = 200) {
            val snap = UiTreeSnapshot(fixture.nodes, fixture.windowText)
            val res = UiTreeEngine.inspectPopupClose(snap, screen, DENSITY, POPUP_CLOSE_MAX_DP)
            val cand = UiTreeEngine.findPopupCloseCandidateIndex(snap, DENSITY, POPUP_CLOSE_MAX_DP)
            (res.targetIndex ?: -1).toLong() + (cand ?: -1).toLong()
        }
    }

    @Test
    fun bench_popup_close_500_nodes_bottom_sheet_hit() {
        val fixture = buildPopupBottomSheetHitFixture(500)
        val verify = UiTreeEngine.inspectPopupClose(
            UiTreeSnapshot(fixture.nodes, fixture.windowText), screen, DENSITY, POPUP_CLOSE_MAX_DP
        )
        assertNotNull(verify.targetIndex)

        runBench("popup_close_500_bottom_sheet_hit", opsPerTrial = 100) {
            val snap = UiTreeSnapshot(fixture.nodes, fixture.windowText)
            val res = UiTreeEngine.inspectPopupClose(snap, screen, DENSITY, POPUP_CLOSE_MAX_DP)
            (res.targetIndex ?: -1).toLong()
        }
    }

    @Test
    fun bench_splash_skip_500_nodes() {
        val missFixture = buildOrdinaryTreeNodes(500)
        val splitFixture = buildSplashSplitCountdownHitFixture(500)
        val explicitFixture = buildSplashExplicitHitFixture(500)

        assertNull(
            UiTreeEngine.inspectSplashSkip(
                UiTreeSnapshot(missFixture.nodes, missFixture.windowText), screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP
            ).targetIndex
        )
        assertNotNull(
            UiTreeEngine.inspectSplashSkip(
                UiTreeSnapshot(splitFixture.nodes, splitFixture.windowText), screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP
            ).targetIndex
        )
        assertNotNull(
            UiTreeEngine.inspectSplashSkip(
                UiTreeSnapshot(explicitFixture.nodes, explicitFixture.windowText), screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP
            ).targetIndex
        )

        runBench("splash_skip_500_miss", opsPerTrial = 150) {
            val snap = UiTreeSnapshot(missFixture.nodes, missFixture.windowText)
            val res = UiTreeEngine.inspectSplashSkip(snap, screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP)
            (res.targetIndex ?: -1).toLong()
        }

        runBench("splash_skip_500_split_countdown_hit", opsPerTrial = 150) {
            val snap = UiTreeSnapshot(splitFixture.nodes, splitFixture.windowText)
            val res = UiTreeEngine.inspectSplashSkip(snap, screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP)
            (res.targetIndex ?: -1).toLong()
        }

        runBench("splash_skip_500_explicit_hit", opsPerTrial = 150) {
            val snap = UiTreeSnapshot(explicitFixture.nodes, explicitFixture.windowText)
            val res = UiTreeEngine.inspectSplashSkip(snap, screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP)
            (res.targetIndex ?: -1).toLong()
        }
    }

    @Test
    fun bench_rule_engine_and_target_search_burst() {
        val engine = RuleEngine.getInstance()
        engine.loadBundledRules()
        val ordinary = buildOrdinaryTreeNodes(500)
        val explicit = buildSplashExplicitHitFixture(500)
        val conditions = MatchConditions(
            windowEvent = "TYPE_WINDOW_STATE_CHANGED",
            textPatterns = listOf("跳过", "跳过广告", "Skip", "Skip Ad"),
            idPatterns = listOf("*skip*", "com.example.app:id/tt_*_btn"),
            positionConstraint = PositionConstraint(areaMaxDp = 120, corner = "top_right")
        )
        assertEquals(0, engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, ordinary.windowText).size)
        assertTrue(UiTreeEngine.findMatchingRuleTargetIndices(UiTreeSnapshot(explicit.nodes, explicit.windowText), conditions, screen, DENSITY).isNotEmpty())

        runBench("rule_engine_match_content_changed_miss", opsPerTrial = 10_000) {
            engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, ordinary.windowText).size.toLong()
        }

        runBench("rule_engine_match_state_changed_miss", opsPerTrial = 2_000) {
            engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, ordinary.windowText).size.toLong()
        }

        runBench("rule_target_search_500_wildcard_corner", opsPerTrial = 150) {
            val snap = UiTreeSnapshot(explicit.nodes, explicit.windowText)
            UiTreeEngine.findMatchingRuleTargetIndices(snap, conditions, screen, DENSITY).size.toLong()
        }
    }

    @Test
    fun bench_event_policy_limiter_storm_10k() {
        val packages = arrayOf(
            "com.example.video",
            "com.example.reader",
            "com.android.settings",
            "com.vendor.custom.launcher",
            "com.example.shop",
            "com.custom.ime.board"
        )
        val eventTypes = intArrayOf(
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_CLICKED
        )
        val dynamicForbidden = setOf("com.custom.launcher.app", "com.custom.ime.board", "com.oem.home")
        val limiter = TraversalWorkLimiter(now = { fakeClockMs })

        runBench("event_policy_limiter_10k_storm", warmupTrials = 3, measuredTrials = 9, opsPerTrial = 1) {
            EventFilter.reset()
            var accepted = 0L
            for (i in 0 until 10_000) {
                fakeClockMs += 20L
                val pkg = packages[i % packages.size]
                val type = eventTypes[i % eventTypes.size]
                val decision = EventFilter.evaluate(pkg, type)
                if (decision.process) {
                    if (!PackagePolicy.isAutoClickForbidden(pkg, dynamicForbidden) && limiter.allowsWork()) {
                        limiter.record((i % 5).toLong())
                        accepted++
                    }
                }
            }
            accepted
        }
    }

    @Test
    fun bench_capture_node_tree_and_full_event_pipeline_500_nodes() {
        val root = buildSyntheticHierarchy(500)
        val engine = RuleEngine.getInstance()
        engine.loadBundledRules()

        // Measure exact reader call counts once
        val countingReader = CountingReader()
        val sampleBudget = NodeTraversalBudget(nowNanos = System::nanoTime)
        val capturedSample = captureNodeTree(root, countingReader, sampleBudget)
        assertEquals(500, capturedSample.size)
        val projectedCacheHitUs = countingReader.childCalls * 5.0
        val projectedBinderMissUs = countingReader.childCalls * 150.0
        val readerMeta = String.format(
            Locale.US,
            "nodes=%d|child_calls=%d|childCount_calls=%d|text_calls=%d|desc_calls=%d|proj_cache_hit_us=%.1f|proj_binder_miss_us=%.1f",
            capturedSample.size,
            countingReader.childCalls,
            countingReader.childCountCalls,
            countingReader.textCalls,
            countingReader.descCalls,
            projectedCacheHitUs,
            projectedBinderMissUs
        )

        val fastReader = object : NodeTreeReader<SyntheticNode> {
            override fun childCount(node: SyntheticNode) = node.children.size
            override fun child(node: SyntheticNode, index: Int) = node.children[index]
            override fun text(node: SyntheticNode) = node.text
            override fun description(node: SyntheticNode) = node.description
        }

        runBench("capture_and_full_pipeline_500_nodes", opsPerTrial = 100, extra = readerMeta) {
            val budget = NodeTraversalBudget(nowNanos = System::nanoTime)
            val entries = captureNodeTree(root, fastReader, budget)
            val uiNodes = entries.mapIndexed { i, e ->
                budget.check()
                UiNode(i, e.parentIndex, e.text, e.description, e.node.viewId, e.node.isVisible, e.node.isEnabled, e.node.isClickable, e.node.bounds)
            }
            val windowText = entries.joinToString(" ") { "${it.text} ${it.description}" }
            val snap = UiTreeSnapshot(uiNodes, windowText)
            val rules = engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, windowText)
            val splash = UiTreeEngine.inspectSplashSkip(snap, screen, DENSITY, BADGE_MAX_DP, BADGE_GAP_DP, budgetCheck = budget::check)
            val popup = UiTreeEngine.inspectPopupClose(snap, screen, DENSITY, POPUP_CLOSE_MAX_DP, budgetCheck = budget::check)
            rules.size.toLong() + (splash.targetIndex ?: 0).toLong() + (popup.targetIndex ?: 0).toLong()
        }
    }
}
