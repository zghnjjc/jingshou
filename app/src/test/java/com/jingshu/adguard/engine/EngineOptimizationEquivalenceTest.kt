package com.jingshu.adguard.engine

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.DiagnosticReasons
import com.jingshu.adguard.data.model.ActionType
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.PositionConstraint
import com.jingshu.adguard.data.model.Rule
import com.jingshu.adguard.data.model.RuleAction
import com.jingshu.adguard.data.model.RuleType
import com.jingshu.adguard.service.ScreenBounds
import com.jingshu.adguard.util.MonotonicClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Exhaustive behavioral equivalence corpus locking exact engine semantics across
 * edge-case strings, resource IDs, Unicode/CJK variants, geometry boundaries, and trees.
 */
class EngineOptimizationEquivalenceTest {

    private val screen = ScreenBounds(0, 0, 1080, 2400)
    private val density = 3.0f
    private lateinit var originalClock: () -> Long
    private var fakeClockMs = 5_000L

    @Before
    fun setUp() {
        originalClock = MonotonicClock.now
        fakeClockMs = 5_000L
        MonotonicClock.now = { fakeClockMs }
        EventFilter.reset()
        RuleEngine.getInstance().loadBundledRules()
    }

    @After
    fun tearDown() {
        EventFilter.reset()
        MonotonicClock.now = originalClock
        RuleEngine.getInstance().loadBundledRules()
    }

    @Test
    fun `AdSignals corpus preserves exact positive and negative semantics`() {
        val looksLikeAdTrue = listOf(
            "广告", "这是推广内容", "赞助商", "SPONSORED post", "Promoted", "AdVeRtIsEmEnT",
            "立即下载应用", "点击下载", "免费安装", "一键安装", "看视频领金币", "看广告免排队"
        )
        val looksLikeAdFalse = listOf(
            null, "", "   ", "首页 推荐 我的", "限时特惠 立即抢购 福利 红包", "免费领取优惠券",
            "安装完成", "下载进度 50%", "sponsor", "promote", "advert"
        )
        for (s in looksLikeAdTrue) assertTrue("expected looksLikeAd=true for '$s'", AdSignals.looksLikeAd(s))
        for (s in looksLikeAdFalse) assertFalse("expected looksLikeAd=false for '$s'", AdSignals.looksLikeAd(s))

        val popupEvidenceTrue = listOf(
            "广告", "  推广  ", "赞助", "Sponsored", "PROMOTED", "Advertisement",
            "广告 · 限时福利", "广告·限时", "广告•品牌推荐", "广告|特惠", "广告｜品牌",
            "广告: 精选", "广告：限时活动\n第二行文案", "Sponsored : Deal of the day",
            "看视频领1433金币", "看广告领 500 积分", "  看视频领\t双倍奖励  "
        )
        val popupEvidenceFalse = listOf(
            null, "", "   ", "打广告呢？", "这个广告真烦", "广告 后面没有分隔符",
            "广告 · ", "广告：", "看视频领", "看视频领   ", "看广告",
            "广告 · " + "a".repeat(95), // exceeds 96 length cap
            "广告 · " + "a".repeat(82), // exceeds 1 + 80 chars after delimiter
            "普通弹窗内容"
        )
        for (s in popupEvidenceTrue) assertTrue("expected isPopupAdEvidenceNode=true for '$s'", AdSignals.isPopupAdEvidenceNode(s))
        for (s in popupEvidenceFalse) assertFalse("expected isPopupAdEvidenceNode=false for '$s'", AdSignals.isPopupAdEvidenceNode(s))

        val standaloneTrue = listOf("广告", " 推广 ", "\t赞助\n", "Sponsored", "PROMOTED", "Advertisement")
        val standaloneFalse = listOf(null, "", "   ", "广告 · 福利", "打广告", "ad", "ads", "Sponsored post")
        for (s in standaloneTrue) assertTrue("expected isStandaloneAdBadge=true for '$s'", AdSignals.isStandaloneAdBadge(s))
        for (s in standaloneFalse) assertFalse("expected isStandaloneAdBadge=false for '$s'", AdSignals.isStandaloneAdBadge(s))

        val countdownTrue = listOf(
            "跳过 5s", "跳过 5S", "跳过 5秒", "跳过5s", "跳过广告 5s", "跳过此广告 3秒", "跳过本广告 12s",
            "Skip 5s", "SKIP AD 3S", "Skip Ads 10s", "5s 跳过", "5秒 跳过广告", "12s SKIP ADS",
            "跳过 5", "跳过 0", "跳过 99", "Skip 3",
            "1 跳过", "15 跳过", "9 Skip", "点击跳过3", "点击 跳过 15",
            "跳过(3)", "跳过(3s)", "跳过(3秒)", "跳过（12秒）", "跳过广告(5s)", "Skip Ad(3S)", "Skip(0)",
            "4s | 跳过", "4秒｜跳过", "4 · 跳过", "12 • Skip", "跳过 | 4s", "跳过｜4秒", "跳过 · 4", "Skip • 12S"
        )
        val countdownFalse = listOf(
            null, "", "   ", "跳过", "Skip", "跳过广告", "Skip Ad",
            "0 跳过", "16 跳过", "点击跳过0", "点击跳过16",
            "跳过 100s", "跳过 100", "跳过(100s)", "100s | 跳过",
            "跳过广告（说明）", "广告将在 3 秒后跳过", "教程 4s | 跳过设置", "跳过 | 更多"
        )
        for (s in countdownTrue) assertTrue("expected hasSkipCountdown=true for '$s'", AdSignals.hasSkipCountdown(s))
        for (s in countdownFalse) assertFalse("expected hasSkipCountdown=false for '$s'", AdSignals.hasSkipCountdown(s))

        val sdkIdTrue = listOf(
            "com.app:id/tt_splash_skip_btn", "com.app:id/KSAD_skip", "com.app:id/gdt_close",
            "com.app:id/admob_view", "com.app:id/splash_ad_close", "com.app:id/my_ad_sdk_btn"
        )
        val sdkIdFalse = listOf(
            null, "", "   ", "com.admob.app:id/skip_btn", "com.tt_splash.app:id/btn",
            "com.app:id/normal_skip_btn", "com.app:id/close_iv"
        )
        for (id in sdkIdTrue) assertTrue("expected isAdSdkControlId=true for '$id'", AdSignals.isAdSdkControlId(id))
        for (id in sdkIdFalse) assertFalse("expected isAdSdkControlId=false for '$id'", AdSignals.isAdSdkControlId(id))
    }

    @Test
    fun `SkipPolicy corpus preserves exact text, ID token, close, and geometry semantics`() {
        val explicitAdSkipTrue = listOf(
            "跳过广告", "跳过此广告", "跳过本广告", "跳过广告 5s", "跳过广告5秒", "跳过广告(3s)",
            "跳过广告（3）", "跳过广告 3", "5s 跳过广告", "5秒 跳过此广告", "Skip Ad", "SKIP ADS 3S",
            "3s Skip Ad", "Skip Ads (5)"
        )
        val explicitAdSkipFalse = listOf(
            null, "", "跳过", "跳过 5s", "Skip", "Skip 3s", "5s 跳过", "跳过广告（由XX提供）",
            "已跳过广告", "Skip Advertisement"
        )
        for (s in explicitAdSkipTrue) assertTrue("expected isExplicitAdSkipLabel=true for '$s'", SkipPolicy.isExplicitAdSkipLabel(s))
        for (s in explicitAdSkipFalse) assertFalse("expected isExplicitAdSkipLabel=false for '$s'", SkipPolicy.isExplicitAdSkipLabel(s))

        val dangerousTextTrue = listOf(
            "取消", "拒绝访问", "删除记录", "清空缓存", "卸载应用", "退出登录", "支付 9.9 元",
            "立即付款", "确认购买", "充值", "转账", "确认", "确定", "同意协议", "允许权限",
            "授权登录", "接受条款", "立即安装", "点击下载", "立即更新", "重启设备", "格式化",
            "Cancel", "DENY", "Delete item", "Uninstall", "Confirm now", "OK", "I Agree"
        )
        val dangerousTextFalse = listOf(
            null, "", "   ", "跳过广告 5s", "关闭弹窗", "Skip Ad", "Close Button", "广告 · 推广"
        )
        for (s in dangerousTextTrue) assertTrue("expected containsDangerousText=true for '$s'", SkipPolicy.containsDangerousText(s))
        for (s in dangerousTextFalse) assertFalse("expected containsDangerousText=false for '$s'", SkipPolicy.containsDangerousText(s))

        val dangerousIdTrue = listOf(
            "com.app:id/btn_delete", "com.app:id/removeItem", "com.app:id/clear_all",
            "com.app:id/uninstall2", "com.app:id/cancel_btn", "com.app:id/denyButton",
            "com.app:id/reject_cta", "com.app:id/confirmOrder", "com.app:id/purchase_now",
            "com.app:id/item_pay", "com.app:id/subscribe_vip", "com.app:id/install_apk",
            "com.app:id/allow_perm", "com.app:id/grantAccess", "com.app:id/HTTPDownloadBtn",
            "com.app:id/btnDownloadNow", "id:download_btn"
        )
        val dangerousIdFalse = listOf(
            null, "", "   ", "com.pay.download.app:id/skip_btn", "com.app:id/token_view",
            "com.app:id/yellow_close_btn", "com.app:id/follow_btn", "com.app:id/payload_skip",
            "com.app:id/skip_btn", "com.app:id/close_iv", "com.app:id/IDCloseBtn", "com.app:id/"
        )
        for (id in dangerousIdTrue) assertTrue("expected containsDangerousId=true for '$id'", SkipPolicy.containsDangerousId(id))
        for (id in dangerousIdFalse) assertFalse("expected containsDangerousId=false for '$id'", SkipPolicy.containsDangerousId(id))

        val downloadInducementTrue = listOf(
            "下载", "立即安装", "立即领取", "立即参与", "立即抢购", "免费领好礼", "点击查看详情",
            "DOWNLOAD NOW", "Install App"
        )
        val downloadInducementFalse = listOf(null, "", "   ", "关闭", "广告", "跳过 5s", "限时福利")
        for (s in downloadInducementTrue) assertTrue("expected looksLikeDownloadInducement=true for '$s'", SkipPolicy.looksLikeDownloadInducement(s))
        for (s in downloadInducementFalse) assertFalse("expected looksLikeDownloadInducement=false for '$s'", SkipPolicy.looksLikeDownloadInducement(s))

        // Close semantic & rejection matrix
        val closeTexts = listOf("x", "X", "×", "✕", "✖", "╳", "✗", "关闭", "关闭广告", "关闭弹窗", "关闭按钮", "close", "CLOSE BUTTON", "Dismiss", "  ×  ")
        for (t in closeTexts) {
            assertTrue("expected hasPopupCloseSemantic=true for '$t'", SkipPolicy.hasPopupCloseSemantic(t, null, null))
            assertTrue("expected isPopupCloseCandidate=true for desc '$t'", SkipPolicy.isPopupCloseCandidate(null, null, t))
        }
        assertTrue(SkipPolicy.hasPopupCloseSemantic(null, "com.app:id/IDCloseBtn", null))
        assertTrue(SkipPolicy.hasPopupCloseSemantic(null, "com.app:id/dismiss2", null))
        assertFalse(SkipPolicy.hasPopupCloseSemantic(null, "com.app:id/disclose_btn", null))
        assertFalse(SkipPolicy.hasPopupCloseSemantic("close now", null, null))
        assertEquals(PopupCloseRejection.NO_CLOSE_SEMANTIC, SkipPolicy.popupCloseSemanticRejection("确定", null, null))
        assertEquals(PopupCloseRejection.SEMANTIC_MISMATCH, SkipPolicy.popupCloseSemanticRejection("关闭", "com.app:id/pay_close", null))
        assertEquals(PopupCloseRejection.SEMANTIC_MISMATCH, SkipPolicy.popupCloseSemanticRejection("确认", "com.app:id/iv_close", null))
        assertEquals(PopupCloseRejection.DOWNLOAD_NEARBY, SkipPolicy.popupCloseTextRejection("×", null, null, "广告", true))
        assertEquals(PopupCloseRejection.NO_AD_EVIDENCE, SkipPolicy.popupCloseTextRejection("×", null, null, "普通内容", false))
        assertNull(SkipPolicy.popupCloseTextRejection("×", null, null, "广告", false))

        // Skip candidate edge cases (including cross-field danger)
        assertTrue(SkipPolicy.isSkipCandidate("跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过 5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("4s | 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("2 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate(null, "com.app:id/btnSkip2", null))
        assertFalse(SkipPolicy.isSkipCandidate("跳过", null, "立即下载"))
        assertFalse(SkipPolicy.isSkipCandidate("确认", "com.app:id/skip_btn", null))
        assertFalse(SkipPolicy.isSkipCandidate("跳过", "com.app:id/skip_and_pay", null))

        // Size sanity boundaries
        assertTrue(SkipPolicy.isSizeSane(10, 10, 3f))
        assertFalse(SkipPolicy.isSizeSane(9, 50, 3f))
        assertFalse(SkipPolicy.isSizeSane(50, 9, 3f))
        assertTrue(SkipPolicy.isSizeSane(600, 100, 3f, 200))
        assertFalse(SkipPolicy.isSizeSane(601, 100, 3f, 200))
        assertTrue(SkipPolicy.isSizeSane(96, 96, 0f, 96))
        assertFalse(SkipPolicy.isSizeSane(97, 96, -1f, 96))
    }

    @Test
    fun `UiTreeEngine corner, wildcard, splash, popup, and rule matching edge cases match exact contract`() {
        // Corner matching edge cases
        assertTrue(UiTreeEngine.cornerMatchesBounds(10, 10, 50, 50, null, null))
        assertTrue(UiTreeEngine.cornerMatchesBounds(10, 10, 50, 50, "   ", null))
        assertTrue(UiTreeEngine.cornerMatchesBounds(10, 10, 50, 50, "center", null))
        assertFalse(UiTreeEngine.cornerMatchesBounds(900, 100, 1000, 160, "TOP-RIGHT", null))
        assertTrue(UiTreeEngine.cornerMatchesBounds(900, 100, 1000, 160, "TOP-RIGHT", screen))
        assertFalse(UiTreeEngine.cornerMatchesBounds(100, 100, 200, 160, "top_right", screen))
        assertTrue(UiTreeEngine.cornerMatchesBounds(100, 2100, 200, 2160, "bottom_left", screen))
        assertFalse(UiTreeEngine.cornerMatchesBounds(1070, 100, 1120, 160, "top_right", screen)) // centerX out of screen

        // Wildcard regex metacharacter escaping & case-insensitivity
        val r1 = UiTreeEngine.wildcardToRegex("com.foo.bar:id/btn_[0]+*skip*")!!
        assertTrue(r1.matches("COM.FOO.BAR:ID/BTN_[0]+my_SKIP_btn"))
        assertFalse(r1.matches("comXfooXbar:id/btn_[0]+skip"))

        // Splash skip: clickable badge cannot authorize plain skip; non-clickable within 48dp can
        val clickableBadgeSnap = UiTreeSnapshot(
            listOf(
                UiNode(0, -1, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
                UiNode(1, 0, "跳过", "", null, true, true, true, UiRect(880, 100, 980, 150)),
                UiNode(2, 0, "广告", "", null, true, true, true, UiRect(990, 100, 1060, 150))
            ),
            "跳过 广告"
        )
        assertNull(UiTreeEngine.inspectSplashSkip(clickableBadgeSnap, screen, density, 160, 48).targetIndex)
        assertEquals(
            DiagnosticReasons.NO_AD_EVIDENCE,
            UiTreeEngine.inspectSplashSkip(clickableBadgeSnap, screen, density, 160, 48).rejectionReason
        )
        // With requireAdEvidence=false, same skip target is returned
        assertEquals(
            1,
            UiTreeEngine.inspectSplashSkip(clickableBadgeSnap, screen, density, 160, 48, requireAdEvidence = false).targetIndex
        )

        // Dangerous ancestor at depth 4 rejects, at depth 5 does NOT reject (MAX_CLICKABLE_ANCESTOR + 1 = 5 steps including self)
        val depthChain = mutableListOf(
            UiNode(0, -1, "立即下载", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
            UiNode(1, 0, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
            UiNode(2, 1, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
            UiNode(3, 2, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
            UiNode(4, 3, "跳过广告 5s", "", null, true, true, true, UiRect(880, 100, 1020, 150)),
            UiNode(5, 4, "", "", null, true, true, false, UiRect(880, 100, 1020, 150)),
            UiNode(6, 5, "跳过广告 5s", "", null, true, true, true, UiRect(880, 100, 1020, 150))
        )
        val depthSnap = UiTreeSnapshot(depthChain, "立即下载 跳过广告 5s")
        assertTrue(UiTreeEngine.hasDangerousAncestor(depthSnap, 4))
        assertFalse(UiTreeEngine.hasDangerousAncestor(depthSnap, 6))

        // Popup close: download overlap within 12px margin rejects even in different container
        val overlapSnap = UiTreeSnapshot(
            listOf(
                UiNode(0, -1, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
                UiNode(1, 0, "", "", null, true, true, false, UiRect(100, 600, 980, 1400)),
                UiNode(2, 1, "×", "", null, true, true, true, UiRect(900, 620, 960, 680)),
                UiNode(3, 1, "广告", "", null, true, true, false, UiRect(140, 630, 220, 670)),
                UiNode(4, 0, "立即下载", "", null, true, true, true, UiRect(970, 620, 1060, 680)) // 10px away <= 12px margin
            ),
            "× 广告 立即下载"
        )
        val overlapDecision = UiTreeEngine.inspectPopupClose(overlapSnap, screen, density, 96)
        assertNull(overlapDecision.targetIndex)
        assertTrue(PopupCloseRejection.DOWNLOAD_NEARBY in overlapDecision.rejections)

        // Rule matching combines text + wildcard id + position + excludes dangerous/invisible/disabled
        val ruleSnap = UiTreeSnapshot(
            listOf(
                UiNode(0, -1, "", "", null, true, true, false, UiRect(0, 0, 1080, 2400)),
                UiNode(1, 0, "跳过", "", "com.a:id/skip_1", false, true, true, UiRect(900, 100, 1020, 150)), // invisible
                UiNode(2, 0, "跳过", "", "com.a:id/skip_2", true, false, true, UiRect(900, 100, 1020, 150)), // disabled
                UiNode(3, 0, "跳过", "", "com.a:id/delete_skip", true, true, true, UiRect(900, 100, 1020, 150)), // dangerous id
                UiNode(4, 0, "", "", "com.a:id/ad_skip_btn", true, true, true, UiRect(900, 100, 1020, 150)), // id match
                UiNode(5, 0, "Skip", "", null, true, true, true, UiRect(880, 120, 1000, 170)) // text match
            ),
            "跳过 Skip"
        )
        val cond = MatchConditions(
            textPatterns = listOf("skip"),
            idPatterns = listOf("*skip_btn"),
            positionConstraint = PositionConstraint(areaMaxDp = 80, corner = "top_right")
        )
        assertEquals(listOf(4, 5), UiTreeEngine.findMatchingRuleTargetIndices(ruleSnap, cond, screen, density))
    }

    @Test
    fun `PackagePolicy, RuleEngine, EventFilter, and TraversalWorkLimiter edge cases match exact contract`() {
        // PackagePolicy: case-insensitivity, 2-dot suffix, dynamic set case-insensitivity
        assertTrue(PackagePolicy.isAutoClickForbidden("COM.ANDROID.SETTINGS"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.oem.providers.downloads"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.oem.PROVIDERS.DOWNLOADS"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.oem.inputmethod"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.my.CustomIme", setOf("com.my.customime")))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.my.customime", setOf("COM.MY.CUSTOMIME")))
        assertFalse(PackagePolicy.isAutoClickForbidden("com.example.downloads", setOf("com.other.ime")))

        // RuleEngine: package rule overrides global; bundled rules only match STATE_CHANGED
        val engine = RuleEngine.getInstance()
        engine.loadBundledRules()
        assertTrue(engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "跳过广告").isNotEmpty())
        assertTrue(engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "跳过广告").isEmpty())
        assertTrue(engine.match("com.example.app", AccessibilityEvent.TYPE_VIEW_SCROLLED, "关闭广告").isEmpty())

        val pkgRule = Rule(
            ruleId = "pkg_only",
            appPackage = "com.example.app",
            ruleType = RuleType.SPLASH_AD,
            matchConditions = MatchConditions(
                windowEvent = "TYPE_WINDOW_CONTENT_CHANGED",
                textPatterns = listOf("跳过"),
                requiredWindowTexts = listOf("广告"),
                excludedWindowTexts = listOf("设置")
            ),
            action = RuleAction(ActionType.CLICK),
            priority = 100
        )
        engine.loadRules(listOf(pkgRule))
        assertEquals(1, engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "广告 跳过").size)
        assertEquals(0, engine.match("com.example.app", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "广告 跳过 设置").size)
        engine.loadBundledRules()
        assertEquals(2, engine.getRuleCount())

        // EventFilter: content changed for background pkg ignored, dedup at 149ms vs 150ms
        assertTrue(EventFilter.evaluate("com.a", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).process)
        assertFalse(EventFilter.evaluate("com.b", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).process)
        fakeClockMs += 100L
        assertTrue(EventFilter.evaluate("com.a", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).process)
        fakeClockMs += 149L
        assertFalse(EventFilter.evaluate("com.a", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).process)
        fakeClockMs += 1L
        assertTrue(EventFilter.evaluate("com.a", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).process)

        // TraversalWorkLimiter: negative clamped to 0, exact boundary eviction
        val limiter = TraversalWorkLimiter(windowMs = 1_000L, maxWorkMs = 100L, now = { fakeClockMs })
        limiter.record(-50L)
        assertEquals(0L, limiter.spent())
        limiter.record(100L)
        assertFalse(limiter.allowsWork())
        fakeClockMs += 999L
        assertFalse(limiter.allowsWork())
        fakeClockMs += 1L
        assertTrue(limiter.allowsWork())
        assertEquals(0L, limiter.spent())
    }
}
