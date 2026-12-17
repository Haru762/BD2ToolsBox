package com.bd2toolsbox.core.fileaccess.localadb

import android.content.Context
import android.os.Build
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.LocalAdbPhase
import com.bd2toolsbox.core.model.LocalAdbStatus
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit

/**
 * 内置无线调试直连状态机与桥接生命周期控制器（Android 11+ / API 30+）。
 *
 * 职责：
 * - 管理持久化 RSA-2048 密钥与自签名 X.509 证书（见 [LocalAdbKeyStore]）；
 * - 驱动 SPAKE2 TLS 1.3 配对（自动 mDNS 端口发现 + 手动端口兜底）；
 * - 通过本机 `adbd` 经 `setsid app_process` 启动持久化 `uid=2000` 桥接守护进程，
 *   并在应用重启后通过保存的回环端口与 256-bit 令牌毫秒级复连（无需再次开启无线调试）。
 */
internal class LocalAdbConnectionController {

    private companion object {
        const val TAG = "LocalAdbController"
        const val BRIDGE_MAIN_CLASS = "com.bd2toolsbox.service.LocalAdbBridgeMain"
        const val CONNECT_DISCOVERY_TIMEOUT_MS = 8_000L
        const val ADB_CONNECT_TIMEOUT_SECONDS = 10L
        const val BRIDGE_READY_TIMEOUT_MS = 10_000L
    }

    private val opMutex = Mutex()
    private val discoveryLock = Any()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var keyStore: LocalAdbKeyStore? = null

    @Volatile
    private var activeBridge: LocalAdbBridgeClient? = null

    private var servicePairingListening: Boolean = false
    private var uiPairingWatchEnabled: Boolean = false
    private var uiPairingDiscovery: LocalAdbDiscovery? = null

    private val _status = MutableStateFlow(
        if (isSupportedApi()) LocalAdbStatus(phase = LocalAdbPhase.NOT_PAIRED)
        else LocalAdbStatus(phase = LocalAdbPhase.UNSUPPORTED_API)
    )
    val status: StateFlow<LocalAdbStatus> = _status.asStateFlow()

    fun isSupportedApi(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun initialize(context: Context) {
        val app = context.applicationContext ?: context
        if (appContext != null) return
        appContext = app
        val ks = LocalAdbKeyStore(File(app.filesDir, "local_adb"))
        keyStore = ks
        if (!isSupportedApi()) {
            updateStatus(LocalAdbStatus(phase = LocalAdbPhase.UNSUPPORTED_API))
            return
        }
        val paired = ks.isPaired()
        updateStatus(
            LocalAdbStatus(
                phase = if (paired) LocalAdbPhase.PAIRED_DISCONNECTED else LocalAdbPhase.NOT_PAIRED,
                paired = paired,
            )
        )
    }

    fun addAvailabilityListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeAvailabilityListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun liveBridgeOrNull(): LocalAdbBridgeClient? {
        val client = activeBridge ?: return null
        return client
    }

    fun isConnected(): Boolean =
        _status.value.phase == LocalAdbPhase.CONNECTED && activeBridge != null

    fun connectedUidOrNull(): Int? = _status.value.bridgeUid

    fun isPaired(): Boolean = keyStore?.isPaired() == true

    /** 更新配对监听状态（由 [com.bd2toolsbox.service.LocalAdbPairService] 驱动）。 */
    fun updatePairingDiscovery(listening: Boolean, pairingPort: Int?, message: String? = null) {
        if (!isSupportedApi()) return
        synchronized(discoveryLock) {
            servicePairingListening = listening
            if (listening) {
                stopUiPairingDiscoveryLocked()
            } else if (uiPairingWatchEnabled && _status.value.phase != LocalAdbPhase.CONNECTED) {
                startUiPairingDiscoveryLocked()
            }
        }
        val cur = _status.value
        if (cur.phase == LocalAdbPhase.CONNECTED) return
        if (listening) {
            updateStatus(
                cur.copy(
                    phase = LocalAdbPhase.PAIRING_LISTENING,
                    discoveredPairingPort = pairingPort,
                    message = message ?: cur.message,
                    errorDetail = null,
                )
            )
        } else if (cur.phase == LocalAdbPhase.PAIRING_LISTENING) {
            val paired = isPaired()
            updateStatus(
                cur.copy(
                    phase = if (paired) LocalAdbPhase.PAIRED_DISCONNECTED else LocalAdbPhase.NOT_PAIRED,
                    discoveredPairingPort = null,
                    message = "",
                )
            )
        }
    }

    /**
     * 前台分屏/小窗填码页使用的轻量 mDNS 端口监听（不弹多余前台通知）。
     * 若 [com.bd2toolsbox.service.LocalAdbPairService] 已在监听则直接复用其结果，不重复注册。
     */
    fun setUiPairingWatch(enabled: Boolean) {
        if (!isSupportedApi()) return
        synchronized(discoveryLock) {
            uiPairingWatchEnabled = enabled
            if (enabled) {
                if (!servicePairingListening && _status.value.phase != LocalAdbPhase.CONNECTED) {
                    startUiPairingDiscoveryLocked()
                }
            } else {
                stopUiPairingDiscoveryLocked()
                if (!servicePairingListening && _status.value.phase != LocalAdbPhase.PAIRING_SUBMITTING) {
                    val cur = _status.value
                    if (cur.discoveredPairingPort != null) {
                        updateStatus(cur.copy(discoveredPairingPort = null))
                    }
                }
            }
        }
    }

    private fun startUiPairingDiscoveryLocked() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (uiPairingDiscovery != null) return
        val app = appContext ?: return
        val discovery = LocalAdbDiscovery(app, LocalAdbDiscovery.TYPE_TLS_PAIRING) { endpoint ->
            val cur = _status.value
            if (cur.phase == LocalAdbPhase.CONNECTED || cur.phase == LocalAdbPhase.PAIRING_SUBMITTING) {
                return@LocalAdbDiscovery
            }
            val shouldApply = synchronized(discoveryLock) { !servicePairingListening && uiPairingWatchEnabled }
            if (!shouldApply) return@LocalAdbDiscovery
            val nextPort = endpoint?.port
            if (cur.discoveredPairingPort != nextPort) {
                updateStatus(cur.copy(discoveredPairingPort = nextPort))
            }
        }
        uiPairingDiscovery = discovery
        if (!discovery.start()) {
            uiPairingDiscovery = null
        }
    }

    private fun stopUiPairingDiscoveryLocked() {
        uiPairingDiscovery?.stop()
        uiPairingDiscovery = null
    }

    /**
     * 快速检测上次持久化保存的桥接进程是否仍在本机存活（无需开启无线调试、无需联网）。
     * 若 APK 路径或协议版本已因应用更新而变化，会自动停掉旧桥接等待重新拉起。
     */
    suspend fun tryAttachExistingBridge(): Boolean = withContext(Dispatchers.IO) {
        if (!isSupportedApi()) return@withContext false
        val app = appContext ?: return@withContext false
        val ks = keyStore ?: return@withContext false
        val currentClient = activeBridge
        if (currentClient != null && currentClient.ping(timeoutMs = 700)) {
            return@withContext true
        }
        opMutex.withLock {
            val rechecked = activeBridge
            if (rechecked != null && rechecked.ping(timeoutMs = 700)) {
                return@withLock true
            }
            val session = ks.loadSession() ?: run {
                if (activeBridge != null) {
                    activeBridge = null
                    markDisconnectedLocked()
                }
                return@withLock false
            }
            val currentApkPath = app.applicationInfo.sourceDir
            val candidate = LocalAdbBridgeClient(session.port, session.token)
            if (session.protocolVersion != LocalAdbBridgeProtocol.PROTOCOL_VERSION.toInt() ||
                session.apkPath != currentApkPath
            ) {
                AppLog.i(TAG, "Existing bridge outdated (proto=${session.protocolVersion}, apkChanged=${session.apkPath != currentApkPath}); shutting down")
                candidate.shutdown()
                ks.clearSession()
                activeBridge = null
                markDisconnectedLocked()
                return@withLock false
            }
            if (candidate.ping(timeoutMs = 900)) {
                val uid = candidate.processUid() ?: session.uid
                activeBridge = candidate
                ks.markPaired(true)
                updateStatus(
                    LocalAdbStatus(
                        phase = LocalAdbPhase.CONNECTED,
                        paired = true,
                        bridgeUid = uid,
                        message = I18n.tr("已自动恢复本机无线调试连接", "Reattached to running wireless bridge"),
                    )
                )
                AppLog.i(TAG, "Reattached to live local ADB bridge", fields = mapOf("port" to session.port, "uid" to uid))
                return@withLock true
            }
            ks.clearSession()
            activeBridge = null
            markDisconnectedLocked()
            false
        }
    }

    /**
     * 若桥接掉线时由文件操作触发调用：先探测本机桥接是否仍在，必要时更新断开态。
     */
    suspend fun ensureBridgeAlive(): LocalAdbBridgeClient? {
        val existing = activeBridge
        if (existing != null && withContext(Dispatchers.IO) { existing.ping(timeoutMs = 800) }) {
            return existing
        }
        if (tryAttachExistingBridge()) return activeBridge
        return null
    }

    /**
     * 校验 6 位配对码并完成无线调试配对；配对成功后立即尝试自动连接并启动持久化桥接。
     */
    suspend fun pairAndConnect(
        host: String?,
        pairingPort: Int,
        rawCode: String,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!isSupportedApi()) {
            return@withContext false to I18n.tr("内置无线调试需要 Android 11 及以上系统", "Built-in Wireless ADB requires Android 11+.")
        }
        val app = appContext
            ?: return@withContext false to I18n.tr("应用上下文未初始化", "Application context not initialized.")
        val ks = keyStore
            ?: return@withContext false to I18n.tr("密钥存储未初始化", "Key store not initialized.")
        val code = rawCode.filter { it.isDigit() }
        if (code.length != 6) {
            return@withContext false to I18n.tr("请输入完整的 6 位数字配对码", "Please enter the full 6-digit pairing code.")
        }
        if (pairingPort !in 1..65535) {
            return@withContext false to I18n.tr("配对端口无效（需为 1–65535）", "Invalid pairing port (must be 1–65535).")
        }

        val pairOutcome = opMutex.withLock {
            updateStatus(
                _status.value.copy(
                    phase = LocalAdbPhase.PAIRING_SUBMITTING,
                    discoveredPairingPort = pairingPort,
                    message = I18n.tr("正在验证 6 位配对码…", "Verifying 6-digit pairing code…"),
                    errorDetail = null,
                )
            )
            val manager = createAdbManager(ks)
            val hostsToTry = buildHostCandidates(host)
            var lastError: Throwable? = null
            var pairedOk = false
            for (candidateHost in hostsToTry) {
                try {
                    AppLog.i(TAG, "Attempting ADB wireless pairing", fields = mapOf("host" to candidateHost, "port" to pairingPort))
                    if (manager.pair(candidateHost, pairingPort, code)) {
                        pairedOk = true
                        break
                    }
                } catch (t: Throwable) {
                    lastError = t
                    AppLog.w(TAG, "Pairing attempt failed host=$candidateHost port=$pairingPort", t)
                }
            }
            if (!pairedOk) {
                val msg = describePairingError(lastError)
                updateStatus(
                    _status.value.copy(
                        phase = LocalAdbPhase.ERROR,
                        paired = ks.isPaired(),
                        message = msg,
                        errorDetail = lastError?.let { "${it.javaClass.simpleName}: ${it.message}" },
                    )
                )
                return@withLock false to msg
            }
            ks.markPaired(true)
            updateStatus(
                LocalAdbStatus(
                    phase = LocalAdbPhase.CONNECTING,
                    paired = true,
                    message = I18n.tr("配对成功，正在自动建立直连桥接…", "Paired! Connecting and starting bridge…"),
                )
            )
            true to ""
        }

        if (!pairOutcome.first) return@withContext pairOutcome

        // adbd refreshes its _adb-tls-connect._tcp mDNS announcement right after pairing.
        delay(450L)
        return@withContext connectAndStartBridge(explicitHost = null, explicitPort = null, retryOnDiscovery = true)
    }

    /**
     * 连接本机无线调试端口并启动持久化 `app_process` 桥接（若已有存活桥接则直接复连）。
     */
    suspend fun connectAndStartBridge(
        explicitHost: String? = null,
        explicitPort: Int? = null,
        retryOnDiscovery: Boolean = false,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!isSupportedApi()) {
            return@withContext false to I18n.tr("内置无线调试需要 Android 11 及以上系统", "Built-in Wireless ADB requires Android 11+.")
        }
        val app = appContext
            ?: return@withContext false to I18n.tr("应用上下文未初始化", "Application context not initialized.")
        val ks = keyStore
            ?: return@withContext false to I18n.tr("密钥存储未初始化", "Key store not initialized.")

        if (explicitPort == null && tryAttachExistingBridge()) {
            return@withContext true to I18n.tr("无线调试直连已就绪", "Built-in Wireless ADB is ready.")
        }

        opMutex.withLock {
            updateStatus(
                _status.value.copy(
                    phase = LocalAdbPhase.CONNECTING,
                    paired = ks.isPaired(),
                    message = I18n.tr("正在发现并连接本机无线调试端口…", "Discovering and connecting to local wireless ADB…"),
                    errorDetail = null,
                )
            )

            val endpoint = if (explicitPort != null && explicitPort in 1..65535) {
                LocalAdbDiscovery.Endpoint("manual", explicitHost?.takeIf { it.isNotBlank() } ?: "127.0.0.1", explicitPort)
            } else {
                discoverConnectEndpointWithRetries(app, attempts = if (retryOnDiscovery) 2 else 1)
            }

            if (endpoint == null) {
                val msg = I18n.tr(
                    "未检测到无线调试端口，请确认已连接 Wi-Fi 并开启「无线调试」。",
                    "Wireless debugging port not detected. Verify Wi-Fi is connected and Wireless debugging is enabled."
                )
                updateStatus(
                    LocalAdbStatus(
                        phase = if (ks.isPaired()) LocalAdbPhase.PAIRED_DISCONNECTED else LocalAdbPhase.NOT_PAIRED,
                        paired = ks.isPaired(),
                        message = msg,
                    )
                )
                return@withLock false to msg
            }

            updateStatus(
                _status.value.copy(
                    phase = LocalAdbPhase.CONNECTING,
                    discoveredConnectPort = endpoint.port,
                    message = I18n.tr("已发现端口 ${endpoint.port}，正在握手并启动文件桥接…", "Found port ${endpoint.port}, starting file bridge…"),
                )
            )

            val manager = createAdbManager(ks)
            var connected = false
            var lastError: Throwable? = null
            var pairingRevoked = false

            try {
                for (candidateHost in buildHostCandidates(endpoint.host)) {
                    try {
                        AppLog.i(TAG, "Connecting ADB TLS", fields = mapOf("host" to candidateHost, "port" to endpoint.port))
                        if (manager.connect(candidateHost, endpoint.port)) {
                            connected = true
                            break
                        }
                    } catch (e: AdbPairingRequiredException) {
                        pairingRevoked = true
                        lastError = e
                        break
                    } catch (e: AdbAuthenticationFailedException) {
                        pairingRevoked = true
                        lastError = e
                        break
                    } catch (t: Throwable) {
                        lastError = t
                        AppLog.w(TAG, "ADB connect failed host=$candidateHost port=${endpoint.port}", t)
                    }
                }

                if (!connected) {
                    if (pairingRevoked) {
                        ks.markPaired(false)
                        ks.clearSession()
                    }
                    val msg = if (pairingRevoked) {
                        I18n.tr(
                            "无线调试授权已失效或尚未配对，请重新进行 6 位配对码配对。",
                            "Wireless debugging authorization expired or not paired yet. Please pair with a 6-digit code."
                        )
                    } else {
                        describeConnectError(lastError)
                    }
                    updateStatus(
                        LocalAdbStatus(
                            phase = if (pairingRevoked) LocalAdbPhase.NOT_PAIRED else LocalAdbPhase.ERROR,
                            paired = ks.isPaired(),
                            discoveredConnectPort = endpoint.port,
                            message = msg,
                            errorDetail = lastError?.let { "${it.javaClass.simpleName}: ${it.message}" },
                        )
                    )
                    return@withLock false to msg
                }

                // Tear down any stale bridge before spawning a fresh one.
                activeBridge?.shutdown()
                activeBridge = null

                val token = ks.generateRandomTokenHex()
                val apkPath = app.applicationInfo.sourceDir
                val ready = spawnDetachedBridge(manager, apkPath, token)
                    ?: run {
                        val msg = I18n.tr(
                            "已连接无线调试，但本地桥接服务启动失败，请重试或查看诊断日志。",
                            "Connected to wireless ADB, but failed to start the local bridge process. Check diagnostic logs."
                        )
                        updateStatus(
                            LocalAdbStatus(
                                phase = LocalAdbPhase.ERROR,
                                paired = true,
                                discoveredConnectPort = endpoint.port,
                                message = msg,
                            )
                        )
                        return@withLock false to msg
                    }

                val client = LocalAdbBridgeClient(ready.port, token)
                var pingOk = false
                repeat(5) {
                    if (client.ping(timeoutMs = 1_000)) {
                        pingOk = true
                        return@repeat
                    }
                    delay(150L)
                }
                if (!pingOk) {
                    val msg = I18n.tr(
                        "桥接进程已启动（端口 ${ready.port}）但回环探测未响应，请重试。",
                        "Bridge started on port ${ready.port} but did not respond to loopback ping."
                    )
                    updateStatus(
                        LocalAdbStatus(
                            phase = LocalAdbPhase.ERROR,
                            paired = true,
                            discoveredConnectPort = endpoint.port,
                            message = msg,
                        )
                    )
                    return@withLock false to msg
                }

                ks.markPaired(true)
                ks.saveSession(
                    LocalAdbKeyStore.BridgeSession(
                        port = ready.port,
                        token = token,
                        protocolVersion = ready.protocolVersion,
                        uid = ready.uid,
                        apkPath = apkPath,
                    )
                )
                activeBridge = client
                synchronized(discoveryLock) {
                    uiPairingWatchEnabled = false
                    stopUiPairingDiscoveryLocked()
                }
                val okMsg = I18n.tr(
                    "无线调试直连已就绪（UID ${ready.uid}），此时可关闭无线调试或切换移动网络。",
                    "Built-in Wireless ADB ready (UID ${ready.uid}). It stays active until reboot."
                )
                updateStatus(
                    LocalAdbStatus(
                        phase = LocalAdbPhase.CONNECTED,
                        paired = true,
                        bridgeUid = ready.uid,
                        discoveredConnectPort = endpoint.port,
                        message = okMsg,
                    )
                )
                AppLog.i(
                    TAG,
                    "Local ADB bridge started and verified",
                    fields = mapOf("port" to ready.port, "uid" to ready.uid, "pid" to ready.pid),
                )
                true to okMsg
            } finally {
                // Important: call disconnect(), NOT close(), so AbsAdbConnectionManager does not destroy PrivateKey.
                runCatching { manager.disconnect() }
            }
        }
    }

    /** 主动断开并停止常驻桥接进程（保留配对记录，下次可一键重连）。 */
    suspend fun disconnect(stopRemoteBridge: Boolean = true) = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val client = activeBridge
            activeBridge = null
            if (stopRemoteBridge && client != null) {
                runCatching { client.shutdown() }
            }
            keyStore?.clearSession()
            markDisconnectedLocked()
        }
    }

    /** 清除配对记录并重置密钥对（下次需重新配对）。 */
    suspend fun clearPairing() = withContext(Dispatchers.IO) {
        opMutex.withLock {
            synchronized(discoveryLock) {
                uiPairingWatchEnabled = false
                stopUiPairingDiscoveryLocked()
            }
            val client = activeBridge
            activeBridge = null
            runCatching { client?.shutdown() }
            keyStore?.resetAll()
            updateStatus(
                LocalAdbStatus(
                    phase = if (isSupportedApi()) LocalAdbPhase.NOT_PAIRED else LocalAdbPhase.UNSUPPORTED_API,
                    paired = false,
                    message = I18n.tr("已清除本机无线调试配对信息", "Cleared saved wireless debugging pairing."),
                )
            )
        }
    }

    private fun markDisconnectedLocked() {
        val paired = keyStore?.isPaired() == true
        updateStatus(
            LocalAdbStatus(
                phase = when {
                    !isSupportedApi() -> LocalAdbPhase.UNSUPPORTED_API
                    paired -> LocalAdbPhase.PAIRED_DISCONNECTED
                    else -> LocalAdbPhase.NOT_PAIRED
                },
                paired = paired,
            )
        )
    }

    private fun updateStatus(next: LocalAdbStatus) {
        val prevReady = _status.value.isReady
        _status.value = next
        if (prevReady != next.isReady) {
            listeners.forEach { listener -> runCatching { listener() } }
        }
    }

    private fun createAdbManager(ks: LocalAdbKeyStore): AbsAdbConnectionManager {
        val (privateKey, certificate) = ks.loadOrCreateIdentity()
        return object : AbsAdbConnectionManager() {
            override fun getPrivateKey(): PrivateKey = privateKey
            override fun getCertificate(): Certificate = certificate
            override fun getDeviceName(): String = "BD2ToolsBox"
        }.apply {
            setApi(Build.VERSION.SDK_INT)
            setHostAddress("127.0.0.1")
            setTimeout(ADB_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            setThrowOnUnauthorised(true)
        }
    }

    private fun buildHostCandidates(discoveredHost: String?): List<String> {
        val out = LinkedHashSet<String>()
        out.add("127.0.0.1")
        discoveredHost?.trim()?.takeIf { it.isNotBlank() }?.let(out::add)
        return out.toList()
    }

    private suspend fun discoverConnectEndpointWithRetries(
        context: Context,
        attempts: Int,
    ): LocalAdbDiscovery.Endpoint? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        repeat(attempts.coerceAtLeast(1)) { attempt ->
            val deferred = CompletableDeferred<LocalAdbDiscovery.Endpoint?>()
            val discovery = LocalAdbDiscovery(context, LocalAdbDiscovery.TYPE_TLS_CONNECT) { ep ->
                if (ep != null && !deferred.isCompleted) {
                    deferred.complete(ep)
                }
            }
            val found = try {
                if (!discovery.start()) null
                else withTimeoutOrNull(CONNECT_DISCOVERY_TIMEOUT_MS) { deferred.await() }
            } finally {
                discovery.stop()
            }
            if (found != null) return found
            if (attempt + 1 < attempts) delay(600L)
        }
        return null
    }

    private suspend fun spawnDetachedBridge(
        manager: AbsAdbConnectionManager,
        apkPath: String,
        token: String,
    ): LocalAdbBridgeProtocol.ReadyLine? {
        val quotedApk = shellSingleQuote(apkPath)
        // Read token from stdin (never in process cmdline), strip any CR, spawn detached session
        // via setsid/nohup, wait for BD2_BRIDGE_READY on stdout, and let bridge dup2 stdio to /dev/null.
        val shellCmd = buildString {
            append("IFS= read -r _bd2_tok; ")
            append("_bd2_tok=\$(printf '%s' \"\$_bd2_tok\" | tr -d '\\r'); ")
            append("trap '' HUP PIPE; ")
            append("if command -v setsid >/dev/null 2>&1; then ")
            append("printf '%s\\n' \"\$_bd2_tok\" | env CLASSPATH=").append(quotedApk)
            append(" setsid app_process /system/bin ").append(BRIDGE_MAIN_CLASS).append(" 2>&1; ")
            append("else ")
            append("printf '%s\\n' \"\$_bd2_tok\" | env CLASSPATH=").append(quotedApk)
            append(" nohup app_process /system/bin ").append(BRIDGE_MAIN_CLASS).append(" 2>&1; ")
            append("fi")
        }

        // Prefer `exec:` (raw binary pipe without PTY echo / CR-LF mangling); fall back to `shell:`.
        val serviceDestinations = listOf(
            "exec:sh -c ${shellSingleQuote(shellCmd)}",
            "shell:$shellCmd",
        )
        for (destination in serviceDestinations) {
            var stream: AdbStream? = null
            try {
                stream = manager.openStream(destination)
                val out = stream.openOutputStream()
                out.write("$token\n".toByteArray(Charsets.UTF_8))
                out.flush()

                val reader = BufferedReader(InputStreamReader(stream.openInputStream(), Charsets.UTF_8))
                val diagnosticTail = ArrayList<String>(8)
                val result = withTimeoutOrNull(BRIDGE_READY_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        while (true) {
                            val line = reader.readLine() ?: break
                            val parsed = LocalAdbBridgeProtocol.parseReadyLine(line)
                            if (parsed != null) return@withContext parsed
                            if (line.isNotBlank()) {
                                if (diagnosticTail.size >= 8) diagnosticTail.removeAt(0)
                                diagnosticTail.add(line.take(200))
                            }
                        }
                        null
                    }
                }
                if (result != null) return result
                AppLog.w(
                    TAG,
                    "Bridge failed to emit BD2_BRIDGE_READY via ${destination.substringBefore(':')}",
                    fields = mapOf("stderrTail" to diagnosticTail.joinToString(" | ")),
                )
            } catch (e: Exception) {
                AppLog.w(TAG, "spawnDetachedBridge attempt failed via ${destination.substringBefore(':')}", e)
            } finally {
                runCatching { stream?.close() }
            }
        }
        return null
    }

    private fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    private fun describePairingError(error: Throwable?): String {
        val text = error?.message.orEmpty()
        return when {
            text.contains("Connection refused", ignoreCase = true) ->
                I18n.tr(
                    "配对端口已关闭，请保持系统的「使用配对码配对设备」弹窗开启后再输入。",
                    "Pairing port was closed. Keep the system pairing code dialog open while submitting."
                )
            text.contains("bad_record_mac", ignoreCase = true) ||
                text.contains("decryption", ignoreCase = true) ||
                text.contains("spake2", ignoreCase = true) ||
                text.contains("handshake", ignoreCase = true) ->
                I18n.tr(
                    "配对码校验未通过，请核对屏幕上最新的 6 位数字后重试。",
                    "Pairing code mismatch. Double-check the latest 6-digit code and try again."
                )
            else ->
                I18n.tr(
                    "配对失败：${error?.message ?: "请检查配对码与端口后重试"}",
                    "Pairing failed: ${error?.message ?: "check pairing code & port and retry."}"
                )
        }
    }

    private fun describeConnectError(error: Throwable?): String {
        val text = error?.message.orEmpty()
        return when {
            text.contains("Connection refused", ignoreCase = true) ->
                I18n.tr(
                    "连接被拒绝，请确认「无线调试」开关处于开启状态。",
                    "Connection refused. Verify Wireless debugging is switched ON."
                )
            else ->
                I18n.tr(
                    "连接失败：${error?.message ?: "请确认已开启无线调试后重试"}",
                    "Connection failed: ${error?.message ?: "ensure Wireless debugging is ON and retry."}"
                )
        }
    }
}
