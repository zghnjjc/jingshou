package com.jingshu.adguard.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdSignalsTest {

    @Test
    fun `评论中的广告一词不是独立弹窗证据`() {
        assertFalse(AdSignals.isPopupAdEvidenceNode("打广告呢？崇祯模拟器滞销了"))
        assertFalse(AdSignals.isPopupAdEvidenceNode("这个广告真烦"))
        assertTrue(AdSignals.isPopupAdEvidenceNode("广告 · 限时福利\n全场五折"))
        assertTrue(AdSignals.isPopupAdEvidenceNode("看视频领1433金币"))
        assertTrue(AdSignals.isStandaloneAdBadge("广告"))
        assertFalse(AdSignals.isStandaloneAdBadge("打广告呢？"))
    }

    @Test
    fun `广告文案能被识别`() {
        assertTrue(AdSignals.looksLikeAd("广告"))
        assertTrue(AdSignals.looksLikeAd("Sponsored content"))
        assertTrue(AdSignals.looksLikeAd("点击下载 App"))
        assertTrue(AdSignals.looksLikeAd("限时特惠 立即抢购 广告"))
        assertFalse(AdSignals.looksLikeAd("设置"))
        assertFalse(AdSignals.looksLikeAd(null))
    }

    @Test
    fun `切回普通页面只有跳过文案不能构成广告证据`() {
        assertFalse(AdSignals.looksLikeAd("首页 引导设置 跳过"))
        assertFalse(AdSignals.isStandaloneAdBadge("首页 立即下载 跳过"))
        assertFalse(AdSignals.isStandaloneAdBadge("Advertisement settings"))
        assertFalse(AdSignals.hasSkipCountdown("跳过"))
        assertFalse(AdSignals.isAdSdkControlId("com.example:id/skip_tutorial"))
        assertFalse(AdSignals.isAdSdkControlId("com.admob.example:id/skip_tutorial"))
    }

    @Test
    fun `跳过倒计时和广告SDK控件可提供独立证据`() {
        assertTrue(AdSignals.hasSkipCountdown("跳过 5s"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 5"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 3"))
        assertFalse(AdSignals.hasSkipCountdown("跳过 个人主页 搜索 游戏中心 5"))
        assertFalse(AdSignals.hasSkipCountdown("广告将在 3 秒后跳过"))
        assertTrue(AdSignals.isAdSdkControlId("com.example:id/tt_splash_skip_btn"))
        assertFalse(AdSignals.hasSkipCountdown("还剩 3 秒可完成设置，跳过"))
    }

    @Test
    fun `中国联通竖线分隔的倒计时提供广告证据`() {
        assertTrue(AdSignals.hasSkipCountdown("4s | 跳过"))
        assertTrue(AdSignals.hasSkipCountdown("2s｜跳过"))
        assertFalse(AdSignals.hasSkipCountdown("教程 4s | 跳过设置"))
    }

    @Test
    fun `前置数字与点击跳过倒计时提供证据但页面散落数字不算`() {
        assertTrue(AdSignals.hasSkipCountdown("2 跳过"))
        assertTrue(AdSignals.hasSkipCountdown("点击跳过3"))
        assertFalse(AdSignals.hasSkipCountdown("首页 2 个人中心 跳过"))
        assertFalse(AdSignals.hasSkipCountdown("点击跳过设置3"))
    }

    @Test
    fun `普通电商营销话术不算广告特征`() {
        // 这张表是"要不要代点关闭按钮"的闸门。把"限时/领取/抢购/福利/抽奖/红包"
        // 收进来会让淘宝、美团首页恒被判为广告窗口，弹窗关闭的广告特征闸门
        // 就完全失效了——那些页面上随便一个"关闭"控件都会被代点。
        assertFalse(AdSignals.looksLikeAd("限时特惠 立即抢购"))
        assertFalse(AdSignals.looksLikeAd("领取优惠券 福利中心 抽奖 红包"))
        assertFalse(AdSignals.looksLikeAd("首页 分类 购物车 我的"))
    }

    @Test
    fun `激励视频类弹窗文案能被识别`() {
        // 激励广告奖励文案正例，与普通视频提示和余额文案反例分别核对。
        val windowText = "花开富贵金币满地 开出专属1433金币 1433 金币 看视频领1433金币 close button"
        assertTrue(AdSignals.looksLikeAd(windowText))
        assertTrue(AdSignals.looksLikeAd("看广告领福利"))
        // 正常业务文案不能被误判
        assertFalse(AdSignals.looksLikeAd("视频播放失败，请重试"))
        assertFalse(AdSignals.looksLikeAd("金币余额：100"))
    }

    @Test
    fun `中文秒数分隔符和括号倒计时也能作为开屏证据`() {
        assertTrue(AdSignals.hasSkipCountdown("跳过 3秒"))
        assertTrue(AdSignals.hasSkipCountdown("3秒 跳过"))
        assertTrue(AdSignals.hasSkipCountdown("跳过(3)"))
        assertTrue(AdSignals.hasSkipCountdown("跳过(3s)"))
        assertTrue(AdSignals.hasSkipCountdown("跳过(3秒)"))
        assertTrue(AdSignals.hasSkipCountdown("跳过（3秒）"))
        assertTrue(AdSignals.hasSkipCountdown("Skip(3s)"))
        assertTrue(AdSignals.hasSkipCountdown("4秒 | 跳过"))
        assertTrue(AdSignals.hasSkipCountdown("4 | 跳过"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 | 4s"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 | 4秒"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 | 4"))
        assertTrue(AdSignals.hasSkipCountdown("跳过 · 3s"))
        assertTrue(AdSignals.hasSkipCountdown("Skip | 3s"))
        assertTrue(AdSignals.hasSkipCountdown("3s | Skip"))
        assertTrue(AdSignals.hasSkipCountdown("跳过广告 5s"))
        assertTrue(AdSignals.hasSkipCountdown("跳过广告 5秒"))

        // 严格整串约束：长句子与非倒计时括号继续拒绝
        assertFalse(AdSignals.hasSkipCountdown("跳过广告（本广告由XX提供）"))
        assertFalse(AdSignals.hasSkipCountdown("跳过 | 更多设置"))
    }

}
