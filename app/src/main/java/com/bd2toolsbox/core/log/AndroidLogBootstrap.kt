package com.bd2toolsbox.core.log

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.StatFs
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 进程级诊断日志挂载器：
 * 1. 将 [AppLog] 双写桥接到 Android Logcat 与 `filesDir/diagnostics/` 本地滚动日志；
 * 2. 安装链式 `UncaughtExceptionHandler`，在任何线程闪退前强制落盘完整堆栈与当时内存/存储水位；
 * 3. 读取 API 30+ `HistoricalProcessExitReasons`，记录上一次进程退出原因（Crash / ANR / LMK 系统内存回收等）。
 */
object AndroidLogBootstrap {
    private const val TAG = "DiagBootstrap"
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var fileStore: RollingFileLogStore? = null

    fun storeOrNull(): RollingFileLogStore? = fileStore

    fun install(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        val diagDir = File(appContext.filesDir, "diagnostics")
        val store = RollingFileLogStore(diagDir)
        fileStore = store

        val logcatSink = object : LogSink {
            override fun emit(
                timestampMs: Long,
                level: LogLevel,
                tag: String,
                traceId: String?,
                threadName: String,
                message: String,
                throwableText: String?,
            ) {
                val decorated = buildString {
                    if (!traceId.isNullOrBlank()) append('[').append(traceId).append("] ")
                    append(message)
                    if (!throwableText.isNullOrBlank()) {
                        append('\n').append(throwableText)
                    }
                }
                when (level) {
                    LogLevel.DEBUG -> Log.d(tag, decorated)
                    LogLevel.INFO -> Log.i(tag, decorated)
                    LogLevel.WARN -> Log.w(tag, decorated)
                    LogLevel.ERROR -> Log.e(tag, decorated)
                }
            }
        }

        AppLog.installSinks(listOf(logcatSink, store))
        installUncaughtCrashHandler(appContext, store)

        val pkgInfo = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }.getOrNull()
        AppLog.i(
            TAG,
            "Process started",
            fields = mapOf(
                "pid" to android.os.Process.myPid(),
                "version" to "${pkgInfo?.versionName ?: "?"}(${pkgInfo?.longVersionCode ?: -1})",
                "abi" to Build.SUPPORTED_ABIS.joinToString("/"),
                "sdk" to Build.VERSION.SDK_INT,
                "heapMaxMB" to (Runtime.getRuntime().maxMemory() / (1024 * 1024)),
            ),
        )

        // 后台异步记录上次进程死因摘要，完全不占首屏启动时间
        Thread({
            runCatching {
                val summary = collectHistoricalExitSummary(appContext, maxCount = 1)
                if (summary.isNotBlank()) {
                    AppLog.i(TAG, "Previous process exit: ${summary.lines().firstOrNull().orEmpty()}")
                }
            }
        }, "bd2-exit-reason-probe").apply {
            isDaemon = true
            start()
        }
    }

    private fun installUncaughtCrashHandler(context: Context, store: RollingFileLogStore) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val runtimeSnapshot = captureMemoryAndStorageLine(context)
                store.recordFatalCrash(thread.name, throwable, runtimeSnapshot)
                Log.e(TAG, "Uncaught fatal exception on thread=${thread.name} ($runtimeSnapshot)", throwable)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun captureMemoryAndStorageLine(context: Context): String {
        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxHeapMb = rt.maxMemory() / (1024 * 1024)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        val freeInternalMb = runCatching {
            StatFs(context.filesDir.absolutePath).availableBytes / (1024 * 1024)
        }.getOrDefault(-1L)
        return "jvmHeap=${usedHeapMb}/${maxHeapMb}MB nativeHeap=${nativeMb}MB internalFree=${freeInternalMb}MB"
    }

    fun collectHistoricalExitSummary(context: Context, maxCount: Int = 3): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "（Android 10 及以下系统不支持 HistoricalProcessExitReasons）"
        }
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return@runCatching ""
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, maxCount)
            if (reasons.isEmpty()) return@runCatching "（无历史进程退出记录）"
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            reasons.joinToString("\n") { info ->
                val ts = fmt.format(Date(info.timestamp))
                val reasonName = exitReasonLabel(info.reason)
                val pssMb = info.pss / 1024
                val rssMb = info.rss / 1024
                val desc = info.description?.takeIf { it.isNotBlank() }?.let { " desc=\"$it\"" }.orEmpty()
                "[$ts] pid=${info.pid} reason=$reasonName(${info.reason}) status=${info.status} " +
                    "importance=${info.importance} pss=${pssMb}MB rss=${rssMb}MB$desc"
            }
        }.getOrElse { e ->
            "（读取历史退出原因失败：${e.javaClass.simpleName}: ${e.message}）"
        }
    }

    private fun exitReasonLabel(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "UNKNOWN"
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_CRASH -> "JAVA_CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY_KILLER"
            ApplicationExitInfo.REASON_OTHER -> "SYSTEM_OTHER"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_ACCOUNT_STOPPED"
            else -> "CODE_$reason"
        }
    }
}
