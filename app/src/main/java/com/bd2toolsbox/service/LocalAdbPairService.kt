package com.bd2toolsbox.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.bd2toolsbox.MainActivity
import com.bd2toolsbox.R
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbDiscovery
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.LocalAdbPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 内置无线调试前台辅助服务（Android 11+ / API 30+）。
 *
 * 支持两种极简模式：
 * 1. **首次配对模式（[ACTION_START]）**：监听 `_adb-tls-pairing._tcp.`，
 *    一旦系统弹出「使用配对码配对设备」弹窗，立即发出高优先级带轻震动的悬浮通知（含 `RemoteInput`），
 *    用户在系统设置界面**不关闭弹窗、直接下拉通知栏输入 6 位配对码**即可自动完成配对与桥接启动；
 *    同时通过 mDNS 把最新端口实时回传给分屏/小窗界面自动填入。
 * 2. **已配对自动重连模式（[ACTION_START_AUTO_CONNECT]）**：监听 `_adb-tls-connect._tcp.`，
 *    用户只需在系统设置里把「无线调试」开关拨开，服务秒级感知并静默连上、拉起常驻桥接，
 *    发一条「已就绪，点此返回」通知后自动退出。
 */
class LocalAdbPairService : Service() {

    companion object {
        private const val TAG = "LocalAdbPairService"
        private const val CHANNEL_STATUS = "local_adb_pair_status"
        private const val LEGACY_CHANNEL_INPUT = "local_adb_pair_input"
        private const val CHANNEL_INPUT = "local_adb_pair_input_v2"
        private const val NOTIFICATION_ID_FG = 4031
        private const val NOTIFICATION_ID_RESULT = 4032
        private const val NOTIFICATION_ID_INPUT = 4033

        private const val ACTION_START = "com.bd2toolsbox.localadb.ACTION_START_PAIRING"
        private const val ACTION_START_AUTO_CONNECT = "com.bd2toolsbox.localadb.ACTION_START_AUTO_CONNECT"
        private const val ACTION_SUBMIT_CODE = "com.bd2toolsbox.localadb.ACTION_SUBMIT_CODE"
        private const val ACTION_SUBMIT_MANUAL_PAIR = "com.bd2toolsbox.localadb.ACTION_SUBMIT_MANUAL_PAIR"
        private const val ACTION_STOP = "com.bd2toolsbox.localadb.ACTION_STOP_PAIRING"
        private const val KEY_REMOTE_PAIR_CODE = "key_pair_code"
        private const val KEY_REMOTE_MANUAL_PAIR = "key_manual_pair"
        private val NUMBER_TOKEN_REGEX = Regex("\\d+")

        fun start(context: Context): Boolean = startAction(context, ACTION_START)

        fun startAutoConnect(context: Context): Boolean = startAction(context, ACTION_START_AUTO_CONNECT)

        /**
         * 解析通知栏手动兜底输入的「端口 + 6 位配对码」，如 `37281 123456`、`37281:123456`、`123456 37281`。
         * 仅在能明确区分出有效端口（1..65535）与 6 位数字配对码时返回结果。
         */
        internal fun parseManualPortAndCode(raw: String): Pair<Int, String>? {
            val parts = NUMBER_TOKEN_REGEX.findAll(raw).map { it.value }.toList()
            if (parts.size != 2) return null
            val first = parts[0]
            val second = parts[1]
            val firstPort = first.toIntOrNull()?.takeIf { it in 1..65535 }
            val secondPort = second.toIntOrNull()?.takeIf { it in 1..65535 }
            return when {
                first.length in 1..5 && firstPort != null && second.length == 6 -> firstPort to second
                second.length in 1..5 && secondPort != null && first.length == 6 -> secondPort to first
                else -> null
            }
        }

        private fun startAction(context: Context, action: String): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val intent = Intent(context, LocalAdbPairService::class.java).apply { this.action = action }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure {
                AppLog.w(TAG, "Failed to start LocalAdbPairService ($action)", it)
            }.getOrDefault(false)
        }

        fun clearOngoingNotifications(context: Context) {
            runCatching {
                val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
                nm.cancel(NOTIFICATION_ID_FG)
                nm.cancel(NOTIFICATION_ID_INPUT)
            }
        }

        private fun scheduleDelayedNotificationSweep(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                Handler(Looper.getMainLooper()).postDelayed(
                    { clearOngoingNotifications(appCtx) },
                    350L
                )
            }
        }

        fun stop(context: Context) {
            clearOngoingNotifications(context)
            runCatching {
                context.stopService(Intent(context, LocalAdbPairService::class.java))
            }
            scheduleDelayedNotificationSweep(context)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pairingDiscovery: LocalAdbDiscovery? = null
    private var connectDiscovery: LocalAdbDiscovery? = null
    private val autoConnecting = AtomicBoolean(false)
    // 正在执行本服务自身发起的配对/自动重连流程时，阻止 onCreate 观察者抢先 stopSelf 吞掉完成通知。
    private val ownActionActive = AtomicBoolean(false)
    private val serviceStopped = AtomicBoolean(false)
    // 每次停止或重启 mDNS 监听递增代次，彻底阻断异步 NSD 回调在服务退出后把常驻通知重新顶回通知栏。
    private val discoveryGeneration = AtomicInteger(0)

    @Volatile
    private var discoveredEndpoint: LocalAdbDiscovery.Endpoint? = null

    @Volatile
    private var lastAnnouncedPort: Int? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceStopped.set(false)
        ensureChannels()
        // 若用户通过分屏/小窗在 App 内直接完成了连接，自动收尾并退出前台服务，不留多余通知。
        serviceScope.launch {
            GameFileAccess.router().localAdbController.status.collectLatest { status ->
                if (status.phase == LocalAdbPhase.CONNECTED && !ownActionActive.get()) {
                    finishAndStopService(postReady = false)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            stopSelf()
            return START_NOT_STICKY
        }
        val controller = GameFileAccess.router().localAdbController
        controller.initialize(applicationContext)

        when (intent?.action) {
            ACTION_STOP -> {
                finishAndStopService(postReady = false)
                return START_NOT_STICKY
            }

            ACTION_SUBMIT_CODE -> {
                if (controller.isConnected()) {
                    finishAndStopService(postReady = false)
                    return START_NOT_STICKY
                }
                val input = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REMOTE_PAIR_CODE)?.toString()
                handleSubmittedCode(input.orEmpty(), allowManualFallback = true)
                return START_NOT_STICKY
            }

            ACTION_SUBMIT_MANUAL_PAIR -> {
                if (controller.isConnected()) {
                    finishAndStopService(postReady = false)
                    return START_NOT_STICKY
                }
                val input = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REMOTE_MANUAL_PAIR)?.toString()
                handleSubmittedCode(input.orEmpty(), allowManualFallback = true, fromWaitingPrompt = true)
                return START_NOT_STICKY
            }

            ACTION_START_AUTO_CONNECT -> {
                if (controller.isConnected()) {
                    finishAndStopService(postReady = false)
                    return START_NOT_STICKY
                }
                serviceStopped.set(false)
                promoteToForeground(buildAutoConnectWaitingNotification())
                startAutoConnectDiscovery()
                return START_NOT_STICKY
            }

            else -> {
                if (controller.isConnected()) {
                    finishAndStopService(postReady = false)
                    return START_NOT_STICKY
                }
                serviceStopped.set(false)
                promoteToForeground(buildWaitingNotification())
                startPairingDiscovery()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        serviceStopped.set(true)
        stopAllDiscovery()
        clearOngoingNotifications(applicationContext)
        scheduleDelayedNotificationSweep(applicationContext)
        GameFileAccess.router().localAdbController.updatePairingDiscovery(listening = false, pairingPort = null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun finishAndStopService(postReady: Boolean, readyDetail: String? = null) {
        serviceStopped.set(true)
        stopAllDiscovery()
        GameFileAccess.router().localAdbController.updatePairingDiscovery(listening = false, pairingPort = null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        clearOngoingNotifications(applicationContext)
        if (postReady && !readyDetail.isNullOrBlank()) {
            postCompletionNotification(success = true, detail = readyDetail)
        }
        scheduleDelayedNotificationSweep(applicationContext)
        stopSelf()
    }

    private fun promoteToForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID_FG, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID_FG, notification)
        }
    }

    private fun startPairingDiscovery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        stopAllDiscovery()
        val gen = discoveryGeneration.get()
        val controller = GameFileAccess.router().localAdbController
        controller.updatePairingDiscovery(
            listening = true,
            pairingPort = null,
            message = I18n.tr(
                "等待打开「使用配对码配对设备」…",
                "Waiting for \"Pair device with pairing code\"…"
            )
        )
        val discovery = LocalAdbDiscovery(applicationContext, LocalAdbDiscovery.TYPE_TLS_PAIRING) { endpoint ->
            if (serviceStopped.get() || discoveryGeneration.get() != gen || controller.isConnected()) {
                return@LocalAdbDiscovery
            }
            discoveredEndpoint = endpoint
            val nm = getSystemService(NotificationManager::class.java) ?: return@LocalAdbDiscovery
            if (endpoint != null) {
                val isNewPort = lastAnnouncedPort != endpoint.port
                lastAnnouncedPort = endpoint.port
                AppLog.i(TAG, "Discovered ADB pairing service", fields = mapOf("host" to endpoint.host, "port" to endpoint.port))
                controller.updatePairingDiscovery(
                    listening = true,
                    pairingPort = endpoint.port,
                    message = I18n.tr(
                        "已识别配对端口 ${endpoint.port}，请在通知栏输入 6 位配对码。",
                        "Pairing port ${endpoint.port} detected. Enter the 6-digit code in the notification."
                    )
                )
                if (serviceStopped.get() || discoveryGeneration.get() != gen || controller.isConnected()) {
                    return@LocalAdbDiscovery
                }
                nm.notify(NOTIFICATION_ID_FG, buildWaitingNotification(detectedPort = endpoint.port))
                if (isNewPort) {
                    // 先取消再发，确保重开系统配对弹窗换了新端口时再次弹出顶部悬浮横幅。
                    cancelInputNotification()
                }
                nm.notify(NOTIFICATION_ID_INPUT, buildCodeInputNotification(endpoint.port, retryReason = null))
            } else {
                lastAnnouncedPort = null
                cancelInputNotification()
                if (serviceStopped.get() || discoveryGeneration.get() != gen || controller.isConnected()) {
                    return@LocalAdbDiscovery
                }
                controller.updatePairingDiscovery(
                    listening = true,
                    pairingPort = null,
                    message = I18n.tr(
                        "等待打开「使用配对码配对设备」…",
                        "Waiting for \"Pair device with pairing code\"…"
                    )
                )
                nm.notify(NOTIFICATION_ID_FG, buildWaitingNotification())
            }
        }
        pairingDiscovery = discovery
        discovery.start()
    }

    private fun startAutoConnectDiscovery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        stopAllDiscovery()
        val gen = discoveryGeneration.get()
        autoConnecting.set(false)
        val controller = GameFileAccess.router().localAdbController
        // 已配对等待重连时不切入 PAIRING_LISTENING，避免误触发配对码页面。
        controller.updatePairingDiscovery(listening = false, pairingPort = null)
        val discovery = LocalAdbDiscovery(applicationContext, LocalAdbDiscovery.TYPE_TLS_CONNECT) { endpoint ->
            if (serviceStopped.get() || discoveryGeneration.get() != gen || controller.isConnected()) {
                return@LocalAdbDiscovery
            }
            if (endpoint == null) return@LocalAdbDiscovery
            if (!autoConnecting.compareAndSet(false, true)) return@LocalAdbDiscovery
            ownActionActive.set(true)
            AppLog.i(TAG, "Auto-connect discovered ADB TLS service", fields = mapOf("host" to endpoint.host, "port" to endpoint.port))
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(
                NOTIFICATION_ID_FG,
                buildStatusNotification(
                    title = I18n.tr("正在自动连接…", "Connecting automatically…"),
                    text = I18n.tr("已检测到无线调试开关，请稍候", "Wireless debugging detected, please wait")
                )
            )
            serviceScope.launch {
                try {
                    val (ok, detail) = controller.connectAndStartBridge(
                        explicitHost = endpoint.host,
                        explicitPort = endpoint.port,
                    )
                    if (ok) {
                        finishAndStopService(
                            postReady = true,
                            readyDetail = I18n.tr(
                                "连接已就绪，点击返回应用（此时可关闭无线调试）。",
                                "Ready to install mods. Tap to return (Wireless debugging may be turned off)."
                            )
                        )
                    } else if (!serviceStopped.get() && !controller.isConnected()) {
                        autoConnecting.set(false)
                        nm?.notify(
                            NOTIFICATION_ID_FG,
                            buildAutoConnectWaitingNotification(extraText = detail)
                        )
                    }
                } finally {
                    ownActionActive.set(false)
                }
            }
        }
        connectDiscovery = discovery
        discovery.start()
    }

    private fun stopAllDiscovery() {
        discoveryGeneration.incrementAndGet()
        pairingDiscovery?.stop()
        pairingDiscovery = null
        connectDiscovery?.stop()
        connectDiscovery = null
        discoveredEndpoint = null
        lastAnnouncedPort = null
        autoConnecting.set(false)
    }

    private fun handleSubmittedCode(
        rawInput: String,
        allowManualFallback: Boolean,
        fromWaitingPrompt: Boolean = false,
    ) {
        val nm = getSystemService(NotificationManager::class.java)
        val manualPair = if (allowManualFallback) parseManualPortAndCode(rawInput) else null
        val digitsOnly = rawInput.filter { it.isDigit() }

        serviceScope.launch {
            var endpoint = discoveredEndpoint
            if (manualPair == null && endpoint == null && digitsOnly.length == 6) {
                // 给正在路上的 mDNS 回调留一点缓冲，避免刚弹出弹窗就提交误判端口未就绪。
                delay(600L)
                endpoint = discoveredEndpoint
            }

            val targetHost: String?
            val targetPort: Int
            val targetCode: String

            when {
                manualPair != null -> {
                    targetHost = endpoint?.host
                    targetPort = manualPair.first
                    targetCode = manualPair.second
                }
                endpoint != null && digitsOnly.length == 6 -> {
                    targetHost = endpoint.host
                    targetPort = endpoint.port
                    targetCode = digitsOnly
                }
                endpoint != null -> {
                    nm?.notify(
                        NOTIFICATION_ID_INPUT,
                        buildCodeInputNotification(
                            endpoint.port,
                            retryReason = I18n.tr("请输入 6 位数字配对码", "Please enter 6 digits")
                        )
                    )
                    return@launch
                }
                fromWaitingPrompt -> {
                    nm?.notify(
                        NOTIFICATION_ID_FG,
                        buildWaitingNotification(
                            extraText = I18n.tr(
                                "格式有误：请输入「端口 空格 6位配对码」（如 37281 123456），并保持弹窗开启。",
                                "Invalid format: enter \"port 6-digit-code\" (e.g. 37281 123456) while keeping the dialog open."
                            )
                        )
                    )
                    return@launch
                }
                else -> {
                    cancelInputNotification()
                    nm?.notify(
                        NOTIFICATION_ID_FG,
                        buildWaitingNotification(
                            extraText = I18n.tr(
                                "系统配对弹窗已关闭，请重新打开「使用配对码配对设备」并保持开启。",
                                "Pairing dialog closed. Reopen \"Pair device with pairing code\" and keep it open."
                            )
                        )
                    )
                    return@launch
                }
            }

            ownActionActive.set(true)
            dismissRemoteInputOnSubmit()
            nm?.notify(
                NOTIFICATION_ID_FG,
                buildStatusNotification(
                    title = I18n.tr("正在配对并连接…", "Pairing & connecting…"),
                    text = I18n.tr("端口 $targetPort · 请稍候", "Port $targetPort · Please wait…")
                )
            )

            try {
                val controller = GameFileAccess.router().localAdbController
                val (ok, message) = controller.pairAndConnect(targetHost, targetPort, targetCode)
                if (ok) {
                    finishAndStopService(
                        postReady = true,
                        readyDetail = I18n.tr(
                            "连接已就绪，点击返回应用（此时可关闭无线调试）。",
                            "Connected. Tap to return to BD2 ToolsBox."
                        )
                    )
                } else if (!serviceStopped.get() && !controller.isConnected()) {
                    val activePort = discoveredEndpoint?.port
                    if (activePort != null) {
                        nm?.notify(NOTIFICATION_ID_FG, buildWaitingNotification(detectedPort = activePort))
                        nm?.notify(NOTIFICATION_ID_INPUT, buildCodeInputNotification(activePort, retryReason = message))
                    } else {
                        cancelInputNotification()
                        nm?.notify(NOTIFICATION_ID_FG, buildWaitingNotification(extraText = message))
                    }
                }
            } finally {
                ownActionActive.set(false)
            }
        }
    }

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        // 清理旧版静默渠道（旧版关闭了声音和震动，Android 会降级屏蔽 Heads-up 横幅）。
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_INPUT) }
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS,
            I18n.tr("无线调试连接状态", "Wireless ADB Status"),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = I18n.tr("无线调试配对或自动重连期间的后台状态", "Background status during Wireless ADB pairing or auto-reconnect")
        }
        val inputChannel = NotificationChannel(
            CHANNEL_INPUT,
            I18n.tr("配对码快捷输入与完成提醒", "Pairing Code Input & Ready Alert"),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = I18n.tr("识别到配对窗口时弹出悬浮输入框，连接就绪时提醒返回", "Shows floating code input when pairing dialog opens and notifies when ready")
            // 保留短促轻震动，确保 Android 11–16 与主流国产 ROM 满足顶部悬浮横幅弹出条件。
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 50L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(statusChannel)
        nm.createNotificationChannel(inputChannel)
    }

    private fun buildWaitingNotification(
        extraText: String? = null,
        detectedPort: Int? = null,
    ): Notification {
        val title = if (detectedPort != null) {
            I18n.tr("无线调试配对服务运行中", "Wireless ADB Pairing Active")
        } else {
            I18n.tr("等待系统配对弹窗", "Waiting for Pairing Dialog")
        }
        val body = extraText ?: if (detectedPort != null) {
            I18n.tr(
                "已识别端口 $detectedPort，请在上方通知中输入 6 位配对码。",
                "Port $detectedPort detected. Enter the 6-digit code in the notification above."
            )
        } else {
            I18n.tr(
                "请打开「使用配对码配对设备」并保持开启，系统将自动识别端口。",
                "Open \"Pair with pairing code\" and keep it open for auto-detection."
            )
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notif_wireless)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setGroup("local_adb_bg")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        // 尚未发现端口时，提供通知栏手动兜底输入（端口 + 6 位码），全程同样无需切回 App 关弹窗。
        if (detectedPort == null) {
            val manualInput = RemoteInput.Builder(KEY_REMOTE_MANUAL_PAIR)
                .setLabel(I18n.tr("端口与配对码（如 37281 123456）", "Port & 6-digit code (e.g. 37281 123456)"))
                .build()
            val manualIntent = Intent(this, LocalAdbPairService::class.java).apply { action = ACTION_SUBMIT_MANUAL_PAIR }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val manualPending = PendingIntent.getService(this, 43, manualIntent, flags)
            val manualAction = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_edit,
                I18n.tr("手动输入", "Manual Input"),
                manualPending
            )
                .addRemoteInput(manualInput)
                .setAllowGeneratedReplies(false)
                .setShowsUserInterface(false)
                .build()
            builder.addAction(manualAction)
        }

        // 注意：配对监听期间不设跳回 MainActivity 的 contentIntent，避免误点通知关掉系统配对弹窗。
        return builder
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildAutoConnectWaitingNotification(extraText: String? = null): Notification {
        val body = extraText ?: I18n.tr(
            "开启「无线调试」后将自动连接。",
            "Enable \"Wireless debugging\" to auto-connect."
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notif_wireless)
            .setContentTitle(I18n.tr("等待开启无线调试", "Waiting for Wireless Debugging"))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setGroup("local_adb_bg")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildCodeInputNotification(port: Int, retryReason: String?): Notification {
        val remoteInput = RemoteInput.Builder(KEY_REMOTE_PAIR_CODE)
            .setLabel(I18n.tr("请输入 6 位配对码", "6-digit pairing code"))
            .build()
        val replyIntent = Intent(this, LocalAdbPairService::class.java).apply { action = ACTION_SUBMIT_CODE }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val replyPending = PendingIntent.getService(this, 41, replyIntent, flags)
        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            I18n.tr("输入配对码", "Enter Code"),
            replyPending
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .setShowsUserInterface(false)
            .build()

        val text = retryReason ?: I18n.tr(
            "请点击「输入配对码」提交 6 位配对码",
            "Tap \"Enter Code\" to submit the 6-digit code"
        )
        // 不设跳回 App 的 contentIntent，且设为非 ongoing 高优消息，最大化触发顶部悬浮横幅且防止误点关弹窗。
        return NotificationCompat.Builder(this, CHANNEL_INPUT)
            .setSmallIcon(R.drawable.ic_notif_wireless)
            .setContentTitle(I18n.tr("无线调试配对 · 端口 $port", "Wireless Pairing · Port $port"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setGroup("local_adb_input")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setOngoing(false)
            .setOnlyAlertOnce(false)
            .addAction(replyAction)
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildStatusNotification(title: String, text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_notif_wireless)
            .setContentTitle(title)
            .setContentText(text)
            .setGroup("local_adb_bg")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()

    private fun postCompletionNotification(success: Boolean, detail: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(this, CHANNEL_INPUT)
            .setSmallIcon(R.drawable.ic_notif_wireless)
            .setContentTitle(
                if (success) I18n.tr("无线调试已连接就绪", "Wireless ADB Ready")
                else I18n.tr("无线调试连接失败", "Wireless ADB Failed")
            )
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setGroup("local_adb_result")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .build()
        nm.notify(NOTIFICATION_ID_RESULT, notif)
    }

    /**
     * Android 11+ 收到 RemoteInput 回复后，若 0ms 连发 `notify + cancel`，HyperOS 等系统会吞掉 `cancel`
     * 导致替换通知常驻；先用带 1.2s 自动超时的非 RemoteInput 通知结束回复态，再延迟 120ms 主动取消。
     * 配对成功时只做 `cancel`，绝不再向 `NOTIFICATION_ID_INPUT` 重发通知。
     */
    private fun dismissRemoteInputOnSubmit() {
        val appCtx = applicationContext
        runCatching {
            val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
            val cleared = NotificationCompat.Builder(appCtx, CHANNEL_STATUS)
                .setSmallIcon(R.drawable.ic_notif_wireless)
                .setContentTitle(I18n.tr("已提交配对码", "Pairing code submitted"))
                .setGroup("local_adb_input")
                .setOngoing(false)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(1_200L)
                .build()
            nm.notify(NOTIFICATION_ID_INPUT, cleared)
            Handler(Looper.getMainLooper()).postDelayed(
                { runCatching { nm.cancel(NOTIFICATION_ID_INPUT) } },
                120L
            )
        }
    }

    private fun cancelInputNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID_INPUT)
        }
    }

    private fun openAppPendingIntent(): PendingIntent {
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            40,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun stopPairingPendingIntent(): PendingIntent {
        val stopIntent = Intent(this, LocalAdbPairService::class.java).apply { action = ACTION_STOP }
        return PendingIntent.getService(
            this,
            42,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
