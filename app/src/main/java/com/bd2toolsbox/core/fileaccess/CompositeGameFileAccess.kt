package com.bd2toolsbox.core.fileaccess

import android.content.Context
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbConnectionController
import com.bd2toolsbox.core.model.AccessTransportMode
import com.bd2toolsbox.core.model.ActiveAccessBackend
import com.bd2toolsbox.data.model.BundleCheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 统一访问路由层（[GameFileAccess] 进程级唯一入口）：
 * 在 Shizuku 与内置无线调试直连（免 Shizuku）之间按用户选择的 [AccessTransportMode] 透明路由，
 * 业务层（[InstallExecutor] / [ScanExecutor] / `MainViewModel`）完全无需关心底层连接方式。
 */
internal class CompositeGameFileAccess(
    val shizuku: ShizukuGameFileAccess = ShizukuGameFileAccess(),
    val localAdbController: LocalAdbConnectionController = LocalAdbConnectionController(),
) : GameFileAccess, TargetWritePreflight, GameProcessProbe {

    val localAdb: LocalAdbGameFileAccess = LocalAdbGameFileAccess(localAdbController)

    private val _transportMode = MutableStateFlow(AccessTransportMode.AUTO)
    val transportMode: StateFlow<AccessTransportMode> = _transportMode.asStateFlow()

    @Volatile
    private var _scanRunning: Boolean = false
    override val scanRunning: Boolean get() = _scanRunning

    override fun markScanRunning(running: Boolean) {
        _scanRunning = running
        shizuku.markScanRunning(running)
        localAdb.markScanRunning(running)
    }

    fun initialize(context: Context, initialMode: AccessTransportMode) {
        localAdbController.initialize(context)
        _transportMode.value = initialMode
    }

    fun setTransportMode(mode: AccessTransportMode) {
        _transportMode.value = mode
    }

    fun activeBackend(): ActiveAccessBackend = selectActiveBackend(
        mode = _transportMode.value,
        shizukuAvailable = shizuku.isAvailable(),
        localAdbAvailable = localAdb.isAvailable(),
    )

    private fun activeDelegate(): GameFileAccess = when (activeBackend()) {
        ActiveAccessBackend.LOCAL_ADB -> localAdb
        ActiveAccessBackend.SHIZUKU -> shizuku
        ActiveAccessBackend.NONE -> when (_transportMode.value) {
            AccessTransportMode.LOCAL_ADB -> localAdb
            AccessTransportMode.SHIZUKU -> shizuku
            AccessTransportMode.AUTO -> if (shizuku.isRunning()) shizuku else localAdb
        }
    }

    override fun acquire(): Any {
        val shizukuToken = shizuku.acquire()
        val adbToken = localAdb.acquire()
        return shizukuToken to adbToken
    }

    override fun release(token: Any) {
        val pair = token as? Pair<*, *> ?: return
        pair.first?.let(shizuku::release)
        pair.second?.let(localAdb::release)
    }

    override fun isAvailable(): Boolean = activeBackend() != ActiveAccessBackend.NONE

    override fun isRunning(): Boolean = when (_transportMode.value) {
        AccessTransportMode.SHIZUKU -> shizuku.isRunning()
        AccessTransportMode.LOCAL_ADB -> localAdb.isRunning()
        AccessTransportMode.AUTO -> shizuku.isRunning() || localAdb.isRunning()
    }

    override fun hasPermission(): Boolean = when (_transportMode.value) {
        AccessTransportMode.SHIZUKU -> shizuku.hasPermission()
        AccessTransportMode.LOCAL_ADB -> localAdb.hasPermission()
        AccessTransportMode.AUTO -> localAdb.isAvailable() || shizuku.hasPermission()
    }

    override fun requestPermission(requestCode: Int) {
        if (_transportMode.value != AccessTransportMode.LOCAL_ADB) {
            shizuku.requestPermission(requestCode)
        }
    }

    override suspend fun copyLocalBundleToCache(bundleName: String, hashDir: String, destPath: String): Boolean =
        activeDelegate().copyLocalBundleToCache(bundleName, hashDir, destPath)

    override suspend fun copyGameDataForRecovery(bundleName: String, hashDir: String?, destPath: String): Boolean =
        activeDelegate().copyGameDataForRecovery(bundleName, hashDir, destPath)

    override suspend fun canWriteGameBundleTarget(bundleName: String, hashDir: String?): Boolean =
        activeDelegate().canWriteGameBundleTarget(bundleName, hashDir)

    override suspend fun readGameDataForRecovery(
        bundleName: String,
        hashDir: String?,
        destPath: String,
    ): RecoveryReadOutcome = activeDelegate().readGameDataForRecovery(bundleName, hashDir, destPath)

    override suspend fun listGameBundles(): DirectoryListingResult =
        activeDelegate().listGameBundles()

    override suspend fun statGameBundles(bundleNames: Collection<String>): DirectoryListingResult =
        activeDelegate().statGameBundles(bundleNames)

    override suspend fun installConvertedBundle(sourceDir: String, bundleName: String): Pair<Boolean, String> =
        activeDelegate().installConvertedBundle(sourceDir, bundleName)

    override suspend fun checkLocalBundles(
        outputDir: String,
        onProgress: (String) -> Unit,
    ): BundleCheckResult? = activeDelegate().checkLocalBundles(outputDir, onProgress)

    override suspend fun executeBundleScan(
        outputDir: String,
        cacheDir: String,
        checkResult: BundleCheckResult,
        onBundleProgress: (currentIndex: Int, total: Int, bundleName: String, message: String) -> Unit,
    ): Triple<Boolean, Int, Int> = activeDelegate().executeBundleScan(outputDir, cacheDir, checkResult, onBundleProgress)

    override suspend fun isGameRunning(packageName: String): Boolean {
        if (activeBackend() == ActiveAccessBackend.NONE) return false
        val delegate = activeDelegate()
        return (delegate as? GameProcessProbe)?.isGameRunning(packageName) ?: false
    }

    override suspend fun forceStopGame(packageName: String): Boolean {
        if (activeBackend() == ActiveAccessBackend.NONE) return false
        val delegate = activeDelegate()
        return (delegate as? GameProcessProbe)?.forceStopGame(packageName) ?: false
    }

    fun connectedRemoteUidOrNull(): Int? = when (activeBackend()) {
        ActiveAccessBackend.LOCAL_ADB -> localAdb.connectedRemoteUidOrNull()
        ActiveAccessBackend.SHIZUKU -> shizuku.connectedRemoteUidOrNull()
        ActiveAccessBackend.NONE -> localAdb.connectedRemoteUidOrNull() ?: shizuku.connectedRemoteUidOrNull()
    }

    fun drainBoundRemoteLogs(): String {
        val parts = ArrayList<String>(2)
        runCatching { shizuku.drainBoundRemoteLogs() }.getOrDefault("").takeIf { it.isNotBlank() }?.let(parts::add)
        runCatching { localAdb.drainBoundRemoteLogs() }.getOrDefault("").takeIf { it.isNotBlank() }?.let(parts::add)
        return parts.joinToString("\n")
    }
}

internal fun selectActiveBackend(
    mode: AccessTransportMode,
    shizukuAvailable: Boolean,
    localAdbAvailable: Boolean,
): ActiveAccessBackend = when (mode) {
    AccessTransportMode.SHIZUKU -> if (shizukuAvailable) ActiveAccessBackend.SHIZUKU else ActiveAccessBackend.NONE
    AccessTransportMode.LOCAL_ADB -> if (localAdbAvailable) ActiveAccessBackend.LOCAL_ADB else ActiveAccessBackend.NONE
    AccessTransportMode.AUTO -> when {
        localAdbAvailable -> ActiveAccessBackend.LOCAL_ADB
        shizukuAvailable -> ActiveAccessBackend.SHIZUKU
        else -> ActiveAccessBackend.NONE
    }
}
