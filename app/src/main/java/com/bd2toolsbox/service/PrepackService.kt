package com.bd2toolsbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.MainActivity
import com.bd2toolsbox.feature.preview.PrepackExecutor
import com.bd2toolsbox.feature.preview.PrepackTarget
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 批量预解包的前台服务。
 *
 * 这活儿原先跑在 `viewModelScope` 上：切到别的 app 仍会继续，但进程一旦被系统回收就中断。
 * 按 176 个产物的规模全解要十几分钟，期间息屏或切走较久，被回收是常态而非例外。
 * 前台服务 + 常驻通知把进程提到不易被杀的优先级，这才是长任务该有的载体。
 *
 * **为什么把循环整个搬过来，而不是只用服务「保活」**：若逻辑仍留在 ViewModel，
 * 用户退出界面时 ViewModel 会 onCleared、viewModelScope 随之取消，任务照样断——
 * 服务活着也没用。搬进来才真正与 UI 生命周期解耦。
 *
 * 进度经 [progress] 这个 companion 里的 StateFlow 回传。服务与 Activity 同进程，
 * 直接共享 Flow 即可，不必为此走 Binder 或广播。
 *
 * 中断安全性不依赖本服务：缓存是逐个提交的，所以无论被杀还是被取消，
 * 下次再点都会跳过已完成的接着做，不会白干。前台服务只是让「被杀」变得罕见。
 */
@AndroidEntryPoint // T16：本进程前台服务接入 Hilt；T18 字段注入 ModEngine
class PrepackService : Service() {

    /** T18：Kotlin–Python 引擎（Hilt 单例），代替旧的 ModdingService 静态桥。 */
    @javax.inject.Inject lateinit var modEngine: com.bd2toolsbox.core.engine.ModEngine

    /**
     * T20：字段注入，不再在 onCreate 里手工 `PreviewCacheRepository(applicationContext)`。
     * 这个仓库本身无内存态（纯文件系统操作），旧写法没有造成实际缓存分割 bug，但仍属于
     * T20 要求清理的「已迁移调用链的临时手工 factory / 重复构造」。
     */
    @javax.inject.Inject lateinit var previewCache: PreviewCacheRepository
    @javax.inject.Inject lateinit var prepackExecutor: PrepackExecutor

    /**
     * 一次预解包的进度。null 表示没在跑。
     *
     * [done]/[total] 是 bundle 级的整体进度，[current] 是当前那个的显示名，
     * [detail] 是它内部在干什么（「拷贝 62%」/「解包 12/48」）。
     *
     * 有 [detail] 是因为单个 bundle 要花几秒到几十秒（先从 SAF 拷几十 MB 的 __data，
     * 再跑 UnityPy 解包），期间 done 一动不动 —— 只看整体进度条会以为卡死了。
     */
    data class Progress(
        val done: Int,
        val total: Int,
        val current: String,
        val detail: String = ""
    )

    /** 待解包的一项。[treeUri] 是产物文件夹（bundle 名那层）的 SAF URI。 */

    companion object {
        private const val TAG = "PrepackService"
        private const val CHANNEL_ID = "prepack"
        private const val NOTIFICATION_ID = 1001

        /** 界面细进度的最小推送间隔（毫秒）。每推一次触发一次重组，不节流会刷爆。 */
        private const val PUSH_INTERVAL_MS = 150L

        /** 通知的最小更新间隔。notify 调太密会被系统限流丢弃，也没必要那么勤。 */
        private const val NOTIFY_INTERVAL_MS = 800L
        private const val WAKE_LOCK_TIMEOUT_MS = 45L * 60L * 1000L

        @Volatile
        private var activeInstance: PrepackService? = null

        const val ACTION_START = "com.bd2toolsbox.action.PREPACK_START"
        const val ACTION_CANCEL = "com.bd2toolsbox.action.PREPACK_CANCEL"

        /** 任务 ID（T24）：交接时校验，避免「后一次 start 的列表被当成前一次的」 */
        private const val EXTRA_TASK_ID = "taskId"

        private val _progress = MutableStateFlow<Progress?>(null)
        val progress: StateFlow<Progress?> = _progress.asStateFlow()

        /**
         * 待办目标的进程内交接。曾经走 Intent extras，但 1044 个目标（URI 里还带
         * 中文路径的百分号转义）会把 Binder 事务顶过 1MB 上限 —— startForegroundService
         * 直接抛 TransactionTooLargeException，任务根本起不来。服务与本 app 同进程
         * （manifest 无 android:process），companion 直传没有任何跨进程代价。
         * onStartCommand 取走后置空；START_NOT_STICKY 不会被系统重启，没有「重启后
         * 丢失」的窗口。
         */
        /**
         * 待办目标的进程内交接（T24：**带任务 ID**）。
         *
         * 以前只有一个裸列表：如果 start 成功但 onStartCommand 晚到，期间又来了
         * 第二次 start，服务取到的是**后一次**的列表却以为是前一次的 —— 任务与
         * 参数错配。现在连 ID 一起存，取走时校验 ID 一致，不一致就丢弃（宁可让用户
         * 重按一次，也不能拿错参数去写缓存）。
         */
        @Volatile
        private var pendingRun: PendingRun? = null

        /** 一次待执行的预解包：任务 ID + 目标。 */
        data class PendingRun(val id: String, val targets: List<PrepackTarget>)

        /** 返回 false 表示系统拒绝启动前台服务（与 InstallService.start 同口径，T15）。 */
        fun start(context: Context, targets: List<PrepackTarget>, taskId: String = java.util.UUID.randomUUID().toString()): Boolean {
            if (targets.isEmpty()) return true
            pendingRun = PendingRun(taskId, targets)
            val intent = Intent(context, PrepackService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TASK_ID, taskId)
            }
            // API 26+ 起后台启动的服务必须用 startForegroundService，且服务要在 5 秒内
            // 调 startForeground。正常由用户点击触发、app 在前台；但点完立刻切走时
            // Android 12+ 仍会抛 ForegroundServiceStartNotAllowedException。
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: Exception) {
                // 目标没被服务取走，清掉，免得下一次 start 带上这批旧目标
                pendingRun = null
                Log.w(TAG, "前台服务启动被拒: ${e.message}")
                false
            }
        }

        fun cancel(context: Context) {
            activeInstance?.let {
                it.requestCancelInProcess()
                return
            }
            val intent = Intent(context, PrepackService::class.java).apply {
                action = ACTION_CANCEL
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                // 服务已经不在了，进度归零就够了
                _progress.value = null
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * 取消旗标。worker.cancel() 只能取消协程，Chaquopy 的 python 调用是
     * 同步阻塞——靠这个旗标让进度回调（python 每个资产调一次）把取消
     * 传进 python，当前 mod 立刻收手，不用等它解完。
     */
    @Volatile
    private var cancelRequested = false

    private fun requestCancelInProcess() {
        Log.d(TAG, "收到取消")
        cancelRequested = true
        worker?.cancel()
        _progress.value = _progress.value?.copy(detail = I18n.tr("正在取消…", "Cancelling…"))
    }

    private fun acquireOrRefreshWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:PrepackService").apply {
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

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            requestCancelInProcess()
            return START_NOT_STICKY
        }

        val pending = pendingRun
        pendingRun = null
        val intentTaskId = intent?.getStringExtra(EXTRA_TASK_ID)
        if (pending != null && intentTaskId != null && pending.id != intentTaskId) {
            Log.w(TAG, "任务 ID 不匹配（交接 ${pending.id}，启动 $intentTaskId），丢弃本次交接")
            startForeground(NOTIFICATION_ID, buildNotification(0, 0, ""))
            stopSelf()
            return START_NOT_STICKY
        }
        val targets = pending?.targets.orEmpty()
        if (targets.isEmpty()) {
            startForeground(NOTIFICATION_ID, buildNotification(0, 0, ""))
            stopSelf()
            return START_NOT_STICKY
        }

        val prepText = I18n.tr("准备中…", "Preparing…")
        startForeground(NOTIFICATION_ID, buildNotification(0, targets.size, prepText))
        activeInstance = this

        if (_progress.value != null || worker?.isActive == true) {
            Log.d(TAG, "已有任务在跑，忽略本次请求")
            return START_NOT_STICKY
        }

        cancelRequested = false
        acquireOrRefreshWakeLock()
        _progress.value = Progress(0, targets.size, "", prepText)
        worker = scope.launch { run(targets) }
        return START_NOT_STICKY
    }

    private suspend fun run(targets: List<PrepackTarget>) {
        val ctx = applicationContext
        try {
            PythonRuntime.ensureStarted(ctx)

            var done = 0
            for (t in targets) {
                if (!currentCoroutineContext().isActive) {
                    Log.d(TAG, "已取消，停在 $done/${targets.size}")
                    break
                }
                Log.i(TAG, "预解包 ${done + 1}/${targets.size}: ${t.displayName}")
                val prepText = I18n.tr("准备中…", "Preparing…")
                _progress.value = Progress(done, targets.size, t.displayName, prepText)
                notify(done, targets.size, t.displayName, prepText)

                val tmp = File(ctx.cacheDir, "prepack_tmp")
                try {
                    tmp.parentFile?.mkdirs()
                    val doc = DocumentFile.fromTreeUri(ctx, Uri.parse(t.treeUri))
                        ?.findFile(t.hashDir)?.findFile("__data")
                    if (doc == null) { done++; continue }
                    val ins = ctx.contentResolver.openInputStream(doc.uri)
                    if (ins == null) { done++; continue }

                    ins.use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(256 * 1024)
                            var copied = 0L
                            var lastPush = 0L
                            while (true) {
                                if (cancelRequested || !currentCoroutineContext().isActive) break
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                copied += read
                                val now = System.currentTimeMillis()
                                if (now - lastPush >= PUSH_INTERVAL_MS) {
                                    lastPush = now
                                    val pct = if (t.size > 0)
                                        (copied * 100 / t.size).coerceIn(0, 100) else 0
                                    push(done, targets.size, t.displayName, I18n.tr("读取 $pct%", "Reading $pct%"))
                                }
                            }
                        }
                    }
                    if (cancelRequested || !currentCoroutineContext().isActive) break

                    val outDir = previewCache.prepareDir(t.bundleName, t.hashDir, t.size)
                    var lastPush = 0L
                    val (ok, _) = modEngine.unpackBundle(
                        tmp.absolutePath, outDir.absolutePath, fast = true
                    ) { line ->
                        // Python 侧每个 asset 报一次，形如
                        // "Processing asset 12/48: illust_charxxxx"。原先这个回调是空的 ——
                        // 进度明明有，只是被丢掉了，于是解包那几十秒界面全静止。
                        val now = System.currentTimeMillis()
                        if (now - lastPush >= PUSH_INTERVAL_MS) {
                            lastPush = now
                            push(done, targets.size, t.displayName, describeUnpack(line))
                        }
                        // 返回取消旗标（lambda 最后一行即返回值；回调跑在
                        // python 线程上，不能查协程 isActive，读旗标）
                        cancelRequested
                    }
                    if (cancelRequested || !currentCoroutineContext().isActive) {
                        prepackExecutor.discard(t)
                        break
                    }
                    // T24：判定与落地交给执行器（服务只负责跑）。
                    prepackExecutor.commit(
                        target = t,
                        unpackOk = ok,
                        fileNames = outDir.listFiles()
                            ?.filter { it.isFile }
                            ?.map { it.name }
                            .orEmpty()
                    )
                } catch (e: Exception) {
                    e.printStackTrace()
                    // 中途出错同样按「丢弃」处理（T24：走执行器）
                    prepackExecutor.discard(t)
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
                done++
                _progress.value = Progress(done, targets.size, t.displayName)
                notify(done, targets.size, t.displayName)
            }
            Log.d(TAG, "批量预解包结束: $done/${targets.size}")
        } finally {
            // 无论正常结束、出错还是被取消，这里都是唯一收场点：
            // python 调用真正返回后才清进度、收服务 —— 取消窗口内 progress
            // 一直非空，扫描入口的忙碌判定才靠得住（见 onStartCommand 注释）
            _progress.value = null
            releaseWakeLock()
            if (activeInstance === this) activeInstance = null
            stopForegroundCompat()
            stopSelf()
            worker = null
        }
    }

    // ---------------------------------------------------------------- 进度上报

    /**
     * 推一次细进度（界面 + 通知）。
     *
     * 通知另做一层节流：NotificationManager.notify 调太密会被系统限流丢弃，
     * 而且通知栏那行字疯狂闪也不好看。界面用 [PUSH_INTERVAL_MS]，通知用
     * [NOTIFY_INTERVAL_MS]（更长）。
     */
    private var lastNotifyMs = 0L

    private fun push(done: Int, total: Int, current: String, detail: String) {
        _progress.value = Progress(done, total, current, detail)
        val now = System.currentTimeMillis()
        if (now - lastNotifyMs >= NOTIFY_INTERVAL_MS) {
            lastNotifyMs = now
            notify(done, total, current, detail)
        }
    }

    /**
     * 把 Python 那句英文进度转成一句中文。
     *
     * 上游报的形如 "Processing asset 12/48: illust_charxxxx"，
     * 也有 "Starting to unpack ..." / "Successfully loaded bundle. Found 48 assets."。
     * 认不出来的一律说「解包中…」—— 与其把英文原文丢给用户，不如给个稳定的说法。
     */
    private fun describeUnpack(line: String): String {
        val m = Regex("""asset\s+(\d+)\s*/\s*(\d+)""", RegexOption.IGNORE_CASE).find(line)
        if (m != null) return I18n.tr("解包 ${m.groupValues[1]}/${m.groupValues[2]}", "Unpacking ${m.groupValues[1]}/${m.groupValues[2]}")
        if (line.contains("loaded bundle", true)) return I18n.tr("读取资源表…", "Reading asset table…")
        if (line.contains("complete", true)) return I18n.tr("收尾…", "Finalizing…")
        return I18n.tr("解包中…", "Unpacking…")
    }

    // ---------------------------------------------------------------- 通知

    private fun createChannel() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            I18n.tr("批量预解包", "Batch Pre-unpack"),
            NotificationManager.IMPORTANCE_LOW
        )
        ch.description = I18n.tr("显示批量预解包的进度", "Shows progress for batch pre-unpacking")
        ch.setShowBadge(false)
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(
        done: Int,
        total: Int,
        current: String,
        detail: String = ""
    ): Notification {
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            MainActivity.createOpenTaskCenterIntent(this),
            pendingFlags
        )
        val cancelIntent = PendingIntent.getService(
            this,
            NOTIFICATION_ID + 1,
            Intent(this, PrepackService::class.java).apply { action = ACTION_CANCEL },
            pendingFlags
        )

        val localizedDetail = I18n.localizeRuntimeNonNull(detail)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(I18n.tr("批量预解包 $done/$total", "Pre-unpacking $done/$total"))
            .setContentText(if (localizedDetail.isBlank()) current else "$current · $localizedDetail")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(total, done, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, I18n.tr("取消", "Cancel"), cancelIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun notify(done: Int, total: Int, current: String, detail: String = "") {
        try {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            mgr.notify(NOTIFICATION_ID, buildNotification(done, total, current, detail))
        } catch (e: Exception) {
            // 用户拒了通知权限（Android 13+）时会走到这里。任务照跑，只是看不见进度——
            // 前台服务的保活效果不依赖通知能否显示。
            Log.d(TAG, "更新通知失败（可能未授予通知权限）: ${e.message}")
        }
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
            // 还得显式 cancel 一次。STOP_FOREGROUND_REMOVE 只撤销「由 startForeground
            // 关联的」那条通知，而进度是用 NotificationManager.notify() 按同一 id 覆盖
            // 更新的 —— 覆盖之后它就成了一条独立通知，stopForeground 撤不掉。
            // 实测漏这一步的后果：任务结束后通知一直挂着，且因为 setOngoing(true)
            // 用户连划都划不掉（flags 从 0x6a 变 0xa，只是少了前台服务标志）。
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
        scope.cancel()
        _progress.value = null
    }
}
