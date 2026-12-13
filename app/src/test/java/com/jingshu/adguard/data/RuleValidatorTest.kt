package com.jingshu.adguard.data

import com.google.gson.Gson
import com.jingshu.adguard.data.model.ActionType
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.PositionConstraint
import com.jingshu.adguard.data.model.Rule
import com.jingshu.adguard.data.model.RuleAction
import com.jingshu.adguard.data.model.RuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规则校验的回归测试。
 *
 * 规则会直接驱动无障碍自动点击，任何一条坏规则都可能让服务在每个事件里抛异常，
 * 或被用来点危险按钮。这里用 Gson 把不完整的 JSON 构造成对象，锁住
 * "结构不合法 / 语义危险 = 整条丢弃"。
 */
class RuleValidatorTest {

    private fun validRule(
        id: String = "rule_ok",
        pkg: String = "com.foo.bar",
        type: RuleType = RuleType.SPLASH_AD,
        texts: List<String> = listOf("跳过"),
        ids: List<String> = emptyList(),
        action: ActionType = ActionType.CLICK,
        version: Int = 1,
        position: PositionConstraint? = null
    ) = Rule(
        ruleId = id,
        appPackage = pkg,
        ruleType = type,
        matchConditions = MatchConditions(
            textPatterns = texts,
            idPatterns = ids,
            positionConstraint = position
        ),
        action = RuleAction(action),
        version = version
    )

    @Test
    fun `合法规则通过并保留内容`() {
        val result = RuleValidator.sanitize(validRule())
        assertNotNull(result)
        assertEquals("rule_ok", result!!.ruleId)
        assertEquals(listOf("跳过"), result.matchConditions.textPatterns)
    }

    @Test
    fun `页面线索只接受具体且有界的文字`() {
        val scoped = validRule().copy(matchConditions = MatchConditions(
            textPatterns = listOf("跳过"),
            requiredWindowTexts = listOf("广告页面"),
            excludedWindowTexts = listOf("设置页面")
        ))
        assertEquals(listOf("广告页面"),
            RuleValidator.sanitize(scoped)?.matchConditions?.requiredWindowTexts)
        assertNull(RuleValidator.sanitize(scoped.copy(matchConditions =
            scoped.matchConditions.copy(requiredWindowTexts = listOf("*")))))
        assertNull(RuleValidator.sanitize(scoped.copy(matchConditions =
            scoped.matchConditions.copy(excludedWindowTexts = listOf(" ")))))
    }

    @Test
    fun `通配包名的全局规则被严格校验拒绝`() {
        // 一条 appPackage="*" 的规则等于"在所有 App 里生效"，属于设备级策略。
        // 内置兜底规则自己就是 "*"，但它们走 sanitizeLocalBindingOnly 这条路。
        assertNull(RuleValidator.sanitize(validRule(pkg = "*")))
        assertNotNull(
            RuleValidator.sanitizeLocalBindingOnly(validRule(pkg = "*"))
        )
    }

    @Test
    fun `缺字段的规则被丢弃`() {
        // Gson 构造：声明为非空的 Kotlin 字段在运行时是 null
        val broken = Gson().fromJson("""{"rule_id":"only_id"}""", Rule::class.java)
        assertNull(RuleValidator.sanitize(broken))
    }

    @Test
    fun `缺少动作的规则被丢弃`() {
        // 有 conditions 但没有 action / 没有 window_event 的形态
        val missingAction = Gson().fromJson(
            """{"rule_id":"r1","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "match_conditions":{"text_patterns":["跳过"]}}""",
            Rule::class.java
        )
        assertNull(RuleValidator.sanitize(missingAction))
    }

    @Test
    fun `无条件、无动作、空条件内容的规则都被丢弃`() {
        val noConditions = Gson().fromJson(
            """{"rule_id":"r2","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "action":{"type":"CLICK"}}""",
            Rule::class.java
        )
        assertNull(RuleValidator.sanitize(noConditions))

        val blankConditions = Gson().fromJson(
            """{"rule_id":"r3","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "match_conditions":{"text_patterns":[],"id_patterns":[]},
                "action":{"type":"CLICK"}}""",
            Rule::class.java
        )
        assertNull(RuleValidator.sanitize(blankConditions))
    }

    @Test
    fun `危险语义的 pattern 被丢弃`() {
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("删除"))))
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("立即安装"))))
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("确认支付"))))
        assertNull(RuleValidator.sanitize(validRule(ids = listOf("com.foo:id/delete_btn"))))
    }

    @Test
    fun `不支持的动作被丢弃`() {
        // 不支持的动作名会得到空动作，整条丢弃。
        val blockRule = Gson().fromJson(
            """{"rule_id":"r4","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "match_conditions":{"text_patterns":["跳过"],"id_patterns":[]},
                "action":{"type":"BLOCK"}}""",
            Rule::class.java
        )
        val notifyRule = Gson().fromJson(
            """{"rule_id":"r5","app_package":"com.foo.bar","rule_type":"SPLASH_AD",
                "match_conditions":{"text_patterns":["跳过"],"id_patterns":[]},
                "action":{"type":"NOTIFY"}}""",
            Rule::class.java
        )
        assertNull(RuleValidator.sanitize(blockRule))
        assertNull(RuleValidator.sanitize(notifyRule))
        assertNotNull(RuleValidator.sanitize(validRule(action = ActionType.DISMISS)))
    }

    @Test
    fun `空条件与非法包名被丢弃`() {
        assertNull(RuleValidator.sanitize(validRule(texts = emptyList(), ids = emptyList())))
        assertNull(RuleValidator.sanitize(validRule(pkg = "com")))
        assertNull(RuleValidator.sanitize(validRule(pkg = "")))
        assertNull(RuleValidator.sanitize(validRule(id = "")))
    }

    @Test
    fun `超长或超量的 pattern 被丢弃`() {
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("跳".repeat(81)))))
        assertNull(RuleValidator.sanitize(validRule(texts = List(33) { "跳过$it" })))
    }

    @Test
    fun `pattern 里的 null 元素让整条规则被丢弃`() {
        // Gson 会在 JSON 数组里留下 null 元素，而 RuleEngine/NodeFinder 用的是
        // contains(pattern)，一个 null 就会让该包每个事件都抛 NPE。
        @Suppress("UNCHECKED_CAST")
        val withNullText = validRule().let {
            it.copy(
                matchConditions = it.matchConditions.copy(
                    textPatterns = listOf("跳过", null) as List<String>
                )
            )
        }
        assertNull(RuleValidator.sanitize(withNullText))

        @Suppress("UNCHECKED_CAST")
        val withNullId = validRule(texts = emptyList(), ids = listOf("com.foo:id/skip")).let {
            it.copy(
                matchConditions = it.matchConditions.copy(
                    idPatterns = listOf(null) as List<String>
                )
            )
        }
        assertNull(RuleValidator.sanitize(withNullId))
    }

    @Test
    fun `退化的匹配一切 pattern 被丢弃`() {
        // 校验的既定目标之一是"避免规则退化成匹配一切"，否则整条规则会
        // 在任意窗口命中，再交给下游闸门兜底。
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("*"))))
        assertNull(RuleValidator.sanitize(validRule(texts = listOf("a"))))
        assertNull(RuleValidator.sanitize(validRule(texts = listOf(".."))))
        assertNull(RuleValidator.sanitize(validRule(ids = listOf("*"))))
        assertNull(RuleValidator.sanitize(validRule(ids = listOf(".*"))))
        assertNull(RuleValidator.sanitize(validRule(ids = listOf("com.foo:id/"))))
    }

    @Test
    fun `id pattern 禁止通配符`() {
        // idPatterns 会被编译成正则，`*` 展开成 `.*`；一旦 viewId 真正可用
        // （flagReportViewIds），`*skip*` 就等于"任意 App 里任意 skip 节点"。
        assertNull(RuleValidator.sanitize(validRule(texts = emptyList(), ids = listOf("*skip*"))))
        assertNull(RuleValidator.sanitize(validRule(texts = emptyList(), ids = listOf("com.*.id/skip"))))
        assertNotNull(
            RuleValidator.sanitize(
                validRule(texts = emptyList(), ids = listOf("com.foo.bar:id/skip_btn"))
            )
        )
    }

    @Test
    fun `version 被钳制在合理区间`() {
        // 只钳下界时，服务器下发 Int.MAX_VALUE 就能把一条规则永久钉死：
        // localVer < remoteVer 永远不成立，且只要它还在列表里就不会被删除。
        val huge = RuleValidator.sanitize(validRule(version = Int.MAX_VALUE))
        assertNotNull(huge)
        assertTrue(huge!!.version in 0..1_000_000)

        val negative = RuleValidator.sanitize(validRule(version = -5))
        assertNotNull(negative)
        assertEquals(0, negative!!.version)
    }

    @Test
    fun `越界的位置约束被收窄而不是丢弃`() {
        // 丢掉对象会变成 null，而 null 在 NodeFinder 里意味着"约束永远满足"，
        // 正好与"位置约束只用来收紧匹配范围"相反。
        val tooBig = RuleValidator.sanitize(
            validRule(position = PositionConstraint(areaMaxDp = 99_999, corner = "top_right"))
        )
        assertNotNull(tooBig)
        assertEquals(500, tooBig!!.matchConditions.positionConstraint?.areaMaxDp)

        val zero = RuleValidator.sanitize(
            validRule(position = PositionConstraint(areaMaxDp = 0, corner = "top_right"))
        )
        assertNotNull(zero)
        assertEquals(1, zero!!.matchConditions.positionConstraint?.areaMaxDp)
    }

    @Test
    fun `批量校验只丢坏规则`() {
        val rules = listOf(
            validRule(id = "good_1"),
            validRule(id = "bad_1", texts = listOf("删除")),
            validRule(id = "good_2", pkg = "com.baz.qux")
        )
        val kept = RuleValidator.sanitizeAll(rules)
        assertEquals(2, kept.size)
        assertTrue(kept.all { it.ruleId.startsWith("good") })
    }

    @Test
    fun `批量校验有总量上限并按优先级截断`() {
        val rules = (1..RuleValidator.MAX_RULES + 50).map {
            validRule(id = "r$it", type = RuleType.SPLASH_AD).copy(priority = it)
        }
        val kept = RuleValidator.sanitizeAll(rules)
        assertEquals(RuleValidator.MAX_RULES, kept.size)
        // 保留的是优先级更高的那批
        assertEquals(RuleValidator.MAX_RULES + 50, kept.first().priority)
    }

    @Test
    fun `本地结构兜底只补结构、不施加收紧策略`() {
        // 集成测试拿真实规则样本做端到端校验时必须走这条路，
        // 否则测的是被归一化过的"另一个规则"：这里 `appPackage="*"` 与
        // `idPatterns` 的通配写法在云端路径都会被丢弃，本地路径必须原样保留。
        val original = validRule(
            pkg = "*",
            texts = listOf("跳过广告 5s"),
            ids = listOf("com.foo.bar:id/*skip*"),
            action = ActionType.CLICK
        ).copy(priority = 1234)

        val kept = RuleValidator.sanitizeLocalBindingOnly(original)
        assertNotNull(kept)
        assertEquals("*", kept!!.appPackage)
        assertEquals(listOf("跳过广告 5s"), kept.matchConditions.textPatterns)
        assertEquals(listOf("com.foo.bar:id/*skip*"), kept.matchConditions.idPatterns)

        // 但结构性越界值仍要被收进合法区间（本地数据也要喂给同一套执行链）
        assertEquals(1000, kept.priority)
    }

    @Test
    fun `所有中英文危险词和包名边界均与原契约完全一致`() {
        val dangerousWords = listOf(
            "删除", "清空", "卸载", "支付", "付款", "购买", "充值", "转账", "注销", "确认",
            "确定", "同意", "允许", "授权", "接受", "安装", "下载", "重启", "格式化",
            "delete", "DELETE", "Uninstall", "Purchase", "PAYMENT", "Confirm",
            "Agree", "Allow", "Grant", "Format", "WIPE"
        )
        for (word in dangerousWords) {
            assertNull("must reject text=$word", RuleValidator.sanitize(validRule(texts = listOf("立即$word"))))
        }
        val validPkgs = listOf("a.b", "com.example.app", "Com.Example_1.App_2")
        for (pkg in validPkgs) {
            assertNotNull("must accept pkg=$pkg", RuleValidator.sanitize(validRule(pkg = pkg)))
        }
        val invalidPkgs = listOf("a", "1com.app", "com..app", "com.app.", ".com.app", "com.a-b.app", "a.")
        for (pkg in invalidPkgs) {
            assertNull("must reject pkg=$pkg", RuleValidator.sanitize(validRule(pkg = pkg)))
        }
    }
}
