package com.jingshu.adguard.data

import com.jingshu.adguard.data.model.*

/** 规则模型安全校验与归一化；[sanitizeLocalBindingOnly] 仅做结构兜底。 */
object RuleValidator {
    private const val MAX_ID_LENGTH = 128
    private const val MAX_PACKAGE_LENGTH = 255
    private const val MAX_CONTRIBUTOR_LENGTH = 64
    private const val MAX_PATTERNS = 32
    private const val MAX_PATTERN_LENGTH = 80
    private const val MAX_AREA_DP = 500
    private const val MAX_DELAY_MS = 5_000L
    private const val MAX_PRIORITY = 1_000
    private const val MAX_VERSION = 1_000_000
    const val MAX_RULES = 500
    private const val WILDCARD = '*'
    private const val DEFAULT_WINDOW_EVENT = "TYPE_WINDOW_STATE_CHANGED"
    private const val DEFAULT_TARGET = "matched_node"
    private val PRIORITY_DESC = Comparator<Rule> { a, b -> b.priority.compareTo(a.priority) }

    private val ASCII_LEAD = ByteArray(128).apply {
        this['d'.code] = 1; this['D'.code] = 1
        this['u'.code] = 2; this['U'.code] = 2
        this['p'.code] = 3; this['P'.code] = 3
        this['c'.code] = 4; this['C'.code] = 4
        this['a'.code] = 5; this['A'.code] = 5
        this['g'.code] = 6; this['G'.code] = 6
        this['f'.code] = 7; this['F'.code] = 7
        this['w'.code] = 8; this['W'.code] = 8
    }

    private const val CJK_LEAD_CHARS = "删清卸支付购充转注确同允授接安下重格"
    private val CJK_LEAD_MASK: Long = run {
        var mask = 0L
        for (i in 0 until CJK_LEAD_CHARS.length) {
            mask = mask or (1L shl (CJK_LEAD_CHARS[i].code and 63))
        }
        mask
    }

    fun sanitizeAll(rules: List<Rule>): List<Rule> {
        if (rules.isEmpty()) return emptyList()
        val result = ArrayList<Rule>(rules.size)
        for (i in 0 until rules.size) {
            val clean = sanitize(rules[i])
            if (clean != null) result.add(clean)
        }
        if (result.size > 1) result.sortWith(PRIORITY_DESC)
        return if (result.size > MAX_RULES) ArrayList(result.subList(0, MAX_RULES)) else result
    }

    fun sanitizeLocalBindingOnly(rule: Rule): Rule? = sanitizeInternal(rule, strict = false)

    fun sanitize(rule: Rule): Rule? = sanitizeInternal(rule, strict = true)

    private fun sanitizeInternal(rule: Rule, strict: Boolean): Rule? {
        // Gson 反序列化可能产生运行时 null，这里显式按可空解包。
        val ruleId: String? = rule.ruleId
        val appPackage: String? = rule.appPackage
        val ruleType: RuleType? = rule.ruleType
        val cond: MatchConditions? = rule.matchConditions
        val act: RuleAction? = rule.action
        if (ruleId == null || appPackage == null || ruleType == null || cond == null || act == null) return null
        if (!isFastNotBlank(ruleId)) return null
        if (strict) {
            if (ruleId.length > MAX_ID_LENGTH || !isValidPackageName(appPackage)) return null
        } else if (!isFastNotBlank(appPackage)) {
            return null
        }

        val rawEvent: String? = cond.windowEvent
        val normEvent: String
        if (strict) {
            if (rawEvent == null) return null
            if (rawEvent.isEmpty()) {
                normEvent = DEFAULT_WINDOW_EVENT
            } else if (WindowEventTypes.resolveEventType(rawEvent) != 0) {
                normEvent = rawEvent
            } else if (isFastNotBlank(rawEvent)) {
                return null
            } else {
                normEvent = DEFAULT_WINDOW_EVENT
            }
        } else {
            normEvent = if (rawEvent != null && isFastNotBlank(rawEvent)) rawEvent else DEFAULT_WINDOW_EVENT
        }

        val rawTexts: List<String>? = cond.textPatterns
        val rawIds: List<String>? = cond.idPatterns
        if (strict && (rawTexts == null || rawIds == null)) return null

        val texts = unpackPatterns(rawTexts, strict) { isSafeTextPattern(it, checkDanger = true) } ?: return null
        val ids = unpackPatterns(rawIds, strict, ::isSafeIdPattern) ?: return null
        if (texts.isEmpty() && ids.isEmpty()) return null
        val rawReq: List<String>? = cond.requiredWindowTexts
        val rawExc: List<String>? = cond.excludedWindowTexts
        val reqTexts = unpackPatterns(rawReq, strict) { isSafeTextPattern(it, checkDanger = false) } ?: return null
        val excTexts = unpackPatterns(rawExc, strict) { isSafeTextPattern(it, checkDanger = false) } ?: return null

        val rawType: ActionType? = act.type
        if (strict && (rawType == null || (rawType != ActionType.CLICK && rawType != ActionType.DISMISS))) return null
        val normType = rawType ?: ActionType.CLICK
        val rawTarget: String? = act.target
        val normTarget = if (rawTarget != null && isFastNotBlank(rawTarget)) rawTarget else DEFAULT_TARGET
        val normDelay = act.delayMs.coerceIn(0L, MAX_DELAY_MS)

        val rawPos = cond.positionConstraint
        val normPos = if (strict && rawPos != null) {
            val clampedDp = rawPos.areaMaxDp.coerceIn(1, MAX_AREA_DP)
            if (clampedDp == rawPos.areaMaxDp) rawPos else PositionConstraint(clampedDp, rawPos.corner)
        } else {
            rawPos
        }

        val normRuleId = if (strict || ruleId.length <= MAX_ID_LENGTH) ruleId else ruleId.substring(0, MAX_ID_LENGTH)
        val normPkg = if (strict || appPackage.length <= MAX_PACKAGE_LENGTH) appPackage else appPackage.substring(0, MAX_PACKAGE_LENGTH)
        val normPriority = rule.priority.coerceIn(0, MAX_PRIORITY)
        val normVersion = rule.version.coerceIn(0, MAX_VERSION)
        val rawContributor = rule.contributor
        val normContributor = if (strict && rawContributor != null && rawContributor.length > MAX_CONTRIBUTOR_LENGTH) {
            rawContributor.substring(0, MAX_CONTRIBUTOR_LENGTH)
        } else {
            rawContributor
        }

        val condUnchanged = normEvent === rawEvent &&
            texts === rawTexts &&
            ids === rawIds &&
            normPos === rawPos &&
            reqTexts === rawReq &&
            excTexts === rawExc
        val actUnchanged = normType == rawType && normTarget === rawTarget && normDelay == act.delayMs

        if (condUnchanged && actUnchanged &&
            normRuleId === ruleId &&
            normPkg === appPackage &&
            normPriority == rule.priority &&
            normVersion == rule.version &&
            normContributor === rawContributor
        ) {
            return rule
        }

        val normCond = if (condUnchanged) cond else MatchConditions(normEvent, texts, ids, normPos, reqTexts, excTexts)
        val normAct = if (actUnchanged) act else RuleAction(normType, normTarget, normDelay)
        return Rule(
            ruleId = normRuleId,
            appPackage = normPkg,
            ruleType = ruleType,
            matchConditions = normCond,
            action = normAct,
            priority = normPriority,
            enabled = rule.enabled,
            version = normVersion,
            contributor = normContributor
        )
    }

    private fun isFastNotBlank(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s[0] in '!'..'~') return true
        return s.isNotBlank()
    }

    private inline fun unpackPatterns(raw: List<String>?, strict: Boolean, check: (String) -> Boolean): List<String>? {
        if (raw == null || raw.isEmpty()) return if (raw != null) raw else emptyList()
        val size = raw.size
        if (strict) {
            if (size > MAX_PATTERNS) return null
            for (i in 0 until size) {
                val item: String? = raw[i]
                if (item == null || !check(item)) return null
            }
            return raw
        }
        val limit = if (size < MAX_PATTERNS) size else MAX_PATTERNS
        var hasNull = false
        for (i in 0 until limit) {
            val item: String? = raw[i]
            if (item == null) {
                hasNull = true
                break
            }
        }
        if (!hasNull && size <= MAX_PATTERNS) return raw
        val clean = ArrayList<String>(limit)
        for (i in 0 until size) {
            val item: String? = raw[i]
            if (item != null) {
                clean.add(item)
                if (clean.size >= MAX_PATTERNS) break
            }
        }
        return clean
    }

    private fun isValidPackageName(s: String): Boolean {
        val len = s.length
        if (len < 3 || len > MAX_PACKAGE_LENGTH) return false
        val first = s[0]
        if (first !in 'a'..'z' && first !in 'A'..'Z') return false
        var dots = 0
        var segLen = 1
        for (i in 1 until len) {
            val c = s[i]
            if (c == '.') {
                if (segLen == 0) return false
                dots++
                segLen = 0
            } else if ((c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_') {
                segLen++
            } else {
                return false
            }
        }
        return dots >= 1 && segLen >= 1
    }

    private fun isSafeIdPattern(pattern: String): Boolean {
        val len = pattern.length
        if (len < 3 || len > MAX_PATTERN_LENGTH) return false
        var hasSep = false
        var letterOrDigitSinceSep = 0
        for (i in 0 until len) {
            val c = pattern[i]
            val code = c.code
            if (code < 128) {
                if (c == WILDCARD) return false
                if (c == ':' || c == '/') {
                    hasSep = true
                    letterOrDigitSinceSep = 0
                } else {
                    if (hasSep && letterOrDigitSinceSep < 2 && isAsciiLetterOrDigit(c)) {
                        letterOrDigitSinceSep++
                    }
                    val lead = ASCII_LEAD[code].toInt()
                    if (lead != 0 && matchesAsciiDangerAt(pattern, i, len, lead)) return false
                }
            } else {
                if (hasSep && letterOrDigitSinceSep < 2 && c.isLetterOrDigit()) {
                    letterOrDigitSinceSep++
                }
                if (((CJK_LEAD_MASK ushr (code and 63)) and 1L) != 0L && matchesCjkDangerAt(pattern, i, len, c)) {
                    return false
                }
            }
        }
        return hasSep && letterOrDigitSinceSep >= 2
    }

    private fun isSafeTextPattern(pattern: String, checkDanger: Boolean): Boolean {
        val len = pattern.length
        if (len < 2 || len > MAX_PATTERN_LENGTH) return false
        var letterOrDigitCount = 0
        if (!checkDanger) {
            for (i in 0 until len) {
                val c = pattern[i]
                val isAlnum = if (c.code < 128) isAsciiLetterOrDigit(c) else c.isLetterOrDigit()
                if (isAlnum && ++letterOrDigitCount >= 2) return true
            }
            return false
        }
        for (i in 0 until len) {
            val c = pattern[i]
            val code = c.code
            if (code < 128) {
                if (letterOrDigitCount < 2 && isAsciiLetterOrDigit(c)) {
                    letterOrDigitCount++
                }
                val lead = ASCII_LEAD[code].toInt()
                if (lead != 0 && matchesAsciiDangerAt(pattern, i, len, lead)) return false
            } else {
                if (letterOrDigitCount < 2 && c.isLetterOrDigit()) {
                    letterOrDigitCount++
                }
                if (((CJK_LEAD_MASK ushr (code and 63)) and 1L) != 0L && matchesCjkDangerAt(pattern, i, len, c)) {
                    return false
                }
            }
        }
        return letterOrDigitCount >= 2
    }

    private fun isAsciiLetterOrDigit(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9')

    private fun matchesAsciiDangerAt(s: String, i: Int, len: Int, lead: Int): Boolean {
        val rem = len - i
        if (rem < 4) return false
        val c1 = s[i + 1].code or 0x20
        return when (lead) {
            1 -> rem >= 6 && c1 == 'e'.code && matchesAsciiLower(s, i + 2, "lete")
            2 -> rem >= 9 && c1 == 'n'.code && matchesAsciiLower(s, i + 2, "install")
            3 -> (rem >= 8 && c1 == 'u'.code && matchesAsciiLower(s, i + 2, "rchase")) ||
                (rem >= 7 && c1 == 'a'.code && matchesAsciiLower(s, i + 2, "yment"))
            4 -> rem >= 7 && c1 == 'o'.code && matchesAsciiLower(s, i + 2, "nfirm")
            5 -> rem >= 5 && (
                (c1 == 'g'.code && matchesAsciiLower(s, i + 2, "ree")) ||
                    (c1 == 'l'.code && matchesAsciiLower(s, i + 2, "low"))
                )
            6 -> rem >= 5 && c1 == 'r'.code && matchesAsciiLower(s, i + 2, "ant")
            7 -> rem >= 6 && c1 == 'o'.code && matchesAsciiLower(s, i + 2, "rmat")
            8 -> c1 == 'i'.code && (s[i + 2].code or 0x20) == 'p'.code && (s[i + 3].code or 0x20) == 'e'.code
            else -> false
        }
    }

    private fun matchesAsciiLower(s: String, offset: Int, lower: String): Boolean {
        for (k in 0 until lower.length) {
            if ((s[offset + k].code or 0x20) != lower[k].code) return false
        }
        return true
    }

    private fun matchesCjkDangerAt(s: String, i: Int, len: Int, c: Char): Boolean {
        if (i + 1 >= len) return false
        val c1 = s[i + 1]
        return when (c) {
            '删' -> c1 == '除'
            '清' -> c1 == '空'
            '卸' -> c1 == '载'
            '支' -> c1 == '付'
            '付' -> c1 == '款'
            '购' -> c1 == '买'
            '充' -> c1 == '值'
            '转' -> c1 == '账'
            '注' -> c1 == '销'
            '确' -> c1 == '认' || c1 == '定'
            '同' -> c1 == '意'
            '允' -> c1 == '许'
            '授' -> c1 == '权'
            '接' -> c1 == '受'
            '安' -> c1 == '装'
            '下' -> c1 == '载'
            '重' -> c1 == '启'
            '格' -> c1 == '式' && i + 2 < len && s[i + 2] == '化'
            else -> false
        }
    }
}
