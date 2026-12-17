package com.bd2toolsbox.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.AccessTransportMode
import com.bd2toolsbox.core.model.ActiveAccessBackend
import com.bd2toolsbox.core.model.LocalAdbStatus
import com.bd2toolsbox.core.storage.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 内置无线调试直连的高层门面（`service` 层）。
 *
 * UI 组件与画面层经本门面订阅连接状态与触发配对/连接动作，不直接依赖 `core.fileaccess`，
 * 严格保持架构分层边界（R7）。
 */
object LocalAdbManager {

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastAutoReconnectMs = AtomicLong(0L)

    private val router get() = GameFileAccess.router()
    private val controller get() = router.localAdbController

    val status: StateFlow<LocalAdbStatus> get() = controller.status
    val transportMode: StateFlow<AccessTransportMode> get() = router.transportMode

    fun isSupportedApi(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun isDeveloperOptionsEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    }.getOrDefault(false)

    fun isWirelessDebuggingEnabled(context: Context): Boolean =
        if (!isSupportedApi()) false
        else runCatching {
            Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
        }.getOrDefault(false)

    /**
     * 探测设备当前是否处于 Wi-Fi / 局域网（无线调试需要任意局域网 Wi-Fi，无需公网连通）。
     * 优先查 `ConnectivityManager` 传输能力，再回退枚举本机网卡（兼容热点 / 模拟器 eth0）。
     */
    @Suppress("DEPRECATION")
    fun isLocalWifiOrLanActive(context: Context? = null): Boolean = runCatching {
        if (context != null) {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    ) {
                        return true
                    }
                }
            }
        }
        val ifaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return false
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val name = nif.name.lowercase()
            val isWifiOrLan = name.startsWith("wlan") || name.startsWith("swlan") ||
                name.startsWith("ap") || name.startsWith("eth") || name.startsWith("en")
            if (!isWifiOrLan) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr is java.net.Inet4Address) {
                    return true
                }
            }
        }
        false
    }.getOrDefault(true)

    fun initialize(context: Context, mode: AccessTransportMode) {
        router.initialize(context, mode)
    }

    fun activeBackend(): ActiveAccessBackend = router.activeBackend()

    fun isConnected(): Boolean = controller.isConnected()

    fun isPaired(): Boolean = controller.isPaired()

    fun addAvailabilityListener(listener: () -> Unit) = controller.addAvailabilityListener(listener)

    fun removeAvailabilityListener(listener: () -> Unit) = controller.removeAvailabilityListener(listener)

    fun setTransportMode(context: Context, mode: AccessTransportMode) {
        router.setTransportMode(mode)
        runCatching {
            context.applicationContext
                .getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                .edit()
                .putString(SettingsRepository.KEY_ACCESS_TRANSPORT_MODE, mode.name)
                .apply()
        }
    }

    /** 后台静默探测已有常驻桥接进程（应用冷启动或 onResume 时调用，零阻塞）。 */
    fun probeExistingBridgeAsync(context: Context, onAttached: (() -> Unit)? = null) {
        if (!isSupportedApi()) return
        val app = context.applicationContext
        controller.initialize(app)
        bgScope.launch {
            val attached = controller.tryAttachExistingBridge()
            if (attached) {
                LocalAdbPairService.stop(app)
                onAttached?.invoke()
            }
        }
    }

    /**
     * 先静默探测已有常驻桥接；若未存活、本机已配对且系统「无线调试」开关正处于开启状态，
     * 则直接后台静默重连，用户切回 App 即自动变绿就绪，无需手动再点按钮。
     */
    fun probeOrAutoReconnectAsync(context: Context, onConnected: (() -> Unit)? = null) {
        if (!isSupportedApi()) return
        val app = context.applicationContext
        controller.initialize(app)
        bgScope.launch {
            if (controller.tryAttachExistingBridge()) {
                LocalAdbPairService.stop(app)
                onConnected?.invoke()
                return@launch
            }
            if (!controller.isPaired() || controller.status.value.isBusy) return@launch
            val wirelessOn = runCatching {
                Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) == 1
            }.getOrDefault(false)
            if (!wirelessOn) return@launch
            val now = System.currentTimeMillis()
            val prev = lastAutoReconnectMs.get()
            if (now - prev < 4_000L || !lastAutoReconnectMs.compareAndSet(prev, now)) return@launch
            val (ok, _) = controller.connectAndStartBridge()
            if (ok) {
                LocalAdbPairService.stop(app)
                onConnected?.invoke()
            }
        }
    }

    /** 开启通知栏配对前台监听服务（首次配对或重新配对）。 */
    fun startPairingService(context: Context): Boolean {
        controller.initialize(context.applicationContext)
        return LocalAdbPairService.start(context.applicationContext)
    }

    /** 开启后台自动重连监听服务（已配对设备：用户拨开无线调试开关后自动连上）。 */
    fun startAutoReconnectService(context: Context): Boolean {
        controller.initialize(context.applicationContext)
        return LocalAdbPairService.startAutoConnect(context.applicationContext)
    }

    fun stopPairingService(context: Context) {
        LocalAdbPairService.stop(context.applicationContext)
    }

    /** 前台分屏/小窗填码页开启或关闭轻量 mDNS 端口自动识别（用于自动填入端口号）。 */
    fun setUiPairingWatch(context: Context, enabled: Boolean) {
        controller.initialize(context.applicationContext)
        controller.setUiPairingWatch(enabled)
    }

    suspend fun pairManually(context: Context, host: String?, port: Int, code: String): Pair<Boolean, String> {
        val app = context.applicationContext
        controller.initialize(app)
        val result = controller.pairAndConnect(host, port, code)
        if (result.first) LocalAdbPairService.stop(app)
        return result
    }

    suspend fun connectNow(context: Context, explicitHost: String? = null, explicitPort: Int? = null): Pair<Boolean, String> {
        val app = context.applicationContext
        controller.initialize(app)
        val result = controller.connectAndStartBridge(explicitHost = explicitHost, explicitPort = explicitPort)
        if (result.first) LocalAdbPairService.stop(app)
        return result
    }

    suspend fun disconnect(context: Context) {
        LocalAdbPairService.stop(context.applicationContext)
        controller.disconnect(stopRemoteBridge = true)
    }

    suspend fun clearPairing(context: Context) {
        LocalAdbPairService.stop(context.applicationContext)
        controller.clearPairing()
    }
}
