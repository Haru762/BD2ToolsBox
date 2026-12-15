package com.bd2toolsbox.core.log

import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class LogLevel(val shortCode: Char) {
    DEBUG('D'),
    INFO('I'),
    WARN('W'),
    ERROR('E'),
}

interface LogSink {
    fun emit(
        timestampMs: Long,
        level: LogLevel,
        tag: String,
        traceId: String?,
        threadName: String,
        message: String,
        throwableText: String?,
    )

    fun flush() {}
}

/**
 * 纯 Kotlin 诊断隐私脱敏器：
 * - 游戏昵称打码（防止玩家分享日志时暴露游戏角色名）
 * - URL 中的敏感查询参数（token / key / auth / sig / password）打码
 */
object LogRedactor {
    private val sensitiveQueryRegex = Regex(
        """([?&](?:token|access_token|key|api_key|auth|signature|sig|password|secret)=)([^&\s]+)""",
        RegexOption.IGNORE_CASE,
    )

    fun maskNickname(nickname: String?): String {
        val clean = nickname?.trim().orEmpty()
        if (clean.isEmpty()) return "<empty>"
        if (clean.length == 1) return "*"
        if (clean.length == 2) return "${clean.first()}*"
        val head = clean.take(if (clean.length >= 5) 2 else 1)
        val tail = clean.takeLast(1)
        return "$head***$tail(len=${clean.length})"
    }

    fun sanitizeText(raw: String): String =
        sensitiveQueryRegex.replace(raw) { "${it.groupValues[1]}<redacted>" }
}

/**
 * 跨全层（core / data / feature / ui）可用的零 Android SDK 依赖日志门面。
 *
 * - JVM 单测默认无外部 sink（也可挂载内存 sink 断言日志内容），不会触发 mockable android.jar Stub! 异常；
 * - Android 进程启动时由 [AndroidLogBootstrap] 注入 Logcat + 本地双缓冲滚动文件 sink；
 * - 支持线程级 [withTrace] 透传批次/任务追踪号，串起批量并发转换与 Python 调用。
 */
object AppLog {
    private val currentTrace = ThreadLocal<String?>()

    @Volatile
    private var sinks: List<LogSink> = emptyList()

    fun installSinks(newSinks: List<LogSink>) {
        sinks = newSinks.toList()
    }

    fun addSink(sink: LogSink) {
        synchronized(this) {
            if (sink !in sinks) {
                sinks = sinks + sink
            }
        }
    }

    fun clearSinksForTest() {
        sinks = emptyList()
        currentTrace.remove()
    }

    fun newTraceId(prefix: String = "op"): String {
        val shortHex = UUID.randomUUID().toString().replace("-", "").take(6)
        return "$prefix#$shortHex"
    }

    fun activeTraceId(): String? = currentTrace.get()

    inline fun <T> withTrace(traceId: String?, block: () -> T): T {
        val previous = activeTraceId()
        val combined = when {
            traceId.isNullOrBlank() -> previous
            previous.isNullOrBlank() -> traceId
            previous.contains(traceId) -> previous
            else -> "$previous|$traceId"
        }
        setActiveTraceId(combined)
        return try {
            block()
        } finally {
            setActiveTraceId(previous)
        }
    }

    @PublishedApi
    internal fun setActiveTraceId(traceId: String?) {
        if (traceId == null) currentTrace.remove() else currentTrace.set(traceId)
    }

    fun d(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        traceId: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) = log(LogLevel.DEBUG, tag, message, throwable, traceId, fields)

    fun i(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        traceId: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) = log(LogLevel.INFO, tag, message, throwable, traceId, fields)

    fun w(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        traceId: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) = log(LogLevel.WARN, tag, message, throwable, traceId, fields)

    fun e(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        traceId: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) = log(LogLevel.ERROR, tag, message, throwable, traceId, fields)

    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        traceId: String? = null,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        val activeSinks = sinks
        if (activeSinks.isEmpty()) return

        val now = System.currentTimeMillis()
        val resolvedTrace = combineTrace(currentTrace.get(), traceId)
        val formattedFields = if (fields.isEmpty()) {
            ""
        } else {
            buildString {
                append(" {")
                var first = true
                for ((k, v) in fields) {
                    if (!first) append(", ")
                    first = false
                    append(k).append('=').append(formatFieldValue(v))
                }
                append('}')
            }
        }
        val cleanMessage = LogRedactor.sanitizeText(message + formattedFields)
        val throwableText = throwable?.let { LogRedactor.sanitizeText(renderStackTrace(it)) }
        val threadName = Thread.currentThread().name

        for (sink in activeSinks) {
            runCatching {
                sink.emit(now, level, tag, resolvedTrace, threadName, cleanMessage, throwableText)
            }
        }
    }

    fun flush() {
        for (sink in sinks) {
            runCatching { sink.flush() }
        }
    }

    fun renderStackTrace(throwable: Throwable): String {
        val sw = StringWriter(1024)
        PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
        return sw.toString().trimEnd()
    }

    private fun combineTrace(ambient: String?, explicit: String?): String? = when {
        explicit.isNullOrBlank() -> ambient
        ambient.isNullOrBlank() -> explicit
        ambient.contains(explicit) -> ambient
        else -> "$ambient|$explicit"
    }

    private fun formatFieldValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> if (value.any { it.isWhitespace() || it == ',' || it == '}' }) "\"$value\"" else value
        else -> value.toString()
    }
}

/**
 * 双缓冲本地滚动日志文件存储器（纯 java.io，可在 JVM 上直接单测）。
 *
 * - 主文件 `bd2_app.log` 达到 [maxBytesPerFile]（默认 1.5 MiB）时原子滚动至 `bd2_app.prev.log`，
 *   总空间严格封顶在 3 MiB 以内；
 * - 常规日志走单后台守护队列微批写入，避免主线程/高频扫描卡顿；
 * - `ERROR` 级别日志与 [recordFatalCrash] 同步落盘并 `fd.sync()`，确保闪退瞬间不丢死前现场。
 */
class RollingFileLogStore(
    private val logDir: File,
    private val maxBytesPerFile: Long = 1_536_000L,
    private val maxCrashEntries: Int = 3,
) : LogSink {

    val activeFile: File = File(logDir, "bd2_app.log")
    val previousFile: File = File(logDir, "bd2_app.prev.log")
    val crashFile: File = File(logDir, "last_crash.log")

    private val writeLock = Any()
    private val wakeLock = Object()
    private val queue = LinkedBlockingQueue<String>(4096)
    private val closed = AtomicBoolean(false)

    private val worker = Thread({
        val batch = ArrayList<String>(64)
        while (!closed.get() || queue.isNotEmpty()) {
            try {
                if (queue.isEmpty()) {
                    synchronized(wakeLock) {
                        if (queue.isEmpty() && !closed.get()) {
                            wakeLock.wait(500L)
                        }
                    }
                }
                if (queue.isEmpty()) continue
                synchronized(writeLock) {
                    batch.clear()
                    queue.drainTo(batch, 64)
                    if (batch.isNotEmpty()) {
                        writeBatch(batch, forceSync = false)
                    }
                }
            } catch (_: InterruptedException) {
                if (closed.get()) break
            } catch (_: Throwable) {
                // 诊断日志自身任何 I/O 异常绝不反噬主应用
            }
        }
    }, "bd2-rolling-log").apply {
        isDaemon = true
        start()
    }

    override fun emit(
        timestampMs: Long,
        level: LogLevel,
        tag: String,
        traceId: String?,
        threadName: String,
        message: String,
        throwableText: String?,
    ) {
        val entry = formatLine(timestampMs, level, tag, traceId, threadName, message, throwableText)
        if (level == LogLevel.ERROR) {
            // 错误级先把队列中已有上下文刷出，再强制 sync 当前错误，确保崩溃前顺序不断裂
            synchronized(writeLock) {
                drainQueueSync()
                writeBatch(listOf(entry), forceSync = true)
            }
        } else {
            if (!queue.offer(entry)) {
                // 极端日志风暴队列满时丢弃最旧一条，绝不阻塞业务线程
                queue.poll()
                queue.offer(entry)
            }
            synchronized(wakeLock) {
                wakeLock.notifyAll()
            }
        }
    }

    override fun flush() {
        drainQueueSync()
    }

    fun recordFatalCrash(
        threadName: String,
        throwable: Throwable,
        runtimeSummary: String,
    ) {
        runCatching {
            drainQueueSync()
            val nowStr = formatTimestamp(System.currentTimeMillis())
            val trace = AppLog.activeTraceId() ?: "none"
            val stack = LogRedactor.sanitizeText(AppLog.renderStackTrace(throwable))
            val block = buildString {
                appendLine("=== FATAL CRASH @ $nowStr ===")
                appendLine("thread=$threadName activeTrace=$trace")
                if (runtimeSummary.isNotBlank()) {
                    appendLine(runtimeSummary.trim())
                }
                appendLine(stack)
                appendLine("=== END CRASH ===")
            }
            writeBatch(listOf(block), forceSync = true)
            synchronized(writeLock) {
                logDir.mkdirs()
                val existing = if (crashFile.isFile) crashFile.readText() else ""
                val sections = existing.split("=== FATAL CRASH @ ")
                    .filter { it.isNotBlank() }
                    .map { "=== FATAL CRASH @ ${it.trimEnd()}\n" }
                val kept = (sections + block).takeLast(maxCrashEntries).joinToString("\n")
                FileOutputStream(crashFile, false).use { fos ->
                    fos.write(kept.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
        }
    }

    fun readPersistedLogs(maxTotalChars: Int = 600_000): String {
        drainQueueSync()
        synchronized(writeLock) {
            val parts = ArrayList<String>(2)
            if (previousFile.isFile && previousFile.length() > 0L) {
                runCatching { parts.add(previousFile.readText()) }
            }
            if (activeFile.isFile && activeFile.length() > 0L) {
                runCatching { parts.add(activeFile.readText()) }
            }
            if (parts.isEmpty()) return ""
            val combined = parts.joinToString("\n")
            return if (combined.length <= maxTotalChars) {
                combined
            } else {
                "…(较早日志已按上限截断，仅保留最新 $maxTotalChars 字符)…\n" +
                    combined.takeLast(maxTotalChars)
            }
        }
    }

    fun readCrashHistory(): String {
        synchronized(writeLock) {
            if (!crashFile.isFile || crashFile.length() == 0L) return ""
            return runCatching { crashFile.readText().trim() }.getOrDefault("")
        }
    }

    fun closeForTest() {
        closed.set(true)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
        worker.interrupt()
        runCatching { worker.join(1_000L) }
        drainQueueSync()
    }

    private fun drainQueueSync() {
        synchronized(writeLock) {
            val pending = ArrayList<String>()
            queue.drainTo(pending)
            if (pending.isNotEmpty()) {
                writeBatch(pending, forceSync = true)
            }
        }
    }

    private fun writeBatch(entries: List<String>, forceSync: Boolean) {
        if (entries.isEmpty()) return
        synchronized(writeLock) {
            if (!logDir.exists()) logDir.mkdirs()
            val chunk = StringBuilder()
            var chunkBytes = 0L
            var currentSize = if (activeFile.isFile) activeFile.length() else 0L

            fun flushChunk() {
                if (chunk.isEmpty()) return
                val bytes = chunk.toString().toByteArray(Charsets.UTF_8)
                FileOutputStream(activeFile, true).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    if (forceSync) {
                        runCatching { fos.fd.sync() }
                    }
                }
                currentSize += bytes.size
                chunk.setLength(0)
                chunkBytes = 0L
            }

            for (entry in entries) {
                val entryBytes = entry.toByteArray(Charsets.UTF_8).size.toLong()
                if (currentSize + chunkBytes + entryBytes > maxBytesPerFile && (currentSize + chunkBytes) > 0L) {
                    flushChunk()
                    rotateLocked()
                    currentSize = 0L
                }
                chunk.append(entry)
                chunkBytes += entryBytes
            }
            flushChunk()
        }
    }

    private fun rotateLocked() {
        runCatching {
            if (previousFile.exists()) {
                previousFile.delete()
            }
            if (!activeFile.renameTo(previousFile)) {
                activeFile.copyTo(previousFile, overwrite = true)
                activeFile.writeBytes(ByteArray(0))
            }
        }
    }

    companion object {
        private val dateFormatLocal = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        }

        private fun formatTimestamp(ms: Long): String =
            requireNotNull(dateFormatLocal.get()).format(Date(ms))

        fun formatLine(
            timestampMs: Long,
            level: LogLevel,
            tag: String,
            traceId: String?,
            threadName: String,
            message: String,
            throwableText: String?,
        ): String = buildString {
            append(formatTimestamp(timestampMs))
            append(' ')
            append(level.shortCode)
            append('/')
            append(tag)
            append(" (")
            append(threadName)
            append(')')
            if (!traceId.isNullOrBlank()) {
                append(" [")
                append(traceId)
                append(']')
            }
            append(": ")
            appendLine(message)
            if (!throwableText.isNullOrBlank()) {
                for (line in throwableText.lines()) {
                    append("    ")
                    appendLine(line)
                }
            }
        }
    }
}
