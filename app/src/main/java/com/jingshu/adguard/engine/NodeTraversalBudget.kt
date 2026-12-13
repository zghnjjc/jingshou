package com.jingshu.adguard.engine

import com.jingshu.adguard.data.DiagnosticReasons

internal data class NodeTraversalContext(
    val scene: String = "node-search", val eventPackage: String? = null, val windowPackage: String? = null, val windowId: Int? = null
)
internal enum class NodeTraversalFailure(val reasonCode: String) {
    TIME(DiagnosticReasons.TREE_INCOMPLETE_TIME), NODES(DiagnosticReasons.TREE_INCOMPLETE_NODES),
    TEXT(DiagnosticReasons.TREE_INCOMPLETE_TEXT), MISSING_CHILD(DiagnosticReasons.TREE_INCOMPLETE_CHILD),
    ACCESS(DiagnosticReasons.TREE_INCOMPLETE_ACCESS)
}
internal data class NodeTraversalStats(val nodes: Int, val textChars: Int, val maxDepth: Int, val elapsedMs: Long, val callbackElapsedMs: Long)

/** A failure invalidates the entire snapshot: an unvisited danger node cannot authorize a tap. */
internal class NodeTraversalLimit(
    val reason: NodeTraversalFailure, val stats: NodeTraversalStats, val context: NodeTraversalContext,
    cause: Exception? = null, val detail: String? = null
) : RuntimeException(
    "reason=${reason.reasonCode} pkg=${context.windowPackage ?: context.eventPackage ?: "unknown"} " +
        "eventPkg=${context.eventPackage ?: "unknown"} scene=${context.scene} window=${context.windowId} " +
        "nodes=${stats.nodes} chars=${stats.textChars} depth=${stats.maxDepth} elapsedMs=${stats.elapsedMs} " +
        "callbackElapsedMs=${stats.callbackElapsedMs}" + (detail?.let { " $it" } ?: ""),
    cause
)

/** Locates a failed child read without node text: parent identity, child index and the parent's reported count. */
internal fun failedChildDetail(
    parentViewId: String?, parentClass: String?, childIndex: Int, childCount: Int, depth: Int
): String {
    val parent = when {
        parentClass != null && parentViewId != null -> "$parentClass#$parentViewId"
        parentClass != null -> parentClass
        parentViewId != null -> parentViewId
        else -> "unknown"
    }
    return "failedParent=$parent failedChildIndex=$childIndex failedChildCount=$childCount failedDepth=$depth"
}

private val DEFAULT_NANO_CLOCK: () -> Long = System::nanoTime

internal class NodeTraversalBudget(
    private val maxNodes: Int = 2_000,
    private val maxTextChars: Int = 32_768,
    private val maxNanos: Long = 150_000_000L,
    private val nowNanos: () -> Long = DEFAULT_NANO_CLOCK,
    context: NodeTraversalContext = NodeTraversalContext()
) {
    private val useSystemClock = (nowNanos === DEFAULT_NANO_CLOCK || nowNanos == DEFAULT_NANO_CLOCK)
    private val callbackStartedAt = readClock()
    private var startedAt = Long.MIN_VALUE
    private var fastCheckCounter = 0
    private var nodes = 0
    private var textChars = 0
    private var maxDepth = 0
    private var failure: NodeTraversalLimit? = null
    var context: NodeTraversalContext = context
        private set

    private fun readClock(): Long = if (useSystemClock) System.nanoTime() else nowNanos()

    fun window(packageName: String?, windowId: Int) {
        if (context.windowPackage == packageName && context.windowId == windowId) return
        context = context.copy(windowPackage = packageName, windowId = windowId)
    }

    fun check() {
        failure?.let { throw it }
        val now = readClock()
        val start = startedAt
        if (start == Long.MIN_VALUE) {
            startedAt = now
        } else if (now - start >= maxNanos) {
            fail(NodeTraversalFailure.TIME)
        }
    }

    fun checkFast() {
        failure?.let { throw it }
        if (!useSystemClock || startedAt == Long.MIN_VALUE || (fastCheckCounter++ and 15) == 0) {
            check()
        }
    }

    fun visit(depth: Int) {
        checkFast()
        if (depth > maxDepth) maxDepth = depth
        if (nodes >= maxNodes) fail(NodeTraversalFailure.NODES)
        nodes++
    }

    fun text(length: Int) {
        checkFast()
        if (length > maxTextChars - textChars) fail(NodeTraversalFailure.TEXT)
        textChars += length
    }

    fun fail(reason: NodeTraversalFailure, cause: Exception? = null, detail: String? = null): Nothing {
        failure?.let { throw it }
        val now = readClock()
        val start = if (startedAt == Long.MIN_VALUE) now else startedAt
        val stats = NodeTraversalStats(nodes, textChars, maxDepth, (now - start) / 1_000_000, (now - callbackStartedAt) / 1_000_000)
        throw NodeTraversalLimit(reason, stats, context, cause, detail).also { failure = it }
    }
}

internal interface NodeTreeReader<T> {
    fun childCount(node: T): Int
    fun child(node: T, index: Int): T?
    fun text(node: T): CharSequence?
    fun description(node: T): CharSequence?
}

internal data class NodeTreeEntry<T>(val node: T, val text: String, val description: String, val parent: T? = null, val parentIndex: Int = -1)

internal fun <T> captureNodeTree(root: T, reader: NodeTreeReader<T>, budget: NodeTraversalBudget): List<NodeTreeEntry<T>> {
    val entries = ArrayList<NodeTreeEntry<T>>(128)
    var capacity = 32
    var nodeStack = arrayOfNulls<Any>(capacity)
    var indexStack = IntArray(capacity)
    var depthStack = IntArray(capacity)
    var childCountStack = IntArray(capacity)
    var childCursorStack = IntArray(capacity)
    var top = -1

    fun enter(node: T, depth: Int, parent: T?, parentIndex: Int) {
        budget.visit(depth)
        val text: CharSequence?
        val desc: CharSequence?
        val children: Int
        try {
            text = reader.text(node)
            desc = reader.description(node)
        } catch (e: NodeTraversalLimit) {
            throw e
        } catch (e: Exception) {
            budget.fail(NodeTraversalFailure.ACCESS, e)
        }
        budget.text((text?.length ?: 0) + (desc?.length ?: 0) + 2)
        val textStr = if (text == null) "" else if (text is String) text else text.toString()
        val descStr = if (desc == null) "" else if (desc is String) desc else desc.toString()
        val index = entries.size
        entries.add(NodeTreeEntry(node, textStr, descStr, parent, parentIndex))
        children = try {
            reader.childCount(node)
        } catch (e: NodeTraversalLimit) {
            throw e
        } catch (e: Exception) {
            budget.fail(NodeTraversalFailure.ACCESS, e)
        }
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

    enter(root, 0, null, -1)
    while (top >= 0) {
        val cursor = childCursorStack[top]
        if (cursor >= childCountStack[top]) {
            nodeStack[top] = null
            top--
        } else {
            budget.checkFast()
            @Suppress("UNCHECKED_CAST")
            val parentNode = nodeStack[top] as T
            val parentIdx = indexStack[top]
            val childDepth = depthStack[top] + 1
            childCursorStack[top] = cursor + 1
            val child = try {
                reader.child(parentNode, cursor)
            } catch (e: NodeTraversalLimit) {
                throw e
            } catch (e: Exception) {
                budget.fail(NodeTraversalFailure.ACCESS, e)
            } ?: budget.fail(NodeTraversalFailure.MISSING_CHILD)
            enter(child, childDepth, parentNode, parentIdx)
        }
    }
    budget.check()
    return entries
}
