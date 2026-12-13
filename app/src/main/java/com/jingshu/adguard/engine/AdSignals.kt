package com.jingshu.adguard.engine

/** Pure-text ad signal checks with no Android node dependencies. */
object AdSignals {
    fun looksLikeAd(text: String?): Boolean {
        if (text == null || text.length < 2) return false
        val len = text.length
        // Fast SIMD-intrinsified check for the overwhelmingly most common marker on long window texts.
        if (len >= 64 && text.indexOf("广告") >= 0) return true
        var i = 0
        while (i < len) {
            when (text[i]) {
                '广' -> if (i + 1 < len && text[i + 1] == '告') return true
                '推' -> if (i + 1 < len && text[i + 1] == '广') return true
                '赞' -> if (i + 1 < len && text[i + 1] == '助') return true
                '立' -> if (i + 3 < len && text[i + 1] == '即' && text[i + 2] == '下' && text[i + 3] == '载') return true
                '点' -> if (i + 3 < len && text[i + 1] == '击' && text[i + 2] == '下' && text[i + 3] == '载') return true
                '免' -> if (i + 3 < len && text[i + 1] == '费' && text[i + 2] == '安' && text[i + 3] == '装') return true
                '一' -> if (i + 3 < len && text[i + 1] == '键' && text[i + 2] == '安' && text[i + 3] == '装') return true
                '看' -> if (i + 2 < len && ((text[i + 1] == '广' && text[i + 2] == '告') ||
                        (i + 3 < len && text[i + 1] == '视' && text[i + 2] == '频' && text[i + 3] == '领'))
                ) return true
                's', 'S' -> if (i + 8 < len && (text[i + 1] == 'p' || text[i + 1] == 'P') && matchesAsciiLower(text, i, "sponsored")) return true
                'p', 'P' -> if (i + 7 < len && (text[i + 1] == 'r' || text[i + 1] == 'R') && matchesAsciiLower(text, i, "promoted")) return true
                'a', 'A' -> if (i + 12 < len && (text[i + 1] == 'd' || text[i + 1] == 'D') && matchesAsciiLower(text, i, "advertisement")) return true
            }
            i++
        }
        return false
    }

    fun isPopupAdEvidenceNode(text: String?): Boolean {
        if (text == null || text.length < 2 || text.length > 96) return false
        val c0 = text[0]
        var start = 0
        if (c0 != '广' && c0 != '推' && c0 != '赞' && c0 != '看' &&
            c0 != 's' && c0 != 'S' && c0 != 'p' && c0 != 'P' && c0 != 'a' && c0 != 'A'
        ) {
            if (!isTrimSpace(c0)) return false
            val len = text.length
            start = 1
            while (start < len && isTrimSpace(text[start])) start++
            if (start >= len) return false
        }
        var end = text.length
        while (end > start && isTrimSpace(text[end - 1])) end--
        val first = text[start]
        if (first == '看') {
            val afterPrefix = when {
                start + 4 <= end && matchesExact(text, start, "看视频领") -> start + 4
                start + 4 <= end && matchesExact(text, start, "看广告领") -> start + 4
                else -> return false
            }
            val p = skipRegexWs(text, afterPrefix, end)
            return p < end && collapsedLength(text, p, end) in 1..81
        }
        val afterBadge = matchExplicitAdPrefix(text, start, end)
        if (afterBadge < 0) return false
        val p = skipRegexWs(text, afterBadge, end)
        if (p == end) return true
        val sep = text[p]
        if (sep != '·' && sep != '•' && sep != '|' && sep != '｜' && sep != ':' && sep != '：') return false
        val bodyStart = skipRegexWs(text, p + 1, end)
        return bodyStart < end && collapsedLength(text, bodyStart, end) in 1..81
    }

    fun isStandaloneAdBadge(text: String?): Boolean {
        if (text == null || text.length < 2) return false
        val c0 = text[0]
        var start = 0
        if (c0 != '广' && c0 != '推' && c0 != '赞' &&
            c0 != 's' && c0 != 'S' && c0 != 'p' && c0 != 'P' && c0 != 'a' && c0 != 'A'
        ) {
            if (!isTrimSpace(c0)) return false
            val len = text.length
            start = 1
            while (start < len && isTrimSpace(text[start])) start++
            if (start >= len) return false
        }
        var end = text.length
        while (end > start && isTrimSpace(text[end - 1])) end--
        return when (end - start) {
            2 -> matchesExact(text, start, "广告") || matchesExact(text, start, "推广") || matchesExact(text, start, "赞助")
            8 -> matchesAsciiLower(text, start, "promoted")
            9 -> matchesAsciiLower(text, start, "sponsored")
            13 -> matchesAsciiLower(text, start, "advertisement")
            else -> false
        }
    }

    fun isSeparatedSkipCountdownLabel(text: String?): Boolean {
        if (text == null || text.length < 4) return false
        val c0 = text[0]
        val len = text.length
        val start = if (c0 in '0'..'9' || c0 == '跳' || c0 == 's' || c0 == 'S') 0
        else if (isRegexWs(c0)) skipRegexWs(text, 1, len)
        else return false
        if (start >= len) return false
        val c = text[start]
        if (c in '0'..'9') {
            var p = matchDigits1To2(text, start, len)
            if (p < 0) return false
            p = skipRegexWs(text, p, len)
            val afterUnit = matchSecUnit(text, p, len)
            if (afterUnit >= 0) p = skipRegexWs(text, afterUnit, len)
            if (p >= len || !isCountdownSep(text[p])) return false
            p = skipRegexWs(text, p + 1, len)
            p = matchSkipWord(text, p, len)
            if (p < 0) return false
            return skipRegexWs(text, p, len) == len
        }
        if (c == '跳' || c == 's' || c == 'S') {
            var p = matchSkipWord(text, start, len)
            if (p < 0) return false
            p = skipRegexWs(text, p, len)
            if (p >= len || !isCountdownSep(text[p])) return false
            p = skipRegexWs(text, p + 1, len)
            p = matchDigits1To2(text, p, len)
            if (p < 0) return false
            p = skipRegexWs(text, p, len)
            val afterUnit = matchSecUnit(text, p, len)
            if (afterUnit >= 0) p = afterUnit
            return skipRegexWs(text, p, len) == len
        }
        return false
    }

    fun isCountedSkipVariant(text: String?): Boolean {
        if (text == null || text.length < 3) return false
        val c0 = text[0]
        val len = text.length
        val start = if (c0 in '1'..'9' || c0 == '点') 0
        else if (isRegexWs(c0)) skipRegexWs(text, 1, len)
        else return false
        if (start >= len) return false
        val c = text[start]
        if (c in '1'..'9') {
            val afterNum = matchCount1To15(text, start, len)
            if (afterNum < 0) return false
            val p = skipRegexWs(text, afterNum, len)
            val afterSkip = matchSkipWord(text, p, len)
            if (afterSkip < 0) return false
            return skipRegexWs(text, afterSkip, len) == len
        }
        if (c == '点' && start + 1 < len && text[start + 1] == '击') {
            var p = skipRegexWs(text, start + 2, len)
            if (p + 1 >= len || text[p] != '跳' || text[p + 1] != '过') return false
            p = skipRegexWs(text, p + 2, len)
            p = matchCount1To15(text, p, len)
            if (p < 0) return false
            return skipRegexWs(text, p, len) == len
        }
        return false
    }

    fun hasSkipCountdown(label: String?): Boolean {
        if (label == null || label.length < 3) return false
        val c0 = label[0]
        val len = label.length
        val start = if (c0 == '跳' || c0 == 's' || c0 == 'S' || c0 == '点' || c0 in '0'..'9') 0
        else if (isRegexWs(c0)) skipRegexWs(label, 1, len)
        else return false
        if (start >= len) return false
        val c = label[start]
        if (c != '跳' && c != 's' && c != 'S' && c != '点' && c !in '0'..'9') return false
        return isSeparatedSkipCountdownLabel(label) ||
            isCountedSkipVariant(label) ||
            matchesBracketedSkipCountdown(label, start, len) ||
            matchesSkipNumberOrCountdown(label, start, len)
    }

    fun isAdSdkControlId(viewId: String?): Boolean {
        if (viewId == null || viewId.length < 4) return false
        val slash = viewId.lastIndexOf('/')
        var i = if (slash >= 0) slash + 1 else 0
        val len = viewId.length
        if (len - i < 4) return false
        while (i < len) {
            when (viewId[i]) {
                't', 'T' -> if (i + 8 < len && (viewId[i + 1] == 't' || viewId[i + 1] == 'T') && matchesAsciiLower(viewId, i, "tt_splash")) return true
                'k', 'K' -> if (i + 4 < len && (viewId[i + 1] == 's' || viewId[i + 1] == 'S') && matchesAsciiLower(viewId, i, "ksad_")) return true
                'g', 'G' -> if (i + 3 < len && (viewId[i + 1] == 'd' || viewId[i + 1] == 'D') && matchesAsciiLower(viewId, i, "gdt_")) return true
                'a', 'A' -> if (i + 4 < len && (viewId[i + 1] == 'd' || viewId[i + 1] == 'D') &&
                    (matchesAsciiLower(viewId, i, "admob") || matchesAsciiLower(viewId, i, "ad_sdk"))
                ) return true
                's', 'S' -> if (i + 8 < len && (viewId[i + 1] == 'p' || viewId[i + 1] == 'P') && matchesAsciiLower(viewId, i, "splash_ad")) return true
            }
            i++
        }
        return false
    }

    private fun matchesBracketedSkipCountdown(s: String, start: Int, len: Int): Boolean {
        var p = matchSkipWord(s, start, len)
        if (p < 0) return false
        p = skipRegexWs(s, p, len)
        val afterAd = matchAdWord(s, p, len)
        if (afterAd >= 0) p = skipRegexWs(s, afterAd, len)
        if (p >= len || (s[p] != '(' && s[p] != '（')) return false
        p = skipRegexWs(s, p + 1, len)
        p = matchDigits1To2(s, p, len)
        if (p < 0) return false
        p = skipRegexWs(s, p, len)
        val afterUnit = matchSecUnit(s, p, len)
        if (afterUnit >= 0) p = skipRegexWs(s, afterUnit, len)
        if (p >= len || (s[p] != ')' && s[p] != '）')) return false
        return skipRegexWs(s, p + 1, len) == len
    }

    private fun matchesSkipNumberOrCountdown(s: String, start: Int, len: Int): Boolean {
        val c = s[start]
        if (c in '0'..'9') {
            var p = matchDigits1To2(s, start, len)
            if (p < 0) return false
            p = skipRegexWs(s, p, len)
            p = matchSecUnit(s, p, len)
            if (p < 0) return false
            p = skipRegexWs(s, p, len)
            p = matchSkipWord(s, p, len)
            if (p < 0) return false
            p = skipRegexWs(s, p, len)
            if (p == len) return true
            val afterAd = matchAdWord(s, p, len)
            if (afterAd < 0) return false
            return skipRegexWs(s, afterAd, len) == len
        }
        var p = matchSkipWord(s, start, len)
        if (p < 0) return false
        p = skipRegexWs(s, p, len)
        val afterAd = matchAdWord(s, p, len)
        val hadAd = afterAd >= 0
        if (hadAd) p = skipRegexWs(s, afterAd, len)
        p = matchDigits1To2(s, p, len)
        if (p < 0) return false
        p = skipRegexWs(s, p, len)
        if (!hadAd && p == len) return true
        p = matchSecUnit(s, p, len)
        if (p < 0) return false
        return skipRegexWs(s, p, len) == len
    }

    private fun matchExplicitAdPrefix(s: String, start: Int, end: Int): Int = when (s[start]) {
        '广' -> if (start + 2 <= end && s[start + 1] == '告') start + 2 else -1
        '推' -> if (start + 2 <= end && s[start + 1] == '广') start + 2 else -1
        '赞' -> if (start + 2 <= end && s[start + 1] == '助') start + 2 else -1
        'p', 'P' -> if (start + 8 <= end && matchesAsciiLower(s, start, "promoted")) start + 8 else -1
        's', 'S' -> if (start + 9 <= end && matchesAsciiLower(s, start, "sponsored")) start + 9 else -1
        'a', 'A' -> if (start + 13 <= end && matchesAsciiLower(s, start, "advertisement")) start + 13 else -1
        else -> -1
    }

    private fun matchSkipWord(s: String, start: Int, len: Int): Int {
        if (start >= len) return -1
        return when (s[start]) {
            '跳' -> if (start + 2 <= len && s[start + 1] == '过') start + 2 else -1
            's', 'S' -> if (start + 4 <= len && matchesAsciiLower(s, start, "skip")) start + 4 else -1
            else -> -1
        }
    }

    private fun matchAdWord(s: String, start: Int, len: Int): Int {
        if (start >= len) return -1
        return when (s[start]) {
            '广' -> if (start + 2 <= len && s[start + 1] == '告') start + 2 else -1
            '此' -> if (start + 3 <= len && s[start + 1] == '广' && s[start + 2] == '告') start + 3 else -1
            '本' -> if (start + 3 <= len && s[start + 1] == '广' && s[start + 2] == '告') start + 3 else -1
            'a', 'A' -> when {
                start + 3 <= len && matchesAsciiLower(s, start, "ads") -> start + 3
                start + 2 <= len && matchesAsciiLower(s, start, "ad") -> start + 2
                else -> -1
            }
            else -> -1
        }
    }

    private fun matchDigits1To2(s: String, start: Int, len: Int): Int {
        if (start >= len || s[start] !in '0'..'9') return -1
        return if (start + 1 < len && s[start + 1] in '0'..'9') start + 2 else start + 1
    }

    private fun matchCount1To15(s: String, start: Int, len: Int): Int {
        if (start >= len) return -1
        val c = s[start]
        if (c == '1' && start + 1 < len && s[start + 1] in '0'..'5') return start + 2
        return if (c in '1'..'9') start + 1 else -1
    }

    private fun matchSecUnit(s: String, start: Int, len: Int): Int {
        if (start >= len) return -1
        val c = s[start]
        return if (c == 's' || c == 'S' || c == '秒') start + 1 else -1
    }

    private fun isCountdownSep(c: Char): Boolean = c == '|' || c == '｜' || c == '·' || c == '•'

    private fun isRegexWs(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

    private fun isTrimSpace(c: Char): Boolean {
        if (c == ' ') return true
        if (c > ' ' && (c < '\u0080' || (c in '\u4E00'..'\u9FFF'))) return false
        return c.isWhitespace()
    }

    private fun skipRegexWs(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && isRegexWs(s[i])) i++
        return i
    }

    private fun collapsedLength(s: String, start: Int, end: Int): Int {
        var count = 0
        var inWs = false
        var i = start
        while (i < end) {
            if (isRegexWs(s[i])) {
                if (!inWs) {
                    count++
                    inWs = true
                }
            } else {
                count++
                inWs = false
            }
            i++
        }
        return count
    }

    private fun matchesExact(s: String, offset: Int, literal: String): Boolean {
        val n = literal.length
        if (offset + n > s.length) return false
        var i = 0
        while (i < n) {
            if (s[offset + i] != literal[i]) return false
            i++
        }
        return true
    }

    private fun matchesAsciiLower(s: String, offset: Int, lowerLiteral: String): Boolean {
        val n = lowerLiteral.length
        if (offset + n > s.length) return false
        var i = 0
        while (i < n) {
            val c = s[offset + i]
            val folded = if (c in 'A'..'Z') (c.code + 32).toChar() else c
            if (folded != lowerLiteral[i]) return false
            i++
        }
        return true
    }
}
