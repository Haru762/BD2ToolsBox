package com.bd2toolsbox.core.fileaccess

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import com.bd2toolsbox.IFileService
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.storage.GameBundleLayout
import com.bd2toolsbox.data.model.BundleCheckResult
import com.bd2toolsbox.service.ShizukuFileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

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
class ShizukuGameFileAccess internal constructor() : GameFileAccess, TargetWritePreflight, GameProcessProbe {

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
        // Restart existing daemons so updated AIDL (isPackageRunning / forceStopPackage) is live.
        .version(15)

    fun connectedRemoteUidOrNull(): Int? = runCatching {
        liveService()?.processUid()
    }.getOrNull()

    fun drainBoundRemoteLogs(): String {
        val drained = runCatching {
            liveService()?.drainDiagnosticLogs()?.trim().orEmpty()
        }.getOrDefault("")
        if (drained.isNotEmpty()) {
            for (line in drained.lines()) {
                AppLog.i("ShizukuRemote", line)
            }
        }
        return drained
    }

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
    } catch (_: Throwable) {
        false
    }

    override fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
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
        runCatching { drainBoundRemoteLogs() }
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
                val ok = copyRemoteGameFileToLocal(service, gamePath, File(destPath))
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
                val ok = copyRemoteGameFileToLocal(service, gamePath, File(destPath))
                if (!ok) Log.w(TAG, "Recovery copy failed: $gamePath")
                ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error copying game data for recovery $bundleName", e)
                false
            }
        }

    override suspend fun canWriteGameBundleTarget(bundleName: String, hashDir: String?): Boolean = withConnection {
        if (!isAvailable()) return@withConnection false
        val service = ensureServiceBound() ?: return@withConnection false
        val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
        queryCanWriteTarget(service, gamePath)
    }

    override suspend fun isGameRunning(packageName: String): Boolean {
        if (!isAvailable()) return false
        return withConnection {
            val service = ensureServiceBound() ?: return@withConnection false
            runCatching { service.isPackageRunning(packageName) }.getOrDefault(false)
        }
    }

    override suspend fun forceStopGame(packageName: String): Boolean {
        if (!isAvailable()) return false
        return withConnection {
            val service = ensureServiceBound() ?: return@withConnection false
            runCatching { service.forceStopPackage(packageName) }.getOrDefault(false)
        }
    }

    override suspend fun readGameDataForRecovery(
        bundleName: String,
        hashDir: String?,
        destPath: String,
    ): RecoveryReadOutcome = withConnection {
        try {
            if (!isAvailable()) return@withConnection RecoveryReadOutcome.READ_FAILED
            val service = ensureServiceBound() ?: return@withConnection RecoveryReadOutcome.READ_FAILED
            readRemoteGameFileForRecovery(service, GAME_SHARED_PATH, bundleName, hashDir, File(destPath)) {
                super<GameFileAccess>.statGameBundles(listOf(bundleName))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error reading game data for recovery $bundleName", e)
            RecoveryReadOutcome.READ_FAILED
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

    override suspend fun statGameBundles(bundleNames: Collection<String>): DirectoryListingResult = withConnection {
        if (!isAvailable()) {
            return@withConnection DirectoryListingResult.Failure(
                OperationError(OperationErrorKind.NOT_CONNECTED, "Shizuku 不可用，无法读取游戏目录")
            )
        }
        val service = ensureServiceBound() ?: return@withConnection DirectoryListingResult.Failure(
            OperationError(OperationErrorKind.NOT_CONNECTED, "无法连接 Shizuku 文件服务")
        )
        requestBundleStats(service, GAME_SHARED_PATH, bundleNames) { super.statGameBundles(bundleNames) }
    }

    override suspend fun installConvertedBundle(sourceDir: String, bundleName: String): Pair<Boolean, String> =
        withConnection {
            val (service, error) = requireService()
            if (service == null) return@withConnection Pair(false, error!!)
            try {
                val ok = service.copyDirectory(sourceDir, "$GAME_SHARED_PATH/$bundleName")
                if (ok) {
                    drainBoundRemoteLogs()
                    Pair(true, "已装入游戏目录")
                } else {
                    val detail = queryLastServiceError(service)
                    drainBoundRemoteLogs()
                    AppLog.e(TAG, "installConvertedBundle returned false", fields = mapOf("bundle" to bundleName, "sourceDir" to sourceDir, "detail" to detail))
                    Pair(false, if (detail != null) "拷贝到游戏目录失败：$bundleName（$detail）" else "拷贝到游戏目录失败：$bundleName")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                drainBoundRemoteLogs()
                AppLog.e(TAG, "Error installing converted bundle $bundleName", e)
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
        try {
            if (!isAvailable()) return@withConnection Triple(false, 0, 0)
            val service = ensureServiceBound()
                ?: return@withConnection Triple(false, 0, 0)

            val needsScan = JSONArray(checkResult.needsScanJson)
            runBundleIndexScan(
                service = service,
                engine = ModEngine.get(),
                sharedDir = GAME_SHARED_PATH,
                outputDir = outputDir,
                cacheDir = cacheDir,
                bundleNames = List(needsScan.length(), needsScan::getString),
                hashes = checkResult.hashMap,
                onBundleProgress = onBundleProgress,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning local bundles", e)
            Triple(false, 0, 0)
        }
    }
}

internal fun queryCanWriteTarget(service: IFileService, gamePath: String): Boolean = try {
    service.canWriteTarget(gamePath)
} catch (_: RemoteException) {
    true
} catch (_: NoSuchMethodError) {
    true
}

internal suspend fun readRemoteGameFileForRecovery(
    service: IFileService,
    sharedDirPath: String,
    bundleName: String,
    hashDir: String?,
    destFile: File,
    fallbackStat: suspend () -> DirectoryListingResult,
): RecoveryReadOutcome {
    val gamePath = GameBundleLayout.remoteDataPath(sharedDirPath, bundleName, hashDir)
    if (copyRemoteGameFileToLocal(service, gamePath, destFile)) return RecoveryReadOutcome.COPIED
    val stats = requestBundleStats(service, sharedDirPath, listOf(bundleName), fallbackStat)
    if (stats is DirectoryListingResult.Success) {
        val entry = stats.entries.firstOrNull { it.name == bundleName }
        if (entry == null || (!hashDir.isNullOrBlank() && entry.key != hashDir)) {
            return RecoveryReadOutcome.CONFIRMED_ABSENT
        }
    }
    return RecoveryReadOutcome.READ_FAILED
}

internal fun queryLastServiceError(service: IFileService): String? = try {
    service.lastError()?.trim()?.takeIf { it.isNotBlank() }
} catch (_: RemoteException) {
    null
} catch (_: NoSuchMethodError) {
    null
} catch (_: Exception) {
    null
}

internal suspend fun copyRemoteGameFileToLocal(
    service: IFileService,
    gamePath: String,
    destFile: File,
    copyViaDescriptor: suspend (ParcelFileDescriptor, File) -> Boolean = { fd, dst ->
        copyBundleDescriptorToCache(fd, dst, currentCoroutineContext())
    },
): Boolean {
    val context = currentCoroutineContext()
    context.ensureActive()
    val target = destFile.absoluteFile
    val copied = openBundleReadOnly(service, gamePath).use { descriptor ->
        descriptor != null && copyViaDescriptor(descriptor, target)
    }
    if (copied) return true
    context.ensureActive()
    return service.copyFile(gamePath, target.absolutePath)
}

private const val STAT_BATCH_SIZE = 500

internal suspend fun requestBundleStats(
    service: IFileService,
    sharedDirPath: String,
    bundleNames: Collection<String>,
    fallback: suspend () -> DirectoryListingResult,
): DirectoryListingResult {
    val entries = ArrayList<DirectoryEntry>()
    for (batch in bundleNames.distinct().chunked(STAT_BATCH_SIZE).ifEmpty { listOf(emptyList()) }) {
        currentCoroutineContext().ensureActive()
        val response: String? = try {
            service.statBundles(sharedDirPath, batch.toTypedArray())
        } catch (_: RemoteException) {
            null
        } catch (_: NoSuchMethodError) {
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DirectoryListingResult.Failure(
                OperationError(OperationErrorKind.IO, "游戏目录读取失败：${e.message}", detail = e.toString())
            )
        }
        // The generated AIDL proxy can also return null for an unimplemented transaction.
        if (response == null) return fallback()
        when (val result = decodeBundleStats(response)) {
            is DirectoryListingResult.Success -> entries.addAll(result.entries)
            is DirectoryListingResult.Failure -> return result
        }
    }
    return DirectoryListingResult.Success(entries)
}

private fun decodeBundleStats(response: String): DirectoryListingResult = try {
    val root = Json.parseToJsonElement(response).jsonObject
    val ok = (root["ok"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    require(ok != null) { "Missing stat result flag" }
    if (ok) {
        val entries = requireNotNull(root["entries"]).jsonArray.map { item ->
            val obj = item.jsonObject
            val name = requireNotNull(obj["name"].nonBlankString())
            val hash = requireNotNull(obj["hash"].nonBlankString())
            val size = (obj["size"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            require(size != null && size >= 0)
            DirectoryEntry(name, hash, size)
        }
        DirectoryListingResult.Success(entries)
    } else {
        DirectoryListingResult.Failure(
            OperationError(OperationErrorKind.IO, "游戏目录读取失败：${root["error"].nonBlankString() ?: "unknown"}")
        )
    }
} catch (e: IllegalArgumentException) {
    DirectoryListingResult.Failure(
        OperationError(OperationErrorKind.MALFORMED_DATA, "游戏目录读取失败：${e.message}", detail = e.toString())
    )
}

private fun JsonElement?.nonBlankString(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private const val SCAN_TAG = "ShizukuGameFileAccess"
private const val SCAN_WORKERS = 3
private const val CHECKPOINT_EVERY = 50

internal suspend fun scanBundlesConcurrently(
    bundleNames: List<String>,
    scan: suspend (bundleName: String) -> Pair<Boolean, String>?,
    onProgress: (currentIndex: Int, total: Int, bundleName: String, message: String) -> Unit,
    checkpoint: () -> Unit,
): Pair<Int, Int> = coroutineScope {
    val next = AtomicInteger()
    val completionMutex = Mutex()
    var scanned = 0
    var failed = 0

    // A worker holds at most one descriptor or fallback copy at a time.
    List(minOf(SCAN_WORKERS, bundleNames.size)) {
        async(Dispatchers.IO) {
            val context = currentCoroutineContext()
            while (true) {
                context.ensureActive()
                val index = next.getAndIncrement()
                if (index >= bundleNames.size) break
                val bundleName = bundleNames[index]
                val (ok, message) = scan(bundleName) ?: continue
                completionMutex.withLock {
                    context.ensureActive()
                    val currentIndex = scanned + failed
                    if (ok) scanned++ else failed++
                    onProgress(currentIndex, bundleNames.size, bundleName, message)
                    if ((scanned + failed) % CHECKPOINT_EVERY == 0) checkpoint()
                }
            }
        }
    }.awaitAll()
    scanned to failed
}

internal suspend fun runBundleIndexScan(
    service: IFileService,
    engine: ModEngine,
    sharedDir: String,
    outputDir: String,
    cacheDir: String,
    bundleNames: List<String>,
    hashes: Map<String, String>,
    onBundleProgress: (currentIndex: Int, total: Int, bundleName: String, message: String) -> Unit,
): Triple<Boolean, Int, Int> {
    val context = currentCoroutineContext()
    context.ensureActive()
    val total = bundleNames.size
    if (total == 0) {
        engine.finalizeScan(outputDir) { context.ensureActive() }
        return Triple(true, 0, 0)
    }

    // Directory creation is unnecessary when all bundles can be scanned directly.
    val workDir = lazy {
        Files.createTempDirectory(File(cacheDir).toPath(), "scan_temp_").toFile()
    }
    try {
        onBundleProgress(0, total, "", "Scanning bundles...")
        val (scanned, failed) = scanBundlesConcurrently(
            bundleNames = bundleNames,
            scan = { name ->
                hashes[name]?.let { hash ->
                    // These path components come from the Shizuku directory listing, not the app filesystem.
                    scanBundle(service, engine, "$sharedDir/$name/$hash/__data", name, hash, workDir)
                }
            },
            onProgress = onBundleProgress,
            checkpoint = { engine.checkpointScan(outputDir) },
        )
        context.ensureActive()
        onBundleProgress(total, total, "", "Saving index...")
        val (success, _) = engine.finalizeScan(outputDir) { message ->
            context.ensureActive()
            onBundleProgress(total, total, "", message)
        }
        return Triple(success, scanned, failed)
    } finally {
        if (workDir.isInitialized()) workDir.value.deleteRecursively()
    }
}

private suspend fun scanBundle(
    service: IFileService,
    engine: ModEngine,
    path: String,
    bundleName: String,
    bundleHash: String,
    workDir: Lazy<File>,
): Pair<Boolean, String> {
    val context = currentCoroutineContext()
    val descriptor = openBundleReadOnly(service, path)

    // Keep the descriptor alive across the Python call. Python borrows it, never owns it.
    return descriptor.use { fd ->
        if (fd != null) {
            try {
                val direct = scanBundleSource(engine, bundleName, bundleHash, "fd:${fd.fd}", context)
                if (direct.first) return@use direct
                Log.w(SCAN_TAG, "Descriptor scan failed; retrying: ${direct.second}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(SCAN_TAG, "Descriptor scan failed for $bundleName; retrying", e)
            }
        }

        context.ensureActive()
        val bundleDir = Files.createTempDirectory(workDir.value.toPath(), "bundle_").toFile()
        try {
            val target = File(bundleDir, "__data")
            val copiedFromDescriptor = fd != null && copyBundleDescriptorToCache(fd, target, context)
            context.ensureActive()
            if (!copiedFromDescriptor && !service.copyFile(path, target.absolutePath)) {
                Log.w(SCAN_TAG, "Failed to copy bundle $bundleName, skipping")
                false to "Failed to copy $bundleName"
            } else {
                scanBundleSource(engine, bundleName, bundleHash, target.absolutePath, context)
            }
        } finally {
            bundleDir.deleteRecursively()
        }
    }
}

private fun scanBundleSource(
    engine: ModEngine,
    bundleName: String,
    bundleHash: String,
    source: String,
    context: CoroutineContext,
): Pair<Boolean, String> {
    context.ensureActive()
    val (ok, count, message) = engine.scanSingleBundle(bundleName, bundleHash, source) {
        context.ensureActive()
    }
    context.ensureActive()
    return ok to if (ok) "Scanned $bundleName: $count assets" else "Failed $bundleName: $message"
}

private fun openBundleReadOnly(service: IFileService, path: String): ParcelFileDescriptor? = try {
    service.openReadOnly(path)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w(SCAN_TAG, "Read-only descriptor unavailable for $path", e)
    null
}

private fun copyBundleDescriptorToCache(
    descriptor: ParcelFileDescriptor,
    target: File,
    context: CoroutineContext,
): Boolean = try {
    val expectedSize = descriptor.statSize
    val parent = requireNotNull(target.parentFile)
    Files.createDirectories(parent.toPath())
    val staged = File.createTempFile(".bundle-copy-", ".tmp", parent)
    try {
        ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { input ->
            input.channel.position(0L)
            Files.newOutputStream(staged.toPath()).use { output ->
                val buffer = ByteArray(FILE_COPY_BUFFER_BYTES)
                while (true) {
                    context.ensureActive()
                    val length = input.read(buffer)
                    if (length < 0) break
                    output.write(buffer, 0, length)
                }
            }
        }
        val copiedSize = staged.length()
        if (copiedSize == 0L || (expectedSize >= 0 && copiedSize != expectedSize)) {
            throw IOException("Invalid cache copy size: expected $expectedSize, copied $copiedSize")
        }
        // Cache files need atomic visibility, not a durable disk sync.
        context.ensureActive()
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } finally {
        staged.delete()
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w(SCAN_TAG, "Cannot copy read-only descriptor into bundle cache", e)
    false
}
