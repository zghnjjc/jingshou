package com.jingshu.adguard.engine

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.jingshu.adguard.BuildConfig
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.service.ScreenBounds

/** AccessibilityNodeInfo adapter layer delegating geometry & safety gates to [UiTreeEngine]. */
object NodeFinder {
    internal data class SplashSkipResult(val target: AccessibilityNodeInfo?, val rejectionReason: String?)
    internal data class PopupCloseSearch(val target: AccessibilityNodeInfo?, val rejections: Set<PopupCloseRejection>)
    private class CapturedWindow(
        val rawNodes: List<AccessibilityNodeInfo>,
        val snapshot: UiTreeSnapshot,
        val budget: NodeTraversalBudget
    ) {
        private var indexByNode: HashMap<AccessibilityNodeInfo, Int>? = null

        fun indexOf(node: AccessibilityNodeInfo): Int {
            val map = indexByNode ?: HashMap<AccessibilityNodeInfo, Int>(rawNodes.size * 2).also { m ->
                val size = rawNodes.size
                var i = 0
                while (i < size) {
                    m[rawNodes[i]] = i
                    i++
                }
                indexByNode = m
            }
            return map[node] ?: -1
        }
    }

    private class Traversal(context: NodeTraversalContext) {
        val budget = NodeTraversalBudget(context = context)
        val windows = HashMap<AccessibilityNodeInfo, CapturedWindow>(4)
    }

    private val traversal = ThreadLocal<Traversal>()
    private const val SPLASH_BADGE_MAX_DP = 160
    private const val SPLASH_BADGE_GAP_DP = 48
    private const val POPUP_CLOSE_MAX_DP = 96
    private const val DIAGNOSTIC_INTERVAL_MS = 5_000L
    @Volatile private var lastDiagnosticAt = 0L

    internal fun <T> withTraversalBudget(context: NodeTraversalContext = NodeTraversalContext(), block: () -> T): T {
        if (traversal.get() != null) return block()
        traversal.set(Traversal(context))
        try { return block() } finally { traversal.remove() }
    }
    internal fun invalidateSnapshots() { traversal.get()?.windows?.clear() }
    internal fun checkTraversalBudget() { traversal.get()?.budget?.check() }

    /** Captures [root] into the thread-local snapshot cache without building `windowText` eagerly. */
    fun ensureSnapshot(root: AccessibilityNodeInfo) {
        captureWindow(root)
    }

    private fun captureWindow(root: AccessibilityNodeInfo): CapturedWindow {
        val current = traversal.get() ?: return withTraversalBudget { captureWindow(root) }
        val budget = current.budget
        budget.window(root.packageName?.toString(), root.windowId)
        budget.check()
        return current.windows.getOrPut(root) {
            captureSinglePass(root, budget)
        }
    }

    private fun childFailureDetail(parent: AccessibilityNodeInfo, childIndex: Int, childCount: Int, depth: Int): String {
        val viewId = runCatching { parent.viewIdResourceName }.getOrNull()
        val className = runCatching { parent.className?.toString() }.getOrNull()
        return failedChildDetail(viewId, className, childIndex, childCount, depth)
    }

    private fun captureSinglePass(root: AccessibilityNodeInfo, budget: NodeTraversalBudget): CapturedWindow {
        val rawNodes = ArrayList<AccessibilityNodeInfo>(128)
        val uiNodes = ArrayList<UiNode>(128)
        val rect = Rect()
        var capacity = 32
        var nodeStack = arrayOfNulls<AccessibilityNodeInfo>(capacity)
        var indexStack = IntArray(capacity)
        var depthStack = IntArray(capacity)
        var childCountStack = IntArray(capacity)
        var childCursorStack = IntArray(capacity)
        var top = -1

        fun enter(node: AccessibilityNodeInfo, depth: Int, parentIndex: Int) {
            budget.visit(depth)
            val text: CharSequence?
            val desc: CharSequence?
            val viewId: String?
            val visible: Boolean
            val enabled: Boolean
            val clickable: Boolean
            val children: Int
            try {
                text = node.text
                desc = node.contentDescription
                budget.text((text?.length ?: 0) + (desc?.length ?: 0) + 2)
                node.getBoundsInScreen(rect)
                viewId = node.viewIdResourceName
                visible = node.isVisibleToUser
                enabled = node.isEnabled
                clickable = node.isClickable
                children = node.childCount
            } catch (e: NodeTraversalLimit) {
                throw e
            } catch (e: Exception) {
                budget.fail(NodeTraversalFailure.ACCESS, e)
            }
            val index = rawNodes.size
            val textStr = if (text == null) "" else if (text is String) text else text.toString()
            val descStr = if (desc == null) "" else if (desc is String) desc else desc.toString()
            rawNodes.add(node)
            uiNodes.add(
                UiNode(
                    index = index,
                    parentIndex = parentIndex,
                    text = textStr,
                    description = descStr,
                    viewId = viewId,
                    isVisible = visible,
                    isEnabled = enabled,
                    isClickable = clickable,
                    bounds = UiRect(rect.left, rect.top, rect.right, rect.bottom)
                )
            )
            if (children > 0) {
                val nextTop = top + 1
                if (nextTop == capacity) {
                    capacity *= 2
                    nodeStack = nodeStack.copyOf(capacity)
                    indexStack = indexStack.copyOf(capacity)
                    depthStack = depthStack.copyOf(capacity)
                    childCountStack = childCountStack.copyOf(capacity)
                    childCursorStack = childCursorStack.copyOf(capacity)
                }
                top = nextTop
                nodeStack[top] = node
                indexStack[top] = index
                depthStack[top] = depth
                childCountStack[top] = children
                childCursorStack[top] = 0
            }
        }

        enter(root, 0, -1)
        while (top >= 0) {
            val cursor = childCursorStack[top]
            if (cursor >= childCountStack[top]) {
                nodeStack[top] = null
                top--
            } else {
                budget.checkFast()
                val parentNode = nodeStack[top]!!
                val parentIdx = indexStack[top]
                val childDepth = depthStack[top] + 1
                childCursorStack[top] = cursor + 1
                val child = try {
                    parentNode.getChild(cursor)
                } catch (e: NodeTraversalLimit) {
                    throw e
                } catch (e: Exception) {
                    budget.fail(NodeTraversalFailure.ACCESS, e)
                } ?: budget.fail(
                    NodeTraversalFailure.MISSING_CHILD,
                    detail = childFailureDetail(parentNode, cursor, childCountStack[top], childDepth)
                )
                enter(child, childDepth, parentIdx)
            }
        }
        budget.check()
        return CapturedWindow(rawNodes, UiTreeSnapshot(uiNodes, explicitWindowText = null), budget)
    }

    private fun captureWithText(root: AccessibilityNodeInfo, windowText: String): Pair<CapturedWindow, UiTreeSnapshot> {
        val w = captureWindow(root)
        val snap = if (w.snapshot.hasExplicitWindowText() &&
            (w.snapshot.windowText === windowText || w.snapshot.windowText == windowText)
        ) {
            w.snapshot
        } else {
            val built = w.snapshot.windowText
            if (built === windowText || built == windowText) w.snapshot else UiTreeSnapshot(w.snapshot.nodes, windowText)
        }
        return w to snap
    }

    fun collectWindowText(root: AccessibilityNodeInfo): String = captureWindow(root).snapshot.windowText

    private fun searchSplashSkip(root: AccessibilityNodeInfo, screen: ScreenBounds?, requireAdEvidence: Boolean, density: Float): SplashSkipResult {
        val window = captureWindow(root)
        val search = UiTreeEngine.inspectSplashSkip(
            window.snapshot, screen, density, SPLASH_BADGE_MAX_DP, SPLASH_BADGE_GAP_DP, requireAdEvidence, window.budget::checkFast
        )
        val target = search.targetIndex?.let { idx ->
            logDebug { "skip candidate: ${window.snapshot.nodes[idx].summary()}" }
            window.rawNodes[idx]
        }
        return SplashSkipResult(target, search.rejectionReason)
    }

    internal fun inspectSplashSkip(root: AccessibilityNodeInfo, screen: ScreenBounds?, density: Float = density()) =
        searchSplashSkip(root, screen, requireAdEvidence = true, density = density)

    internal fun findSkipButton(root: AccessibilityNodeInfo, screen: ScreenBounds?, requireAdEvidence: Boolean = true, density: Float = density()) =
        searchSplashSkip(root, screen, requireAdEvidence, density).target

    fun hasSkipSemanticNode(root: AccessibilityNodeInfo): Boolean {
        val window = captureWindow(root)
        val nodes = window.snapshot.nodes
        val check = window.budget::checkFast
        val size = nodes.size
        var i = 0
        while (i < size) {
            check()
            val n = nodes[i]
            if (n.isVisible && n.isEnabled && SkipPolicy.isSkipCandidate(n.text, n.viewId, n.description)) return true
            i++
        }
        return false
    }

    fun isSafeSkipTarget(root: AccessibilityNodeInfo, node: AccessibilityNodeInfo, density: Float = density()): Boolean {
        val w = captureWindow(root)
        val idx = w.indexOf(node)
        if (idx >= 0) {
            val ui = w.snapshot.nodes[idx]
            return UiTreeEngine.isSafeSkipTarget(ui, density).also { ok ->
                if (ok) logDebug { "skip candidate: ${ui.summary()}" }
            }
        }
        return isSafeSkipTarget(node, density)
    }

    fun isSafeSkipTarget(node: AccessibilityNodeInfo, density: Float = density()): Boolean {
        if (!node.isVisibleToUser || !node.isEnabled) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val w = rect.width()
        val h = rect.height()
        if (w <= 0 || h <= 0 || !SkipPolicy.isSizeSane(w, h, density)) return false
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        val viewId = node.viewIdResourceName
        if (!SkipPolicy.isSkipCandidate(text, viewId, desc)) return false
        logDebug { "skip candidate: text=$text desc=$desc id=$viewId rect=[${rect.left},${rect.top},${rect.right},${rect.bottom}]" }
        return true
    }

    internal fun inspectPopupCloseButton(root: AccessibilityNodeInfo, windowText: String, screen: ScreenBounds?, density: Float = density()): PopupCloseSearch {
        val (window, snapshot) = captureWithText(root, windowText)
        val decision = UiTreeEngine.inspectPopupClose(snapshot, screen, density, POPUP_CLOSE_MAX_DP, window.budget::checkFast)
        return PopupCloseSearch(
            decision.targetIndex?.let { idx ->
                logPopupClose("approved", snapshot.nodes[idx])
                window.rawNodes[idx]
            },
            decision.rejections
        )
    }

    fun findPopupCloseCandidate(root: AccessibilityNodeInfo, density: Float = density()): AccessibilityNodeInfo? {
        val w = captureWindow(root)
        return UiTreeEngine.findPopupCloseCandidateIndex(w.snapshot, density, POPUP_CLOSE_MAX_DP, w.budget::checkFast)
            ?.let { w.rawNodes[it] }
    }

    internal fun popupCloseRejection(
        root: AccessibilityNodeInfo, node: AccessibilityNodeInfo, windowText: String, screen: ScreenBounds?, density: Float = density()
    ): PopupCloseRejection? {
        val (window, snapshot) = captureWithText(root, windowText)
        val idx = window.indexOf(node)
        if (idx < 0) return PopupCloseRejection.TARGET_UNAVAILABLE
        val rejection = UiTreeEngine.popupCloseRejection(snapshot, idx, screen, density, POPUP_CLOSE_MAX_DP, window.budget::checkFast)
        if (rejection == null || rejection == PopupCloseRejection.EVIDENCE_NOT_SCOPED) {
            logPopupClose(if (rejection == null) "approved" else "rejected-no-local-ad", snapshot.nodes[idx])
        }
        return rejection
    }

    fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val captured = findCapturedNode(node)
        if (captured != null) {
            return UiTreeEngine.clickableAncestorIndex(captured.first.snapshot, captured.second)
                ?.let { captured.first.rawNodes[it] }
        }
        val rect = Rect()
        val labelArea = areaOf(node, rect)
        return walkParents(parentOf(node), UiTreeEngine.MAX_CLICKABLE_ANCESTOR) { p ->
            if (p.isDangerous()) return null
            if (p.isClickable) return if (labelArea > 0L && areaOf(p, rect) in 1L..(labelArea * 4L)) p else null
            false
        }
    }

    fun hasDangerousAncestor(node: AccessibilityNodeInfo): Boolean {
        val captured = findCapturedNode(node)
        if (captured != null) {
            return UiTreeEngine.hasDangerousAncestor(captured.first.snapshot, captured.second)
        }
        return walkParents(node, UiTreeEngine.MAX_CLICKABLE_ANCESTOR + 1) { it.isDangerous() } != null
    }

    internal fun hasSplashAdEvidence(root: AccessibilityNodeInfo, skipNode: AccessibilityNodeInfo, screen: ScreenBounds?, density: Float = density()): Boolean {
        val w = captureWindow(root)
        val idx = w.indexOf(skipNode)
        if (idx < 0) return false
        return UiTreeEngine.hasSplashAdEvidence(w.snapshot, idx, screen, density, SPLASH_BADGE_MAX_DP, SPLASH_BADGE_GAP_DP, w.budget::checkFast)
    }

    internal fun findTarget(root: AccessibilityNodeInfo, conditions: MatchConditions, screen: ScreenBounds?, density: Float = density()) =
        findTargets(root, conditions, screen, density).firstOrNull()

    internal fun findTargets(root: AccessibilityNodeInfo, conditions: MatchConditions, screen: ScreenBounds?, density: Float = density()): List<AccessibilityNodeInfo> {
        val w = captureWindow(root)
        val indices = UiTreeEngine.findMatchingRuleTargetIndices(w.snapshot, conditions, screen, density, w.budget::checkFast)
        if (indices.isEmpty()) return emptyList()
        return ArrayList<AccessibilityNodeInfo>(indices.size).apply {
            for (i in indices.indices) add(w.rawNodes[indices[i]])
        }
    }

    internal fun isFullscreenHeight(rootHeight: Int, screenHeight: Int) = UiTreeEngine.isFullscreenHeight(rootHeight, screenHeight)

    private fun findCapturedNode(node: AccessibilityNodeInfo): Pair<CapturedWindow, Int>? {
        val windows = traversal.get()?.windows ?: return null
        for (w in windows.values) {
            val idx = w.indexOf(node)
            if (idx >= 0) return w to idx
        }
        return null
    }

    private inline fun walkParents(start: AccessibilityNodeInfo?, maxSteps: Int, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var cursor = start
        repeat(maxSteps) {
            val current = cursor ?: return null
            if (match(current)) return current
            cursor = parentOf(current)
        }
        return null
    }
    private fun parentOf(node: AccessibilityNodeInfo) = runCatching { node.parent }.getOrNull()
    private fun AccessibilityNodeInfo.isDangerous() =
        SkipPolicy.containsDangerousText(text?.toString()) ||
            SkipPolicy.containsDangerousText(contentDescription?.toString()) ||
            SkipPolicy.containsDangerousId(viewIdResourceName)
    private fun UiNode.summary() = "text=$text desc=$description id=$viewId rect=[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]"
    private fun logPopupClose(status: String, node: UiNode) =
        logDebug { "popup-close $status: text=\"${node.text.take(16)}\" desc=\"${node.description.take(16)}\" id=${node.viewId}" }
    private inline fun logDebug(message: () -> String) {
        if (!BuildConfig.DEBUG) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDiagnosticAt < DIAGNOSTIC_INTERVAL_MS) return
        lastDiagnosticAt = now
        android.util.Log.i("NodeFinder", message())
    }
    private fun areaOf(node: AccessibilityNodeInfo, rect: Rect): Long {
        node.getBoundsInScreen(rect)
        return rect.width().toLong() * rect.height().toLong()
    }
    private fun density() = android.content.res.Resources.getSystem().displayMetrics.density
}

internal fun cornerMatchesBounds(left: Int, top: Int, right: Int, bottom: Int, corner: String?, screen: ScreenBounds?) =
    UiTreeEngine.cornerMatchesBounds(left, top, right, bottom, corner, screen)
internal fun String.toRegexFromWildcard(): Regex? = UiTreeEngine.wildcardToRegex(this)
