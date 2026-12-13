package com.jingshu.adguard.data

import android.view.accessibility.AccessibilityEvent
import com.jingshu.adguard.data.model.ActionType
import com.jingshu.adguard.data.model.MatchConditions
import com.jingshu.adguard.data.model.PositionConstraint
import com.jingshu.adguard.data.model.Rule
import com.jingshu.adguard.data.model.RuleAction
import com.jingshu.adguard.data.model.RuleType
import com.jingshu.adguard.data.model.WindowEventTypes
import com.jingshu.adguard.data.seed.DefaultRules
import com.jingshu.adguard.util.DayWindow
import com.jingshu.adguard.util.MonotonicClock
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Pure-JVM microbenchmarks for data, storage, validation, and utility hot paths.
 *
 * Gated behind `-Djingshu.bench=true` so regular `:app:testDebugUnitTest` runs stay fast.
 */
class DataHotPathBenchmark {

    companion object {
        @Volatile
        private var blackhole: Long = 0L

        private val allocBean: Any? = runCatching {
            Class.forName("java.lang.management.ManagementFactory")
                .getMethod("getThreadMXBean")
                .invoke(null)
        }.getOrNull()
        private val allocMethod = runCatching {
            val iface = Class.forName("com.sun.management.ThreadMXBean")
            if (allocBean != null && iface.isInstance(allocBean)) {
                iface.getMethod("getCurrentThreadAllocatedBytes")
            } else {
                null
            }
        }.getOrNull()

        private fun threadAllocatedBytes(): Long {
            val bean = allocBean ?: return -1L
            val method = allocMethod ?: return -1L
            return runCatching { method.invoke(bean) as Long }.getOrDefault(-1L)
        }
    }

    private fun requireBenchEnabled() {
        assumeTrue("Run with -Djingshu.bench=true", System.getProperty("jingshu.bench") == "true")
    }

    private fun runBench(
        name: String,
        warmupRounds: Int = 5,
        measureRounds: Int = 21,
        opsPerRound: Int = 10_000,
        extra: String = "",
        block: (Int) -> Long
    ) {
        var acc = 0L
        repeat(warmupRounds) {
            for (i in 0 until opsPerRound) {
                acc += block(i)
            }
        }
        blackhole = acc

        val usPerOpSamples = DoubleArray(measureRounds)
        val allocSamples = DoubleArray(measureRounds)
        for (r in 0 until measureRounds) {
            val allocBefore = threadAllocatedBytes()
            val t0 = System.nanoTime()
            var roundAcc = 0L
            for (i in 0 until opsPerRound) {
                roundAcc += block(i)
            }
            val elapsedNs = System.nanoTime() - t0
            val allocAfter = threadAllocatedBytes()
            blackhole = roundAcc
            usPerOpSamples[r] = elapsedNs.toDouble() / 1_000.0 / opsPerRound
            allocSamples[r] = if (allocBefore >= 0L && allocAfter >= allocBefore) {
                (allocAfter - allocBefore).toDouble() / opsPerRound
            } else {
                -1.0
            }
        }

        usPerOpSamples.sort()
        allocSamples.sort()
        val medianUs = usPerOpSamples[measureRounds / 2]
        val p95Us = usPerOpSamples[((measureRounds - 1) * 0.95).toInt()]
        val opsPerSec = if (medianUs > 0.0) 1_000_000.0 / medianUs else Double.POSITIVE_INFINITY
        val medianAlloc = allocSamples[measureRounds / 2]
        val suffix = if (extra.isEmpty()) "" else "|$extra"
        println(
            String.format(
                Locale.US,
                "BENCH|%s|median_us=%.4f|p95_us=%.4f|ops_per_sec=%.1f|alloc_bytes_per_op=%.1f%s",
                name,
                medianUs,
                p95Us,
                opsPerSec,
                medianAlloc,
                suffix
            )
        )
        assertTrue(medianUs >= 0.0)
    }

    @Test
    fun benchDiagnosticStoreFormat() {
        requireBenchEnabled()
        val entries = arrayOf(
            DiagnosticStore.Entry(1_790_000_000_100L, "com.example.reader.app", "splash", DiagnosticReasons.NO_SKIP_SEMANTIC_NODE, 310L),
            DiagnosticStore.Entry(1_790_000_000_250L, "com.example.video.player", "popup", DiagnosticReasons.NO_AD_EVIDENCE_IN_WINDOW, 4_200L),
            DiagnosticStore.Entry(1_790_000_000_500L, "com.example.shop_lite", "action", DiagnosticReasons.SKIP_DISPATCHED, 780L),
            DiagnosticStore.Entry(1_790_000_000_900L, "com.example.dirty/../pkg\tbad", "outcome", DiagnosticReasons.TARGET_GONE, 1_450L)
        )
        runBench("data.diagnostic_format", warmupRounds = 6, measureRounds = 21, opsPerRound = 20_000) { i ->
            DiagnosticStore.format(entries[i and 3]).length.toLong()
        }
    }

    @Test
    fun benchDiagnosticStoreAppendBurstBaseline() {
        requireBenchEnabled()
        val tempDir = Files.createTempDirectory("jingshu-diag-bench").toFile()
        try {
            val targetFile = File(tempDir, "diagnostics.tsv")
            val tmpFile = File(tempDir, "diagnostics.tsv.new")
            val entries = Array(50) { idx ->
                DiagnosticStore.Entry(
                    timestampMs = 1_790_000_000_000L + idx * 100L,
                    appPackage = "com.example.app${idx and 7}",
                    scene = if (idx % 5 == 0) "action" else "splash",
                    reason = if (idx % 5 == 0) DiagnosticReasons.SKIP_DISPATCHED else DiagnosticReasons.NO_SKIP_SEMANTIC_NODE,
                    elapsedMs = (idx * 50).toLong()
                )
            }
            // Pre-populate 256-row ring buffer to reflect steady-state write amplification of current AtomicFile.finishWrite per entry.
            val seedRows = ArrayDeque<String>(256)
            for (k in 0 until 256) {
                DiagnosticStore.appendRow(seedRows, DiagnosticStore.format(entries[k % entries.size]), 256)
            }
            var totalSyncs = 0L
            runBench(
                name = "data.diagnostic_append_burst50_per_entry_fsync",
                warmupRounds = 2,
                measureRounds = 9,
                opsPerRound = 1,
                extra = "entries_per_burst=50|fsyncs_per_burst=50"
            ) { _ ->
                val rows = ArrayDeque(seedRows)
                var bytesWritten = 0L
                for (entry in entries) {
                    DiagnosticStore.appendRow(rows, DiagnosticStore.format(entry), 256)
                    val payload = rows.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
                    FileOutputStream(tmpFile).use { fos ->
                        fos.write(payload)
                        fos.flush()
                        fos.fd.sync()
                    }
                    Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    totalSyncs++
                    bytesWritten += payload.size
                }
                bytesWritten
            }
            assertTrue(totalSyncs > 0L)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun benchDiagnosticStoreEnqueueBurst50Batched() {
        requireBenchEnabled()
        val tempDir = Files.createTempDirectory("jingshu-diag-batched-bench").toFile()
        val benchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val targetFile = File(tempDir, "diagnostics.tsv")
            val entries = Array(50) { idx ->
                DiagnosticStore.Entry(
                    timestampMs = 1_790_000_000_000L + idx * 100L,
                    appPackage = "com.example.app${idx and 7}",
                    scene = "splash",
                    reason = DiagnosticReasons.NO_SKIP_SEMANTIC_NODE,
                    elapsedMs = (idx * 50).toLong()
                )
            }
            val seedLines = List(256) { k -> DiagnosticStore.format(entries[k % entries.size]) }
            targetFile.writeText(seedLines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            var writeCount = 0
            val countingStorage = object : DiagnosticStore.Storage {
                override fun readLines(): List<String> =
                    if (!targetFile.isFile) emptyList() else targetFile.readLines(Charsets.UTF_8)

                override fun writeLines(rows: List<String>) {
                    writeCount++
                    val tmp = File(tempDir, "diagnostics.tsv.new")
                    FileOutputStream(tmp).use { fos ->
                        val buffered = java.io.BufferedOutputStream(fos, 8_192)
                        for (i in 0 until rows.size) {
                            val row = rows[i]
                            for (j in 0 until row.length) buffered.write(row[j].code)
                            buffered.write('\n'.code)
                        }
                        buffered.flush()
                        fos.fd.sync()
                    }
                    Files.move(tmp.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            val store = DiagnosticStore(countingStorage, flushDelayMs = 60_000L, ioScope = benchScope)
            runBlocking { store.flush() }

            val writesBeforeMeasure = writeCount
            runBench(
                name = "data.diagnostic_enqueue_burst50_batched",
                warmupRounds = 2,
                measureRounds = 9,
                opsPerRound = 1,
                extra = "entries_per_burst=50|fsyncs_per_burst=1"
            ) { _ ->
                for (entry in entries) {
                    store.enqueue(entry)
                }
                runBlocking { store.flush() }
                targetFile.length()
            }
            assertEquals(writesBeforeMeasure + 11, writeCount)
        } finally {
            benchScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun benchDiagnosticStoreEnqueueCallerOnly() {
        requireBenchEnabled()
        val benchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val noOpStorage = object : DiagnosticStore.Storage {
                override fun readLines(): List<String> = emptyList()
                override fun writeLines(rows: List<String>) = Unit
            }
            val store = DiagnosticStore(noOpStorage, flushDelayMs = 60_000L, ioScope = benchScope)
            val entries = arrayOf(
                DiagnosticStore.Entry(1_790_000_000_100L, "com.example.reader.app", "splash", DiagnosticReasons.NO_SKIP_SEMANTIC_NODE, 310L),
                DiagnosticStore.Entry(1_790_000_000_250L, "com.example.video.player", "popup", DiagnosticReasons.NO_AD_EVIDENCE_IN_WINDOW, 4_200L)
            )
            runBench("data.diagnostic_enqueue_caller_only", warmupRounds = 6, measureRounds = 21, opsPerRound = 20_000) { i ->
                store.enqueue(entries[i and 1])
                1L
            }
        } finally {
            benchScope.cancel()
        }
    }

    @Test
    fun benchDayWindowOfSameDayAndShift() {
        requireBenchEnabled()
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val baseNow = 1_790_000_000_000L
        runBench("data.day_window_of_same_day", warmupRounds = 6, measureRounds = 21, opsPerRound = 10_000) { i ->
            val span = DayWindow.of(baseNow + (i and 1023) * 1_000L, tz)
            span.start xor span.end
        }
        val todayStart = DayWindow.of(baseNow, tz).start
        runBench("data.day_window_shift_days", warmupRounds = 6, measureRounds = 21, opsPerRound = 10_000) { i ->
            DayWindow.shiftDays(todayStart, -(i and 7), tz)
        }
    }

    @Test
    fun benchWindowEventTypesMatches() {
        requireBenchEnabled()
        val names = arrayOf(
            "TYPE_WINDOW_STATE_CHANGED",
            "TYPE_WINDOW_CONTENT_CHANGED",
            "TYPE_VIEW_SCROLLED",
            "TYPE_WINDOW_STATE_CHANGED"
        )
        val events = intArrayOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        )
        runBench("data.window_event_types_matches", warmupRounds = 6, measureRounds = 21, opsPerRound = 100_000) { i ->
            val idx = i and 3
            if (WindowEventTypes.matches(names[idx], events[idx])) 1L else 0L
        }
    }

    @Test
    fun benchRuleValidatorSanitizeAndSanitizeAll() {
        requireBenchEnabled()
        val sampleRules = List(100) { i ->
            when {
                i % 10 == 0 -> Rule(
                    ruleId = "bad_danger_$i",
                    appPackage = "com.example.app$i",
                    ruleType = RuleType.POPUP_AD,
                    matchConditions = MatchConditions(
                        windowEvent = "TYPE_WINDOW_STATE_CHANGED",
                        textPatterns = listOf("确认支付", "删除"),
                        idPatterns = listOf("com.example.app$i:id/btn_ok")
                    ),
                    action = RuleAction(ActionType.CLICK),
                    priority = 100 + i
                )
                i % 10 == 1 -> Rule(
                    ruleId = "bad_pkg_$i",
                    appPackage = "invalidpkg",
                    ruleType = RuleType.SPLASH_AD,
                    matchConditions = MatchConditions(textPatterns = listOf("跳过广告")),
                    action = RuleAction(ActionType.CLICK),
                    priority = 80 + i
                )
                else -> Rule(
                    ruleId = "valid_rule_$i",
                    appPackage = "com.example.vendor.app$i",
                    ruleType = if (i % 2 == 0) RuleType.SPLASH_AD else RuleType.POPUP_AD,
                    matchConditions = MatchConditions(
                        windowEvent = "TYPE_WINDOW_STATE_CHANGED",
                        textPatterns = listOf("跳过", "跳过广告", "Skip Ad", "关闭弹窗"),
                        idPatterns = listOf("com.example.vendor.app$i:id/iv_ad_skip", "com.example.vendor.app$i:id/btn_close"),
                        positionConstraint = PositionConstraint(areaMaxDp = 48, corner = "top_right"),
                        requiredWindowTexts = listOf("广告"),
                        excludedWindowTexts = listOf("设置页面")
                    ),
                    action = RuleAction(ActionType.CLICK, delayMs = 0L),
                    priority = 50 + (i % 40),
                    version = 2,
                    contributor = "bundled"
                )
            }
        }
        val singleValid = sampleRules[2]
        runBench("data.rule_validator_sanitize_single", warmupRounds = 6, measureRounds = 21, opsPerRound = 10_000) { _ ->
            if (RuleValidator.sanitize(singleValid) != null) 1L else 0L
        }
        runBench("data.rule_validator_sanitize_all_100", warmupRounds = 5, measureRounds = 21, opsPerRound = 200) { _ ->
            RuleValidator.sanitizeAll(sampleRules).size.toLong()
        }
    }

    @Test
    fun benchDefaultRulesGetDefaultRules() {
        requireBenchEnabled()
        runBench("data.default_rules_get", warmupRounds = 6, measureRounds = 21, opsPerRound = 50_000) { _ ->
            DefaultRules.getDefaultRules().size.toLong()
        }
    }

    @Test
    fun benchMonotonicClockNow() {
        requireBenchEnabled()
        val original = MonotonicClock.now
        var counter = 1_000L
        MonotonicClock.now = {
            counter += 1L
            counter
        }
        try {
            runBench("data.monotonic_clock_now", warmupRounds = 6, measureRounds = 21, opsPerRound = 100_000) { _ ->
                MonotonicClock.now()
            }
        } finally {
            MonotonicClock.now = original
        }
    }
}
