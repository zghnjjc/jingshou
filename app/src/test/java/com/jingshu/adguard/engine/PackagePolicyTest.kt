package com.jingshu.adguard.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动点击禁区的回归测试。
 *
 * 真实事故：用户在「设置 → 无障碍」里给净手授权时，设置页文本里含"关闭"，
 * 命中弹窗关闭规则后服务开始连续代点设置项。系统界面必须整体排除。
 */
class PackagePolicyTest {

    @Test
    fun `系统设置与系统界面禁止自动点击`() {
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.settings"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.systemui"))
        assertTrue(PackagePolicy.isAutoClickForbidden("android"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.permissioncontroller"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.google.android.permissioncontroller"))
    }

    @Test
    fun `安装器与下载、文件选择界面禁止自动点击`() {
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.packageinstaller"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.google.android.packageinstaller"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.providers.downloads"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.documentsui"))
    }

    @Test
    fun `厂商定制的设置与安全中心按后缀识别`() {
        assertTrue(PackagePolicy.isAutoClickForbidden("com.miui.securitycenter"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.coloros.securityguard"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.huawei.systemmanager"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.unknown.vendor.settings"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.unknown.vendor.packageinstaller"))
    }

    @Test
    fun `拨号与联系人界面禁止自动点击`() {
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.dialer"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.google.android.dialer"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.contacts"))
    }

    @Test
    fun `桌面禁止自动点击`() {
        // 真机取证：厂商桌面 com.bbk.launcher2 的主页文案会反复触发 splash-miss 诊断日志，
        // 桌面无广告可跳，属于纯噪音与潜在误点
        assertTrue(PackagePolicy.isAutoClickForbidden("com.bbk.launcher2"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.vivo.launcher"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.launcher3"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.miui.home"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.google.android.apps.nexuslauncher"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.some.vendor.launcher"))
    }

    @Test
    fun `系统级界面（负一屏 搜索 指纹 输入法）禁止自动点击`() {
        // 系统级前台界面不执行广告自动点击。
        assertTrue(PackagePolicy.isAutoClickForbidden("com.vivo.hiboard"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.vivo.globalsearch"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.vivo.fingerprintui"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.vivo.ai.ime.nex"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.sohu.inputmethod.sogou"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.iflytek.inputmethod"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.google.android.inputmethod.latin"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.tencent.wetype"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.incallui"))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.android.captiveportallogin"))
    }

    @Test
    fun `动态解析的默认桌面和输入法包名也在禁区内`() {
        val dynamic = setOf("com.custom.launcher.app", "com.custom.ime.board")
        assertTrue(PackagePolicy.isAutoClickForbidden("com.custom.launcher.app", dynamic))
        assertTrue(PackagePolicy.isAutoClickForbidden("com.CUSTOM.ime.board", dynamic))
        assertFalse(PackagePolicy.isAutoClickForbidden("com.example.app", dynamic))
    }

    @Test
    fun `普通应用不受影响`() {
        assertFalse(PackagePolicy.isAutoClickForbidden("com.tencent.mm"))
        assertFalse(PackagePolicy.isAutoClickForbidden("com.zhihu.android"))
        assertFalse(PackagePolicy.isAutoClickForbidden("tv.danmaku.bili"))
        assertFalse(PackagePolicy.isAutoClickForbidden("com.taobao.taobao"))
        assertFalse(PackagePolicy.isAutoClickForbidden("com.baidu.searchbox"))
    }

    @Test
    fun `包名缺失时不动手`() {
        assertTrue(PackagePolicy.isAutoClickForbidden(null))
        assertTrue(PackagePolicy.isAutoClickForbidden(""))
    }
}
