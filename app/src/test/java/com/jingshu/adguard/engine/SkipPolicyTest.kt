package com.jingshu.adguard.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动点击安全策略的回归测试。
 *
 * 这些用例锁住的是"宁可漏点，也不能点错"这条底线：
 * 任何一次误点系统弹窗，对用户来说都比少跳一个广告严重得多。
 */
class SkipPolicyTest {

    @Test
    fun `书评整页内容不能给底部关闭钮提供广告证据`() {
        // 截图中的书评面板占据大部分屏幕，评论文字和底部 X 只在大容器相遇。
        assertFalse(SkipPolicy.isPopupEvidenceScoped(false, 85, 100, 100))
        assertFalse(SkipPolicy.isPopupEvidenceScoped(true, 100, 100, 100))
        // 真正紧凑的广告卡片可与关闭钮共享证据。
        assertTrue(SkipPolicy.isPopupEvidenceScoped(false, 40, 100, 100))
        assertTrue(SkipPolicy.isPopupEvidenceScoped(true, 40, 40, 100))
    }

    @Test
    fun `紧凑根容器阈值使用完整屏幕面积`() {
        val rootArea = 2_650_000L
        assertTrue(SkipPolicy.isPopupEvidenceScoped(
            true, rootArea, rootArea, 1440L * 3168L
        ))
        assertFalse(SkipPolicy.isPopupEvidenceScoped(
            true, rootArea, rootArea, 1440L * 2976L
        ))
    }

    @Test
    fun `底部大广告面板的右上角关闭钮可以使用独立广告角标`() {
        // 2026-09-26 B 站美团闪购截图：视频下方的大面板、右上角 X、下方“广告”角标。
        assertTrue(SkipPolicy.isLargePopupSheetEvidence(
            rootWidth = 873, rootHeight = 1920,
            sheetLeft = 0, sheetTop = 584, sheetRight = 873, sheetBottom = 1920,
            closeX = 815, closeY = 669, badgeY = 1365
        ))
        // 起点书评的关闭钮位于左下角；正文里的广告一词也不是独立角标。
        assertFalse(SkipPolicy.isLargePopupSheetEvidence(
            rootWidth = 873, rootHeight = 1920,
            sheetLeft = 0, sheetTop = 270, sheetRight = 873, sheetBottom = 1920,
            closeX = 58, closeY = 1820, badgeY = 1600
        ))
        // 上方普通页面的关闭按钮和下方广告角标不属于同一个底部面板。
        assertFalse(SkipPolicy.isLargePopupSheetEvidence(
            rootWidth = 873, rootHeight = 1920,
            sheetLeft = 0, sheetTop = 0, sheetRight = 873, sheetBottom = 1920,
            closeX = 815, closeY = 80, badgeY = 1365
        ))
    }

    @Test
    fun `明确的跳过语义可以被点击`() {
        assertTrue(SkipPolicy.isSkipCandidate("跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过 5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("Skip Ad", null, null))
        assertTrue(SkipPolicy.isSkipCandidate(null, "com.foo:id/skip_btn", null))
    }

    @Test
    fun `中国联通竖线分隔的跳过按钮严格整串匹配`() {
        assertTrue(SkipPolicy.isSkipCandidate("4s | 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate(null, null, "2s｜跳过"))
        assertFalse(SkipPolicy.isSkipCandidate("教程 4s | 跳过设置", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("4s | 跳过并下载", null, null))
    }

    @Test
    fun `截图中的前置倒计时和点击跳过只接受完整短标签`() {
        assertTrue(SkipPolicy.isSkipCandidate("2 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate(null, null, "点击跳过3"))
        assertFalse(SkipPolicy.isSkipCandidate("教程 2 跳过", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("点击跳过设置3", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("2 跳过并下载", null, null))
    }

    @Test
    fun `取消与关闭类按钮不再被当作跳过按钮`() {
        assertFalse(SkipPolicy.isSkipCandidate("取消", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("关闭", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("知道了", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("暂不", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("取消安装", null, null))
    }

    @Test
    fun `skip 需要单独成词`() {
        assertTrue(SkipPolicy.isSkipCandidate("skip ad", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("skipping list", null, null))
    }

    @Test
    fun `广告词与倒计时同时出现的跳过按钮要能识别`() {
        // 跳过标签可同时包含广告词和倒计时，但仍需整串匹配。
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告 5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告3", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过此广告 5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过本广告 3s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告 5 s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("Skip Ad 5s", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("Skip Ads 3", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("5s 跳过广告", null, null))

        // 放宽的只是"广告词+倒计时"的组合，严格整串匹配的底线不能破
        assertFalse(SkipPolicy.isSkipCandidate("跳过视频广告，会员可免广告", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("跳过广告（本广告由XX提供）", null, null))
        assertFalse(SkipPolicy.isSkipCandidate("已跳过广告 5s", null, null))
    }

    @Test
    fun `只有完整广告跳过标签可直接作为广告证据`() {
        assertTrue(SkipPolicy.isExplicitAdSkipLabel("跳过广告 5s"))
        assertTrue(SkipPolicy.isExplicitAdSkipLabel("Skip Ads"))
        assertFalse(SkipPolicy.isExplicitAdSkipLabel("Skip"))
        assertFalse(SkipPolicy.isExplicitAdSkipLabel("Skip Advertisement settings"))
    }

    @Test
    fun `弹窗关闭按钮必须是精确的关闭语义`() {
        assertTrue(SkipPolicy.isPopupCloseCandidate("X", null, null))
        assertTrue(SkipPolicy.isPopupCloseCandidate("关闭", null, null))
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, null, "关闭"))
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, "com.foo:id/close_iv", null))

        assertFalse(SkipPolicy.isPopupCloseCandidate("取消", null, null))
        assertFalse(SkipPolicy.isPopupCloseCandidate("知道了", null, null))
        assertFalse(SkipPolicy.isPopupCloseCandidate("Next", null, null))
    }

    @Test
    fun `番茄小说真机取证的 close button 语义可以被识别`() {
        // 真机 dump（2026-09-17）：番茄小说激励弹窗的关闭钮
        // 是 ImageView，无 resource-id，contentDescription = "close button"
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, null, "close button"))
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, null, "Close Button"))
        assertTrue(SkipPolicy.isPopupCloseCandidate("关闭按钮", null, null))

        // 相似但非关闭语义的不能放进词表
        assertFalse(SkipPolicy.isPopupCloseCandidate(null, null, "back button"))
        assertFalse(SkipPolicy.isPopupCloseCandidate(null, null, "close the ad now"))
    }

    @Test
    fun `没有广告特征时不动手关闭弹窗`() {
        // 系统设置页里的"关闭"不应该被代点
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = "关闭",
                viewId = "com.android.settings:id/button1",
                contentDescription = null,
                windowText = "无线和网络 蓝牙 更多设置",
                dangerNearby = false
            )
        )

        // close 资源 ID **不足以**放行：它只证明"这是个关闭按钮"，
        // 证明不了"这是个广告弹窗"。阅读页/书评页/相册/设置页的关闭钮
        // id 同样可能叫 close（真机误判见下方专门用例）。
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = "com.foo:id/ad_close",
                contentDescription = null,
                windowText = "设置",
                dangerNearby = false
            )
        )

        // close 资源 ID + 窗口带广告特征，才放行
        assertTrue(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = "com.foo:id/ad_close",
                contentDescription = null,
                windowText = "广告 限时福利",
                dangerNearby = false
            )
        )

        // 窗口带广告特征时放行
        assertTrue(
            SkipPolicy.shouldClickPopupClose(
                text = "X",
                viewId = null,
                contentDescription = null,
                windowText = "限时特惠 立即抢购 广告",
                dangerNearby = false
            )
        )

        // 关闭按钮旁边就是"立即下载"，放弃自动关闭
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = "X",
                viewId = null,
                contentDescription = null,
                windowText = "限时特惠 广告",
                dangerNearby = true
            )
        )
    }

    @Test
    fun `只有 contentDescription 是关闭语义时也能走完全部闸门`() {
        // 只有 contentDescription 提供关闭语义时，所有后续安全检查仍需使用它。
        assertTrue(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = null,
                contentDescription = "close button",
                windowText = "看视频领 1433 金币",
                dangerNearby = false
            )
        )
    }

    @Test
    fun `普通页面的关闭按钮不能在无广告证据时自动点击`() {
        // 2026-09-18 真机取证：番茄小说倒计时弹窗，窗口里只有数字与主页导航词
        val windowText =
            "3 8 1 4 Close Button 女尊：我成了主角必吃榜？ 分类 听书 书城 短剧 赚钱 签到 书架 我的"

        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = "close button",
                viewId = null,
                contentDescription = null,
                windowText = windowText,
                dangerNearby = false
            )
        )
    }

    @Test
    fun `普通页面即使有关闭按钮也不能自动点击`() {
        val readingPage = "Chapter 12 关闭 目录 夜间模式 字号"
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = "关闭",
                viewId = null,
                contentDescription = null,
                windowText = readingPage,
                dangerNearby = false
            )
        )

        // 明确的广告窗口依然可以关闭。
        assertTrue(
            SkipPolicy.shouldClickPopupClose(
                text = "关闭",
                viewId = null,
                contentDescription = null,
                windowText = "限时福利 立即领取 广告",
                dangerNearby = false
            )
        )

        // resource-id 含 close 只能证明它是关闭按钮，不能证明窗口是广告。
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = "com.foo:id/ad_close",
                contentDescription = null,
                windowText = readingPage,
                dangerNearby = false
            )
        )
    }

    @Test
    fun `整屏页面里的 close 图标不会被当成广告关闭按钮`() {
        // 普通整屏书评页的 iv_close 只有关闭语义，缺广告证据时不得点击。
        assertFalse(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = "com.qidian.QDReader:id/iv_close",
                contentDescription = null,
                windowText = "作者说 求票了 距上一名差1291票，投月票支持作品",
                dangerNearby = false
            )
        )

        // 同样的按钮，出现在真正的广告窗里就应当关闭
        assertTrue(
            SkipPolicy.shouldClickPopupClose(
                text = null,
                viewId = "com.qidian.QDReader:id/iv_close",
                contentDescription = null,
                windowText = "广告 · 开通会员免广告",
                dangerNearby = false
            )
        )
    }

    @Test
    fun `危险语义按钮永远不会被点击`() {
        assertTrue(SkipPolicy.containsDangerousText("确认支付"))
        assertTrue(SkipPolicy.containsDangerousText("立即安装"))
        assertTrue(SkipPolicy.containsDangerousText("删除全部"))
        assertFalse(SkipPolicy.containsDangerousText("跳过广告"))
    }

    @Test
    fun `危险资源 ID 不会被当作可点目标`() {
        // 图标型按钮没有文本，resource-id 是唯一线索：
        // 删除 / 支付 / 授权类 id 必须拒绝，正常 close / skip id 不受影响
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/btn_delete"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/item_pay"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/downloadButton"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/grant_permission"))
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/skip_btn"))
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/close_iv"))
        assertFalse(SkipPolicy.containsDangerousId("com.download.example:id/skip_btn"))
        // "token" 含 "ok" 子串，说明 ID 词表不能用文本词表那一套
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/token_view"))
        assertFalse(SkipPolicy.containsDangerousId(null))

        // id 命中 skip 不再无条件放行
        assertFalse(SkipPolicy.isSkipCandidate(null, "com.foo:id/delete_skip", null))
        assertTrue(SkipPolicy.isSkipCandidate(null, "com.foo:id/skip_btn", null))
        assertFalse(SkipPolicy.isSkipCandidate("跳过", "com.foo:id/install", null))
        assertFalse(SkipPolicy.isSkipCandidate("Skip", "com.foo:id/download", null))
        assertFalse(SkipPolicy.isSkipCandidate("Skip Ad 5s", "com.foo:id/skip_then_download", null))
        assertFalse(SkipPolicy.isSkipCandidate(null, "com.foo:id/pay", "跳过"))
        assertFalse(SkipPolicy.shouldClickPopupClose(
            "关闭", "com.foo:id/pay", null, "广告", false
        ))
        assertFalse(SkipPolicy.isPopupCloseCandidate(
            null, "com.foo:id/install", "关闭"
        ))
    }

    @Test
    fun `按钮尺寸按 dp 判断`() {
        // 100px / 3.0 = 33dp，正常跳过按钮
        assertTrue(SkipPolicy.isSizeSane(widthPx = 100, heightPx = 40, density = 3f))
        // 900px / 3.0 = 300dp，整屏级别元素，不点
        assertFalse(SkipPolicy.isSizeSane(widthPx = 900, heightPx = 100, density = 3f))
        // 小于最小触摸尺寸的装饰元素
        assertFalse(SkipPolicy.isSizeSane(widthPx = 5, heightPx = 5, density = 3f))
        // 非法密度不应该导致除零
        assertTrue(SkipPolicy.isSizeSane(widthPx = 60, heightPx = 60, density = 0f))
    }

    @Test
    fun `中文秒数和括号倒计时跳过按钮识别一致`() {
        assertTrue(SkipPolicy.isSkipCandidate("跳过 3秒", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("3秒 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过广告 3秒", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过此广告 5秒", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过本广告 3秒", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过(3)", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过(3s)", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过(3秒)", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过（3秒）", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("Skip(3s)", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("4秒 | 跳过", null, null))
        assertTrue(SkipPolicy.isSkipCandidate("跳过 · 3s", null, null))
        assertTrue(SkipPolicy.isExplicitAdSkipLabel("跳过广告 3秒"))
        assertTrue(SkipPolicy.isExplicitAdSkipLabel("跳过广告(3s)"))
        assertFalse(SkipPolicy.isSkipCandidate("跳过（说明文字）", null, null))
    }

    @Test
    fun `资源 ID 按分词边界与 entry name 匹配，不被包名或子串误伤`() {
        assertFalse(SkipPolicy.containsDangerousId("com.pay.app:id/close_btn"))
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/yellow_close_btn"))
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/follow_close_btn"))
        assertFalse(SkipPolicy.containsDangerousId("com.foo:id/payload_skip"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/downloadButton"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/btnDownloadNow"))
        assertTrue(SkipPolicy.containsDangerousId("com.foo:id/skip_then_download"))

        assertFalse(SkipPolicy.isSkipCandidate(null, "com.skip.app:id/btn_home", null))
        assertTrue(SkipPolicy.isSkipCandidate(null, "com.foo:id/btnSkipAd", null))
        assertTrue(SkipPolicy.isSkipCandidate(null, "com.foo:id/skip1", null))

        assertFalse(SkipPolicy.isPopupCloseCandidate(null, "com.close.app:id/btn_home", null))
        assertFalse(SkipPolicy.isPopupCloseCandidate(null, "com.foo:id/disclose_btn", null))
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, "com.foo:id/closeBtn", null))
        assertTrue(SkipPolicy.isPopupCloseCandidate(null, "com.foo:id/close2", null))
    }
}
