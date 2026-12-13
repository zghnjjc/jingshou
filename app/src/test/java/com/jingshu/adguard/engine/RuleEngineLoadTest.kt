package com.jingshu.adguard.engine

import com.jingshu.adguard.data.model.ActionType
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.Rule
import com.jingshu.adguard.data.model.RuleAction
import com.jingshu.adguard.data.model.RuleType
import com.jingshu.adguard.data.seed.DefaultRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证规则读取时的完整校验与非法规则拒绝。
 * 内置兜底规则允许通配包名；其他通配包名、危险词或通配 ID 不应被装载。
 */
class RuleEngineLoadTest {

    private fun rule(
        id: String,
        pkg: String,
        texts: List<String> = listOf("跳过"),
        ids: List<String> = emptyList()
    ) = Rule(
        ruleId = id,
        appPackage = pkg,
        ruleType = RuleType.SPLASH_AD,
        matchConditions = MatchConditions(textPatterns = texts, idPatterns = ids),
        action = RuleAction(ActionType.CLICK)
    )

    @Test
    fun `内置兜底规则必须活下来`() {
        val engine = RuleEngine.getInstance()
        engine.loadBundledRules()
        assertEquals(
            "内置规则用的是通配包名，严格校验会误杀，必须走结构兜底那条路",
            DefaultRules.getDefaultRules().size,
            engine.getRuleCount()
        )
    }

    @Test
    fun `重新装载内置规则会替换掉内部装载的规则`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "legacy", pkg = "com.foo.bar")))
        engine.loadBundledRules()
        assertEquals(DefaultRules.getDefaultRules().size, engine.getRuleCount())
    }

    @Test
    fun `存量里的通配包名规则在装载时被剔除`() {
        // 非内置规则的 appPackage="*" 属于"在所有 App 里生效"的设备级策略，
        // 经内部装载入口传入这种规则时仍须拒绝它。
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "legacy_wildcard", pkg = "*")))
        assertEquals(0, engine.getRuleCount())
    }

    @Test
    fun `存量里的危险词规则在装载时被剔除`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "legacy_danger", pkg = "com.foo.bar", texts = listOf("删除"))))
        assertEquals(0, engine.getRuleCount())
    }

    @Test
    fun `存量里的通配 ID 规则在装载时被剔除`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(
            listOf(rule(id = "legacy_id", pkg = "com.foo.bar", texts = emptyList(), ids = listOf("*skip*")))
        )
        assertEquals(0, engine.getRuleCount())
    }

    @Test
    fun `正常规则照常装载`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "ok", pkg = "com.foo.bar")))
        assertEquals(1, engine.getRuleCount())
    }

    @Test
    fun `剔除坏规则不影响同批次里的好规则`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(
            listOf(
                rule(id = "good", pkg = "com.foo.bar"),
                rule(id = "bad_wildcard", pkg = "*"),
                rule(id = "bad_danger", pkg = "com.baz.qux", texts = listOf("确认支付"))
            )
        )
        assertEquals(1, engine.getRuleCount())
    }

    @Test
    fun `windowEvent 缺失的存量行不会进入匹配`() {
        // Gson 缺字段时留下 null（声明为非空的 String 在运行时仍是 null）。
        // 不完整数据库对象必须在进入匹配前被拒绝。
        // 用 Gson 构造才真实——Kotlin 代码本身无法给非空字段赋 null。
        val broken = com.google.gson.Gson().fromJson(
            """{"rule_id":"broken","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "match_conditions":{"text_patterns":["跳过"]},
                "action":{"type":"CLICK"}}""",
            Rule::class.java
        )
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(broken))
        assertEquals(0, engine.getRuleCount())
    }

    @Test
    fun `禁用规则不装载`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "off", pkg = "com.foo.bar").copy(enabled = false)))
        assertEquals(0, engine.getRuleCount())
    }

    @Test
    fun `装载是整体替换而不是累加`() {
        val engine = RuleEngine.getInstance()
        engine.loadRules(listOf(rule(id = "a", pkg = "com.foo.bar")))
        engine.loadRules(listOf(rule(id = "b", pkg = "com.baz.qux")))
        assertEquals(1, engine.getRuleCount())
    }

    @Test
    fun `按应用规则必须满足页面线索且不能命中排除词`() {
        val engine = RuleEngine.getInstance()
        val contextual = rule("scoped", "com.foo.bar").copy(
            matchConditions = MatchConditions(
                textPatterns = listOf("跳过"),
                requiredWindowTexts = listOf("广告", "倒计时"),
                excludedWindowTexts = listOf("设置页面")
            )
        )
        engine.loadRules(listOf(contextual))
        val event = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        assertTrue(engine.match("com.foo.bar", event, "广告 倒计时 跳过").isNotEmpty())
        assertFalse(engine.match("com.foo.bar", event, "广告 跳过").isNotEmpty())
        assertFalse(engine.match("com.foo.bar", event, "广告 倒计时 跳过 设置页面").isNotEmpty())
        assertFalse(engine.match("com.other.app", event, "广告 倒计时 跳过").isNotEmpty())
    }
}
