package com.jingshu.adguard.engine

/** Pure-function auto-click safety policy. */
object SkipPolicy {
    private const val MIN_TOUCH_PX = 10
    private const val ID_FLAG_DANGEROUS = 1
    private const val ID_FLAG_SKIP = 2
    private const val ID_FLAG_CLOSE = 4

    internal fun isExplicitAdSkipLabel(label: String?): Boolean = matchSkipText(label, trimUnicode = false) == 2

    fun containsDangerousText(text: String?): Boolean {
        if (text == null || text.length < 2) return false
        val len = text.length
        var i = 0
        while (i < len) {
            when (text[i]) {
                '取' -> if (i + 1 < len && text[i + 1] == '消') return true
                '拒' -> if (i + 1 < len && text[i + 1] == '绝') return true
                '删' -> if (i + 1 < len && text[i + 1] == '除') return true
                '清' -> if (i + 1 < len && text[i + 1] == '空') return true
                '卸' -> if (i + 1 < len && text[i + 1] == '载') return true
                '退' -> if (i + 1 < len && text[i + 1] == '出') return true
                '支' -> if (i + 1 < len && text[i + 1] == '付') return true
                '付' -> if (i + 1 < len && text[i + 1] == '款') return true
                '购' -> if (i + 1 < len && text[i + 1] == '买') return true
                '充' -> if (i + 1 < len && text[i + 1] == '值') return true
                '转' -> if (i + 1 < len && text[i + 1] == '账') return true
                '确' -> if (i + 1 < len && (text[i + 1] == '认' || text[i + 1] == '定')) return true
                '同' -> if (i + 1 < len && text[i + 1] == '意') return true
                '允' -> if (i + 1 < len && text[i + 1] == '许') return true
                '授' -> if (i + 1 < len && text[i + 1] == '权') return true
                '接' -> if (i + 1 < len && text[i + 1] == '受') return true
                '安' -> if (i + 1 < len && text[i + 1] == '装') return true
                '下' -> if (i + 1 < len && text[i + 1] == '载') return true
                '更' -> if (i + 1 < len && text[i + 1] == '新') return true
                '重' -> if (i + 1 < len && text[i + 1] == '启') return true
                '格' -> if (i + 2 < len && text[i + 1] == '式' && text[i + 2] == '化') return true
                'c', 'C' -> if (i + 5 < len && (
                        ((text[i + 1] == 'a' || text[i + 1] == 'A') && matchesAsciiLower(text, i, "cancel")) ||
                            (i + 6 < len && (text[i + 1] == 'o' || text[i + 1] == 'O') && matchesAsciiLower(text, i, "confirm"))
                    )
                ) return true
                'd', 'D' -> if (i + 3 < len && (text[i + 1] == 'e' || text[i + 1] == 'E') &&
                    (matchesAsciiLower(text, i, "deny") || matchesAsciiLower(text, i, "delete"))
                ) return true
                'u', 'U' -> if (i + 8 < len && (text[i + 1] == 'n' || text[i + 1] == 'N') && matchesAsciiLower(text, i, "uninstall")) return true
                'o', 'O' -> if (i + 1 < len && (text[i + 1] == 'k' || text[i + 1] == 'K')) return true
                'a', 'A' -> if (i + 4 < len && (text[i + 1] == 'g' || text[i + 1] == 'G') && matchesAsciiLower(text, i, "agree")) return true
            }
            i++
        }
        return false
    }

    fun containsDangerousId(viewId: String?): Boolean = (classifyViewId(viewId) and ID_FLAG_DANGEROUS) != 0

    fun looksLikeDownloadInducement(text: String?): Boolean {
        if (text == null || text.length < 2) return false
        val len = text.length
        var i = 0
        while (i < len) {
            when (text[i]) {
                '下' -> if (i + 1 < len && text[i + 1] == '载') return true
                '安' -> if (i + 1 < len && text[i + 1] == '装') return true
                '立' -> if (i + 3 < len && text[i + 1] == '即' && (
                        (text[i + 2] == '领' && text[i + 3] == '取') ||
                            (text[i + 2] == '参' && text[i + 3] == '与') ||
                            (text[i + 2] == '抢' && text[i + 3] == '购')
                    )
                ) return true
                '免' -> if (i + 2 < len && text[i + 1] == '费' && text[i + 2] == '领') return true
                '点' -> if (i + 3 < len && text[i + 1] == '击' && text[i + 2] == '查' && text[i + 3] == '看') return true
                'd', 'D' -> if (i + 7 < len && (text[i + 1] == 'o' || text[i + 1] == 'O') && matchesAsciiLower(text, i, "download")) return true
                'i', 'I' -> if (i + 6 < len && (text[i + 1] == 'n' || text[i + 1] == 'N') && matchesAsciiLower(text, i, "install")) return true
            }
            i++
        }
        return false
    }

    fun isSkipCandidate(text: String?, viewId: String?, contentDescription: String?): Boolean {
        val hasSkipClue = hasSkipLabelClue(text) ||
            hasSkipLabelClue(contentDescription) ||
            hasSkipIdToken(viewId)
        if (!hasSkipClue) return false
        return !containsDangerousId(viewId) &&
            !containsDangerousText(text) &&
            !containsDangerousText(contentDescription)
    }

    fun isPopupCloseCandidate(text: String?, viewId: String?, contentDescription: String?): Boolean =
        popupCloseSemanticRejection(text, viewId, contentDescription) == null

    internal fun popupCloseSemanticRejection(text: String?, viewId: String?, contentDescription: String?): PopupCloseRejection? {
        if (!hasPopupCloseSemantic(text, viewId, contentDescription)) return PopupCloseRejection.NO_CLOSE_SEMANTIC
        val dangerous = containsDangerousId(viewId) ||
            containsDangerousText(text) ||
            containsDangerousText(contentDescription)
        return if (dangerous) PopupCloseRejection.SEMANTIC_MISMATCH else null
    }

    internal fun hasPopupCloseSemantic(text: String?, viewId: String?, contentDescription: String?): Boolean =
        isCloseText(text) || isCloseText(contentDescription) || hasCloseIdToken(viewId)

    fun shouldClickPopupClose(
        text: String?, viewId: String?, contentDescription: String?, windowText: String?, dangerNearby: Boolean
    ): Boolean = popupCloseTextRejection(text, viewId, contentDescription, windowText, dangerNearby) == null

    internal fun popupCloseTextRejection(
        text: String?, viewId: String?, contentDescription: String?, windowText: String?, dangerNearby: Boolean
    ): PopupCloseRejection? = popupCloseSemanticRejection(text, viewId, contentDescription)
        ?: popupCloseWindowRejection(AdSignals.looksLikeAd(windowText), dangerNearby)

    internal fun popupCloseWindowRejection(windowLooksLikeAd: Boolean, dangerNearby: Boolean): PopupCloseRejection? =
        if (dangerNearby) PopupCloseRejection.DOWNLOAD_NEARBY
        else if (windowLooksLikeAd) null
        else PopupCloseRejection.NO_AD_EVIDENCE

    /** Independent ad evidence must share a compact popup with the close target. */
    fun isPopupEvidenceScoped(commonIsRoot: Boolean, commonArea: Long, rootArea: Long, screenArea: Long) =
        commonArea > 0L && rootArea > 0L && screenArea > 0L &&
            if (commonIsRoot) rootArea * 10L <= screenArea * 6L else commonArea * 10L <= rootArea * 6L

    /** Large bottom sheets are allowed only with a close icon in their top-right header. */
    fun isLargePopupSheetEvidence(
        rootWidth: Int, rootHeight: Int, sheetLeft: Int, sheetTop: Int, sheetRight: Int, sheetBottom: Int,
        closeX: Int, closeY: Int, badgeY: Int
    ): Boolean {
        val sheetWidth = sheetRight - sheetLeft
        val sheetHeight = sheetBottom - sheetTop
        return rootWidth > 0 && rootHeight > 0 && sheetWidth > 0 && sheetHeight > 0 &&
            sheetLeft <= rootWidth / 8 && sheetRight >= rootWidth * 7 / 8 &&
            sheetTop in (rootHeight / 8)..(rootHeight * 3 / 5) && sheetBottom >= rootHeight * 9 / 10 &&
            closeX >= sheetLeft + sheetWidth * 3 / 4 && closeY in sheetTop..(sheetTop + sheetHeight / 5) &&
            badgeY > closeY && badgeY < sheetBottom
    }

    fun isSizeSane(widthPx: Int, heightPx: Int, density: Float, maxDp: Int = 200) =
        widthPx >= MIN_TOUCH_PX && heightPx >= MIN_TOUCH_PX &&
            maxOf(widthPx, heightPx) / (if (density > 0f) density else 1f) <= maxDp

    private fun hasSkipLabelClue(label: String?): Boolean {
        if (label == null || label.length < 2) return false
        val c0 = label[0]
        if (c0 != '跳' && c0 != 's' && c0 != 'S' && c0 != '点' && c0 !in '0'..'9' && !isTrimSpace(c0)) {
            return false
        }
        return matchSkipText(label, trimUnicode = true) != 0 ||
            AdSignals.isSeparatedSkipCountdownLabel(label) ||
            AdSignals.isCountedSkipVariant(label)
    }

    private fun isCloseText(text: String?): Boolean {
        if (text == null || text.isEmpty()) return false
        val c0 = text[0]
        var start = 0
        if (c0 != 'x' && c0 != 'X' && c0 != '×' && c0 != '✕' && c0 != '✖' && c0 != '╳' && c0 != '✗' &&
            c0 != '关' && c0 != 'c' && c0 != 'C' && c0 != 'd' && c0 != 'D'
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
            1 -> {
                val c = text[start]
                c == 'x' || c == 'X' || c == '×' || c == '✕' || c == '✖' || c == '╳' || c == '✗'
            }
            2 -> text[start] == '关' && text[start + 1] == '闭'
            4 -> matchesExact(text, start, "关闭广告") || matchesExact(text, start, "关闭弹窗") || matchesExact(text, start, "关闭按钮")
            5 -> matchesAsciiLower(text, start, "close")
            7 -> matchesAsciiLower(text, start, "dismiss")
            12 -> matchesAsciiLower(text, start, "close button")
            else -> false
        }
    }

    private fun findEntryStart(viewId: String): Int {
        var i = viewId.length - 1
        while (i >= 0) {
            val c = viewId[i]
            if (c == '/' || c == ':') return i + 1
            i--
        }
        return 0
    }

    private fun hasSkipIdToken(viewId: String?): Boolean {
        if (viewId == null || viewId.length < 4) return false
        val len = viewId.length
        val entryStart = findEntryStart(viewId)
        val maxStart = len - 4
        var i = entryStart
        while (i <= maxStart) {
            val c = viewId[i]
            if ((c == 's' || c == 'S') && (viewId[i + 1] == 'k' || viewId[i + 1] == 'K') &&
                (viewId[i + 2] == 'i' || viewId[i + 2] == 'I') && (viewId[i + 3] == 'p' || viewId[i + 3] == 'P') &&
                isExactToken(viewId, entryStart, len, i, i + 4)
            ) return true
            i++
        }
        return false
    }

    private fun hasCloseIdToken(viewId: String?): Boolean {
        if (viewId == null || viewId.length < 5) return false
        val len = viewId.length
        val entryStart = findEntryStart(viewId)
        val maxClose = len - 5
        var i = entryStart
        while (i <= maxClose) {
            val c = viewId[i]
            if ((c == 'c' || c == 'C') && (viewId[i + 1] == 'l' || viewId[i + 1] == 'L') &&
                (viewId[i + 2] == 'o' || viewId[i + 2] == 'O') && (viewId[i + 3] == 's' || viewId[i + 3] == 'S') &&
                (viewId[i + 4] == 'e' || viewId[i + 4] == 'E') &&
                isExactToken(viewId, entryStart, len, i, i + 5)
            ) return true
            if ((c == 'd' || c == 'D') && i + 7 <= len &&
                (viewId[i + 1] == 'i' || viewId[i + 1] == 'I') &&
                matchesAsciiLower(viewId, i, "dismiss") &&
                isExactToken(viewId, entryStart, len, i, i + 7)
            ) return true
            i++
        }
        return false
    }

    private fun isExactToken(s: String, entryStart: Int, len: Int, start: Int, end: Int): Boolean {
        if (start > entryStart) {
            val prev = s[start - 1]
            if (isLetterChar(prev)) {
                val cur = s[start]
                if (!isUpper(cur)) return false
                if (!isLower(prev) && !(isUpper(prev) && start + 1 < len && isLower(s[start + 1]))) return false
            }
        }
        if (end < len) {
            val next = s[end]
            if (isLetterChar(next)) {
                if (!isUpper(next)) return false
                val last = s[end - 1]
                if (!isLower(last) && !(isUpper(last) && end + 1 < len && isLower(s[end + 1]))) return false
            }
        }
        var k = start + 1
        while (k < end) {
            val cur = s[k]
            if (isUpper(cur)) {
                val prev = s[k - 1]
                if (isLower(prev) || (isUpper(prev) && k + 1 < len && isLower(s[k + 1]))) return false
            }
            k++
        }
        return true
    }

    private fun classifyViewId(viewId: String?): Int {
        if (viewId == null || viewId.length < 3) return 0
        val len = viewId.length
        val entryStart = findEntryStart(viewId)
        if (entryStart >= len) return 0
        var flags = 0
        var tokenStart = -1
        var i = entryStart
        while (i < len) {
            val c = viewId[i]
            if (!isLetterChar(c)) {
                if (tokenStart >= 0) {
                    flags = flags or classifyIdToken(viewId, tokenStart, i)
                    tokenStart = -1
                }
            } else {
                if (tokenStart >= 0 && isUpper(c)) {
                    val prev = viewId[i - 1]
                    if (isLower(prev) || (isUpper(prev) && i + 1 < len && isLower(viewId[i + 1]))) {
                        flags = flags or classifyIdToken(viewId, tokenStart, i)
                        tokenStart = i
                    }
                } else if (tokenStart < 0) {
                    tokenStart = i
                }
            }
            i++
        }
        if (tokenStart >= 0) {
            flags = flags or classifyIdToken(viewId, tokenStart, len)
        }
        return flags
    }

    private fun classifyIdToken(s: String, start: Int, end: Int): Int = when (end - start) {
        3 -> if (matchesAsciiLower(s, start, "pay")) ID_FLAG_DANGEROUS else 0
        4 -> when {
            matchesAsciiLower(s, start, "skip") -> ID_FLAG_SKIP
            matchesAsciiLower(s, start, "deny") -> ID_FLAG_DANGEROUS
            else -> 0
        }
        5 -> when {
            matchesAsciiLower(s, start, "close") -> ID_FLAG_CLOSE
            matchesAsciiLower(s, start, "clear") || matchesAsciiLower(s, start, "allow") || matchesAsciiLower(s, start, "grant") -> ID_FLAG_DANGEROUS
            else -> 0
        }
        6 -> if (matchesAsciiLower(s, start, "delete") || matchesAsciiLower(s, start, "remove") ||
            matchesAsciiLower(s, start, "cancel") || matchesAsciiLower(s, start, "reject")
        ) ID_FLAG_DANGEROUS else 0
        7 -> when {
            matchesAsciiLower(s, start, "dismiss") -> ID_FLAG_CLOSE
            matchesAsciiLower(s, start, "confirm") || matchesAsciiLower(s, start, "install") -> ID_FLAG_DANGEROUS
            else -> 0
        }
        8 -> if (matchesAsciiLower(s, start, "purchase") || matchesAsciiLower(s, start, "download")) ID_FLAG_DANGEROUS else 0
        9 -> if (matchesAsciiLower(s, start, "uninstall") || matchesAsciiLower(s, start, "subscribe")) ID_FLAG_DANGEROUS else 0
        else -> 0
    }

    /**
     * Exact zero-allocation parser for SKIP_TEXT_REGEX:
     * returns 0 (no match), 1 (skip match without explicit ad word), or 2 (explicit ad-skip match).
     */
    private fun matchSkipText(label: String?, trimUnicode: Boolean): Int {
        if (label == null || label.length < 2) return 0
        var p = 0
        var len = label.length
        if (trimUnicode) {
            while (p < len && isTrimSpace(label[p])) p++
            while (len > p && isTrimSpace(label[len - 1])) len--
        } else {
            p = skipRegexWs(label, 0, len)
        }
        if (p >= len) return 0
        val first = label[p]
        if (first in '0'..'9') {
            while (p < len && label[p] in '0'..'9') p++
            p = skipRegexWs(label, p, len)
            if (p >= len || !isSecUnit(label[p])) return 0
            p = skipRegexWs(label, p + 1, len)
        } else if (first != '跳' && first != 's' && first != 'S') {
            return 0
        }
        p = matchSkipWord(label, p, len)
        if (p < 0) return 0
        p = skipRegexWs(label, p, len)
        if (p == len) return 1

        val afterAd = matchAdWord(label, p, len)
        val hasAd = afterAd >= 0
        if (hasAd) {
            p = skipRegexWs(label, afterAd, len)
            if (p == len) return 2
        }
        if (label[p] == '(' || label[p] == '（') {
            p = skipRegexWs(label, p + 1, len)
            if (p >= len || label[p] !in '0'..'9') return 0
            while (p < len && label[p] in '0'..'9') p++
            p = skipRegexWs(label, p, len)
            if (p < len && isSecUnit(label[p])) p = skipRegexWs(label, p + 1, len)
            if (p >= len || (label[p] != ')' && label[p] != '）')) return 0
            return if (skipRegexWs(label, p + 1, len) == len) (if (hasAd) 2 else 1) else 0
        }
        if (label[p] in '0'..'9') {
            while (p < len && label[p] in '0'..'9') p++
            p = skipRegexWs(label, p, len)
            if (p < len && isSecUnit(label[p])) p++
            return if (skipRegexWs(label, p, len) == len) (if (hasAd) 2 else 1) else 0
        }
        return 0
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

    private fun isSecUnit(c: Char): Boolean = c == 's' || c == 'S' || c == '秒'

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

    private fun isLetterChar(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z') || (c > '\u007F' && c.isLetter())
    private fun isUpper(c: Char): Boolean = (c in 'A'..'Z') || (c > '\u007F' && c.isUpperCase())
    private fun isLower(c: Char): Boolean = (c in 'a'..'z') || (c > '\u007F' && c.isLowerCase())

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
