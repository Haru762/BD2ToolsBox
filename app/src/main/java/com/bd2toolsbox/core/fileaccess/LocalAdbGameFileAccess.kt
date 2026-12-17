package com.bd2toolsbox.core.fileaccess

import android.util.Log
import com.bd2toolsbox.core.engine.BundleRangeReader
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbBridgeClient
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbConnectionController
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.storage.GameBundleLayout
import com.bd2toolsbox.data.model.BundleCheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [GameFileAccess] 的内置无线调试直连实现（无需安装外部 Shizuku 应用）。
 *
 * 通过 [LocalAdbConnectionController] 维护的 `uid=2000` 本地回环桥接守护进程，
 * 复用与 [ShizukuGameFileAccess] 完全一致的分页列举、批量 stat、可写预检、
 * 原子目录写入与远端日志回传语义。
 */
internal class LocalAdbGameFileAccess(
    internal val controller: LocalAdbConnectionController,
) : GameFileAccess, TargetWritePreflight, GameProcessProbe {

    private companion object {
        const val TAG = "LocalAdbGameFileAccess"
        const val GAME_SHARED_PATH =
            "/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared"
        const val LIST_PAGE_SIZE = 500
        const val STAT_BATCH_SIZE = 500
    }

    private val connectionLock = Any()
    private val occupancy = ConnectionOccupancy(connectionLock, onAllReleased = {})
    private val listingMutex = Mutex()

    @Volatile
    private var _scanRunning: Boolean = false
    override val scanRunning: Boolean get() = _scanRunning
    override fun markScanRunning(running: Boolean) {
        _scanRunning = running
    }

    override fun acquire(): Any = occupancy.acquire()
    override fun release(token: Any) = occupancy.release(token)

    override fun isAvailable(): Boolean = controller.isConnected()
    override fun isRunning(): Boolean = controller.isConnected()
    override fun hasPermission(): Boolean = controller.isConnected()
    override fun requestPermission(requestCode: Int) = Unit

    fun connectedRemoteUidOrNull(): Int? = controller.connectedUidOrNull()

    fun drainBoundRemoteLogs(): String {
        val client = controller.liveBridgeOrNull() ?: return ""
        val drained = runCatching { client.drainDiagnosticLogs().trim() }.getOrDefault("")
        if (drained.isNotEmpty()) {
            for (line in drained.lines()) {
                AppLog.i("LocalAdbBridge", line)
            }
        }
        return drained
    }

    private suspend inline fun <T> withBridge(crossinline block: suspend (LocalAdbBridgeClient) -> T): T? {
        val token = acquire()
        return try {
            withContext(Dispatchers.IO) {
                val client = controller.ensureBridgeAlive() ?: return@withContext null
                block(client)
            }
        } finally {
            release(token)
        }
    }

    override suspend fun copyLocalBundleToCache(bundleName: String, hashDir: String, destPath: String): Boolean =
        withBridge { client ->
            try {
                val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
                val target = File(destPath).absoluteFile
                val ctx = currentCoroutineContext()
                val ok = client.readFileToLocal(gamePath, target) { ctx.ensureActive() } ||
                    client.copyFile(gamePath, target.absolutePath)
                if (!ok) Log.w(TAG, "Local bundle copy failed via wireless bridge: $gamePath")
                ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error copying local bundle $bundleName via wireless bridge", e)
                false
            }
        } ?: false

    override suspend fun copyGameDataForRecovery(bundleName: String, hashDir: String?, destPath: String): Boolean =
        withBridge { client ->
            try {
                val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
                val target = File(destPath).absoluteFile
                val ctx = currentCoroutineContext()
                val ok = client.readFileToLocal(gamePath, target) { ctx.ensureActive() } ||
                    client.copyFile(gamePath, target.absolutePath)
                if (!ok) Log.w(TAG, "Recovery copy failed via wireless bridge: $gamePath")
                ok
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error copying recovery data $bundleName via wireless bridge", e)
                false
            }
        } ?: false

    override suspend fun readGameDataForRecovery(
        bundleName: String,
        hashDir: String?,
        destPath: String,
    ): RecoveryReadOutcome = withBridge { client ->
        try {
            val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
            val target = File(destPath).absoluteFile
            val ctx = currentCoroutineContext()
            val copied = client.readFileToLocal(gamePath, target) { ctx.ensureActive() } ||
                client.copyFile(gamePath, target.absolutePath)
            if (copied) return@withBridge RecoveryReadOutcome.COPIED
            val stats = statGameBundles(listOf(bundleName))
            if (stats is DirectoryListingResult.Success) {
                val entry = stats.entries.firstOrNull { it.name == bundleName }
                if (entry == null || (!hashDir.isNullOrBlank() && entry.key != hashDir)) {
                    return@withBridge RecoveryReadOutcome.CONFIRMED_ABSENT
                }
            }
            RecoveryReadOutcome.READ_FAILED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error reading recovery data $bundleName via wireless bridge", e)
            RecoveryReadOutcome.READ_FAILED
        }
    } ?: RecoveryReadOutcome.READ_FAILED

    override suspend fun canWriteGameBundleTarget(bundleName: String, hashDir: String?): Boolean =
        withBridge { client ->
            val gamePath = GameBundleLayout.remoteDataPath(GAME_SHARED_PATH, bundleName, hashDir)
            runCatching { client.canWriteTarget(gamePath) }.getOrDefault(false)
        } ?: false

    override suspend fun isGameRunning(packageName: String): Boolean {
        if (!isAvailable()) return false
        return withBridge { client -> client.isPackageRunning(packageName) } ?: false
    }

    override suspend fun forceStopGame(packageName: String): Boolean {
        if (!isAvailable()) return false
        return withBridge { client -> client.forceStopPackage(packageName) } ?: false
    }

    override suspend fun listGameBundles(): DirectoryListingResult = withBridge { client ->
        val result = listingMutex.withLock {
            PagedDirectoryLister(LIST_PAGE_SIZE).list { offset, limit ->
                try {
                    val pageJson = client.listBundleDirectoryPaged(GAME_SHARED_PATH, offset, limit)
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
                    Log.e(TAG, "Error listing game bundles page offset=$offset via wireless bridge", e)
                    DirectoryPage.Failed(
                        OperationError(
                            OperationErrorKind.MALFORMED_DATA,
                            "游戏目录列举失败（offset=$offset）：${e.message}",
                            detail = e.toString(),
                        )
                    )
                }
            }
        }
        result
    } ?: DirectoryListingResult.Failure(
        OperationError(OperationErrorKind.NOT_CONNECTED, "内置无线调试未连接，无法读取游戏目录")
    )

    override suspend fun statGameBundles(bundleNames: Collection<String>): DirectoryListingResult =
        withBridge { client ->
            val entries = ArrayList<DirectoryEntry>()
            for (batch in bundleNames.distinct().chunked(STAT_BATCH_SIZE).ifEmpty { listOf(emptyList()) }) {
                currentCoroutineContext().ensureActive()
                val response = try {
                    client.statBundles(GAME_SHARED_PATH, batch)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    return@withBridge DirectoryListingResult.Failure(
                        OperationError(OperationErrorKind.IO, "游戏目录读取失败：${e.message}", detail = e.toString())
                    )
                }
                when (val decoded = decodeStatsJson(response)) {
                    is DirectoryListingResult.Success -> entries.addAll(decoded.entries)
                    is DirectoryListingResult.Failure -> return@withBridge decoded
                }
            }
            DirectoryListingResult.Success(entries)
        } ?: DirectoryListingResult.Failure(
            OperationError(OperationErrorKind.NOT_CONNECTED, "内置无线调试未连接，无法读取游戏目录")
        )

    override suspend fun installConvertedBundle(sourceDir: String, bundleName: String): Pair<Boolean, String> =
        withBridge { client ->
            try {
                val ok = client.copyDirectory(sourceDir, "$GAME_SHARED_PATH/$bundleName")
                if (ok) {
                    drainBoundRemoteLogs()
                    true to "已装入游戏目录"
                } else {
                    val detail = client.lastError()
                    drainBoundRemoteLogs()
                    AppLog.e(
                        TAG,
                        "installConvertedBundle returned false (local_adb)",
                        fields = mapOf("bundle" to bundleName, "sourceDir" to sourceDir, "detail" to detail),
                    )
                    false to (if (detail != null) "拷贝到游戏目录失败：$bundleName（$detail）" else "拷贝到游戏目录失败：$bundleName")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                drainBoundRemoteLogs()
                AppLog.e(TAG, "Error installing converted bundle $bundleName via wireless bridge", e)
                false to "出错：${e.message}"
            }
        } ?: (false to "内置无线调试未连接，请先在设置中连接无线调试后再试。")

    override suspend fun checkLocalBundles(
        outputDir: String,
        onProgress: (String) -> Unit,
    ): BundleCheckResult? {
        val token = acquire()
        return try {
            withContext(Dispatchers.IO) {
                if (!isAvailable()) {
                    onProgress("Built-in wireless ADB is not connected. Skipping local bundle scan.")
                    return@withContext null
                }
                onProgress("Listing local game bundles...")
                val entries = when (val listing = listGameBundles()) {
                    is DirectoryListingResult.Success -> listing.entries
                    is DirectoryListingResult.Failure -> {
                        onProgress(listing.error.message)
                        return@withContext null
                    }
                }
                val bundleList = JSONArray()
                for (entry in entries) {
                    bundleList.put(
                        JSONObject()
                            .put("name", entry.name)
                            .put("hash", entry.key)
                            .put("size", entry.sizeBytes)
                    )
                }
                if (bundleList.length() == 0) {
                    onProgress("No bundles found in game directory.")
                    return@withContext null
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
                    needsScanCount = needsScan.length(),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Error checking local bundles via wireless bridge", e)
            onProgress("Error: ${e.message}")
            null
        } finally {
            release(token)
        }
    }

    override suspend fun executeBundleScan(
        outputDir: String,
        cacheDir: String,
        checkResult: BundleCheckResult,
        onBundleProgress: (currentIndex: Int, total: Int, bundleName: String, message: String) -> Unit,
    ): Triple<Boolean, Int, Int> = withBridge { client ->
        val context = currentCoroutineContext()
        context.ensureActive()
        val needsScan = JSONArray(checkResult.needsScanJson)
        val bundleNames = List(needsScan.length(), needsScan::getString)
        val engine = ModEngine.get()
        val total = bundleNames.size
        if (total == 0) {
            engine.finalizeScan(outputDir) { context.ensureActive() }
            return@withBridge Triple(true, 0, 0)
        }
        val workDir = lazy {
            Files.createTempDirectory(File(cacheDir).toPath(), "scan_adb_").toFile()
        }
        val rangeSupported = AtomicBoolean(true)
        try {
            onBundleProgress(0, total, "", "Scanning bundles...")
            val (scanned, failed) = scanBundlesConcurrently(
                bundleNames = bundleNames,
                scan = { name ->
                    val hash = checkResult.hashMap[name] ?: return@scanBundlesConcurrently null
                    val remotePath = "$GAME_SHARED_PATH/$name/$hash/__data"
                    val workerCtx = currentCoroutineContext()
                    workerCtx.ensureActive()

                    if (rangeSupported.get()) {
                        when (val opened = client.openRangeSession(remotePath)) {
                            is LocalAdbBridgeClient.RangeOpenResult.Opened -> {
                                val rangeResult = opened.session.use { session ->
                                    if (session.fileSize <= 0L) null
                                    else {
                                        val reader = BundleRangeReader { offset, length ->
                                            workerCtx.ensureActive()
                                            session.readRange(offset, length)
                                        }
                                        engine.scanSingleBundleRanges(name, hash, session.fileSize, reader) {
                                            workerCtx.ensureActive()
                                        }
                                    }
                                }
                                if (rangeResult != null && rangeResult.first) {
                                    return@scanBundlesConcurrently true to "Scanned $name: ${rangeResult.second} assets"
                                }
                            }
                            LocalAdbBridgeClient.RangeOpenResult.Unsupported -> {
                                rangeSupported.set(false)
                            }
                            is LocalAdbBridgeClient.RangeOpenResult.Unavailable -> Unit
                        }
                    }

                    workerCtx.ensureActive()
                    val bundleDir = Files.createTempDirectory(workDir.value.toPath(), "b_").toFile()
                    try {
                        val target = File(bundleDir, "__data")
                        val copied = client.readFileToLocal(remotePath, target) { workerCtx.ensureActive() }
                        if (!copied) {
                            false to "Failed to read $name"
                        } else {
                            workerCtx.ensureActive()
                            val (ok, count, msg) = engine.scanSingleBundle(name, hash, target.absolutePath) {
                                workerCtx.ensureActive()
                            }
                            ok to if (ok) "Scanned $name: $count assets" else "Failed $name: $msg"
                        }
                    } finally {
                        runCatching { bundleDir.deleteRecursively() }
                    }
                },
                onProgress = onBundleProgress,
                checkpoint = { engine.checkpointScan(outputDir) },
            )
            context.ensureActive()
            onBundleProgress(total, total, "", "Saving index...")
            val (success, _) = engine.finalizeScan(outputDir) { msg ->
                context.ensureActive()
                onBundleProgress(total, total, "", msg)
            }
            Triple(success, scanned, failed)
        } finally {
            if (workDir.isInitialized()) runCatching { workDir.value.deleteRecursively() }
        }
    } ?: Triple(false, 0, 0)

    private fun decodeStatsJson(response: String): DirectoryListingResult = try {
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
    } catch (e: Exception) {
        DirectoryListingResult.Failure(
            OperationError(OperationErrorKind.MALFORMED_DATA, "游戏目录读取失败：${e.message}", detail = e.toString())
        )
    }

    private fun JsonElement?.nonBlankString(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}
