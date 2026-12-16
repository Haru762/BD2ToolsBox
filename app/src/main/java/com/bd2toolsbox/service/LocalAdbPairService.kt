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
import android.os.IBinder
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 内置无线调试前台辅助服务（Android 11+ / API 30+）。
 *
 * 支持两种极简模式：
 * 1. **首次配对模式（[ACTION_START]）**：监听 `_adb-tls-pairing._tcp.`，
 *    一旦系统弹出配对窗口，立即弹出带 `RemoteInput` 输入框的通知，同时把端口回传给界面
 *    （支持通知栏直接回复或分屏/切回 6 格验证码直输，均无需手动填端口）。
 * 2. **已配对自动重连模式（[ACTION_START_AUTO_CONNECT]）**：监听 `_adb-tls-connect._tcp.`，
 *    用户只需在系统设置里把「无线调试」开关拨开，服务秒级感知并静默连上、拉起常驻桥接，
 *    发一条「已就绪，点击返回」通知后自动退出，无需回到 App 再点一次连接按钮。
 */
class LocalAdbPairService : Service() {

    companion object {
        private const val TAG = "LocalAdbPairService"
        private const val CHANNEL_STATUS = "local_adb_pair_status"
        private const val CHANNEL_INPUT = "local_adb_pair_input"
        private const val NOTIFICATION_ID_FG = 4031
        private const val NOTIFICATION_ID_RESULT = 4032
        private const val NOTIFICATION_ID_INPUT = 4033

        private const val ACTION_START = "com.bd2toolsbox.localadb.ACTION_START_PAIRING"
        private const val ACTION_START_AUTO_CONNECT = "com.bd2toolsbox.localadb.ACTION_START_AUTO_CONNECT"
        private const val ACTION_SUBMIT_CODE = "com.bd2toolsbox.localadb.ACTION_SUBMIT_CODE"
        private const val ACTION_STOP = "com.bd2toolsbox.localadb.ACTION_STOP_PAIRING"
        private const val KEY_REMOTE_PAIR_CODE = "key_pair_code"

        fun start(context: Context): Boolean = startAction(context, ACTION_START)

        fun startAutoConnect(context: Context): Boolean = startAction(context, ACTION_START_AUTO_CONNECT)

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

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, LocalAdbPairService::class.java))
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pairingDiscovery: LocalAdbDiscovery? = null
    private var connectDiscovery: LocalAdbDiscovery? = null
    private val autoConnecting = AtomicBoolean(false)

    @Volatile
    private var discoveredEndpoint: LocalAdbDiscovery.Endpoint? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
        // 若用户通过 App 内 6 格输入框直接完成了连接，自动收尾并退出前台服务，不留多余通知。
        serviceScope.launch {
            GameFileAccess.router().localAdbController.status.collectLatest { status ->
                if (status.phase == LocalAdbPhase.CONNECTED) {
                    stopAllDiscovery()
                    cancelInputNotification()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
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
                stopAllDiscovery()
                cancelInputNotification()
                controller.updatePairingDiscovery(listening = false, pairingPort = null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SUBMIT_CODE -> {
                val input = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REMOTE_PAIR_CODE)?.toString()
                handleSubmittedCode(input.orEmpty())
                return START_NOT_STICKY
            }

            ACTION_START_AUTO_CONNECT -> {
                promoteToForeground(buildAutoConnectWaitingNotification())
                startAutoConnectDiscovery()
                return START_NOT_STICKY
            }

            else -> {
                promoteToForeground(buildWaitingNotification())
                startPairingDiscovery()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        stopAllDiscovery()
        cancelInputNotification()
        GameFileAccess.router().localAdbController.updatePairingDiscovery(listening = false, pairingPort = null)
        serviceScope.cancel()
        super.onDestroy()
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
            discoveredEndpoint = endpoint
            val nm = getSystemService(NotificationManager::class.java) ?: return@LocalAdbDiscovery
            if (endpoint != null) {
                AppLog.i(TAG, "Discovered ADB pairing service", fields = mapOf("host" to endpoint.host, "port" to endpoint.port))
                controller.updatePairingDiscovery(
                    listening = true,
                    pairingPort = endpoint.port,
                    message = I18n.tr(
                        "已识别配对窗口（端口 ${endpoint.port}），直接输入 6 位码即可",
                        "Pairing dialog detected (port ${endpoint.port}). Enter the 6-digit code."
                    )
                )
                nm.notify(NOTIFICATION_ID_INPUT, buildCodeInputNotification(endpoint.port, retryReason = null))
            } else {
                cancelInputNotification()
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
        autoConnecting.set(false)
        val controller = GameFileAccess.router().localAdbController
        controller.updatePairingDiscovery(
            listening = true,
            pairingPort = null,
            message = I18n.tr(
                "打开系统「无线调试」开关后将自动连接…",
                "Turn on \"Wireless debugging\" to connect automatically…"
            )
        )
        val discovery = LocalAdbDiscovery(applicationContext, LocalAdbDiscovery.TYPE_TLS_CONNECT) { endpoint ->
            if (endpoint == null) return@LocalAdbDiscovery
            if (!autoConnecting.compareAndSet(false, true)) return@LocalAdbDiscovery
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
                val (ok, detail) = controller.connectAndStartBridge(
                    explicitHost = endpoint.host,
                    explicitPort = endpoint.port,
                )
                if (ok) {
                    stopAllDiscovery()
                    postCompletionNotification(
                        success = true,
                        detail = I18n.tr(
                            "已连接就绪，点此返回装入 Mod（现在可关闭无线调试）",
                            "Ready to install mods. Tap to return (you can now turn off Wireless debugging)."
                        )
                    )
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    autoConnecting.set(false)
                    nm?.notify(
                        NOTIFICATION_ID_FG,
                        buildAutoConnectWaitingNotification(extraText = detail)
                    )
                }
            }
        }
        connectDiscovery = discovery
        discovery.start()
    }

    private fun stopAllDiscovery() {
        pairingDiscovery?.stop()
        pairingDiscovery = null
        connectDiscovery?.stop()
        connectDiscovery = null
        discoveredEndpoint = null
        autoConnecting.set(false)
    }

    private fun handleSubmittedCode(rawCode: String) {
        val endpoint = discoveredEndpoint
        val nm = getSystemService(NotificationManager::class.java)
        if (endpoint == null) {
            cancelInputNotification()
            nm?.notify(
                NOTIFICATION_ID_FG,
                buildWaitingNotification(
                    extraText = I18n.tr(
                        "配对窗口已关闭，请重新点击「使用配对码配对设备」。",
                        "Pairing window closed. Reopen \"Pair device with pairing code\"."
                    )
                )
            )
            return
        }
        val code = rawCode.filter { it.isDigit() }
        if (code.length != 6) {
            nm?.notify(
                NOTIFICATION_ID_INPUT,
                buildCodeInputNotification(
                    endpoint.port,
                    retryReason = I18n.tr("请输入 6 位数字配对码", "Please enter 6 digits")
                )
            )
            return
        }
        cancelInputNotification()
        nm?.notify(
            NOTIFICATION_ID_FG,
            buildStatusNotification(
                title = I18n.tr("正在配对并连接…", "Pairing & connecting…"),
                text = I18n.tr("请稍候，完成后将自动通知", "Please wait…")
            )
        )

        serviceScope.launch {
            val controller = GameFileAccess.router().localAdbController
            val (ok, message) = controller.pairAndConnect(endpoint.host, endpoint.port, code)
            if (ok) {
                stopAllDiscovery()
                cancelInputNotification()
                postCompletionNotification(
                    success = true,
                    detail = I18n.tr(
                        "已连接，点此返回装入 Mod（可关无线调试）",
                        "Connected. Tap to return to BD2 ToolsBox."
                    )
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                val activePort = discoveredEndpoint?.port
                if (activePort != null) {
                    nm?.notify(NOTIFICATION_ID_INPUT, buildCodeInputNotification(activePort, retryReason = message))
                } else {
                    cancelInputNotification()
                    nm?.notify(NOTIFICATION_ID_FG, buildWaitingNotification(extraText = message))
                }
            }
        }
    }

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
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
            description = I18n.tr("检测到系统配对弹窗时显示 6 位码输入框，连接就绪时提醒返回", "Shows quick 6-digit input when pairing dialog opens and notifies when ready")
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(statusChannel)
        nm.createNotificationChannel(inputChannel)
    }

    private fun buildWaitingNotification(extraText: String? = null): Notification {
        val body = extraText ?: I18n.tr(
            "点「使用配对码配对设备」后，在此输入 6 位码。",
            "Tap \"Pair with pairing code\", then enter the 6 digits here."
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(I18n.tr("等待配对码窗口", "Waiting for Pairing Code"))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildAutoConnectWaitingNotification(extraText: String? = null): Notification {
        val body = extraText ?: I18n.tr(
            "拨开「无线调试」开关即可自动连上。",
            "Turn on \"Wireless debugging\" to auto-connect."
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(I18n.tr("等待开启无线调试", "Waiting for Wireless Debugging"))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildCodeInputNotification(port: Int, retryReason: String?): Notification {
        val remoteInput = RemoteInput.Builder(KEY_REMOTE_PAIR_CODE)
            .setLabel(I18n.tr("6 位配对码", "6-digit code"))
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
            "已识别配对端口 $port，点下方「输入配对码」填入 6 位数字即可自动连上。",
            "Detected port $port. Tap \"Enter Code\" and submit the 6 digits."
        )
        return NotificationCompat.Builder(this, CHANNEL_INPUT)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(I18n.tr("在这里输入 6 位配对码", "Enter 6-Digit Pairing Code"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setOngoing(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(replyAction)
            .addAction(0, I18n.tr("取消", "Cancel"), stopPairingPendingIntent())
            .build()
    }

    private fun buildStatusNotification(title: String, text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    private fun postCompletionNotification(success: Boolean, detail: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(this, CHANNEL_INPUT)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(
                if (success) I18n.tr("无线调试已连接就绪", "Wireless ADB Ready")
                else I18n.tr("无线调试连接失败", "Wireless ADB Failed")
            )
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .build()
        nm.notify(NOTIFICATION_ID_RESULT, notif)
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
