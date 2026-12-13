package com.jingshu.adguard.engine

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.RuleValidator
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.Rule
import com.jingshu.adguard.data.model.WindowEventTypes
import com.jingshu.adguard.data.seed.DefaultRules
import java.util.Collections

/** Copy-on-write rule engine indexing package and global rules by priority with precompiled matchers. */
class RuleEngine private constructor() {
    private class CompiledPattern(val raw: String) {
        val isCaseInvariant: Boolean
        val isAscii: Boolean
        val lowerChars: CharArray?

        init {
            var invariant = true
            var ascii = true
            var i = 0
            val len = raw.length
            while (i < len) {
                val c = raw[i]
                if (c >= '\u0080') {
                    ascii = false
                    if (c.lowercaseChar() != c || c.uppercaseChar() != c) invariant = false
                } else if (c in 'A'..'Z' || c in 'a'..'z') {
                    invariant = false
                }
                i++
            }
            isCaseInvariant = invariant
            isAscii = ascii
            lowerChars = if (!invariant && ascii) {
                CharArray(len) { idx ->
                    val c = raw[idx]
                    if (c in 'A'..'Z') (c.code + 32).toChar() else c
                }
            } else null
        }

        fun matchesIn(text: String): Boolean {
            if (raw.isEmpty()) return true
            if (isCaseInvariant) return text.indexOf(raw) >= 0
            val lower = lowerChars
            if (lower != null) return containsAsciiLower(text, lower)
            return UiTreeEngine.containsIgnoreCase(text, raw)
        }
    }

    private class CompiledRule(
        val rule: Rule,
        val resolvedEventType: Int,
        val eventBit: Int,
        val hasPatterns: Boolean,
        val requiredPatterns: Array<CompiledPattern>,
        val excludedPatterns: Array<CompiledPattern>,
        val anyTextPatterns: Array<CompiledPattern>
    ) {
        fun matchesEvent(eventType: Int): Boolean =
            resolvedEventType == 0 || resolvedEventType == eventType

        fun matchesWindowText(windowText: String): Boolean {
            if (!hasPatterns) return false
            var i = 0
            while (i < requiredPatterns.size) {
                if (!requiredPatterns[i].matchesIn(windowText)) return false
                i++
            }
            i = 0
            while (i < excludedPatterns.size) {
                if (excludedPatterns[i].matchesIn(windowText)) return false
                i++
            }
            if (anyTextPatterns.isEmpty()) return true
            i = 0
            while (i < anyTextPatterns.size) {
                if (anyTextPatterns[i].matchesIn(windowText)) return true
                i++
            }
            return false
        }
    }

    private class CompiledBucket(val eventMask: Int, val rules: Array<CompiledRule>)
    private class Snapshot(
        val packageIndex: Map<String, CompiledBucket>,
        val globalBucket: CompiledBucket,
        val totalCount: Int
    )

    @Volatile private var snapshot = Snapshot(emptyMap(), EMPTY_BUCKET, 0)
    @Volatile private var bundledLoaded = false

    companion object {
        private const val EVENT_STATE = 1
        private const val EVENT_CONTENT = 2
        private const val EVENT_SCROLL = 4
        private const val EVENT_OTHER = 8
        private const val EVENT_ANY = EVENT_STATE or EVENT_CONTENT or EVENT_SCROLL or EVENT_OTHER

        private val EMPTY_PATTERNS = emptyArray<CompiledPattern>()
        private val EMPTY_BUCKET = CompiledBucket(0, emptyArray())

        @Volatile private var instance: RuleEngine? = null
        fun getInstance(): RuleEngine = instance ?: synchronized(this) { instance ?: RuleEngine().also { instance = it } }

        private fun eventBitFor(eventType: Int): Int = when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> EVENT_STATE
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> EVENT_CONTENT
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> EVENT_SCROLL
            else -> EVENT_OTHER
        }

        private fun containsAsciiLower(haystack: String, needleLower: CharArray): Boolean {
            val nLen = needleLower.size
            val hLen = haystack.length
            if (nLen == 0) return true
            if (nLen > hLen) return false
            val firstLower = needleLower[0]
            val firstUpper = if (firstLower in 'a'..'z') (firstLower.code - 32).toChar() else firstLower
            val maxStart = hLen - nLen
            var i = 0
            while (i <= maxStart) {
                val c = haystack[i]
                if (c == firstLower || c == firstUpper) {
                    var j = 1
                    while (j < nLen) {
                        val hc = haystack[i + j]
                        val hf = if (hc in 'A'..'Z') (hc.code + 32).toChar() else hc
                        if (hf != needleLower[j]) break
                        j++
                    }
                    if (j == nLen) return true
                }
                i++
            }
            return false
        }

        private fun compileRule(rule: Rule): CompiledRule {
            val c = rule.matchConditions
            val resolved = WindowEventTypes.resolveEventType(c.windowEvent)
            val eventBit = if (resolved == 0) EVENT_ANY else eventBitFor(resolved)
            val hasPatterns = c.textPatterns.isNotEmpty() || c.idPatterns.isNotEmpty()
            val req = if (c.requiredWindowTexts.isEmpty()) EMPTY_PATTERNS else Array(c.requiredWindowTexts.size) { CompiledPattern(c.requiredWindowTexts[it]) }
            val exc = if (c.excludedWindowTexts.isEmpty()) EMPTY_PATTERNS else Array(c.excludedWindowTexts.size) { CompiledPattern(c.excludedWindowTexts[it]) }
            // Prune subsumed text patterns for `any { contains }` without altering the Rule's own list.
            val anyTexts = if (c.textPatterns.isEmpty()) {
                EMPTY_PATTERNS
            } else {
                val kept = ArrayList<String>(c.textPatterns.size)
                val raw = c.textPatterns
                for (i in raw.indices) {
                    val candidate = raw[i]
                    var subsumed = false
                    for (j in raw.indices) {
                        if (i == j) continue
                        val other = raw[j]
                        if (other.length < candidate.length || (other.length == candidate.length && j < i)) {
                            if (UiTreeEngine.containsIgnoreCase(candidate, other)) {
                                subsumed = true
                                break
                            }
                        }
                    }
                    if (!subsumed) kept.add(candidate)
                }
                Array(kept.size) { CompiledPattern(kept[it]) }
            }
            return CompiledRule(rule, resolved, eventBit, hasPatterns, req, exc, anyTexts)
        }

        private fun buildBucket(rules: List<Rule>): CompiledBucket {
            if (rules.isEmpty()) return EMPTY_BUCKET
            val sorted = rules.sortedByDescending { it.priority }
            var mask = 0
            val compiled = Array(sorted.size) { i ->
                compileRule(sorted[i]).also { mask = mask or it.eventBit }
            }
            return CompiledBucket(mask, compiled)
        }
    }

    fun loadBundledRules() {
        if (bundledLoaded) return
        synchronized(this) {
            if (bundledLoaded) return
            loadRulesInternal(DefaultRules.getDefaultRules(), isBundled = true)
        }
    }

    internal fun loadRules(rules: List<Rule>) {
        synchronized(this) {
            loadRulesInternal(rules, isBundled = false)
        }
    }

    private fun loadRulesInternal(rules: List<Rule>, isBundled: Boolean) {
        val byPackage = HashMap<String, MutableList<Rule>>()
        val globals = ArrayList<Rule>()
        var count = 0
        for (raw in rules) {
            if (!raw.enabled) continue
            val rule = (if (raw.ruleId in DefaultRules.defaultRuleIds) RuleValidator.sanitizeLocalBindingOnly(raw)
            else RuleValidator.sanitize(raw)) ?: continue
            if (!isUsable(rule)) continue
            count++
            if (rule.appPackage == "*") globals.add(rule) else byPackage.getOrPut(rule.appPackage) { ArrayList() }.add(rule)
        }
        val pkgBuckets = HashMap<String, CompiledBucket>(byPackage.size * 2)
        for ((pkg, list) in byPackage) {
            pkgBuckets[pkg] = buildBucket(list)
        }
        snapshot = Snapshot(pkgBuckets, buildBucket(globals), count)
        bundledLoaded = isBundled
    }

    fun hasRulesFor(packageName: String, eventType: Int): Boolean {
        val current = snapshot
        val bit = eventBitFor(eventType)
        val pkgBucket = current.packageIndex[packageName]
        if (pkgBucket != null && (pkgBucket.eventMask and bit) != 0 && bucketHasEvent(pkgBucket, eventType)) return true
        val global = current.globalBucket
        return (global.eventMask and bit) != 0 && bucketHasEvent(global, eventType)
    }

    fun match(packageName: String, eventType: Int, windowText: String): List<Rule> {
        val current = snapshot
        val bit = eventBitFor(eventType)
        val pkgBucket = current.packageIndex[packageName]
        if (pkgBucket != null && (pkgBucket.eventMask and bit) != 0) {
            val matched = matchBucket(pkgBucket, eventType, windowText)
            if (matched.isNotEmpty()) return matched
        }
        val global = current.globalBucket
        if ((global.eventMask and bit) == 0) return emptyList()
        return matchBucket(global, eventType, windowText)
    }

    fun match(packageName: String, eventType: Int, windowTextProvider: () -> String): List<Rule> {
        val current = snapshot
        val bit = eventBitFor(eventType)
        val pkgBucket = current.packageIndex[packageName]
        val hasPkg = pkgBucket != null && (pkgBucket.eventMask and bit) != 0 && bucketHasEvent(pkgBucket, eventType)
        val global = current.globalBucket
        val hasGlobal = (global.eventMask and bit) != 0 && bucketHasEvent(global, eventType)
        if (!hasPkg && !hasGlobal) return emptyList()
        val windowText = windowTextProvider()
        if (hasPkg) {
            val matched = matchBucket(pkgBucket!!, eventType, windowText)
            if (matched.isNotEmpty()) return matched
        }
        if (!hasGlobal) return emptyList()
        return matchBucket(global, eventType, windowText)
    }

    fun getRuleCount(): Int = snapshot.totalCount

    fun conditionsMatchFor(rule: Rule, windowText: String): Boolean = conditionsMatch(rule.matchConditions, windowText)

    private fun bucketHasEvent(bucket: CompiledBucket, eventType: Int): Boolean {
        val rules = bucket.rules
        var i = 0
        while (i < rules.size) {
            if (rules[i].matchesEvent(eventType)) return true
            i++
        }
        return false
    }

    private fun matchBucket(bucket: CompiledBucket, eventType: Int, windowText: String): List<Rule> {
        val rules = bucket.rules
        var first: Rule? = null
        var list: ArrayList<Rule>? = null
        var i = 0
        while (i < rules.size) {
            val cr = rules[i]
            if (cr.matchesEvent(eventType) && cr.matchesWindowText(windowText)) {
                if (first == null) {
                    first = cr.rule
                } else {
                    val out = list ?: ArrayList<Rule>(4).apply { add(first); list = this }
                    out.add(cr.rule)
                }
            }
            i++
        }
        return list ?: if (first != null) Collections.singletonList(first) else emptyList()
    }

    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    private fun isUsable(rule: Rule): Boolean {
        val c = rule.matchConditions ?: return false
        return !rule.ruleId.isNullOrBlank() && !rule.appPackage.isNullOrBlank() && rule.ruleType != null && rule.action != null &&
            c.textPatterns != null && c.idPatterns != null && !c.windowEvent.isNullOrBlank() &&
            c.textPatterns.none { it.isNullOrBlank() } && c.idPatterns.none { it.isNullOrBlank() } &&
            (c.textPatterns.isNotEmpty() || c.idPatterns.isNotEmpty())
    }

    private fun conditionsMatch(c: MatchConditions, windowText: String): Boolean {
        if (c.textPatterns.isEmpty() && c.idPatterns.isEmpty()) return false
        for (i in c.requiredWindowTexts.indices) {
            if (!UiTreeEngine.containsIgnoreCase(windowText, c.requiredWindowTexts[i])) return false
        }
        for (i in c.excludedWindowTexts.indices) {
            if (UiTreeEngine.containsIgnoreCase(windowText, c.excludedWindowTexts[i])) return false
        }
        if (c.textPatterns.isEmpty()) return true
        for (i in c.textPatterns.indices) {
            if (UiTreeEngine.containsIgnoreCase(windowText, c.textPatterns[i])) return true
        }
        return false
    }
}
