package com.bd2toolsbox.core.fileaccess.localadb

import android.content.Context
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本机 Android 11+ 无线调试 mDNS 服务发现器。
 *
 * 相比直接用 `libadb-android` 内置的旧版 `AdbMdns`：
 * - 在 Android 14+ (API 34+) 使用 `registerServiceInfoCallback`，避开已废弃的 `resolveService`；
 * - 在 Android 11–13 (API 30–33) 串行排队调用 `resolveService`，彻底避免并发解析触发 `FAILURE_ALREADY_ACTIVE` 丢包；
 * - 严格按本机网卡 IP（去除 IPv6 `%zone` 后缀）过滤，避免局域网共享 Wi-Fi 下误连到他人手机的无线调试端口。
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
    )

    companion object {
        private const val TAG = "LocalAdbDiscovery"
        const val TYPE_TLS_PAIRING = "_adb-tls-pairing._tcp."
        const val TYPE_TLS_CONNECT = "_adb-tls-connect._tcp."
    }

    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val running = AtomicBoolean(false)
    private val registered = AtomicBoolean(false)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bd2-nsd-$serviceType").apply { isDaemon = true }
    }

    private val activeEndpoints = ConcurrentHashMap<String, Endpoint>()
    private val infoCallbacks = ConcurrentHashMap<String, Any>()
    private val legacyResolveQueue = LinkedBlockingQueue<NsdServiceInfo>()
    private val legacyResolving = AtomicBoolean(false)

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
                for ((_, cb) in infoCallbacks) {
                    runCatching {
                        manager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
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
        runCatching { executor.shutdownNow() }
    }

    private fun resolveEndpoint(info: NsdServiceInfo) {
        val manager = nsdManager ?: return
        val name = info.serviceName ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (infoCallbacks.containsKey(name)) return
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
                    infoCallbacks.remove(name)
                }
            }
            infoCallbacks[name] = callback
            runCatching {
                manager.registerServiceInfoCallback(info, executor, callback)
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
            val cb = infoCallbacks.remove(name) as? NsdManager.ServiceInfoCallback ?: return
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
        val matching = hosts.filter { addr ->
            val ip = normalizeHostAddress(addr.hostAddress)
            ip != null && (addr.isLoopbackAddress || ip in localIps)
        }
        val matched = matching.firstOrNull { it is Inet4Address } ?: matching.firstOrNull() ?: return
        val normalizedHost = normalizeHostAddress(matched.hostAddress) ?: "127.0.0.1"
        activeEndpoints[serviceName] = Endpoint(serviceName = serviceName, host = normalizedHost, port = port)
        emitLatestEndpoint()
    }

    private fun emitLatestEndpoint() {
        val current = activeEndpoints.values.maxByOrNull { it.port }
        onEndpointChanged(current)
    }

    private fun collectLocalDeviceIps(): Set<String> {
        val out = HashSet<String>()
        out.add("127.0.0.1")
        out.add("::1")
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

    private fun normalizeHostAddress(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val stripped = raw.substringBefore('%').trim()
        return stripped.ifBlank { null }
    }
}
