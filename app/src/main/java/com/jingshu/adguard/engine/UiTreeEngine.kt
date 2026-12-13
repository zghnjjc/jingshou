package com.jingshu.adguard.engine

import com.jingshu.adguard.data.DiagnosticReasons
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.service.ScreenBounds

/** Pure-Kotlin axis-aligned rectangle used by [UiTreeEngine] without Android framework dependencies. */
internal data class UiRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val isUsable get() = width > 0 && height > 0
    val area get() = if (isUsable) width.toLong() * height.toLong() else 0L
    val centerX get() = left + width / 2
    val centerY get() = top + height / 2
    fun inflated(m: Int) = UiRect(left - m, top - m, right + m, bottom + m)
    fun intersects(o: UiRect) = isUsable && o.isUsable && left < o.right && right > o.left && top < o.bottom && bottom > o.top
    fun contains(o: UiRect) = isUsable && o.isUsable && left <= o.left && top <= o.top && right >= o.right && bottom >= o.bottom
    fun containsCenter(o: UiRect) = o.centerX in left until right && o.centerY in top until bottom
    fun intersectsInflated(o: UiRect, margin: Int): Boolean {
        val il = left - margin
        val it = top - margin
        val ir = right + margin
        val ib = bottom + margin
        return (ir > il && ib > it) && o.isUsable && il < o.right && ir > o.left && it < o.bottom && ib > o.top
    }
}

internal data class UiNode(
    val index: Int, val parentIndex: Int, val text: String, val description: String, val viewId: String?,
    val isVisible: Boolean, val isEnabled: Boolean, val isClickable: Boolean, val bounds: UiRect
) {
    fun combinedLabel(): String = when {
        text.isEmpty() -> description
        description.isEmpty() -> text
        else -> "$text $description"
    }

    fun isDangerous(): Boolean =
        SkipPolicy.containsDangerousText(text) ||
            SkipPolicy.containsDangerousText(description) ||
            SkipPolicy.containsDangerousId(viewId)
}

internal class UiTreeSnapshot(
    val nodes: List<UiNode>,
    private var explicitWindowText: String? = null,
    private val windowTextBuilder: (() -> String)? = null
) {
    constructor(nodes: List<UiNode>, windowText: String) : this(nodes, windowText, null)

    val windowText: String
        get() {
            explicitWindowText?.let { return it }
            val built = windowTextBuilder?.invoke() ?: buildDefaultWindowText(nodes)
            explicitWindowText = built
            return built
        }

    internal class CloseCandidateIndex(val indices: IntArray, val dangerous: BooleanArray)
    internal class PopupEvidenceIndex(
        val downloadIndices: IntArray,
        val adEvidenceIndices: IntArray,
        val adEvidenceStandalone: BooleanArray,
        val largeSheetIndices: IntArray
    )
    internal class SplashEvidenceIndex(
        val countdownIndices: IntArray,
        val standaloneBadgeIndices: IntArray
    )

    private var cachedWindowLooksLikeAd: Byte = -1
    private var closeCandidateIndex: CloseCandidateIndex? = null
    private var popupEvidenceIndex: PopupEvidenceIndex? = null
    private var splashEvidenceIndex: SplashEvidenceIndex? = null

    fun hasExplicitWindowText(): Boolean = explicitWindowText != null

    fun windowLooksLikeAd(): Boolean {
        val cached = cachedWindowLooksLikeAd
        if (cached >= 0) return cached == 1.toByte()
        val result = explicitWindowText?.let { AdSignals.looksLikeAd(it) } ?: run {
            var found = false
            val size = nodes.size
            var i = 0
            while (i < size) {
                val n = nodes[i]
                if ((n.text.length >= 2 && AdSignals.looksLikeAd(n.text)) ||
                    (n.description.length >= 2 && AdSignals.looksLikeAd(n.description))
                ) {
                    found = true
                    break
                }
                i++
            }
            found
        }
        cachedWindowLooksLikeAd = if (result) 1 else 0
        return result
    }

    /**
     * Single-pass popup scan: when 0 close candidates exist, performs ONLY cheap close-semantic checks;
     * as soon as the 1st close candidate is found, fuses evidence & large-sheet indexing into the same pass.
     */
    internal fun getCloseCandidateIndex(budgetCheck: () -> Unit, fuseEvidence: Boolean = false): CloseCandidateIndex {
        closeCandidateIndex?.let { return it }
        val size = nodes.size
        var count = 0
        var idxBuf: IntArray? = null
        var dangerBuf: BooleanArray? = null

        var collectingEvidence = false
        val rootBounds = if (size > 0) nodes[0].bounds else null
        val rLeft = rootBounds?.left ?: 0
        val rTop = rootBounds?.top ?: 0
        val rW = rootBounds?.width ?: 0
        val rH = rootBounds?.height ?: 0
        val checkSheets = rW > 0 && rH > 0
        val maxSheetLeft = rW / 8
        val minSheetRight = rW * 7 / 8
        val minSheetTop = rH / 8
        val maxSheetTop = rH * 3 / 5
        val minSheetBottom = rH * 9 / 10

        var dlCount = 0
        var dlBuf: IntArray? = null
        var evCount = 0
        var evBuf: IntArray? = null
        var evStandaloneBuf: BooleanArray? = null
        var sheetCount = 0
        var sheetBuf: IntArray? = null

        fun collectEvidenceNode(idx: Int, n: UiNode) {
            if (n.isVisible) {
                val text = n.text
                val desc = n.description
                if (n.bounds.isUsable &&
                    ((text.length >= 2 && SkipPolicy.looksLikeDownloadInducement(text)) ||
                        (desc.length >= 2 && SkipPolicy.looksLikeDownloadInducement(desc)))
                ) {
                    if (dlBuf == null) dlBuf = IntArray(8)
                    else if (dlCount == dlBuf!!.size) dlBuf = dlBuf!!.copyOf(dlCount * 2)
                    dlBuf!![dlCount++] = idx
                }
                if ((text.length >= 2 && AdSignals.isPopupAdEvidenceNode(text)) ||
                    (desc.length >= 2 && AdSignals.isPopupAdEvidenceNode(desc))
                ) {
                    if (evBuf == null) {
                        evBuf = IntArray(8)
                        evStandaloneBuf = BooleanArray(8)
                    } else if (evCount == evBuf!!.size) {
                        evBuf = evBuf!!.copyOf(evCount * 2)
                        evStandaloneBuf = evStandaloneBuf!!.copyOf(evCount * 2)
                    }
                    evBuf!![evCount] = idx
                    evStandaloneBuf!![evCount] = AdSignals.isStandaloneAdBadge(text) || AdSignals.isStandaloneAdBadge(desc)
                    evCount++
                }
            }
            if (checkSheets && idx != 0) {
                val b = n.bounds
                val sL = b.left - rLeft
                val sT = b.top - rTop
                val sR = b.right - rLeft
                val sB = b.bottom - rTop
                if (sR > sL && sB > sT &&
                    sL <= maxSheetLeft && sR >= minSheetRight &&
                    sT in minSheetTop..maxSheetTop && sB >= minSheetBottom
                ) {
                    if (sheetBuf == null) sheetBuf = IntArray(4)
                    else if (sheetCount == sheetBuf!!.size) sheetBuf = sheetBuf!!.copyOf(sheetCount * 2)
                    sheetBuf!![sheetCount++] = idx
                }
            }
        }

        var i = 0
        while (i < size) {
            budgetCheck()
            val n = nodes[i]
            if (n.isVisible && n.bounds.isUsable &&
                (n.text.isNotEmpty() || n.description.isNotEmpty() || n.viewId != null) &&
                SkipPolicy.hasPopupCloseSemantic(n.text, n.viewId, n.description)
            ) {
                val dangerous = SkipPolicy.containsDangerousId(n.viewId) ||
                    SkipPolicy.containsDangerousText(n.text) ||
                    SkipPolicy.containsDangerousText(n.description)
                if (idxBuf == null) {
                    idxBuf = IntArray(8)
                    dangerBuf = BooleanArray(8)
                } else if (count == idxBuf.size) {
                    idxBuf = idxBuf.copyOf(count * 2)
                    dangerBuf = dangerBuf!!.copyOf(count * 2)
                }
                idxBuf[count] = i
                dangerBuf!![count] = dangerous
                count++
                if (fuseEvidence && !collectingEvidence && !dangerous && n.isEnabled && popupEvidenceIndex == null) {
                    collectingEvidence = true
                    var j = 0
                    while (j < i) {
                        collectEvidenceNode(j, nodes[j])
                        j++
                    }
                }
            }
            if (collectingEvidence) {
                collectEvidenceNode(i, n)
            }
            i++
        }
        val builtClose = if (count == 0) {
            EMPTY_CLOSE_INDEX
        } else {
            CloseCandidateIndex(idxBuf!!.copyOf(count), dangerBuf!!.copyOf(count))
        }
        closeCandidateIndex = builtClose
        if (collectingEvidence) {
            popupEvidenceIndex = PopupEvidenceIndex(
                downloadIndices = if (dlCount == 0) EMPTY_INT_ARRAY else dlBuf!!.copyOf(dlCount),
                adEvidenceIndices = if (evCount == 0) EMPTY_INT_ARRAY else evBuf!!.copyOf(evCount),
                adEvidenceStandalone = if (evCount == 0) EMPTY_BOOLEAN_ARRAY else evStandaloneBuf!!.copyOf(evCount),
                largeSheetIndices = if (sheetCount == 0) EMPTY_INT_ARRAY else sheetBuf!!.copyOf(sheetCount)
            )
        }
        return builtClose
    }

    internal fun getPopupEvidenceIndex(budgetCheck: () -> Unit): PopupEvidenceIndex {
        popupEvidenceIndex?.let { return it }
        val size = nodes.size
        val rootBounds = if (size > 0) nodes[0].bounds else null
        val rLeft = rootBounds?.left ?: 0
        val rTop = rootBounds?.top ?: 0
        val rW = rootBounds?.width ?: 0
        val rH = rootBounds?.height ?: 0
        val checkSheets = rW > 0 && rH > 0
        val maxSheetLeft = rW / 8
        val minSheetRight = rW * 7 / 8
        val minSheetTop = rH / 8
        val maxSheetTop = rH * 3 / 5
        val minSheetBottom = rH * 9 / 10

        var dlCount = 0
        var dlBuf: IntArray? = null
        var evCount = 0
        var evBuf: IntArray? = null
        var evStandaloneBuf: BooleanArray? = null
        var sheetCount = 0
        var sheetBuf: IntArray? = null

        var i = 0
        while (i < size) {
            budgetCheck()
            val n = nodes[i]
            if (n.isVisible) {
                val text = n.text
                val desc = n.description
                if (n.bounds.isUsable &&
                    ((text.length >= 2 && SkipPolicy.looksLikeDownloadInducement(text)) ||
                        (desc.length >= 2 && SkipPolicy.looksLikeDownloadInducement(desc)))
                ) {
                    if (dlBuf == null) dlBuf = IntArray(8)
                    else if (dlCount == dlBuf.size) dlBuf = dlBuf.copyOf(dlCount * 2)
                    dlBuf[dlCount++] = i
                }
                if ((text.length >= 2 && AdSignals.isPopupAdEvidenceNode(text)) ||
                    (desc.length >= 2 && AdSignals.isPopupAdEvidenceNode(desc))
                ) {
                    if (evBuf == null) {
                        evBuf = IntArray(8)
                        evStandaloneBuf = BooleanArray(8)
                    } else if (evCount == evBuf.size) {
                        evBuf = evBuf.copyOf(evCount * 2)
                        evStandaloneBuf = evStandaloneBuf!!.copyOf(evCount * 2)
                    }
                    evBuf[evCount] = i
                    evStandaloneBuf!![evCount] = AdSignals.isStandaloneAdBadge(text) || AdSignals.isStandaloneAdBadge(desc)
                    evCount++
                }
            }
            if (checkSheets && i != 0) {
                val b = n.bounds
                val sL = b.left - rLeft
                val sT = b.top - rTop
                val sR = b.right - rLeft
                val sB = b.bottom - rTop
                if (sR > sL && sB > sT &&
                    sL <= maxSheetLeft && sR >= minSheetRight &&
                    sT in minSheetTop..maxSheetTop && sB >= minSheetBottom
                ) {
                    if (sheetBuf == null) sheetBuf = IntArray(4)
                    else if (sheetCount == sheetBuf.size) sheetBuf = sheetBuf.copyOf(sheetCount * 2)
                    sheetBuf[sheetCount++] = i
                }
            }
            i++
        }
        val built = PopupEvidenceIndex(
            downloadIndices = if (dlCount == 0) EMPTY_INT_ARRAY else dlBuf!!.copyOf(dlCount),
            adEvidenceIndices = if (evCount == 0) EMPTY_INT_ARRAY else evBuf!!.copyOf(evCount),
            adEvidenceStandalone = if (evCount == 0) EMPTY_BOOLEAN_ARRAY else evStandaloneBuf!!.copyOf(evCount),
            largeSheetIndices = if (sheetCount == 0) EMPTY_INT_ARRAY else sheetBuf!!.copyOf(sheetCount)
        )
        popupEvidenceIndex = built
        return built
    }

    internal fun getSplashEvidenceIndex(budgetCheck: () -> Unit): SplashEvidenceIndex {
        splashEvidenceIndex?.let { return it }
        val size = nodes.size
        var cdCount = 0
        var cdBuf: IntArray? = null
        var badgeCount = 0
        var badgeBuf: IntArray? = null
        var i = 0
        while (i < size) {
            budgetCheck()
            val n = nodes[i]
            if (n.isVisible) {
                val text = n.text
                val label = if (text.isNotEmpty() && !UiTreeEngine.isAllBlank(text)) text else n.description
                if (label.isNotEmpty()) {
                    if (UiTreeEngine.isCountdownOnly(label)) {
                        if (cdBuf == null) cdBuf = IntArray(4)
                        else if (cdCount == cdBuf.size) cdBuf = cdBuf.copyOf(cdCount * 2)
                        cdBuf[cdCount++] = i
                    }
                    if (!n.isClickable && AdSignals.isStandaloneAdBadge(label)) {
                        if (badgeBuf == null) badgeBuf = IntArray(4)
                        else if (badgeCount == badgeBuf.size) badgeBuf = badgeBuf.copyOf(badgeCount * 2)
                        badgeBuf[badgeCount++] = i
                    }
                }
            }
            i++
        }
        val built = SplashEvidenceIndex(
            countdownIndices = if (cdCount == 0) EMPTY_INT_ARRAY else cdBuf!!.copyOf(cdCount),
            standaloneBadgeIndices = if (badgeCount == 0) EMPTY_INT_ARRAY else badgeBuf!!.copyOf(badgeCount)
        )
        splashEvidenceIndex = built
        return built
    }

    fun ancestorIndices(nodeIndex: Int, maxDepth: Int): List<Int> = buildList(maxDepth) {
        var current = nodeIndex
        val size = nodes.size
        var step = 0
        while (step < maxDepth && current in 0 until size) {
            add(current)
            current = nodes[current].parentIndex
            step++
        }
    }

    fun commonAncestorIndex(first: List<Int>, second: List<Int>) = first.firstOrNull { it in second }

    fun commonAncestorIndex(firstIndex: Int, secondIndex: Int, maxDepth: Int): Int {
        val size = nodes.size
        var a = firstIndex
        var stepA = 0
        while (stepA < maxDepth && a in 0 until size) {
            var b = secondIndex
            var stepB = 0
            while (stepB < maxDepth && b in 0 until size) {
                if (a == b) return a
                b = nodes[b].parentIndex
                stepB++
            }
            a = nodes[a].parentIndex
            stepA++
        }
        return -1
    }

    companion object {
        private val EMPTY_INT_ARRAY = IntArray(0)
        private val EMPTY_BOOLEAN_ARRAY = BooleanArray(0)
        private val EMPTY_CLOSE_INDEX = CloseCandidateIndex(EMPTY_INT_ARRAY, EMPTY_BOOLEAN_ARRAY)

        internal fun buildDefaultWindowText(nodes: List<UiNode>): String {
            val sb = StringBuilder(nodes.size * 8)
            val size = nodes.size
            var i = 0
            while (i < size) {
                val n = nodes[i]
                if (n.text.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(n.text)
                }
                if (n.description.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(n.description)
                }
                i++
            }
            return sb.toString()
        }
    }
}

internal data class SplashSkipSearch(val targetIndex: Int?, val rejectionReason: String?)
internal data class PopupCloseDecision(val targetIndex: Int?, val rejections: Set<PopupCloseRejection>)

/** Pure-Kotlin decision engine for splash skip, popup close, safety gates, and rule matching. */
internal object UiTreeEngine {
    const val MAX_CLICKABLE_ANCESTOR = 4
    private const val MAX_ANCESTOR_AREA_RATIO = 4L
    private const val DANGER_OVERLAP_MARGIN_PX = 12
    private const val MAX_ANCESTOR_DEPTH = 8
    private const val CORNER_ZONE_RATIO = 0.4f

    private const val CORNER_LEFT = 1
    private const val CORNER_RIGHT = 2
    private const val CORNER_TOP = 4
    private const val CORNER_BOTTOM = 8

    fun isSafeSkipTarget(node: UiNode, density: Float) =
        node.isVisible && node.isEnabled && node.bounds.isUsable &&
            SkipPolicy.isSizeSane(node.bounds.width, node.bounds.height, density) &&
            SkipPolicy.isSkipCandidate(node.text, node.viewId, node.description)

    fun hasDangerousAncestor(snapshot: UiTreeSnapshot, nodeIndex: Int) =
        anyAncestor(snapshot, nodeIndex, MAX_CLICKABLE_ANCESTOR + 1) { it.isDangerous() }

    fun clickableAncestorIndex(snapshot: UiTreeSnapshot, nodeIndex: Int): Int? {
        val labelArea = snapshot.nodes.getOrNull(nodeIndex)?.bounds?.area ?: return null
        var cursor = snapshot.nodes[nodeIndex].parentIndex
        val size = snapshot.nodes.size
        var step = 0
        while (step < MAX_CLICKABLE_ANCESTOR && cursor in 0 until size) {
            val parent = snapshot.nodes[cursor]
            if (parent.isDangerous()) return null
            if (parent.isClickable) {
                return if (labelArea > 0L && parent.bounds.area in 1L..(labelArea * MAX_ANCESTOR_AREA_RATIO)) parent.index else null
            }
            cursor = parent.parentIndex
            step++
        }
        return null
    }

    fun hasSplashAdEvidence(
        snapshot: UiTreeSnapshot, nodeIndex: Int, screen: ScreenBounds?, density: Float,
        badgeMaxDp: Int, badgeGapDp: Int, budgetCheck: () -> Unit = {}
    ): Boolean {
        val skipNode = snapshot.nodes.getOrNull(nodeIndex) ?: return false
        if (hasSelfSplashEvidence(skipNode) || hasSdkAncestorId(snapshot, nodeIndex)) return true
        val visibleScreen = screen ?: return false
        return hasNearbySplashEvidence(snapshot, skipNode, visibleScreen, density, badgeMaxDp, badgeGapDp, budgetCheck)
    }

    fun inspectSplashSkip(
        snapshot: UiTreeSnapshot, screen: ScreenBounds?, density: Float,
        badgeMaxDp: Int, badgeGapDp: Int, requireAdEvidence: Boolean = true, budgetCheck: () -> Unit = {}
    ): SplashSkipSearch {
        var sawSemantic = false
        var sawBounded = false
        var bestIndex = -1
        var bestScore = Int.MIN_VALUE
        val nodes = snapshot.nodes
        val size = nodes.size
        var i = 0
        while (i < size) {
            budgetCheck()
            val node = nodes[i]
            if (node.isVisible && node.isEnabled &&
                (node.text.isNotEmpty() || node.description.isNotEmpty() || node.viewId != null)
            ) {
                val boundsOk = node.bounds.isUsable && SkipPolicy.isSizeSane(node.bounds.width, node.bounds.height, density)
                // Once semantic was already seen, oversized/unusable nodes cannot change rejection reason or win.
                if ((boundsOk || !sawSemantic) && SkipPolicy.isSkipCandidate(node.text, node.viewId, node.description)) {
                    sawSemantic = true
                    if (boundsOk) {
                        sawBounded = true
                        if (!hasDangerousAncestor(snapshot, i)) {
                            val selfEv = hasSelfSplashEvidence(node)
                            val sdkEv = if (selfEv) false else hasSdkAncestorId(snapshot, i)
                            val hasEvidence = !requireAdEvidence || selfEv || sdkEv ||
                                (screen != null && hasNearbySplashEvidence(snapshot, node, screen, density, badgeMaxDp, badgeGapDp, budgetCheck))
                            if (hasEvidence) {
                                var score = 0
                                if (selfEv) score += 4
                                if (sdkEv || (selfEv && hasSdkAncestorId(snapshot, i))) score += 2
                                if (screen != null && SkipCountdownProximity.isTopRight(
                                        node.bounds.left - screen.left, node.bounds.top - screen.top,
                                        node.bounds.right - screen.left, node.bounds.bottom - screen.top,
                                        screen.width, screen.height
                                    )
                                ) score += 1
                                if (score > bestScore) {
                                    bestScore = score
                                    bestIndex = i
                                }
                            }
                        }
                    }
                }
            }
            i++
        }
        return SplashSkipSearch(
            if (bestIndex >= 0) bestIndex else null,
            when {
                bestIndex >= 0 -> null
                !sawSemantic -> DiagnosticReasons.NO_SKIP_SEMANTIC_NODE
                !sawBounded -> DiagnosticReasons.UNSAFE_SKIP_BOUNDS
                else -> DiagnosticReasons.NO_AD_EVIDENCE
            }
        )
    }

    fun inspectPopupClose(
        snapshot: UiTreeSnapshot, screen: ScreenBounds?, density: Float, popupCloseMaxDp: Int, budgetCheck: () -> Unit = {}
    ): PopupCloseDecision {
        val nodes = snapshot.nodes
        if (nodes.isEmpty()) return PopupCloseDecision(null, emptySet())
        if (screen == null) {
            budgetCheck()
            return PopupCloseDecision(null, setOf(PopupCloseRejection.SCREEN_UNAVAILABLE))
        }
        val closeIndex = snapshot.getCloseCandidateIndex(budgetCheck, fuseEvidence = true)
        val count = closeIndex.indices.size
        if (count == 0) return PopupCloseDecision(null, emptySet())

        val root = nodes[0]
        var rejections: MutableSet<PopupCloseRejection>? = null
        var i = 0
        while (i < count) {
            budgetCheck()
            val nodeIdx = closeIndex.indices[i]
            val node = nodes[nodeIdx]
            if (!node.isEnabled) {
                i++
                continue
            }
            val rejection = if (closeIndex.dangerous[i]) {
                PopupCloseRejection.SEMANTIC_MISMATCH
            } else {
                evaluatePopupCloseAfterSemantic(snapshot, root, node, screen, density, popupCloseMaxDp, budgetCheck)
            }
            if (rejection == null) {
                return PopupCloseDecision(nodeIdx, rejections ?: emptySet())
            }
            if (rejection.reasonCode != null && rejection != PopupCloseRejection.TARGET_UNAVAILABLE) {
                val set = rejections ?: LinkedHashSet<PopupCloseRejection>(4).also { rejections = it }
                set.add(rejection)
            }
            i++
        }
        return PopupCloseDecision(null, rejections ?: emptySet())
    }

    fun popupCloseRejection(
        snapshot: UiTreeSnapshot, nodeIndex: Int, screen: ScreenBounds?, density: Float,
        popupCloseMaxDp: Int, budgetCheck: () -> Unit = {}
    ): PopupCloseRejection? {
        val root = snapshot.nodes.firstOrNull() ?: return PopupCloseRejection.TARGET_UNAVAILABLE
        val node = snapshot.nodes.getOrNull(nodeIndex) ?: return PopupCloseRejection.TARGET_UNAVAILABLE
        if (screen == null) return PopupCloseRejection.SCREEN_UNAVAILABLE
        if (!node.isVisible || !node.isEnabled || !node.bounds.isUsable) return PopupCloseRejection.TARGET_UNAVAILABLE
        SkipPolicy.popupCloseSemanticRejection(node.text, node.viewId, node.description)?.let { return it }
        return evaluatePopupCloseAfterSemantic(snapshot, root, node, screen, density, popupCloseMaxDp, budgetCheck)
    }

    private fun evaluatePopupCloseAfterSemantic(
        snapshot: UiTreeSnapshot, root: UiNode, node: UiNode, screen: ScreenBounds,
        density: Float, popupCloseMaxDp: Int, budgetCheck: () -> Unit
    ): PopupCloseRejection? {
        if (!SkipPolicy.isSizeSane(node.bounds.width, node.bounds.height, density, popupCloseMaxDp)) {
            return PopupCloseRejection.UNSAFE_BOUNDS
        }
        val dangerNearby = hasDownloadInducementInSameContainer(
            snapshot, root, node, screen, isFullscreenHeight(root.bounds.height, screen.height), budgetCheck
        )
        SkipPolicy.popupCloseWindowRejection(snapshot.windowLooksLikeAd(), dangerNearby)?.let { return it }
        return if (hasPopupAdEvidenceInSameContainer(snapshot, root, node, screen, budgetCheck)) {
            null
        } else {
            PopupCloseRejection.EVIDENCE_NOT_SCOPED
        }
    }

    fun findPopupCloseCandidateIndex(snapshot: UiTreeSnapshot, density: Float, popupCloseMaxDp: Int, budgetCheck: () -> Unit = {}): Int? {
        val closeIndex = snapshot.getCloseCandidateIndex(budgetCheck, fuseEvidence = false)
        val count = closeIndex.indices.size
        val nodes = snapshot.nodes
        var i = 0
        while (i < count) {
            if (!closeIndex.dangerous[i]) {
                val idx = closeIndex.indices[i]
                val b = nodes[idx].bounds
                if (SkipPolicy.isSizeSane(b.width, b.height, density, popupCloseMaxDp)) return idx
            }
            i++
        }
        return null
    }

    fun findMatchingRuleTargetIndices(
        snapshot: UiTreeSnapshot, conditions: MatchConditions, screen: ScreenBounds?, density: Float, budgetCheck: () -> Unit = {}
    ): List<Int> {
        val textPatterns = conditions.textPatterns
        val idPatterns = conditions.idPatterns
        val hasTextPatterns = textPatterns.isNotEmpty()
        val hasIdPatterns = idPatterns.isNotEmpty()
        if (!hasTextPatterns && !hasIdPatterns) return emptyList()

        val constraint = conditions.positionConstraint
        val areaMaxDp = constraint?.areaMaxDp ?: 0
        val cornerMask = if (constraint != null) parseCornerMask(constraint.corner) else 0
        if (cornerMask != 0 && screen == null) return emptyList()

        val checkSize = areaMaxDp > 0 && density > 0f
        val maxDimPx = if (checkSize) areaMaxDp * density else Float.MAX_VALUE
        val sLeft = screen?.left ?: 0
        val sTop = screen?.top ?: 0
        val maxLeftCx = if (screen != null) sLeft + screen.width * CORNER_ZONE_RATIO else 0f
        val minRightCx = if (screen != null) sLeft + screen.width * (1f - CORNER_ZONE_RATIO) else 0f
        val maxTopCy = if (screen != null) sTop + screen.height * CORNER_ZONE_RATIO else 0f
        val minBottomCy = if (screen != null) sTop + screen.height * (1f - CORNER_ZONE_RATIO) else 0f
        val checkLeft = (cornerMask and CORNER_LEFT) != 0
        val checkRight = (cornerMask and CORNER_RIGHT) != 0
        val checkTop = (cornerMask and CORNER_TOP) != 0
        val checkBottom = (cornerMask and CORNER_BOTTOM) != 0

        // Pre-classify wildcard ID shapes once outside the node loop (zero String allocations).
        val idCount = idPatterns.size
        val idFirstStar = if (hasIdPatterns) IntArray(idCount) { idPatterns[it].indexOf('*') } else EMPTY_INT_ARRAY
        val idLastStar = if (hasIdPatterns) IntArray(idCount) { i ->
            val fs = idFirstStar[i]
            if (fs < 0) -1 else idPatterns[i].lastIndexOf('*')
        } else EMPTY_INT_ARRAY
        val idIsContains = if (hasIdPatterns) BooleanArray(idCount) { i ->
            val p = idPatterns[i]
            val fs = idFirstStar[i]
            val ls = idLastStar[i]
            fs == 0 && ls == p.length - 1 && ls > 1 && p.indexOf('*', 1) == ls
        } else EMPTY_BOOL_ARRAY

        val tpSize = textPatterns.size
        val nodes = snapshot.nodes
        val size = nodes.size
        var matches: MutableList<Int>? = null
        var i = 0
        while (i < size) {
            budgetCheck()
            val node = nodes[i]
            if (node.isVisible && node.isEnabled) {
                val b = node.bounds
                var posOk = true
                if (checkSize) {
                    val w = b.right - b.left
                    val h = b.bottom - b.top
                    if (w > maxDimPx || h > maxDimPx) posOk = false
                }
                if (posOk && cornerMask != 0) {
                    if (!screen!!.containsCenter(b.left, b.top, b.right, b.bottom)) {
                        posOk = false
                    } else {
                        val cxf = b.left + (b.right - b.left) / 2f
                        val cyf = b.top + (b.bottom - b.top) / 2f
                        if ((checkLeft && cxf > maxLeftCx) ||
                            (checkRight && cxf < minRightCx) ||
                            (checkTop && cyf > maxTopCy) ||
                            (checkBottom && cyf < minBottomCy)
                        ) posOk = false
                    }
                }
                if (posOk) {
                    var matched = false
                    if (hasTextPatterns) {
                        val t = node.text
                        val d = node.description
                        if (t.isNotEmpty() || d.isNotEmpty()) {
                            var p = 0
                            while (p < tpSize) {
                                val pat = textPatterns[p]
                                if ((t.isNotEmpty() && containsIgnoreCase(t, pat)) ||
                                    (d.isNotEmpty() && containsIgnoreCase(d, pat))
                                ) {
                                    matched = true
                                    break
                                }
                                p++
                            }
                        }
                    }
                    if (!matched && hasIdPatterns) {
                        val vid = node.viewId ?: ""
                        var p = 0
                        while (p < idCount) {
                            if (matchesIdWildcardFast(vid, idPatterns[p], idFirstStar[p], idLastStar[p], idIsContains[p])) {
                                matched = true
                                break
                            }
                            p++
                        }
                    }
                    if (matched && !node.isDangerous()) {
                        val list = matches ?: ArrayList<Int>(4).also { matches = it }
                        list.add(i)
                    }
                }
            }
            i++
        }
        return matches ?: emptyList()
    }

    fun isFullscreenHeight(rootHeight: Int, screenHeight: Int) =
        rootHeight > 0 && screenHeight > 0 && rootHeight.toLong() * 10L >= screenHeight.toLong() * 9L

    fun cornerMatchesBounds(left: Int, top: Int, right: Int, bottom: Int, corner: String?, screen: ScreenBounds?): Boolean {
        val mask = parseCornerMask(corner)
        return cornerMaskMatchesBounds(left, top, right, bottom, mask, screen)
    }

    fun wildcardToRegex(wildcard: String): Regex? = runCatching {
        val sb = StringBuilder(wildcard.length + 8)
        for (i in wildcard.indices) {
            val c = wildcard[i]
            if (c == '*') sb.append(".*")
            else if (c in ".()[]{}+?^$|\\") sb.append('\\').append(c)
            else sb.append(c)
        }
        sb.toString().toRegex(RegexOption.IGNORE_CASE)
    }.getOrNull()

    internal fun isAllBlank(s: String): Boolean {
        val len = s.length
        var i = 0
        while (i < len) {
            if (!isTrimSpace(s[i])) return false
            i++
        }
        return true
    }

    internal fun isCountdownOnly(label: String): Boolean {
        val len = label.length
        if (len == 0) return false
        val c0 = label[0]
        var p = if (c0 in '1'..'9') 0
        else if (isRegexWs(c0)) {
            var q = 1
            while (q < len && isRegexWs(label[q])) q++
            q
        } else return false
        if (p >= len) return false
        val c = label[p]
        if (c == '1' && p + 1 < len && label[p + 1] in '0'..'5') p += 2
        else if (c in '1'..'9') p += 1
        else return false
        while (p < len && isRegexWs(label[p])) p++
        if (p < len && (label[p] == 's' || label[p] == 'S' || label[p] == '秒')) {
            p++
            while (p < len && isRegexWs(label[p])) p++
        }
        return p == len
    }

    internal fun matchesWildcardIgnoreCase(text: String, pattern: String): Boolean {
        var ti = 0
        var pi = 0
        var starPi = -1
        var starTi = 0
        val tLen = text.length
        val pLen = pattern.length
        while (ti < tLen) {
            if (pi < pLen && pattern[pi] == '*') {
                starPi = pi++
                starTi = ti
            } else if (pi < pLen && charsEqualIgnoreCase(text[ti], pattern[pi])) {
                ti++
                pi++
            } else if (starPi != -1) {
                pi = starPi + 1
                ti = ++starTi
            } else {
                return false
            }
        }
        while (pi < pLen && pattern[pi] == '*') pi++
        return pi == pLen
    }

    internal fun containsIgnoreCase(haystack: String, needle: String): Boolean =
        containsIgnoreCaseSlice(haystack, needle, 0, needle.length)

    private fun matchesIdWildcardFast(vid: String, pattern: String, firstStar: Int, lastStar: Int, isContains: Boolean): Boolean {
        val pLen = pattern.length
        if (firstStar < 0) return vid.length == pLen && regionMatchesIgnoreCase(vid, 0, pattern, 0, pLen)
        if (firstStar == lastStar) {
            if (pLen == 1) return true
            val vLen = vid.length
            if (vLen < pLen - 1) return false
            val suffixLen = pLen - 1 - firstStar
            if (suffixLen > 0 && !regionMatchesIgnoreCase(vid, vLen - suffixLen, pattern, firstStar + 1, suffixLen)) return false
            return firstStar == 0 || regionMatchesIgnoreCase(vid, 0, pattern, 0, firstStar)
        }
        if (isContains) return containsIgnoreCaseSlice(vid, pattern, 1, pLen - 1)
        return matchesWildcardIgnoreCase(vid, pattern)
    }

    private fun regionMatchesIgnoreCase(a: String, aOff: Int, b: String, bOff: Int, len: Int): Boolean {
        var i = 0
        while (i < len) {
            if (!charsEqualIgnoreCase(a[aOff + i], b[bOff + i])) return false
            i++
        }
        return true
    }

    private fun containsIgnoreCaseSlice(haystack: String, needle: String, nStart: Int, nEnd: Int): Boolean {
        val nLen = nEnd - nStart
        if (nLen <= 0) return true
        val hLen = haystack.length
        if (nLen > hLen) return false
        val first = needle[nStart]
        val maxStart = hLen - nLen
        if (first < '\u0080') {
            val firstLower = if (first in 'A'..'Z') (first.code + 32).toChar() else first
            val firstUpper = if (firstLower in 'a'..'z') (firstLower.code - 32).toChar() else firstLower
            var i = 0
            while (i <= maxStart) {
                val hc = haystack[i]
                if (hc == firstLower || hc == firstUpper) {
                    var j = 1
                    while (j < nLen && charsEqualIgnoreCase(haystack[i + j], needle[nStart + j])) j++
                    if (j == nLen) return true
                }
                i++
            }
            return false
        }
        var i = 0
        while (i <= maxStart) {
            if (charsEqualIgnoreCase(haystack[i], first)) {
                var j = 1
                while (j < nLen && charsEqualIgnoreCase(haystack[i + j], needle[nStart + j])) j++
                if (j == nLen) return true
            }
            i++
        }
        return false
    }

    private inline fun anyAncestor(snapshot: UiTreeSnapshot, startIndex: Int, maxSteps: Int, predicate: (UiNode) -> Boolean): Boolean {
        val nodes = snapshot.nodes
        val size = nodes.size
        var cursor = startIndex
        var step = 0
        while (step < maxSteps && cursor in 0 until size) {
            val node = nodes[cursor]
            if (predicate(node)) return true
            cursor = node.parentIndex
            step++
        }
        return false
    }

    private fun hasSelfSplashEvidence(n: UiNode): Boolean {
        if (n.text.isNotEmpty() && (SkipPolicy.isExplicitAdSkipLabel(n.text) || AdSignals.hasSkipCountdown(n.text))) return true
        if (n.description.isNotEmpty() && (SkipPolicy.isExplicitAdSkipLabel(n.description) || AdSignals.hasSkipCountdown(n.description))) return true
        if (n.text.isNotEmpty() && n.description.isNotEmpty()) {
            return AdSignals.hasSkipCountdown("${n.text} ${n.description}")
        }
        return false
    }

    private fun hasSdkAncestorId(snapshot: UiTreeSnapshot, nodeIndex: Int) =
        anyAncestor(snapshot, nodeIndex, MAX_CLICKABLE_ANCESTOR + 1) { it.isVisible && AdSignals.isAdSdkControlId(it.viewId) }

    private fun isPlainSkipLabel(text: String, desc: String): Boolean {
        val src = if (text.isNotEmpty() && !isAllBlank(text)) text else desc
        val len = src.length
        var start = 0
        while (start < len && isTrimSpace(src[start])) start++
        var end = len
        while (end > start && isTrimSpace(src[end - 1])) end--
        return when (end - start) {
            2 -> src[start] == '跳' && src[start + 1] == '过'
            4 -> charsEqualIgnoreCase(src[start], 's') &&
                charsEqualIgnoreCase(src[start + 1], 'k') &&
                charsEqualIgnoreCase(src[start + 2], 'i') &&
                charsEqualIgnoreCase(src[start + 3], 'p')
            else -> false
        }
    }

    private fun hasNearbySplashEvidence(
        snapshot: UiTreeSnapshot, skipNode: UiNode, screen: ScreenBounds,
        density: Float, badgeMaxDp: Int, badgeGapDp: Int, budgetCheck: () -> Unit
    ): Boolean {
        val anchor = skipNode.bounds
        if (!screen.containsRect(anchor.left, anchor.top, anchor.right, anchor.bottom)) return false
        val relLeft = anchor.left - screen.left
        val relTop = anchor.top - screen.top
        val relRight = anchor.right - screen.left
        val relBottom = anchor.bottom - screen.top
        val allowSplit = isPlainSkipLabel(skipNode.text, skipNode.description) &&
            SkipCountdownProximity.isTopRight(relLeft, relTop, relRight, relBottom, screen.width, screen.height)
        val countdownGap = maxOf((24 * density).toInt(), anchor.height)
        val badgeGap = (badgeGapDp * density).toInt()
        val evidence = snapshot.getSplashEvidenceIndex(budgetCheck)
        val nodes = snapshot.nodes

        if (allowSplit) {
            val cdIndices = evidence.countdownIndices
            var i = 0
            while (i < cdIndices.size) {
                budgetCheck()
                val idx = cdIndices[i]
                if (idx != skipNode.index) {
                    val b = nodes[idx].bounds
                    if (SkipCountdownProximity.matches(
                            relLeft, relTop, relRight, relBottom,
                            b.left - screen.left, b.top - screen.top, b.right - screen.left, b.bottom - screen.top,
                            screen.width, screen.height, countdownGap
                        )
                    ) return true
                }
                i++
            }
        }
        val badgeIndices = evidence.standaloneBadgeIndices
        var i = 0
        while (i < badgeIndices.size) {
            budgetCheck()
            val idx = badgeIndices[i]
            if (idx != skipNode.index) {
                val badge = nodes[idx].bounds
                if (screen.containsRect(badge.left, badge.top, badge.right, badge.bottom) &&
                    SkipPolicy.isSizeSane(badge.width, badge.height, density, badgeMaxDp) &&
                    maxOf(badge.left - anchor.right, anchor.left - badge.right) <= badgeGap &&
                    maxOf(badge.top - anchor.bottom, anchor.top - badge.bottom) <= badgeGap
                ) return true
            }
            i++
        }
        return false
    }

    private fun isCommonContainerScoped(
        snapshot: UiTreeSnapshot, root: UiNode, closeIndex: Int, otherIndex: Int, screenArea: Long, allowFullscreenSubtree: Boolean = false
    ): Boolean {
        val idx = snapshot.commonAncestorIndex(closeIndex, otherIndex, MAX_ANCESTOR_DEPTH)
        if (idx < 0) return false
        val containerArea = snapshot.nodes[idx].bounds.area
        val rootArea = root.bounds.area
        return SkipPolicy.isPopupEvidenceScoped(idx == root.index, containerArea, rootArea, screenArea) ||
            (allowFullscreenSubtree && idx != root.index && containerArea * 10L >= rootArea * 6L)
    }

    private fun hasDownloadInducementInSameContainer(
        snapshot: UiTreeSnapshot, root: UiNode, closeNode: UiNode, screen: ScreenBounds, isFullscreen: Boolean, budgetCheck: () -> Unit
    ): Boolean {
        // Missing root geometry cannot certify the close target as safe (fail closed).
        if (root.bounds.area <= 0L) return true
        val evidence = snapshot.getPopupEvidenceIndex(budgetCheck)
        val dlIndices = evidence.downloadIndices
        if (dlIndices.isEmpty()) return false
        val screenArea = screen.width.toLong() * screen.height
        val closeBounds = closeNode.bounds
        val nodes = snapshot.nodes
        var i = 0
        while (i < dlIndices.size) {
            budgetCheck()
            val idx = dlIndices[i]
            val node = nodes[idx]
            if (closeBounds.intersectsInflated(node.bounds, DANGER_OVERLAP_MARGIN_PX) ||
                isCommonContainerScoped(snapshot, root, closeNode.index, idx, screenArea, allowFullscreenSubtree = isFullscreen)
            ) return true
            i++
        }
        return false
    }

    private fun hasPopupAdEvidenceInSameContainer(
        snapshot: UiTreeSnapshot, root: UiNode, closeNode: UiNode, screen: ScreenBounds, budgetCheck: () -> Unit
    ): Boolean {
        if (AdSignals.isAdSdkControlId(closeNode.viewId)) return true
        if (root.bounds.area <= 0L) return false
        val evidence = snapshot.getPopupEvidenceIndex(budgetCheck)
        val evIndices = evidence.adEvidenceIndices
        if (evIndices.isEmpty()) return false
        val screenArea = screen.width.toLong() * screen.height
        val nodes = snapshot.nodes
        var i = 0
        while (i < evIndices.size) {
            budgetCheck()
            val idx = evIndices[i]
            if (isCommonContainerScoped(snapshot, root, closeNode.index, idx, screenArea)) return true
            if (evidence.adEvidenceStandalone[i] &&
                hasLargeBottomSheetContainer(snapshot, evidence, root, closeNode.bounds, nodes[idx].bounds, budgetCheck)
            ) return true
            i++
        }
        return false
    }

    private fun hasLargeBottomSheetContainer(
        snapshot: UiTreeSnapshot, evidence: UiTreeSnapshot.PopupEvidenceIndex,
        root: UiNode, closeBounds: UiRect, badgeBounds: UiRect, budgetCheck: () -> Unit
    ): Boolean {
        val sheetIndices = evidence.largeSheetIndices
        if (sheetIndices.isEmpty()) return false
        val r = root.bounds
        val nodes = snapshot.nodes
        var i = 0
        while (i < sheetIndices.size) {
            budgetCheck()
            val sheet = nodes[sheetIndices[i]].bounds
            if (sheet.containsCenter(closeBounds) && sheet.containsCenter(badgeBounds) &&
                SkipPolicy.isLargePopupSheetEvidence(
                    r.width, r.height, sheet.left - r.left, sheet.top - r.top, sheet.right - r.left, sheet.bottom - r.top,
                    closeBounds.centerX - r.left, closeBounds.centerY - r.top, badgeBounds.centerY - r.top
                )
            ) return true
            i++
        }
        return false
    }

    private fun parseCornerMask(corner: String?): Int {
        if (corner.isNullOrBlank()) return 0
        var mask = 0
        if (containsIgnoreCase(corner, "left")) mask = mask or CORNER_LEFT
        if (containsIgnoreCase(corner, "right")) mask = mask or CORNER_RIGHT
        if (containsIgnoreCase(corner, "top")) mask = mask or CORNER_TOP
        if (containsIgnoreCase(corner, "bottom")) mask = mask or CORNER_BOTTOM
        return mask
    }

    private fun cornerMaskMatchesBounds(left: Int, top: Int, right: Int, bottom: Int, mask: Int, screen: ScreenBounds?): Boolean {
        if (mask == 0) return true
        val bounds = screen ?: return false
        if (!bounds.containsCenter(left, top, right, bottom)) return false
        val cx = left + (right - left) / 2f - bounds.left
        val cy = top + (bottom - top) / 2f - bounds.top
        if ((mask and CORNER_LEFT) != 0 && cx > bounds.width * CORNER_ZONE_RATIO) return false
        if ((mask and CORNER_RIGHT) != 0 && cx < bounds.width * (1f - CORNER_ZONE_RATIO)) return false
        if ((mask and CORNER_TOP) != 0 && cy > bounds.height * CORNER_ZONE_RATIO) return false
        if ((mask and CORNER_BOTTOM) != 0 && cy < bounds.height * (1f - CORNER_ZONE_RATIO)) return false
        return true
    }

    private fun isRegexWs(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'

    private fun isTrimSpace(c: Char): Boolean {
        if (c == ' ') return true
        if (c > ' ' && (c < '\u0080' || (c in '\u4E00'..'\u9FFF'))) return false
        return c.isWhitespace()
    }

    private fun charsEqualIgnoreCase(a: Char, b: Char): Boolean {
        if (a == b) return true
        if (a < '\u0080' && b < '\u0080') {
            val al = if (a in 'A'..'Z') a.code + 32 else a.code
            val bl = if (b in 'A'..'Z') b.code + 32 else b.code
            return al == bl
        }
        return a.equals(b, ignoreCase = true)
    }

    private val EMPTY_INT_ARRAY = IntArray(0)
    private val EMPTY_BOOL_ARRAY = BooleanArray(0)
}
