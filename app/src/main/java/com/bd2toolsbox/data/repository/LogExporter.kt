package com.bd2toolsbox.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import com.bd2toolsbox.core.fileaccess.CompositeGameFileAccess
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.ShizukuGameFileAccess
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AndroidLogBootstrap
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.storage.SettingsRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全景诊断报告导出器（5 段式结构化自含报告）：
 *  [1/5] 环境、存储/内存水位、Shizuku 状态（含跨进程 UID）、游戏版本、本地索引与账本状态快照
 *  [2/5] 历史进程退出原因（Android 11+ HistoricalProcessExitReasons）与未捕获崩溃记录（last_crash.log）
 *  [3/5] Shizuku 跨进程文件服务环形日志（实时抽干 shell/root 进程中的操作与 errno 明细）
 *  [4/5] 持久化结构化应用日志（跨重启保留，含任务追踪号 traceId 与免带 Mod 原包的双侧结构解剖清单）
 *  [5/5] 本次进程原始 Logcat（含 Chaquopy python.stdout/python.stderr 全量输出）
 */
object LogExporter {

    private const val TAG = "LogExporter"
    private const val GAME_PACKAGE = "com.neowizgames.game.browndust2"
    private const val LOGCAT_TIMEOUT_MS = 10_000L

    fun collect(context: Context): File {
        AppLog.i(TAG, "Collecting diagnostic report...")
        val access = GameFileAccess.get()
        val liveRemoteLogs = runCatching {
            when (access) {
                is CompositeGameFileAccess -> access.drainBoundRemoteLogs()
                is ShizukuGameFileAccess -> access.drainBoundRemoteLogs()
                else -> ""
            }
        }.getOrDefault("")
        AppLog.flush()

        val store = AndroidLogBootstrap.storeOrNull()
        val envSection = buildEnvironmentSnapshot(context, access)
        val crashSection = buildExitAndCrashSection(context, store?.readCrashHistory().orEmpty())
        val remoteSection = if (liveRemoteLogs.isNotBlank()) {
            liveRemoteLogs
        } else {
            "（当前导出瞬间无新增未抽干的跨进程缓冲；历史跨进程日志已并入下方 [4/5] ShizukuRemote 标签）"
        }
        val persistedSection = store?.readPersistedLogs()?.takeIf { it.isNotBlank() }
            ?: "（尚无持久化结构化日志文件）"

        val logcatSection = try {
            runLogcat(
                arrayOf(
                    "logcat",
                    "-d",
                    "-v",
                    "threadtime",
                    "--pid=${android.os.Process.myPid()}",
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "logcat 收集失败", e)
            "（logcat 收集失败：${e.javaClass.simpleName}: ${e.message}）"
        }

        val out = File(context.cacheDir, "bd2_log_${System.currentTimeMillis()}.txt")
        val fullText = buildString {
            appendLine("=================================================================")
            appendLine("                 BD2 ToolsBox 全景诊断报告 (v2)")
            appendLine("=================================================================")
            appendLine()
            appendLine("===== [1/5] 环境与运行时状态快照 =====")
            appendLine(envSection)
            appendLine()
            appendLine("===== [2/5] 历史进程退出原因与崩溃记录 =====")
            appendLine(crashSection)
            appendLine()
            appendLine("===== [3/5] Shizuku 跨进程服务即时缓冲 =====")
            appendLine(remoteSection)
            appendLine()
            appendLine("===== [4/5] 持久化结构化日志 & Mod 结构摘要（跨重启保留） =====")
            appendLine(persistedSection)
            appendLine()
            appendLine("===== [5/5] 当前进程原始 Logcat (pid=${android.os.Process.myPid()}) =====")
            appendLine(logcatSection)
        }
        out.writeText(fullText)
        return out
    }

    fun exportToDownloads(context: Context, content: File): Uri? {
        val prefix = I18n.tr("BD2ToolsBox日志_", "BD2ToolsBox_Log_")
        val name = "$prefix${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.txt"
        var uri: Uri? = null
        return try {
            val values = android.content.ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
            uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: return null
            val written = context.contentResolver.openOutputStream(uri)?.use { os ->
                content.inputStream().use { it.copyTo(os) }
                true
            } ?: false
            if (!written) {
                throw java.io.IOException("打不开输出流")
            }
            uri
        } catch (e: Exception) {
            AppLog.w(TAG, "导出到 Download 失败", e)
            uri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            null
        }
    }

    fun share(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(
                Intent.createChooser(intent, I18n.tr("分享诊断日志", "Share Diagnostic Log"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "分享面板拉起失败", e)
        }
    }

    private fun buildEnvironmentSnapshot(
        context: Context,
        access: GameFileAccess,
    ): String {
        val pm = context.packageManager
        var appVersionCode = -1L
        val appVersion = runCatching {
            val info = pm.getPackageInfo(context.packageName, 0)
            appVersionCode = info.longVersionCode
            "${info.versionName} (versionCode=${info.longVersionCode})"
        }.getOrDefault("unknown")

        val gameStatus = runCatching {
            val gInfo = pm.getPackageInfo(GAME_PACKAGE, 0)
            "installed (${gInfo.versionName}, code=${gInfo.longVersionCode})"
        }.getOrDefault("not_installed_or_invisible")

        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val totalHeapMb = rt.totalMemory() / (1024 * 1024)
        val maxHeapMb = rt.maxMemory() / (1024 * 1024)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)

        val internalStat = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val internalFreeMb = internalStat?.let { it.availableBytes / (1024 * 1024) } ?: -1L
        val internalTotalMb = internalStat?.let { it.totalBytes / (1024 * 1024) } ?: -1L

        val externalFreeMb = runCatching {
            @Suppress("DEPRECATION")
            StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes / (1024 * 1024)
        }.getOrDefault(-1L)

        val composite = access as? CompositeGameFileAccess
        val shizukuAccess = composite?.shizuku ?: (access as? ShizukuGameFileAccess)
        val shizukuRunning = runCatching { shizukuAccess?.isRunning() == true }.getOrDefault(false)
        val shizukuGranted = runCatching { shizukuAccess?.hasPermission() == true }.getOrDefault(false)
        val shizukuUid = shizukuAccess?.connectedRemoteUidOrNull()?.let { uid ->
            when (uid) {
                0 -> "0 (root)"
                2000 -> "2000 (shell/adb)"
                else -> uid.toString()
            }
        } ?: "not_bound"
        val localAdbStatus = composite?.localAdbController?.status?.value
        val accessBackendLine = if (composite != null) {
            "mode=${composite.transportMode.value}, active=${composite.activeBackend()}, " +
                "localAdbPhase=${localAdbStatus?.phase}, paired=${localAdbStatus?.paired}, " +
                "bridgeUid=${localAdbStatus?.bridgeUid ?: "not_bound"}"
        } else {
            "mode=LEGACY"
        }

        val prefs = runCatching {
            context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        }.getOrNull()
        val quality = prefs?.getString(SettingsRepository.KEY_SELECTED_QUALITY, "HD") ?: "?"
        val useAstc = prefs?.getBoolean(SettingsRepository.KEY_USE_ASTC, false)
        val lang = prefs?.getString(SettingsRepository.KEY_APP_LANGUAGE, "SYSTEM") ?: "?"
        val channel = prefs?.getString("update_channel", "STABLE") ?: "?"
        val modFolderRaw = prefs?.getString(SettingsRepository.KEY_MOD_SOURCE_DIRS, null)
            ?: prefs?.getString(SettingsRepository.KEY_LEGACY_MOD_SOURCE_DIR_URI, null)
        val modFolderCount = modFolderRaw
            ?.split(SettingsRepository.DIR_SEPARATOR)
            ?.count { it.isNotBlank() } ?: 0

        val filesDir = context.filesDir
        val indexFile = File(filesDir, "local_bundle_index.json")
        val indexStatus = if (indexFile.isFile) {
            "present (${indexFile.length() / 1024} KB, mtime=${formatEpoch(indexFile.lastModified())})"
        } else {
            "missing (尚未建立本地文件索引)"
        }
        val catalogFiles = filesDir.listFiles { f -> f.name.startsWith("catalog_") && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { "${it.name}(${it.length() / 1024}KB)" }
            .orEmpty()

        val ledgerFile = File(filesDir, "installed_mods.json")
        val corruptLedgers = filesDir.listFiles { f -> f.name.startsWith("installed_mods.json.corrupt-") }
            ?.map { "${it.name}(${it.length()}B)" }.orEmpty()
        val ledgerStatus = buildString {
            if (ledgerFile.isFile) {
                append("present (${ledgerFile.length()} B, mtime=${formatEpoch(ledgerFile.lastModified())})")
            } else {
                append("none")
            }
            if (corruptLedgers.isNotEmpty()) {
                append(" | corruptBackups=${corruptLedgers.joinToString(",")}")
            }
        }
        val journalFile = File(filesDir, "install_journal.json")
        val journalStatus = if (journalFile.isFile) {
            "PENDING (${journalFile.length()} B, mtime=${formatEpoch(journalFile.lastModified())})"
        } else {
            "clean (absent)"
        }
        val stagedDir = File(context.getExternalFilesDir(null), "staged_shared")
        val stagedCount = stagedDir.listFiles()?.size ?: 0

        return buildString {
            appendLine("exportTime      = ${formatEpoch(System.currentTimeMillis())}")
            appendLine("appVersion      = $appVersion")
            appendLine("pythonHotfix    = ${com.bd2toolsbox.core.python.PythonHotfixManager.diagnosticSummary(filesDir, appVersionCode)}")
            appendLine("processPid      = ${android.os.Process.myPid()}")
            appendLine("device          = ${Build.MANUFACTURER} ${Build.MODEL} (${Build.PRODUCT})")
            appendLine("android         = Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("supportedAbis   = ${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("memory          = jvmUsed=${usedHeapMb}MB / jvmAlloc=${totalHeapMb}MB / jvmMax=${maxHeapMb}MB | nativeAlloc=${nativeMb}MB")
            appendLine("storage         = internalFree=${internalFreeMb}MB / ${internalTotalMb}MB | externalFree=${externalFreeMb}MB")
            appendLine("gameClient      = $gameStatus")
            appendLine("shizuku         = running=$shizukuRunning, granted=$shizukuGranted, remoteServiceUid=$shizukuUid")
            appendLine("accessTransport = $accessBackendLine")
            appendLine("settings        = quality=$quality, useAstc=$useAstc, lang=$lang, updateChannel=$channel, modFolders=$modFolderCount")
            appendLine("localBundleIdx  = $indexStatus")
            appendLine("cachedCatalogs  = ${if (catalogFiles.isEmpty()) "none" else catalogFiles.joinToString(", ")}")
            appendLine("installLedger   = $ledgerStatus")
            appendLine("operationJournal= $journalStatus")
            appendLine("stagedShared    = $stagedCount bundle(s) in external staged_shared")
        }.trimEnd()
    }

    private fun buildExitAndCrashSection(context: Context, crashHistory: String): String = buildString {
        appendLine("--- Android HistoricalProcessExitReasons (最近 3 次) ---")
        appendLine(AndroidLogBootstrap.collectHistoricalExitSummary(context, maxCount = 3))
        appendLine()
        appendLine("--- Uncaught Fatal Crash Records (last_crash.log) ---")
        if (crashHistory.isBlank()) {
            append("（无未捕获崩溃记录）")
        } else {
            append(crashHistory)
        }
    }

    private fun formatEpoch(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    private fun runLogcat(command: Array<String>): String {
        val process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        val buffer = StringBuilder()
        val readerThread = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { reader ->
                    val chars = CharArray(4096)
                    while (true) {
                        val n = reader.read(chars)
                        if (n < 0) break
                        synchronized(buffer) { buffer.append(chars, 0, n) }
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "bd2-logcat-reader"
            start()
        }
        return try {
            val finished = process.waitFor(
                LOGCAT_TIMEOUT_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS,
            )
            if (!finished) {
                process.destroyForcibly()
            }
            readerThread.join(1_000L)
            val output = synchronized(buffer) { buffer.toString() }
            if (!finished) {
                output + "\n（logcat 超时被截断）"
            } else {
                output
            }
        } finally {
            process.destroy()
        }
    }
}
