package com.jingshu.adguard.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeTraversalBudgetTest {
    private data class Node(
        val text: String = "", val children: List<Node> = emptyList(),
        val visible: Boolean = true, val enabled: Boolean = true, val clickable: Boolean = false,
        val description: String = ""
    )
    private val reader = object : NodeTreeReader<Node> {
        override fun childCount(node: Node) = node.children.size
        override fun child(node: Node, index: Int) = node.children[index]
        override fun text(node: Node) = node.text
        override fun description(node: Node): CharSequence = node.description
    }
    private fun budget(nodes: Int = 100, chars: Int = 1_000) =
        NodeTraversalBudget(maxNodes = nodes, maxTextChars = chars, nowNanos = { 0L })

    @Test fun `wide tree fails before a partial snapshot can authorize a target`() {
        val root = Node(children = List(100) { Node(if (it == 0) "关闭" else "立即下载") })
        assertThrows(NodeTraversalLimit::class.java) { captureNodeTree(root, reader, budget(nodes = 20)) }
    }

    @Test fun `text budget counts descriptions and does not truncate danger evidence`() {
        val root = Node(children = listOf(Node("关闭"), Node(description = "a".repeat(1_000) + "立即下载")))
        assertThrows(NodeTraversalLimit::class.java) { captureNodeTree(root, reader, budget(chars = 100)) }
    }

    @Test fun `time limit stays exhausted even if a later check is cheap`() {
        var time = 0L
        val budget = NodeTraversalBudget(maxNanos = 100L, nowNanos = { time })
        budget.check()
        time = 100L
        assertThrows(NodeTraversalLimit::class.java) { budget.check() }
        time = 0L
        assertThrows(NodeTraversalLimit::class.java) { budget.check() }
    }

    @Test fun `deep sibling cannot hide a shallow target or unseen danger evidence`() {
        var deep = Node("立即下载")
        repeat(60) { deep = Node(children = listOf(deep)) }
        val root = Node(children = listOf(Node("关闭"), deep))
        val snapshot = captureNodeTree(root, reader, budget())
        assertEquals(63, snapshot.size)
        assertTrue(snapshot.any { it.text == "关闭" })
        assertTrue(snapshot.any { it.text == "立即下载" })
    }

    @Test fun `extreme depth stays bounded by node count without recursion`() {
        var root = Node()
        repeat(2_500) { root = Node(children = listOf(root)) }
        val error = assertThrows(NodeTraversalLimit::class.java) {
            captureNodeTree(root, reader, budget(nodes = 2_000, chars = 10_000))
        }
        assertEquals(NodeTraversalFailure.NODES, error.reason)
        assertEquals(2_000, error.stats.nodes)
        assertEquals(2_000, error.stats.maxDepth)
    }

    @Test fun `routing time is separate from tree time and both are measured`() {
        var time = 0L
        val budget = NodeTraversalBudget(maxNanos = 150_000_000, nowNanos = { time },
            context = NodeTraversalContext("event", "com.example.app"))
        time = 500_000_000L // Slow setup before any tree access must not discard a complete small tree.
        captureNodeTree(Node("取消"), reader, budget)
        time += 150_000_000L
        val error = assertThrows(NodeTraversalLimit::class.java) { budget.check() }
        assertEquals(150L, error.stats.elapsedMs)
        assertEquals(650L, error.stats.callbackElapsedMs)
        assertEquals("event", error.context.scene)
    }

    @Test fun `missing reported child is sticky and never returns a partial snapshot`() {
        val unavailable = object : NodeTreeReader<Node> by reader {
            override fun child(node: Node, index: Int): Node? = null
        }
        val shared = budget()
        shared.window("com.example.app", 42)
        val error = assertThrows(NodeTraversalLimit::class.java) {
            captureNodeTree(Node(children = listOf(Node("关闭"))), unavailable, shared)
        }
        assertEquals(NodeTraversalFailure.MISSING_CHILD, error.reason)
        assertEquals("com.example.app", error.context.windowPackage)
        assertEquals(42, error.context.windowId)
        assertSame(error, assertThrows(NodeTraversalLimit::class.java) { shared.check() })
    }

    @Test fun `node access exception has structured attribution without node contents`() {
        val unavailable = object : NodeTreeReader<Node> by reader {
            override fun childCount(node: Node): Int = throw IllegalStateException("private window contents")
        }
        val error = assertThrows(NodeTraversalLimit::class.java) {
            captureNodeTree(Node(), unavailable, budget())
        }
        assertEquals(NodeTraversalFailure.ACCESS, error.reason)
        assertTrue(!error.message.orEmpty().contains("private window contents"))
    }

    @Test fun `budget is shared across multiple windows`() {
        val budget = budget(nodes = 3)
        captureNodeTree(Node(children = listOf(Node())), reader, budget)
        assertThrows(NodeTraversalLimit::class.java) {
            captureNodeTree(Node(children = listOf(Node())), reader, budget)
        }
    }

    @Test fun `missing child detail locates the failing parent without node text`() {
        val detail = failedChildDetail(
            "com.example.app:id/list", "androidx.recyclerview.widget.RecyclerView", 3, 12, 27
        )
        assertEquals(
            "failedParent=androidx.recyclerview.widget.RecyclerView#com.example.app:id/list " +
                "failedChildIndex=3 failedChildCount=12 failedDepth=27",
            detail
        )
        val error = assertThrows(NodeTraversalLimit::class.java) {
            budget().fail(NodeTraversalFailure.MISSING_CHILD, detail = detail)
        }
        assertEquals(detail, error.detail)
        assertTrue(error.message.orEmpty().endsWith(detail))
    }

    @Test fun `failed child detail falls back from class and id to unknown`() {
        assertTrue(failedChildDetail(null, "android.webkit.WebView", 0, 2, 5).startsWith("failedParent=android.webkit.WebView "))
        assertTrue(failedChildDetail("com.example.app:id/x", null, 0, 2, 5).startsWith("failedParent=com.example.app:id/x "))
        assertTrue(failedChildDetail(null, null, 0, 2, 5).startsWith("failedParent=unknown "))
    }
}
