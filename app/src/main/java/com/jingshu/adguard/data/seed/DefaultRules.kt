package com.jingshu.adguard.data.seed

import com.jingshu.adguard.data.model.*

/** 随 APK 发布的两条通用兜底规则；匹配仍受点击安全检查约束。 */
object DefaultRules {
    val defaultRuleIds = setOf("global_splash_skip_v1", "global_popup_close_v1")
    const val DEFAULT_RULE_COUNT: Int = 2

    private val cachedDefaultRules: List<Rule> = listOf(
        globalRule("global_splash_skip_v1", RuleType.SPLASH_AD, 50, listOf("跳过", "跳过广告", "跳过此广告", "跳过本广告", "Skip", "Skip Ad")),
        globalRule("global_popup_close_v1", RuleType.POPUP_AD, 40, listOf("关闭", "关闭广告", "关闭弹窗", "Close"))
    )

    fun getDefaultRules(): List<Rule> = cachedDefaultRules

    private fun globalRule(id: String, type: RuleType, priority: Int, texts: List<String>) = Rule(
        ruleId = id,
        appPackage = "*",
        ruleType = type,
        matchConditions = MatchConditions("TYPE_WINDOW_STATE_CHANGED", textPatterns = texts),
        action = RuleAction(ActionType.CLICK),
        priority = priority,
        version = 2
    )
}
