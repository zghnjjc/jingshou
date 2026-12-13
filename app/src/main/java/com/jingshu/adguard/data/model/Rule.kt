package com.jingshu.adguard.data.model

enum class RuleType { SPLASH_AD, POPUP_AD }
enum class ActionType { CLICK, DISMISS }

data class MatchConditions(
    val windowEvent: String = "TYPE_WINDOW_STATE_CHANGED",
    val textPatterns: List<String> = emptyList(),
    val idPatterns: List<String> = emptyList(),
    val positionConstraint: PositionConstraint? = null,
    val requiredWindowTexts: List<String> = emptyList(),
    val excludedWindowTexts: List<String> = emptyList()
)

data class PositionConstraint(val areaMaxDp: Int = 48, val corner: String = "top_right")
data class RuleAction(val type: ActionType, val target: String = "matched_node", val delayMs: Long = 0)

data class Rule(
    val ruleId: String,
    val appPackage: String,
    val ruleType: RuleType,
    val matchConditions: MatchConditions,
    val action: RuleAction,
    val priority: Int = 100,
    val enabled: Boolean = true,
    val version: Int = 1,
    val contributor: String? = null
)
