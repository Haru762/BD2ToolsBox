package com.bd2toolsbox.core.fileaccess

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import com.bd2toolsbox.IFileService
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.storage.GameBundleLayout
import com.bd2toolsbox.data.model.BundleCheckResult
import com.bd2toolsbox.service.ShizukuFileService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File

/**
 * [GameFileAccess] 的 Shizuku 实现（T19）。
 *
 * 逻辑与旧 `ShizukuManager` object 完全相同（绑定/解绑/扫描编排/游戏目录操作），
 * 区别只有一处：**解绑不再由 `Activity.isFinishing` 直接触发**，而是由
 * [acquire]/[release] 维护的占用集合决定——只要还有一个 token 未释放，
 * [unbindService] 的调用就是 no-op。
 *
 * **不用 `@Inject constructor`**：与 [com.bd2toolsbox.core.engine.ChaquopyModEngine] 同样的理由
 * ——进程内只能有一份实例（否则占用计数分裂），由 [GameFileAccess.get] 的惰性单例持有，
 * `di.FileAccessModule` 显式委托到同一个实例，不让 Hilt 自己新建。
 */
class ShizukuGameFileAccess internal constructor() : GameFileAccess {

    private companion object {
        const val TAG = "ShizukuGameFileAccess"
        const val GAME_UNITY_CACHE_PATH =
            "/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/files/UnityCache/"
        const val GAME_SHARED_PATH =
            "/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared"
        const val PERMISSION_REQUEST_CODE = 1001
        const val BIND_TIMEOUT_MS = 5000L
        const val LIST_PAGE_SIZE = 500
    }

    // ---------------------------------------------------------------- 占用计数

    /** 计数逻辑抽到 [ConnectionOccupancy]（纯逻辑，可独立测试），这里只接释放完毕后的真实 unbind。 */
    private val connectionLock = Any()
    private val occupancy = ConnectionOccupancy(connectionLock, onAllReleased = ::unbindService)

    private suspend inline fun <T> withConnection(crossinline action: suspend () -> T): T {
        val token = acquire()
        return try {
            withContext(Dispatchers.IO) { action() }
        } finally {
            release(token)
        }
    }

    override fun acquire(): Any = occupancy.acquire()

    override fun release(token: Any) = occupancy.release(token)

    // ---------------------------------------------------------------- 扫描标志

    @Volatile
    private var _scanRunning: Boolean = false
    override val scanRunning: Boolean get() = _scanRunning
    override fun markScanRunning(running: Boolean) {
        _scanRunning = running
    }

    // ---------------------------------------------------------------- 绑定

    @Volatile private var fileService: IFileService? = null
    private var binding: Binding? = null
    private val bindMutex = Mutex()
    private val listingMutex = Mutex()

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName("com.bd2toolsbox", ShizukuFileService::class.java.name)
    )
        .daemon(true)
        .processNameSuffix("file_service")
        .debuggable(android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.R)
        .tag("file_service")
        // v8 updates owner inheritance for both file copies and newly created directories.
        .version(8)

    private inner class Binding : ServiceConnection, IBinder.DeathRecipient {
        val ready = CompletableDeferred<Boolean>()
        var binder: IBinder? = null

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(connectionLock) {
                if (binding !== this) return
                if (service?.isBinderAlive != true) {
                    disconnect(this)
                    return
                }
                try {
                    service.linkToDeath(this, 0)
                    binder = service
                    fileService = IFileService.Stub.asInterface(service)
                    ready.complete(true)
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot attach to Shizuku file service", e)
                    disconnect(this)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = binderDied()
        override fun onBindingDied(name: ComponentName?) = binderDied()
        override fun onNullBinding(name: ComponentName?) = binderDied()
        override fun binderDied() {
            synchronized(connectionLock) { disconnect(this) }
        }
    }

    override fun isAvailable(): Boolean = isRunning() && hasPermission()

    override fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Exception) {
        false
    }

    override fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    override fun requestPermission(requestCode: Int) {
        Shizuku.requestPermission(requestCode)
    }

    private suspend fun requireService(): Pair<IFileService?, String?> {
        if (!isRunning()) {
            return null to "Shizuku 未运行，请先启动 Shizuku 再重试。"
        }
        if (!hasPermission()) {
            withContext(Dispatchers.Main) { requestPermission(PERMISSION_REQUEST_CODE) }
            return null to "已发起 Shizuku 授权请求，请在弹窗中允许后再试一次。"
        }
        val service = ensureServiceBound()
        return service to ("无法连接 Shizuku 文件服务，请重启 Shizuku 后重试。".takeIf { service == null })
    }

    private fun liveService(): IFileService? = fileService?.takeIf { it.asBinder().isBinderAlive }

    private suspend fun ensureServiceBound(): IFileService? {
        liveService()?.let { return it }
        return bindMutex.withLock {
            val attempt = synchronized(connectionLock) {
                liveService()?.let { return@withLock it }
                binding?.let(::disconnect)
                Binding().also { binding = it }
            }
            var connected = false
            try {
                synchronized(connectionLock) { Shizuku.bindUserService(userServiceArgs, attempt) }
                if (withTimeoutOrNull(BIND_TIMEOUT_MS) { attempt.ready.await() } == true) {
                    return@withLock liveService().also { connected = it != null }
                }
                Log.w(TAG, "Shizuku file service did not bind")
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind service", e)
                null
            } finally {
                if (!connected) synchronized(connectionLock) { disconnect(attempt) }
            }
        }
    }

    private fun unbindService() = binding?.let(::disconnect) ?: Unit

    // Called under connectionLock, including the last-token release. Stale callbacks
    // from an expired attempt cannot disconnect its replacement.
    private fun disconnect(attempt: Binding) {
        if (binding !== attempt) return
        binding = null
        fileService = null
        attempt.ready.complete(false)
        runCatching { attempt.binder?.unlinkToDeath(attempt, 0) }
        try {
            Shizuku.unbindUserService(userServiceArgs, attempt, true)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove Shizuku file service", e)
        } finally {
            runCatching { Shizuku.unbindUserService(userServiceArgs, attempt, false) }
        }
    }

    // ---------------------------------------------------------------- 游戏目录操作

    override suspend fun copyLocalBundleToCache(bundleName: String, hashDir: String, destPath: String): Boolean =
        withConnection {
            try {
                if (!isAvailable()) return@withConnection false
                val service = ensureServiceBound() ?: return@withConnection false
                val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
                val ok = service.copyFile(gamePath, destPath)
                if (!ok) Log.w(TAG, "Local bundle copy failed: $gamePath")
                ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error copying local bundle $bundleName", e)
                false
            }
        }

    override suspend fun copyGameDataForRecovery(bundleName: String, hashDir: String?, destPath: String): Boolean =
        withConnection {
            try {
                if (!isAvailable()) return@withConnection false
                val service = ensureServiceBound() ?: return@withConnection false
                val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
                val ok = service.copyFile(gamePath, destPath)
                if (!ok) Log.w(TAG, "Recovery copy failed: $gamePath")
                ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error copying game data for recovery $bundleName", e)
                false
            }
        }

    /**
     * 用 [PagedDirectoryLister] 驱动真实分页协议：一页失败即整次失败，
     * 不再把「不可用」「某页失败」「解析失败」都折叠成同一个 `null`。
     */
    override suspend fun listGameBundles(): DirectoryListingResult = withConnection {
        if (!isAvailable()) {
            return@withConnection DirectoryListingResult.Failure(
                OperationError(OperationErrorKind.NOT_CONNECTED, "Shizuku 不可用，无法读取游戏目录")
            )
        }
        val service = ensureServiceBound() ?: return@withConnection DirectoryListingResult.Failure(
            OperationError(OperationErrorKind.NOT_CONNECTED, "无法连接 Shizuku 文件服务")
        )
        val result = listingMutex.withLock {
            PagedDirectoryLister(LIST_PAGE_SIZE).list { offset, limit ->
                try {
                    val pageJson = service.listBundleDirectoryPaged(GAME_SHARED_PATH, offset, limit)
                    val envelope = JSONObject(pageJson)
                    if (!envelope.optBoolean("ok", false)) {
                        return@list DirectoryPage.Failed(
                            OperationError(
                                OperationErrorKind.IO,
                                "游戏目录列举失败（offset=$offset）：${envelope.optString("error", "unknown")}"
                            )
                        )
                    }
                    val arr = envelope.optJSONArray("entries") ?: JSONArray()
                    val entries = (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        val name = o.optString("name").ifBlank { null } ?: return@mapNotNull null
                        val hash = o.optString("hash").ifBlank { null } ?: return@mapNotNull null
                        DirectoryEntry(name = name, key = hash, sizeBytes = o.optLong("size", -1L))
                    }
                    DirectoryPage.Content(entries)
                } catch (e: Exception) {
                    Log.e(TAG, "Error listing game bundles page at offset $offset", e)
                    DirectoryPage.Failed(
                        OperationError(
                            OperationErrorKind.MALFORMED_DATA,
                            "游戏目录列举失败（offset=$offset）：${e.message}",
                            detail = e.toString()
                        )
                    )
                }
            }
        }
        if (result is DirectoryListingResult.Failure) {
            Log.e(TAG, "Error listing game bundles: ${result.error.message}")
        }
        result
    }

    override suspend fun installConvertedBundle(sourceDir: String, bundleName: String): Pair<Boolean, String> =
        withConnection {
            val (service, error) = requireService()
            if (service == null) return@withConnection Pair(false, error!!)
            try {
                val ok = service.copyDirectory(sourceDir, "$GAME_SHARED_PATH/$bundleName")
                if (ok) {
                    Pair(true, "已装入游戏目录")
                } else {
                    Log.e(TAG, "installConvertedBundle returned false for bundle=$bundleName sourceDir=$sourceDir")
                    Pair(false, "拷贝到游戏目录失败：$bundleName")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error installing converted bundle $bundleName", e)
                Pair(false, "出错：${e.message}")
            }
        }

    // ---------------------------------------------------------------- bundle 扫描编排

    override suspend fun checkLocalBundles(
        outputDir: String,
        onProgress: (String) -> Unit
    ): BundleCheckResult? = withConnection {
        try {
            if (!isAvailable()) {
                onProgress("Shizuku is not available. Skipping local bundle scan.")
                return@withConnection null
            }
            onProgress("Listing local game bundles...")
            val entries = when (val listing = listGameBundles()) {
                is DirectoryListingResult.Success -> listing.entries
                is DirectoryListingResult.Failure -> {
                    onProgress(listing.error.message)
                    return@withConnection null
                }
            }
            val bundleList = JSONArray()
            for (entry in entries) bundleList.put(JSONObject()
                .put("name", entry.name).put("hash", entry.key).put("size", entry.sizeBytes))
            if (bundleList.length() == 0) {
                onProgress("No bundles found in game directory.")
                return@withConnection null
            }
            onProgress("Found ${bundleList.length()} bundles. Checking cache...")

            val needsScanJson = ModEngine.get().checkScanNeeded(outputDir, bundleList.toString(), onProgress)
            val needsScan = JSONArray(needsScanJson)

            val hashMap = HashMap<String, String>(bundleList.length())
            for (i in 0 until bundleList.length()) {
                val obj = bundleList.getJSONObject(i)
                hashMap[obj.getString("name")] = obj.getString("hash")
            }

            BundleCheckResult(
                bundleListJson = bundleList.toString(),
                needsScanJson = needsScanJson,
                hashMap = hashMap,
                needsScanCount = needsScan.length()
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error checking local bundles", e)
            onProgress("Error: ${e.message}")
            null
        }
    }

    override suspend fun executeBundleScan(
        outputDir: String,
        cacheDir: String,
        checkResult: BundleCheckResult,
        onBundleProgress: (currentIndex: Int, total: Int, bundleName: String, message: String) -> Unit
    ): Triple<Boolean, Int, Int> = withConnection {
        var tempDir: File? = null
        try {
            if (!isAvailable()) return@withConnection Triple(false, 0, 0)
            val service = ensureServiceBound()
                ?: return@withConnection Triple(false, 0, 0)

            val needsScan = JSONArray(checkResult.needsScanJson)
            val total = needsScan.length()
            if (total == 0) {
                ModEngine.get().finalizeScan(outputDir) { }
                return@withConnection Triple(true, 0, 0)
            }

            val workDir = java.nio.file.Files.createTempDirectory(File(cacheDir).toPath(), "scan_temp_").toFile()
            tempDir = workDir
            val tempDataFile = File(workDir, "__data")

            var scanned = 0
            var failed = 0
            val checkpointEvery = 10
            for (i in 0 until total) {
                currentCoroutineContext().ensureActive()
                val bundleName = needsScan.getString(i)
                val bundleHash = checkResult.hashMap[bundleName] ?: continue

                onBundleProgress(i, total, bundleName, "Copying $bundleName...")
                val copied = service.copyFile(
                    "$GAME_SHARED_PATH/$bundleName/$bundleHash/__data",
                    tempDataFile.absolutePath
                )
                if (!copied) {
                    Log.w(TAG, "Failed to copy bundle $bundleName, skipping")
                    failed++
                    continue
                }

                onBundleProgress(i, total, bundleName, "Scanning $bundleName...")
                val (ok, _, _) = ModEngine.get().scanSingleBundle(
                    bundleName, bundleHash, tempDataFile.absolutePath
                ) { msg -> onBundleProgress(i, total, bundleName, msg) }
                if (ok) scanned++ else failed++

                tempDataFile.delete()

                if ((i + 1) % checkpointEvery == 0) {
                    ModEngine.get().checkpointScan(outputDir)
                }
            }
            onBundleProgress(total, total, "", "Saving index...")
            val (finalSuccess, _) = ModEngine.get().finalizeScan(outputDir) { msg ->
                onBundleProgress(total, total, "", msg)
            }
            Triple(finalSuccess, scanned, failed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning local bundles", e)
            Triple(false, 0, 0)
        } finally {
            tempDir?.deleteRecursively()
        }
    }
}
