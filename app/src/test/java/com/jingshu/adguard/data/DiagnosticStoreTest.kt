package com.jingshu.adguard.data

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `format` 是诊断行落盘的唯一出口：主机侧脚本按制表符切分它，所以列的个数、顺序与
 * 白名单行为都是可被外部观察的契约。
 */
class DiagnosticStoreTest {

    private fun row(
        scene: String = "popup",
        reason: String = "no_ad_evidence_in_window",
        appPackage: String = "com.example.app",
        timestampMs: Long = 1_790_000_000_000,
        elapsedMs: Long = 500
    ): String = DiagnosticStore.format(
        DiagnosticStore.Entry(timestampMs, appPackage, scene, reason, elapsedMs)
    )

    @Test fun `every produced reason code survives serialization`() {
        for (reason in DiagnosticReasons.PRODUCED) {
            assertEquals(reason, row(reason = reason).split('\t')[3])
        }
    }

    @Test fun `unknown scene and reason fall back to other instead of being dropped`() {
        // 末尾空格不属于场景码表，未知值必须显式落成 other，而不是静默写进表外词。
        val unknown = row(scene = "splash ", reason = "not_a_reason").split('\t')
        assertEquals("other", unknown[2])
        assertEquals("other", unknown[3])
    }

    @Test fun `negative values are clamped so the host parser sees numbers`() {
        val fields = row(timestampMs = -1L, elapsedMs = -5L).split('\t')
        assertEquals("0", fields[0])
        assertEquals("0", fields[4])
    }

    @Test fun `fields cannot inject extra rows or columns`() {
        val line = row(appPackage = "com.example.app\t私密页面\n", scene = "splash\nother",
            reason = "no_ad_evidence\tsecret")
        assertEquals(5, line.split('\t').size)
        assertFalse(line.contains('\n'))
        assertFalse(line.contains("私密页面"))
        assertFalse(line.contains("secret"))
    }

    @Test fun `package names keep only token characters`() {
        val line = row(appPackage = "com.example.app/../evil")
        assertTrue(line.startsWith("1790000000000\tcom.example.app..evil\t"))
    }

    @Test fun `ring buffer preserves FIFO ordering within capacity`() {
        val rows = ArrayDeque<String>()
        for (i in 1..300) {
            DiagnosticStore.appendRow(rows, "row-$i", maxRecords = 256)
        }
        assertEquals(256, rows.size)
        assertEquals("row-45", rows.first())
        assertEquals("row-300", rows.last())
    }

    @Test fun `format truncates long package names after stripping illegal characters`() {
        val dirtyLong = "com.example." + "a/".repeat(130) + "tail"
        val expected = Regex("[^A-Za-z0-9_.-]").replace(dirtyLong, "").take(120)
        val fields = row(appPackage = dirtyLong).split('\t')
        assertEquals(expected, fields[1])
        assertEquals(120, fields[1].length)
    }

    @Test fun `enqueue coalesces burst into a single write and preserves existing rows`() = runBlocking {
        val tempDir = Files.createTempDirectory("jingshu-diag-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val file = File(tempDir, "diagnostics.tsv")
            val seed = List(10) { i -> row(appPackage = "com.seed.app$i", timestampMs = 1_000L + i) }
            file.writeText(seed.joinToString("\n", postfix = "\n"), Charsets.UTF_8)

            val writes = AtomicInteger(0)
            val delegate = object : DiagnosticStore.Storage {
                override fun readLines(): List<String> = file.readLines(Charsets.UTF_8)
                override fun writeLines(rows: List<String>) {
                    writes.incrementAndGet()
                    file.writeText(rows.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
                }
            }
            val store = DiagnosticStore(delegate, flushDelayMs = 60_000L, ioScope = scope)
            for (i in 0 until 50) {
                store.enqueue(
                    DiagnosticStore.Entry(
                        timestampMs = 2_000L + i,
                        appPackage = "com.burst.app$i",
                        scene = "splash",
                        reason = DiagnosticReasons.NO_SKIP_SEMANTIC_NODE,
                        elapsedMs = i.toLong()
                    )
                )
            }
            store.flush()
            assertEquals(1, writes.get())
            val persisted = file.readLines(Charsets.UTF_8)
            assertEquals(60, persisted.size)
            assertTrue(persisted.first().contains("com.seed.app0"))
            assertTrue(persisted.last().contains("com.burst.app49"))
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test fun `action scene triggers immediate async flush without waiting for debounce`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val flushed = CountDownLatch(1)
            val writtenRows = AtomicReference<List<String>>(emptyList())
            val storage = object : DiagnosticStore.Storage {
                override fun readLines(): List<String> = emptyList()
                override fun writeLines(rows: List<String>) {
                    writtenRows.set(rows)
                    flushed.countDown()
                }
            }
            val store = DiagnosticStore(storage, flushDelayMs = 60_000L, ioScope = scope)
            store.enqueue(
                DiagnosticStore.Entry(1_000L, "com.example.app", "splash", DiagnosticReasons.NO_SKIP_SEMANTIC_NODE, 10L)
            )
            store.enqueue(
                DiagnosticStore.Entry(1_100L, "com.example.app", "action", DiagnosticReasons.SKIP_DISPATCHED, 110L)
            )
            assertTrue("action scene must flush immediately", flushed.await(3, TimeUnit.SECONDS))
            val persisted = writtenRows.get()
            assertEquals(2, persisted.size)
            assertTrue(persisted.last().contains(DiagnosticReasons.SKIP_DISPATCHED))
        } finally {
            scope.cancel()
        }
    }

    @Test fun `forFile append persists durably and caps ring buffer at 256`() = runBlocking {
        val tempDir = Files.createTempDirectory("jingshu-diag-file").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val file = File(tempDir, "diagnostics.tsv")
            val store = DiagnosticStore.forFile(file, flushDelayMs = 60_000L, ioScope = scope)
            for (i in 1..260) {
                store.enqueue(
                    DiagnosticStore.Entry(i.toLong(), "com.example.a$i", "popup", DiagnosticReasons.NO_AD_EVIDENCE_IN_WINDOW, 5L)
                )
            }
            store.append(
                DiagnosticStore.Entry(261L, "com.example.a261", "outcome", DiagnosticReasons.TARGET_GONE, 15L)
            )
            val lines = file.readLines(Charsets.UTF_8)
            assertEquals(256, lines.size)
            assertTrue(lines.first().startsWith("6\tcom.example.a6\t"))
            assertTrue(lines.last().startsWith("261\tcom.example.a261\toutcome\t"))
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test fun `concurrent appends all become durable`() = runBlocking {
        val tempDir = Files.createTempDirectory("jingshu-diag-conc").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val file = File(tempDir, "diagnostics.tsv")
            val store = DiagnosticStore.forFile(file, flushDelayMs = 60_000L, ioScope = scope)
            val jobs = List(16) { idx ->
                launch(Dispatchers.IO) {
                    store.append(
                        DiagnosticStore.Entry(
                            100L + idx,
                            "com.conc.app$idx",
                            "splash",
                            DiagnosticReasons.NO_SKIP_SEMANTIC_NODE,
                            idx.toLong()
                        )
                    )
                }
            }
            jobs.forEach { it.join() }
            assertEquals(16, file.readLines(Charsets.UTF_8).size)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
