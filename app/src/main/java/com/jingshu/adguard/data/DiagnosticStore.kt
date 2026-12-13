package com.jingshu.adguard.data

import android.content.Context
import android.util.AtomicFile
import com.jingshu.adguard.util.runCatchingCancellable
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 只写不读的结构化诊断日志（不记录窗口文本或节点内容）。 */
class DiagnosticStore internal constructor(
    private val storage: Storage,
    private val flushDelayMs: Long = DEFAULT_FLUSH_DELAY_MS,
    private val ioScope: CoroutineScope = defaultIoScope
) {
    constructor(context: Context) : this(
        storage = AtomicFileStorage(
            AtomicFile(File((context.applicationContext ?: context).filesDir, "diagnostics.tsv"))
        )
    )

    internal interface Storage {
        fun readLines(): List<String>
        fun writeLines(rows: List<String>)
    }

    data class Entry(
        val timestampMs: Long,
        val appPackage: String,
        val scene: String,
        val reason: String,
        val elapsedMs: Long
    )

    private val bufferLock = Any()
    private val ioMutex = Mutex()
    private val rows = ArrayDeque<String>(MAX_RECORDS)
    private var loadedFromDisk = false
    private var dirtyGeneration = 0L
    private var flushedGeneration = 0L
    private var flushState = STATE_IDLE
    private var scheduledFlushJob: Job? = null

    /** 非阻塞写入内存环形缓冲区，常规场景合并延迟落盘，动作/结果场景立即触发异步落盘。 */
    fun enqueue(entry: Entry) {
        enqueueInternal(entry, triggerSchedule = true)
    }

    /** 兼容阻塞式写入接口：写入缓冲区并等待该批次落盘（并发调用自动合并刷盘）。 */
    suspend fun append(entry: Entry) {
        val targetGen = enqueueInternal(entry, triggerSchedule = false)
        withContext(Dispatchers.IO) {
            flushInternal(targetGen)
        }
    }

    /** 等待当前所有已入队的诊断记录全部落盘。 */
    suspend fun flush() {
        val targetGen = synchronized(bufferLock) { dirtyGeneration }
        if (targetGen == 0L) return
        withContext(Dispatchers.IO) {
            flushInternal(targetGen)
        }
    }

    /** 立即在后台触发一次异步刷盘（用于服务解绑/销毁前尽快落盘）。 */
    fun flushAsync() {
        synchronized(bufferLock) {
            if (dirtyGeneration > flushedGeneration) {
                scheduleFlushLocked(immediate = true)
            }
        }
    }

    private fun enqueueInternal(entry: Entry, triggerSchedule: Boolean): Long {
        val formatted = format(entry)
        synchronized(bufferLock) {
            appendRow(rows, formatted, MAX_RECORDS)
            val gen = ++dirtyGeneration
            if (triggerSchedule) {
                val immediate = entry.scene == SCENE_ACTION || entry.scene == SCENE_OUTCOME
                scheduleFlushLocked(immediate)
            }
            return gen
        }
    }

    private fun scheduleFlushLocked(immediate: Boolean) {
        if (dirtyGeneration <= flushedGeneration) return
        when (flushState) {
            STATE_RUNNING -> return
            STATE_DELAYING -> {
                if (!immediate) return
                scheduledFlushJob?.cancel()
            }
        }
        val delayMs = if (immediate || flushDelayMs <= 0L) 0L else flushDelayMs
        flushState = if (delayMs > 0L) STATE_DELAYING else STATE_RUNNING
        scheduledFlushJob = ioScope.launch {
            val myJob = currentCoroutineContext()[Job]
            if (delayMs > 0L) {
                delay(delayMs)
                val shouldProceed = synchronized(bufferLock) {
                    if (scheduledFlushJob !== myJob) {
                        false
                    } else {
                        flushState = STATE_RUNNING
                        true
                    }
                }
                if (!shouldProceed) return@launch
            }
            try {
                runCatchingCancellable { flushInternal(Long.MAX_VALUE) }
            } finally {
                synchronized(bufferLock) {
                    if (scheduledFlushJob === myJob) {
                        scheduledFlushJob = null
                        flushState = STATE_IDLE
                        if (dirtyGeneration > flushedGeneration) {
                            scheduleFlushLocked(immediate = false)
                        }
                    }
                }
            }
        }
    }

    private suspend fun flushInternal(targetGen: Long) {
        ioMutex.withLock {
            while (true) {
                val needsLoad = synchronized(bufferLock) { !loadedFromDisk }
                if (needsLoad) {
                    val existing = runCatching { storage.readLines() }.getOrDefault(emptyList())
                    synchronized(bufferLock) {
                        if (!loadedFromDisk) {
                            if (rows.size < MAX_RECORDS && existing.isNotEmpty()) {
                                var remaining = MAX_RECORDS - rows.size
                                for (i in existing.lastIndex downTo 0) {
                                    if (remaining <= 0) break
                                    val line = existing[i]
                                    if (line.isNotBlank()) {
                                        rows.addFirst(line)
                                        remaining--
                                    }
                                }
                            }
                            loadedFromDisk = true
                        }
                    }
                }

                var snapGen = 0L
                val snapshot: ArrayList<String>? = synchronized(bufferLock) {
                    val done = if (targetGen == Long.MAX_VALUE) {
                        flushedGeneration >= dirtyGeneration
                    } else {
                        flushedGeneration >= targetGen
                    }
                    if (done) {
                        null
                    } else {
                        snapGen = dirtyGeneration
                        ArrayList<String>(rows.size).apply { addAll(rows) }
                    }
                }
                if (snapshot == null) return

                storage.writeLines(snapshot)

                val finished = synchronized(bufferLock) {
                    if (snapGen > flushedGeneration) {
                        flushedGeneration = snapGen
                    }
                    if (targetGen == Long.MAX_VALUE) {
                        flushedGeneration >= dirtyGeneration
                    } else {
                        flushedGeneration >= targetGen
                    }
                }
                if (finished) return
            }
        }
    }

    private class AtomicFileStorage(private val file: AtomicFile) : Storage {
        override fun readLines(): List<String> =
            file.openRead().bufferedReader(Charsets.UTF_8).use { it.readLines() }

        override fun writeLines(rows: List<String>) {
            val stream = file.startWrite()
            try {
                writeUtf8Rows(stream, rows)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    private class JvmAtomicFileStorage(private val targetFile: File) : Storage {
        override fun readLines(): List<String> =
            if (!targetFile.isFile) emptyList() else targetFile.readLines(Charsets.UTF_8)

        override fun writeLines(rows: List<String>) {
            val parent = targetFile.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmpFile = File(targetFile.parentFile, "${targetFile.name}.new")
            FileOutputStream(tmpFile).use { fos ->
                writeUtf8Rows(fos, rows)
                fos.flush()
                fos.fd.sync()
            }
            Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val MAX_RECORDS = 256
        private const val MAX_PACKAGE_CHARS = 120
        private const val DEFAULT_FLUSH_DELAY_MS = 500L
        private const val SCENE_ACTION = "action"
        private const val SCENE_OUTCOME = "outcome"
        private const val STATE_IDLE = 0
        private const val STATE_DELAYING = 1
        private const val STATE_RUNNING = 2
        private val defaultIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun forFile(
            file: File,
            flushDelayMs: Long = DEFAULT_FLUSH_DELAY_MS,
            ioScope: CoroutineScope = defaultIoScope
        ): DiagnosticStore = DiagnosticStore(JvmAtomicFileStorage(file), flushDelayMs, ioScope)

        internal fun appendRow(rows: ArrayDeque<String>, row: String, maxRecords: Int = MAX_RECORDS) {
            while (rows.size >= maxRecords) rows.removeFirst()
            rows.addLast(row)
        }

        internal fun format(entry: Entry): String {
            val pkg = entry.appPackage
            val scene = if (entry.scene in DiagnosticReasons.SCENES) entry.scene else "other"
            val reason = if (entry.reason in DiagnosticReasons.ALL) entry.reason else "other"
            val pkgCap = if (pkg.length < MAX_PACKAGE_CHARS) pkg.length else MAX_PACKAGE_CHARS
            val sb = StringBuilder(pkgCap + scene.length + reason.length + 36)
            sb.append(entry.timestampMs.coerceAtLeast(0L))
            sb.append('\t')
            appendSanitizedPackage(sb, pkg)
            sb.append('\t')
            sb.append(scene)
            sb.append('\t')
            sb.append(reason)
            sb.append('\t')
            sb.append(entry.elapsedMs.coerceAtLeast(0L))
            return sb.toString()
        }

        private fun appendSanitizedPackage(sb: StringBuilder, pkg: String) {
            val len = pkg.length
            var allValid = true
            val fastLimit = if (len < MAX_PACKAGE_CHARS) len else MAX_PACKAGE_CHARS
            for (i in 0 until fastLimit) {
                if (!isTokenChar(pkg[i])) {
                    allValid = false
                    break
                }
            }
            if (allValid) {
                sb.append(pkg, 0, fastLimit)
                return
            }
            var written = 0
            for (i in 0 until len) {
                val c = pkg[i]
                if (isTokenChar(c)) {
                    sb.append(c)
                    if (++written >= MAX_PACKAGE_CHARS) break
                }
            }
        }

        private fun isTokenChar(c: Char): Boolean =
            (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '.' || c == '_' || c == '-'

        private fun writeUtf8Rows(out: OutputStream, rows: List<String>) {
            val buffered = BufferedOutputStream(out, 8_192)
            val chunk = ByteArray(256)
            for (i in 0 until rows.size) {
                val row = rows[i]
                val len = row.length
                var pos = 0
                var nonAsciiAt = -1
                for (j in 0 until len) {
                    val code = row[j].code
                    if (code >= 0x80) {
                        nonAsciiAt = j
                        break
                    }
                    if (pos == chunk.size) {
                        buffered.write(chunk, 0, pos)
                        pos = 0
                    }
                    chunk[pos++] = code.toByte()
                }
                if (nonAsciiAt < 0) {
                    if (pos == chunk.size) {
                        buffered.write(chunk, 0, pos)
                        pos = 0
                    }
                    chunk[pos++] = '\n'.code.toByte()
                    buffered.write(chunk, 0, pos)
                } else {
                    if (pos > 0) buffered.write(chunk, 0, pos)
                    buffered.write(row.substring(nonAsciiAt).toByteArray(Charsets.UTF_8))
                    buffered.write('\n'.code)
                }
            }
            buffered.flush()
        }
    }
}
