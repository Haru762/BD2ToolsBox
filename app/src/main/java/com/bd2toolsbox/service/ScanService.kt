package com.bd2toolsbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bd2toolsbox.MainActivity
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.feature.mods.ScanExecutor
import com.bd2toolsbox.feature.mods.ScanRun
import com.bd2toolsbox.feature.mods.ScanRunHost
import com.bd2toolsbox.feature.mods.ScanRunProgress
import com.bd2toolsbox.feature.mods.ScanRunRequest
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 游戏资源扫描期间的前台服务：把进程钉在前台，并在通知栏显示进度条。
 *
 * 全量扫描一次要 20–40 分钟，用户几乎必然会切出去干别的 —— 没有这条服务，
 * 切后台后整个进程被当空闲后台回收，扫描断在一半。与 [InstallService] 同构
 * （那条流程踩过的坑这里不重踩，见它的类注释）；扫描逻辑仍留在
 * [com.bd2toolsbox.ui.viewmodel.MainViewModel]，服务只负责通知与保活。
 *
 * 与 InstallService 的两点差异：
 *  - 扫描**完成时要留一条可划掉的摘要通知**（成功/失败数）。装入完成时用户
 *    本来就盯着 app，扫描完成时用户多半在别的 app 里 —— 通知是唯一能让
 *    他知道「可以回来了」的渠道。
 *  - 重复 start 不重置进度：扫描中途的 start 只可能来自异常路径（误触、
 *    界面重建后的初始化检查），归零会让用户以为扫描从头来过。
 */
@AndroidEntryPoint // T16：本进程前台服务接入 Hilt；T23 注入 ScanExecutor
class ScanService : Service() {

    @Inject lateinit var scanExecutor: ScanExecutor

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeRun: PendingRun? = null

    private class PendingRun(val request: ScanRunRequest) {
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<ScanRun>()
        val progress = MutableStateFlow<ScanRunProgress?>(null)
    }

    /**
     * 生产宿主（T23）：把扫描交给本服务执行。
     *
     * 服务持有自己的 scope 与前台状态，**界面销毁不会取消它** —— 这正是把扫描从
     * viewModelScope 搬过来的理由。进度同时走通知栏（服务自己的）与 [onProgress]。
     */
    class Host @Inject constructor(
        @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
    ) : ScanRunHost {
        override suspend fun run(
            request: ScanRunRequest,
            onProgress: (ScanRunProgress) -> Unit
        ): ScanRun? = kotlinx.coroutines.coroutineScope {
            val pending = PendingRun(request)
            if (!enqueue(context, pending)) return@coroutineScope null
            val progressJob = launch {
                pending.progress.collect { p ->
                    if (p != null) onProgress(p)
                }
            }
            try {
                pending.result.await()
            } finally {
                progressJob.cancel()
            }
        }
    }

    companion object {
        private const val TAG = "ScanService"
        private const val CHANNEL_ID = "scan"

        /** InstallService 是 1002、PrepackService 是 1001；扫描与装入不同时挂也可能重叠换界面，分开。 */
        const val NOTIFICATION_ID = 1003

        const val ACTION_START = "com.bd2toolsbox.action.SCAN_START"
        const val ACTION_UPDATE = "com.bd2toolsbox.action.SCAN_UPDATE"
        const val ACTION_FINISH = "com.bd2toolsbox.action.SCAN_FINISH"
        const val ACTION_STOP = "com.bd2toolsbox.action.SCAN_STOP"

        private const val EXTRA_DONE = "done"
        private const val EXTRA_TOTAL = "total"
        private const val EXTRA_BUNDLE = "bundle"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_FAILED = "failed"

        /** notify 调太密会被系统限流丢弃，这里兜一层。 */
        private const val NOTIFY_INTERVAL_MS = 700L

        /**
         * 返回 false 表示系统拒绝启动前台服务（T15）：Android 12+ 从后台调用会抛
         * `ForegroundServiceStartNotAllowedException`。调用方必须据此停下、告诉用户，
         * 不能照常开跑 —— 没有前台服务，切后台后进程随时可能被回收。
         */
        fun start(context: Context, total: Int): Boolean =
            send(context, ACTION_START) { putExtra(EXTRA_TOTAL, total) }

        fun update(context: Context, done: Int, total: Int, bundleName: String, text: String) {
            send(context, ACTION_UPDATE) {
                putExtra(EXTRA_DONE, done)
                putExtra(EXTRA_TOTAL, total)
                putExtra(EXTRA_BUNDLE, bundleName)
                putExtra(EXTRA_TEXT, text)
            }
        }

        /** 扫描结束：把通知换成可划掉的摘要（成功/失败数），不再常驻。 */
        fun finish(context: Context, succeeded: Int, failed: Int) {
            send(context, ACTION_FINISH) {
                putExtra(EXTRA_DONE, succeeded)
                putExtra(EXTRA_FAILED, failed)
            }
        }

        fun stop(context: Context) {
            send(context, ACTION_STOP) {}
        }

        const val ACTION_RUN = "com.bd2toolsbox.action.SCAN_RUN"

        private const val EXTRA_REQUEST_ID = "requestId"
        private val pendingRuns = ConcurrentHashMap<String, PendingRun>()

        private val _runResult = MutableStateFlow<ScanRun?>(null)
        val scanRunResult: StateFlow<ScanRun?> = _runResult.asStateFlow()

        private val _scanProgress = MutableStateFlow<ScanRunProgress?>(null)
        val scanProgress: StateFlow<ScanRunProgress?> = _scanProgress.asStateFlow()

        fun clearRunResult() {
            _runResult.value = null
            _scanProgress.value = null
        }

        /**
         * 把一次扫描交给服务执行（T23）。返回 false 表示前台服务启动被拒。
         *
         * 请求经 companion 直传（同进程，与 InstallService/PrepackService 同一手法）。
         */
        fun run(context: Context, request: ScanRunRequest): Boolean = enqueue(context, PendingRun(request))

        private fun enqueue(context: Context, pending: PendingRun): Boolean {
            pendingRuns[pending.id] = pending
            val intent = Intent(context, ScanService::class.java).apply {
                action = ACTION_RUN
                putExtra(EXTRA_REQUEST_ID, pending.id)
                putExtra(EXTRA_TOTAL, pending.request.checkResult.needsScanCount)
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: Exception) {
                pendingRuns.remove(pending.id, pending)
                Log.w(TAG, "扫描的前台服务启动被拒: ${e.message}")
                false
            }
        }

        private inline fun send(context: Context, action: String, fill: Intent.() -> Unit): Boolean {
            val intent = Intent(context, ScanService::class.java).apply {
                this.action = action
                fill()
            }
            return try {
                // 与 InstallService 同理：只有 START 需要 startForegroundService（5 秒内
                // 必须调 startForeground），后续走普通 startService。
                if (action == ACTION_START) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                // START 失败由调用方处理（见 start）；UPDATE/STOP 失败只影响通知，
                // 不影响扫描本身的结果，只记一行。
                Log.w(TAG, "发送 $action 失败: ${e.message}")
                false
            }
        }
    }

    private var lastNotifyMs = 0L
    private var total = 0
    private var started = false
    private var done = 0
    private var bundleName = ""
    private var text = ""
    /** finish 已发过摘要：onDestroy 清退时要跳过，否则摘要把刚挂上去就被删。 */
    private var summaryPosted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RUN -> {
                if (!started) total = intent.getIntExtra(EXTRA_TOTAL, total)
                promoteForeground()
                val pending = intent.getStringExtra(EXTRA_REQUEST_ID)?.let(pendingRuns::remove)
                when {
                    pending == null -> if (activeRun == null && pendingRuns.isEmpty() && stopSelfResult(startId)) {
                        stopForegroundCompat()
                    }
                    activeRun != null -> publish(
                        pending,
                        ScanRun.Failed(I18n.tr("已有扫描正在进行，请稍后重试", "Another indexing task is already running. Try again shortly."))
                    )
                    else -> startRun(pending)
                }
            }

            ACTION_START -> {
                if (activeRun == null) total = intent.getIntExtra(EXTRA_TOTAL, total)
                promoteForeground()
            }

            ACTION_UPDATE -> {
                if (!started || activeRun != null) {
                    // 没经过 START 就来 UPDATE（异常路径）：当没收到，别凭空挂通知
                } else {
                    done = intent.getIntExtra(EXTRA_DONE, done)
                    total = intent.getIntExtra(EXTRA_TOTAL, total)
                    bundleName = intent.getStringExtra(EXTRA_BUNDLE) ?: ""
                    text = intent.getStringExtra(EXTRA_TEXT) ?: ""
                    val now = System.currentTimeMillis()
                    // 最后一个完成（done == total）时不节流
                    if (now - lastNotifyMs >= NOTIFY_INTERVAL_MS || (total > 0 && done >= total)) {
                        lastNotifyMs = now
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildProgressNotification())
                    }
                }
            }

            ACTION_FINISH -> {
                if (activeRun != null || pendingRuns.isNotEmpty()) return START_NOT_STICKY
                val succeeded = intent.getIntExtra(EXTRA_DONE, 0)
                val failed = intent.getIntExtra(EXTRA_FAILED, 0)
                Log.i(TAG, "扫描收尾：成功 $succeeded 失败 $failed")
                summaryPosted = true
                postSummary(succeeded, failed)
                stopSelf()
            }

            ACTION_STOP -> {
                if (activeRun != null || pendingRuns.isNotEmpty()) return START_NOT_STICKY
                Log.i(TAG, "前台服务收尾")
                stopForegroundCompat()
                stopSelf()
            }
        }
        // 同 InstallService：进程被杀后重启空服务毫无意义，真正在扫的协程已随进程没了
        return START_NOT_STICKY
    }

    private fun promoteForeground() {
        startForeground(NOTIFICATION_ID, buildProgressNotification())
        started = true
        summaryPosted = false
    }

    private fun startRun(pending: PendingRun) {
        activeRun = pending
        done = 0
        bundleName = ""
        text = ""
        total = pending.request.checkResult.needsScanCount
        clearRunResult()
        scope.launch {
            val progressJob = launch {
                pending.progress.collect { progress ->
                    if (progress == null || activeRun !== pending) return@collect
                    done = progress.currentIndex
                    total = progress.total
                    bundleName = progress.bundleName
                    text = progress.message
                    val now = System.currentTimeMillis()
                    if (now - lastNotifyMs >= NOTIFY_INTERVAL_MS || done >= total) {
                        lastNotifyMs = now
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildProgressNotification())
                    }
                }
            }
            val request = pending.request
            val result = try {
                withContext(Dispatchers.IO) {
                    scanExecutor.run(request.outputDir, request.cacheDir, request.checkResult) { index, count, name, message ->
                        val progress = ScanRunProgress(index, count, name, message)
                        pending.progress.value = progress
                        _scanProgress.value = progress
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                ScanRun.Failed(I18n.tr("扫描被中断：服务已停止", "Indexing interrupted: service stopped"))
            } catch (e: Exception) {
                Log.e(TAG, "扫描执行失败", e)
                ScanRun.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                progressJob.cancel()
            }
            if (activeRun === pending) {
                activeRun = null
                if (pendingRuns.isEmpty()) {
                    if (result is ScanRun.Finished) {
                        summaryPosted = true
                        postSummary(result.scanned, result.failed)
                    } else stopForegroundCompat()
                    stopSelf()
                }
                publish(pending, result)
            }
        }
    }

    private fun publish(pending: PendingRun, result: ScanRun) {
        _runResult.value = result
        pending.result.complete(result)
    }

    override fun onDestroy() {
        val interrupted = activeRun
        activeRun = null
        scope.cancel()
        if (interrupted != null) publish(
            interrupted,
            ScanRun.Failed(I18n.tr("扫描被中断：服务已停止", "Indexing interrupted: service stopped"))
        )
        if (!summaryPosted) stopForegroundCompat()
        super.onDestroy()
    }

    private fun createChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                I18n.tr("文件索引", "Bundle Index"),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = I18n.tr("建立文件索引时显示进度", "Shows progress while indexing game bundles") }
        )
    }

    private fun buildProgressNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE or Intent.FLAG_ACTIVITY_NEW_TASK
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )
        val localizedText = I18n.localizeRuntimeNonNull(text)
        val content = listOf(bundleName, localizedText)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { I18n.tr("处理中…", "Processing…") }
        val titleText = if (total > 0) {
            I18n.tr("正在建立文件索引 $done/$total", "Building Bundle Index $done/$total")
        } else {
            I18n.tr("正在建立文件索引", "Building Bundle Index")
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleText)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(total, done, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** 完成摘要：可划掉、不常驻。内容要自含 —— 用户没盯着进度，回来只看这一条。 */
    private fun postSummary(succeeded: Int, failed: Int) {
        stopForegroundCompat()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE or Intent.FLAG_ACTIVITY_NEW_TASK
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(I18n.tr("文件索引建立完成", "Bundle Index Complete"))
            .setContentText(
                I18n.tr(
                    "成功 $succeeded 个，失败 $failed 个。回到应用后请重新扫描 mod 文件夹。",
                    "$succeeded succeeded, $failed failed. Reopen the app to rescan your mod folders."
                )
            )
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, n)
    }

    /** 与 InstallService.stopForegroundCompat 同构：收掉 startForeground 关联的通知。 */
    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.w(TAG, "stopForeground 失败: ${e.message}")
        }
        // STOP_FOREGROUND_REMOVE 只撤销「由 startForeground 关联的」那一条；进度通知
        // （notify 覆盖更新的）和 finish 的摘要都是独立通知，必须再显式 cancel ——
        // 少这一步的话摘要会一直挂在通知栏（InstallService 注释里踩过的同一个坑）。
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
}
