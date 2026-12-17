package com.bd2toolsbox.core.fileaccess.localadb

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.bd2toolsbox.core.log.AppLog
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本机 Android 11+ 无线调试 mDNS 服务发现器。
 *
 * 相比直接用 `libadb-android` 内置的旧版 `AdbMdns`：
 * - 在 Android 14+ (API 34+) 使用 `registerServiceInfoCallback`，避开已废弃的 `resolveService`，
 *   并在重复打开配对弹窗时自动刷新同服务名回调；
 * - 在 Android 11–13 (API 30–33) 串行排队调用 `resolveService`，彻底避免并发解析触发 `FAILURE_ALREADY_ACTIVE` 丢包；
 * - 结合 `ConnectivityManager` 与 `NetworkInterface` 完整收集本机网卡 IP（去除 IPv6 `%zone` 后缀），
 *   按最新发现时间戳选取当前有效端口，避免重开配对窗口时被旧端口覆盖。
 */
@RequiresApi(Build.VERSION_CODES.R)
internal class LocalAdbDiscovery(
    context: Context,
    private val serviceType: String,
    private val onEndpointChanged: (Endpoint?) -> Unit,
) {
    data class Endpoint(
        val serviceName: String,
        val host: String,
        val port: Int,
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    companion object {
        private const val TAG = "LocalAdbDiscovery"
        private const val CALLBACK_REREGISTER_DEBOUNCE_MS = 400L
        const val TYPE_TLS_PAIRING = "_adb-tls-pairing._tcp."
        const val TYPE_TLS_CONNECT = "_adb-tls-connect._tcp."

        /**
         * 进程级共享守护回调线程池（空闲 15 秒自动回收线程，永不 shutdown）。
         *
         * Android 14+ 的 `NsdManager.unregisterServiceInfoCallback` 会在取消注册之后
         * 异步从系统 `NsdManager` HandlerThread 向回调 `Executor` 投递 `onServiceInfoCallbackUnregistered`；
         * 若像常规局部线程池那样在 `stop()` 中立即 `shutdownNow()`，会在 `NsdManager` 线程抛出
         * 未捕获的 `RejectedExecutionException` 直接导致应用崩溃。
         */
        private val sharedCallbackPool = ThreadPoolExecutor(
            1,
            1,
            15L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            { r -> Thread(r, "bd2-nsd-cb").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy(),
        ).apply {
            allowCoreThreadTimeOut(true)
        }

        internal val safeCallbackExecutor = Executor { task ->
            runCatching { sharedCallbackPool.execute(task) }
        }

        /** 按最新更新时间戳选出最活跃的端点（同时间戳时取较大端口保证确定性）。 */
        internal fun selectLatestEndpoint(endpoints: Collection<Endpoint>): Endpoint? =
            endpoints.maxWithOrNull(compareBy<Endpoint> { it.updatedAtMs }.thenBy { it.port })

        /** 从候选主机地址中筛选出属于本机的地址（优先 IPv4）。 */
        internal fun matchLocalHost(hosts: List<InetAddress>, localIps: Set<String>): String? {
            val matching = hosts.filter { addr ->
                val ip = normalizeHostAddress(addr.hostAddress)
                ip != null && (addr.isLoopbackAddress || ip in localIps)
            }
            val matched = matching.firstOrNull { it is Inet4Address } ?: matching.firstOrNull() ?: return null
            return normalizeHostAddress(matched.hostAddress) ?: "127.0.0.1"
        }

        internal fun normalizeHostAddress(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val stripped = raw.substringBefore('%').trim()
            return stripped.ifBlank { null }
        }
    }

    private val appContext: Context = context.applicationContext
    private val nsdManager: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val running = AtomicBoolean(false)
    private val registered = AtomicBoolean(false)

    private val activeEndpoints = ConcurrentHashMap<String, Endpoint>()
    private val infoCallbacks = ConcurrentHashMap<String, RegisteredCallback>()
    private val legacyResolveQueue = LinkedBlockingQueue<NsdServiceInfo>()
    private val legacyResolving = AtomicBoolean(false)

    private data class RegisteredCallback(
        val callback: Any,
        val registeredAtMs: Long,
    )

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            AppLog.w(TAG, "onStartDiscoveryFailed type=$serviceType code=$errorCode")
            registered.set(false)
            running.set(false)
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            AppLog.w(TAG, "onStopDiscoveryFailed type=$serviceType code=$errorCode")
            registered.set(false)
        }

        override fun onDiscoveryStarted(serviceType: String) {
            if (!running.get()) {
                registered.set(false)
                runCatching { nsdManager?.stopServiceDiscovery(this) }
                return
            }
            registered.set(true)
            AppLog.i(TAG, "Discovery started: $serviceType")
        }

        override fun onDiscoveryStopped(serviceType: String) {
            registered.set(false)
            AppLog.i(TAG, "Discovery stopped: $serviceType")
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!running.get()) return
            resolveEndpoint(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            val name = serviceInfo.serviceName ?: return
            unregisterServiceCallbackIfAny(name)
            if (activeEndpoints.remove(name) != null) {
                emitLatestEndpoint()
            }
        }
    }

    fun start(): Boolean {
        val manager = nsdManager ?: return false
        if (!running.compareAndSet(false, true)) return true
        return try {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            true
        } catch (e: Exception) {
            running.set(false)
            AppLog.w(TAG, "discoverServices failed for $serviceType", e)
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        val manager = nsdManager
        if (manager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                for ((_, entry) in infoCallbacks) {
                    runCatching {
                        manager.unregisterServiceInfoCallback(entry.callback as NsdManager.ServiceInfoCallback)
                    }
                }
            }
            infoCallbacks.clear()
            if (registered.getAndSet(false)) {
                runCatching { manager.stopServiceDiscovery(discoveryListener) }
            }
        }
        legacyResolveQueue.clear()
        activeEndpoints.clear()
    }

    private fun resolveEndpoint(info: NsdServiceInfo) {
        val manager = nsdManager ?: return
        val name = info.serviceName ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val now = System.currentTimeMillis()
            val existing = infoCallbacks[name]
            if (existing != null) {
                if (now - existing.registeredAtMs < CALLBACK_REREGISTER_DEBOUNCE_MS) return
                unregisterServiceCallbackIfAny(name)
            }
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    infoCallbacks.remove(name)
                }

                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    if (!running.get()) return
                    val hosts = updated.hostAddresses
                    handleResolved(updated.serviceName ?: name, hosts, updated.port)
                }

                override fun onServiceLost() {
                    infoCallbacks.remove(name)
                    if (activeEndpoints.remove(name) != null) emitLatestEndpoint()
                }

                override fun onServiceInfoCallbackUnregistered() {
                    infoCallbacks.entries.removeIf { it.key == name && it.value.callback === this }
                }
            }
            infoCallbacks[name] = RegisteredCallback(callback = callback, registeredAtMs = now)
            runCatching {
                manager.registerServiceInfoCallback(info, safeCallbackExecutor, callback)
            }.onFailure {
                infoCallbacks.remove(name)
            }
        } else {
            legacyResolveQueue.offer(info)
            drainLegacyResolveQueue()
        }
    }

    private fun unregisterServiceCallbackIfAny(name: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val entry = infoCallbacks.remove(name) ?: return
            val cb = entry.callback as? NsdManager.ServiceInfoCallback ?: return
            runCatching { nsdManager?.unregisterServiceInfoCallback(cb) }
        }
    }

    @Suppress("DEPRECATION")
    private fun drainLegacyResolveQueue() {
        val manager = nsdManager ?: return
        if (!running.get()) return
        if (!legacyResolving.compareAndSet(false, true)) return
        val next = legacyResolveQueue.poll()
        if (next == null) {
            legacyResolving.set(false)
            return
        }
        try {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    legacyResolving.set(false)
                    drainLegacyResolveQueue()
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    try {
                        val host = resolved.host
                        val hosts = if (host != null) listOf(host) else emptyList()
                        handleResolved(resolved.serviceName ?: next.serviceName ?: "", hosts, resolved.port)
                    } finally {
                        legacyResolving.set(false)
                        drainLegacyResolveQueue()
                    }
                }
            })
        } catch (_: Exception) {
            legacyResolving.set(false)
        }
    }

    private fun handleResolved(serviceName: String, hosts: List<InetAddress>, port: Int) {
        if (port !in 1..65535 || hosts.isEmpty()) return
        val localIps = collectLocalDeviceIps()
        val normalizedHost = matchLocalHost(hosts, localIps)
        if (normalizedHost == null) {
            AppLog.w(
                TAG,
                "Ignored non-local mDNS endpoint",
                fields = mapOf(
                    "type" to serviceType,
                    "port" to port,
                    "hostCount" to hosts.size,
                    "localIpCount" to localIps.size,
                ),
            )
            return
        }
        activeEndpoints[serviceName] = Endpoint(
            serviceName = serviceName,
            host = normalizedHost,
            port = port,
            updatedAtMs = System.currentTimeMillis(),
        )
        emitLatestEndpoint()
    }

    private fun emitLatestEndpoint() {
        val current = selectLatestEndpoint(activeEndpoints.values)
        onEndpointChanged(current)
    }

    @Suppress("DEPRECATION")
    private fun collectLocalDeviceIps(): Set<String> {
        val out = HashSet<String>()
        out.add("127.0.0.1")
        out.add("::1")
        runCatching {
            val cm = connectivityManager ?: return@runCatching
            for (network in cm.allNetworks) {
                val props = cm.getLinkProperties(network) ?: continue
                for (linkAddr in props.linkAddresses) {
                    normalizeHostAddress(linkAddr.address?.hostAddress)?.let(out::add)
                }
            }
        }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in Collections.list(ifaces)) {
                if (!iface.isUp) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    normalizeHostAddress(addr.hostAddress)?.let(out::add)
                }
            }
        }
        return out
    }
}
