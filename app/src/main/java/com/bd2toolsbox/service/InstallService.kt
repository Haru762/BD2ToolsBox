package com.bd2toolsbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.bd2toolsbox.MainActivity
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.feature.install.InstallExecutor
import com.bd2toolsbox.feature.install.MoveCommitHost
import com.bd2toolsbox.feature.install.MoveCommitRequest
import com.bd2toolsbox.feature.install.MoveCommitResult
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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 转换 / 装入期间的前台服务。
 *
 * 职责：把进程钉在前台、在通知栏显示进度，并且**亲自执行提交**（T22）。
 *
 * 为什么只搬「提交」这一段：整条流程牵着 Python 重打包、CDN 下载、Shizuku 写入、
 * 原版备份、装入账本五摊子事，全搬进服务的收益远不如风险（这一条判断没有变）。
 * 但**真正被点名的缺陷**是第 2 条：提交跑在 viewModelScope 上，用户退出界面时
 * ViewModel onCleared、协程被取消，会在游戏目录留下半个 `__data`。
 * 所以这里只把 [InstallExecutor.move] 那次提交搬进来 —— 它本来就已经是
 * 「冻结事实进、真实结果出」的形态，不读 UI 状态、不持调用方闭包。
 * 提交完成后的 UI 状态刷新仍然留在 ViewModel。
 *
 * 「放着不管就被杀」是两个原因叠出来的，所以要两处一起改：
 *   1. 没有前台服务 → 切后台后系统把整个进程当空闲后台回收
 *   2. 安装跑在 viewModelScope 上 → 用户退出界面时 ViewModel onCleared、协程被取消
 * 只做第 1 条的话，退出界面照样断在一半（v6.5 做预解包时踩过这个坑）；
 * 只做第 2 条的话，进程被杀了协程也活不下来。
 *
 * 通知里刻意**不放取消按钮**：重打包中途断掉会在游戏目录留下半个 __data，
 * 而这条流程目前也没有干净的中断点。要停就等它跑完再卸载。
 */
@AndroidEntryPoint // T16：本进程前台服务接入 Hilt；T22 注入 InstallExecutor
class InstallService : Service() {

    @Inject lateinit var installExecutor: InstallExecutor

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeRun: PendingRun? = null
    private var keepAliveStarted = false
    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper() }.getOrNull()?.let { Handler(it) }
    }
    private var pendingNotifyRunnable: Runnable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    internal data class ProgressSnapshot(val done: Int, val total: Int, val text: String)

    private class PendingRun(val request: MoveCommitRequest) {
        val result = CompletableDeferred<MoveCommitResult>()
    }

    /**
     * 生产宿主：把提交交给本服务执行（T22）。
     *
     * 服务持有自己的 scope 与前台状态，**界面销毁不会取消它** —— 这正是把提交从
     * viewModelScope 搬过来的理由。请求通过 companion 直传（同进程，避免 Binder 1MB 上限）。
     */
    class Host @Inject constructor(
        @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
    ) : MoveCommitHost {
        override suspend fun execute(request: MoveCommitRequest): MoveCommitResult? {
            val pending = PendingRun(request)
            if (!withContext(Dispatchers.Main.immediate) { enqueue(context, pending) }) return null
            return pending.result.await()
        }
    }

    companion object {
        private const val TAG = "InstallService"
        const val CHANNEL_ID = "install"
        /** 和 PrepackService 的 1001 分开，两者可能同时挂着。 */
        const val NOTIFICATION_ID = 1002

        const val ACTION_START = "com.bd2toolsbox.action.INSTALL_START"
        const val ACTION_UPDATE = "com.bd2toolsbox.action.INSTALL_UPDATE"
        const val ACTION_STOP = "com.bd2toolsbox.action.INSTALL_STOP"
        const val ACTION_RUN = "com.bd2toolsbox.action.INSTALL_RUN"

        private val pendingRuns = ConcurrentHashMap<String, PendingRun>()
        private val stateLock = Any()
        @Volatile
        private var foregroundInstance: InstallService? = null
        private var keepAliveRequested = false
        private var startInFlight = false
        private var pendingProgress: ProgressSnapshot? = null

        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val FAST_DONE_NOTIFY_INTERVAL_MS = 250L

        private val _runResult = MutableStateFlow<MoveCommitResult?>(null)
        val runResult: StateFlow<MoveCommitResult?> = _runResult.asStateFlow()

        fun clearRunResult() {
            _runResult.value = null
        }

        private fun postToMain(block: () -> Unit) {
            val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
            if (mainLooper == null || Looper.myLooper() == mainLooper) {
                block()
            } else {
                Handler(mainLooper).post(block)
            }
        }

        /**
         * 把一次提交交给服务执行（T22）。返回 false 表示前台服务启动被拒 ——
         * 调用方必须据此停下并告诉用户，不能照常开跑。
         */
        fun run(context: Context, request: MoveCommitRequest): Boolean = enqueue(context, PendingRun(request))

        private fun enqueue(context: Context, pending: PendingRun): Boolean {
            val request = pending.request
            // Reuse the running conversion service without asking Android to start an FGS
            // from the background. Access to the running instance is main-thread only.
            if (Looper.myLooper() == Looper.getMainLooper()) {
                foregroundInstance?.let {
                    it.startRun(pending)
                    return true
                }
            }
            if (pendingRuns.putIfAbsent(request.id, pending) != null) return false
            val intent = Intent(context, InstallService::class.java).apply {
                action = ACTION_RUN
                putExtra(EXTRA_REQUEST_ID, request.id)
                putExtra(EXTRA_TOTAL, request.targets.size)
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: Exception) {
                pendingRuns.remove(request.id, pending)
                Log.w(TAG, "提交任务的前台服务启动被拒: ${e.message}")
                false
            }
        }

        private const val EXTRA_REQUEST_ID = "requestId"
        private const val EXTRA_DONE = "done"
        private const val EXTRA_TOTAL = "total"
        private const val EXTRA_TEXT = "text"

        /** notify 调太密会被系统限流丢弃。调用方已经节流过一层，这里再兜一次。 */
        private const val NOTIFY_INTERVAL_MS = 700L

        /**
         * 返回 false 表示系统拒绝启动前台服务（T15）：Android 12+ 从后台调用会抛
         * `ForegroundServiceStartNotAllowedException`。调用方必须据此停下、告诉用户，
         * 不能照常开跑 —— 没有前台服务，切后台后进程随时可能被回收。
         */
        fun start(context: Context, total: Int): Boolean {
            val prevKeepAlive: Boolean
            val prevStartInFlight: Boolean
            val prevProgress: ProgressSnapshot?
            synchronized(stateLock) {
                prevKeepAlive = keepAliveRequested
                prevStartInFlight = startInFlight
                prevProgress = pendingProgress
                val alreadyActive = foregroundInstance != null || keepAliveRequested
                keepAliveRequested = true
                startInFlight = true
                if (!alreadyActive) {
                    pendingProgress = ProgressSnapshot(0, total, "")
                }
            }
            val started = sendForegroundStart(context, total)
            if (!started) {
                synchronized(stateLock) {
                    keepAliveRequested = prevKeepAlive
                    startInFlight = prevStartInFlight
                    pendingProgress = prevProgress
                }
            }
            return started
        }

        fun update(context: Context, done: Int, total: Int, text: String) {
            val instance = synchronized(stateLock) {
                pendingProgress = ProgressSnapshot(done, total, text)
                foregroundInstance
            }
            // 同进程直接通知已运行的前台服务更新通知栏，不走后台 startService()，
            // 避免 Android 12+ / 定制 ROM 在应用切后台时静默丢弃或拒绝 UPDATE。
            if (instance != null) {
                postToMain { instance.applyExternalProgress(done, total, text) }
            }
        }

        fun stop(context: Context) {
            val instance: InstallService?
            val shouldFallbackStop: Boolean
            synchronized(stateLock) {
                keepAliveRequested = false
                pendingProgress = null
                instance = foregroundInstance
                shouldFallbackStop = instance == null && !startInFlight && pendingRuns.isEmpty()
            }
            if (instance != null) {
                postToMain { instance.stopKeepAliveInProcess() }
            } else if (shouldFallbackStop) {
                runCatching { context.stopService(Intent(context, InstallService::class.java)) }
                runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
            }
        }

        internal fun pendingProgressForTest(): ProgressSnapshot? = synchronized(stateLock) { pendingProgress }

        internal fun resetStateForTest() {
            synchronized(stateLock) {
                foregroundInstance = null
                keepAliveRequested = false
                startInFlight = false
                pendingProgress = null
            }
        }

        private fun sendForegroundStart(context: Context, total: Int): Boolean {
            val intent = Intent(context, InstallService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TOTAL, total)
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "发送 $ACTION_START 失败: ${e.message}")
                false
            }
        }
    }

    private var lastNotifyMs = 0L
    private var lastNotifiedDone = -1
    private var lastNotifiedTotal = -1
    private var total = 0
    private var lastDone = 0
    private var lastText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RUN -> {
                if (activeRun == null && !keepAliveStarted) total = intent.getIntExtra(EXTRA_TOTAL, total)
                promoteForeground()
                val pending = intent.getStringExtra(EXTRA_REQUEST_ID)?.let(pendingRuns::remove)
                if (pending != null) startRun(pending) else stopIfIdle(startId)
            }

            ACTION_START -> {
                val (shouldKeepAlive, latest) = synchronized(stateLock) {
                    startInFlight = false
                    keepAliveRequested to pendingProgress
                }
                if (activeRun == null && !keepAliveStarted) {
                    if (latest != null) {
                        lastDone = latest.done
                        total = latest.total
                        lastText = latest.text
                    } else {
                        lastDone = 0
                        total = intent.getIntExtra(EXTRA_TOTAL, total)
                        lastText = ""
                    }
                    lastNotifyMs = 0L
                    lastNotifiedDone = lastDone
                    lastNotifiedTotal = total
                }
                promoteForeground()
                if (shouldKeepAlive) {
                    keepAliveStarted = true
                    acquireOrRefreshWakeLock()
                } else {
                    keepAliveStarted = false
                    stopIfIdle(startId)
                }
            }

            ACTION_UPDATE -> {
                val done = intent.getIntExtra(EXTRA_DONE, 0)
                val t = intent.getIntExtra(EXTRA_TOTAL, total)
                val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
                applyExternalProgress(done, t, text)
            }

            ACTION_STOP -> {
                synchronized(stateLock) { keepAliveRequested = false }
                keepAliveStarted = false
                stopIfIdle(startId)
            }
        }
        // 不要 START_STICKY：进程被杀后重启一个空 Intent 的服务毫无意义 ——
        // 真正在装的那个协程已经随进程没了，留个空通知只会误导。
        return START_NOT_STICKY
    }

    private fun promoteForeground() {
        startForeground(NOTIFICATION_ID, buildNotification(lastDone, total, lastText))
        synchronized(stateLock) {
            foregroundInstance = this
        }
    }

    private fun applyExternalProgress(done: Int, t: Int, text: String) {
        if (foregroundInstance !== this || activeRun != null) return
        lastDone = done
        total = t
        lastText = text
        acquireOrRefreshWakeLock()
        val now = System.currentTimeMillis()
        val elapsed = now - lastNotifyMs
        val doneChanged = done != lastNotifiedDone || t != lastNotifiedTotal
        val shouldNotifyNow =
            lastNotifyMs == 0L ||
                (t > 0 && done >= t) ||
                elapsed >= NOTIFY_INTERVAL_MS ||
                (doneChanged && elapsed >= FAST_DONE_NOTIFY_INTERVAL_MS)
        if (shouldNotifyNow) {
            cancelPendingNotifyFlush()
            postProgressNotificationNow(now)
        } else {
            scheduleTrailingNotifyFlush(
                delayMs = (if (doneChanged) FAST_DONE_NOTIFY_INTERVAL_MS else NOTIFY_INTERVAL_MS) - elapsed
            )
        }
    }

    private fun postProgressNotificationNow(now: Long = System.currentTimeMillis()) {
        if (foregroundInstance !== this || activeRun != null) return
        lastNotifyMs = now
        lastNotifiedDone = lastDone
        lastNotifiedTotal = total
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(lastDone, total, lastText))
    }

    private fun scheduleTrailingNotifyFlush(delayMs: Long) {
        val handler = mainHandler ?: return
        if (pendingNotifyRunnable != null) return
        val runnable = Runnable {
            pendingNotifyRunnable = null
            postProgressNotificationNow()
        }
        pendingNotifyRunnable = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(50L))
    }

    private fun cancelPendingNotifyFlush() {
        pendingNotifyRunnable?.let { mainHandler?.removeCallbacks(it) }
        pendingNotifyRunnable = null
    }

    private fun stopKeepAliveInProcess() {
        keepAliveStarted = false
        cancelPendingNotifyFlush()
        stopIfIdle()
    }

    private fun acquireOrRefreshWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:InstallService").apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun startRun(pending: PendingRun) {
        val request = pending.request
        if (activeRun != null) {
            val error = OperationError(
                OperationErrorKind.BUSY,
                I18n.tr("已有装入提交正在进行，请稍后重试", "Another installation commit is already running. Try again shortly.")
            )
            val rejected = ConvertedSubmitResult(false, error, error.message, requiresReconciliation = false)
            publish(pending, MoveCommitResult(request.id, rejected, emptyList(), null))
            return
        }
        cancelPendingNotifyFlush()
        acquireOrRefreshWakeLock()
        activeRun = pending
        total = request.targets.size
        lastDone = 0
        lastText = I18n.tr("正在装入…", "Installing…")
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(lastDone, total, lastText))
        scope.launch {
            val result = try {
                val executed = withContext(Dispatchers.IO) {
                    installExecutor.move(
                        id = com.bd2toolsbox.core.model.OperationId(request.id),
                        shared = File(request.sharedPath),
                        stagingRoot = File(request.stagingPath),
                        targets = request.targets,
                        restoredTargets = request.removals
                    )
                }
                MoveCommitResult(request.id, executed.submission, executed.ledgerNotices, null)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                MoveCommitResult(
                    request.id,
                    null,
                    emptyList(),
                    I18n.tr("装入被中断：服务已停止", "Installation interrupted: service stopped")
                )
            } catch (e: Exception) {
                Log.e(TAG, "提交执行失败", e)
                AppLog.e(TAG, "提交执行失败", e, traceId = request.id)
                MoveCommitResult(request.id, null, emptyList(), e.message ?: e.javaClass.simpleName)
            }
            if (activeRun === pending) {
                activeRun = null
                stopIfIdle()
                publish(pending, result)
            }
        }
    }

    private fun publish(pending: PendingRun, result: MoveCommitResult) {
        _runResult.value = result
        pending.result.complete(result)
    }

    private fun stopIfIdle(startId: Int? = null) {
        val stillWanted = synchronized(stateLock) { keepAliveRequested || startInFlight }
        if (activeRun != null || keepAliveStarted || stillWanted || pendingRuns.isNotEmpty()) return
        if (startId != null && !stopSelfResult(startId)) return
        cancelPendingNotifyFlush()
        releaseWakeLock()
        synchronized(stateLock) {
            if (foregroundInstance === this) foregroundInstance = null
        }
        stopForegroundCompat()
        if (startId == null) stopSelf()
    }

    override fun onDestroy() {
        cancelPendingNotifyFlush()
        releaseWakeLock()
        synchronized(stateLock) {
            if (foregroundInstance === this) foregroundInstance = null
        }
        val interrupted = activeRun
        activeRun = null
        scope.cancel()
        if (interrupted != null) publish(interrupted, MoveCommitResult(
            interrupted.request.id,
            null,
            emptyList(),
            I18n.tr("装入被中断：服务已停止", "Installation interrupted: service stopped")
        ))
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun createChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                I18n.tr("转换与装入", "Mod Conversion & Install"),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = I18n.tr("转换 mod 并装入游戏时显示进度", "Shows progress while converting and installing mods")
            }
        )
    }

    private fun buildNotification(done: Int, total: Int, text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            MainActivity.createOpenTaskCenterIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val localizedText = I18n.localizeRuntimeNonNull(text).ifBlank {
            I18n.tr("处理中…", "Processing…")
        }
        val titleText = if (total > 0) {
            I18n.tr("正在转换并装入 $done/$total", "Converting & Installing $done/$total")
        } else {
            I18n.tr("正在转换并装入", "Converting & Installing")
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titleText)
            .setContentText(localizedText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(total, done, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /**
     * 收掉通知。STOP_FOREGROUND_REMOVE 只撤销「由 startForeground 关联的」那一条，
     * 而进度是用 notify() 按同 id 覆盖更新的、覆盖后它成了独立通知，
     * 所以必须再显式 cancel 一次 —— 少这一步的话跑完还挂着且划不掉
     * （PrepackService 那边实测过 flags 从 0x6a 变 0xa 仍在）。
     */
    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.w(TAG, "stopForeground 失败: ${e.message}")
        }
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
}
