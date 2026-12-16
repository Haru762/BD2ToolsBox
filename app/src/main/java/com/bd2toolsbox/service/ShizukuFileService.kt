package com.bd2toolsbox.service

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.bd2toolsbox.IFileService
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.fileaccess.FILE_COPY_BUFFER_BYTES
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbBridgePolicy
import com.bd2toolsbox.feature.mods.BundleEntry
import com.bd2toolsbox.feature.mods.BundleListingSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 经 Shizuku 跑在 shell 权限里的文件服务（AIDL 实现）。
 *
 * App 自己没有权限写游戏目录（/Android/data/...），一切对游戏目录的读写
 * 都经这里的 [copyFile] / [copyDirectory] / [listBundleDirectoryPaged] / [openReadOnly] 完成。
 */
class ShizukuFileService @JvmOverloads constructor(context: Context? = null) : IFileService.Stub() {

    /** T23：按路径缓存的列举快照，避免分页时每页重扫整个目录。 */
    private val listing = BundleListingSnapshot()

    @Volatile private var lastErrorMessage: String? = null
    private val remoteLogRing = ArrayDeque<String>(MAX_RING_LINES)

    override fun lastError(): String? = lastErrorMessage

    override fun processUid(): Int = Os.getuid()

    override fun drainDiagnosticLogs(): String = synchronized(remoteLogRing) {
        if (remoteLogRing.isEmpty()) return ""
        val joined = remoteLogRing.joinToString("\n")
        remoteLogRing.clear()
        joined
    }

    override fun isPackageRunning(packageName: String?): Boolean {
        if (!LocalAdbBridgePolicy.isValidPackageName(packageName)) return false
        val pkg = requireNotNull(packageName)
        return checkPackageRunning(pkg).also { running ->
            if (running) recordRemoteLog('I', "isPackageRunning($pkg)=true")
        }
    }

    override fun forceStopPackage(packageName: String?): Boolean {
        if (!LocalAdbBridgePolicy.isAllowedForceStopPackage(packageName)) {
            recordRemoteLog('W', "forceStopPackage rejected non-allowlisted pkg=$packageName")
            return false
        }
        val pkg = requireNotNull(packageName)
        val ok = runForceStopPackage(pkg)
        recordRemoteLog(if (ok) 'I' else 'W', "forceStopPackage($pkg)=$ok")
        return ok
    }

    private fun recordRemoteLog(level: Char, message: String, error: Throwable? = null) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val detail = if (error != null) " | ${describeThrowableWithErrno(error)}" else ""
        val line = "[$ts][$level][uid=${Os.getuid()},pid=${Os.getpid()}] $message$detail"
        synchronized(remoteLogRing) {
            if (remoteLogRing.size >= MAX_RING_LINES) {
                remoteLogRing.removeFirst()
            }
            remoteLogRing.addLast(line)
        }
    }

    private fun describeThrowableWithErrno(t: Throwable): String {
        val chain = mutableListOf<String>()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 5) {
            val part = if (cur is ErrnoException) {
                val name = OsConstants.errnoName(cur.errno) ?: "ERRNO_${cur.errno}"
                "ErrnoException($name/${cur.errno}): ${cur.message}"
            } else {
                "${cur.javaClass.simpleName}: ${cur.message ?: "unknown"}"
            }
            chain.add(part)
            cur = cur.cause
            depth++
        }
        return chain.joinToString(" <- ")
    }

    override fun canWriteTarget(destFilePath: String?): Boolean {
        if (destFilePath.isNullOrBlank()) return false
        val writable = canProcessWriteTarget(File(destFilePath), Os.getuid())
        if (!writable) {
            recordRemoteLog('W', "canWriteTarget=false dest=$destFilePath")
        }
        return writable
    }

    override fun copyFile(sourcePath: String, destPath: String): Boolean {
        lastErrorMessage = null
        return try {
            val dest = File(destPath)
            val owner = ensureDirectory(requireNotNull(dest.absoluteFile.parentFile))
            copyStream(File(sourcePath), dest)
            restoreOwner(dest, owner)
            Log.d(TAG, "Successfully copied $sourcePath to $destPath")
            recordRemoteLog('I', "copyFile ok: $destPath (${File(destPath).length()}B)")
            true
        } catch (e: Exception) {
            val detail = describeThrowableWithErrno(e)
            lastErrorMessage = detail
            recordRemoteLog('E', "copyFile failed src=$sourcePath dest=$destPath", e)
            Log.e(TAG, "Error copying $sourcePath to $destPath", e)
            false
        }
    }

    /**
     * 递归复制一个目录。
     *
     * **这不是事务。** [copyTree] 逐文件调用 [copyStream]，每个文件各自是一次独立的
     * 原子提交（T07）：第 k 个文件失败时前 k-1 个**已经落进目标目录**了，返回的
     * `false` 只表示「这个目录没拷完」。调用方必须按目标分别上报成功与失败，
     * 不许把它说成「整批成功/整批失败」。
     */
    override fun copyDirectory(sourceDirPath: String, destDirPath: String): Boolean {
        lastErrorMessage = null
        return try {
            val sourceDir = File(sourceDirPath)
            // 必须先确认源存在：否则递归里 listFiles() 返回 null 会被 ?. 跳过，
            // 结果是「创建了一个空的目标目录 + 报告成功」—— 对游戏目录等于塞进一个空 bundle
            if (!sourceDir.isDirectory) {
                lastErrorMessage = "Source directory does not exist: $sourceDirPath"
                recordRemoteLog('E', "copyDirectory missing sourceDir=$sourceDirPath")
                Log.e(TAG, "Source directory does not exist: $sourceDirPath")
                return false
            }
            copyTree(sourceDir, File(destDirPath))
            recordRemoteLog('I', "copyDirectory ok dest=$destDirPath")
            Log.d(TAG, "Successfully copied directory $sourceDirPath to $destDirPath")
            true
        } catch (e: Exception) {
            val detail = describeThrowableWithErrno(e)
            lastErrorMessage = detail
            recordRemoteLog('E', "copyDirectory failed src=$sourceDirPath dest=$destDirPath", e)
            Log.e(TAG, "Error copying directory $sourceDirPath to $destDirPath", e)
            false
        }
    }

    /**
     * 返回 envelope：`{"ok":true,"entries":[...]}` 或 `{"ok":false,"error":"..."}`（T19）。
     *
     * 旧实现把「目录不存在」「listFiles() 返 null」「异常」三种情况都返回裸数组 `[]`，
     * 调用方（`ShizukuManager`）拿到同一个值，无法区分「确实为空」与「读失败」。
     * 现在明确分开：目录不存在/listFiles 返 null 都是 `ok:false`（不是「确实没文件」）；
     * 只有真正遍历完毕且没有子目录无法读取时才返回 `ok:true`（entries 可以为空）。
     */
    override fun listBundleDirectoryPaged(sharedDirPath: String, offset: Int, limit: Int): String {
        val sharedDir = File(sharedDirPath)
        if (!sharedDir.isDirectory) {
            recordRemoteLog('W', "listBundleDirectoryPaged missing sharedDir=$sharedDirPath")
            Log.w(TAG, "Shared directory does not exist: $sharedDirPath")
            return listingFailure("Shared directory does not exist: $sharedDirPath")
        }

        return try {
            // T23：分页不再每页重扫整个目录。BundleListingSnapshot 按路径缓存枚举结果，
            // offset==0 时重建快照，后续页复用同一份；枚举语义（失败不等于空表）不变。
            val page = listing.page(sharedDir, offset, limit)
            Log.d(TAG, "Listed bundles offset=$offset count=${page.size} from $sharedDirPath")
            listingSuccess(page)
        } catch (e: IOException) {
            recordRemoteLog('W', "listBundleDirectoryPaged IO failed dir=$sharedDirPath offset=$offset", e)
            Log.w(TAG, "Cannot list bundle directory $sharedDirPath: ${e.message}")
            listingFailure(e.message ?: "Cannot list $sharedDirPath")
        } catch (e: Exception) {
            recordRemoteLog('E', "listBundleDirectoryPaged error dir=$sharedDirPath offset=$offset", e)
            Log.e(TAG, "Error listing bundle directory $sharedDirPath", e)
            listingFailure("Exception while listing $sharedDirPath: ${e.message}")
        }
    }

    override fun statBundles(sharedDirPath: String, bundleNames: Array<out String>?): String = try {
        listingSuccess(BundleListingSnapshot.stat(File(sharedDirPath), bundleNames.orEmpty().asIterable()))
    } catch (e: Exception) {
        Log.w(TAG, "Cannot stat bundles in $sharedDirPath", e)
        listingFailure(e.message ?: "Cannot stat bundles in $sharedDirPath")
    }

    private fun listingFailure(message: String): String =
        JSONObject().put("ok", false).put("error", message).toString()

    private fun listingSuccess(bundles: List<BundleEntry>): String {
        val entries = JSONArray()
        for (entry in bundles) {
            entries.put(JSONObject().apply {
                put("name", entry.name)
                put("hash", entry.hash)
                put("size", entry.sizeBytes)
            })
        }
        return JSONObject().put("ok", true).put("entries", entries).toString()
    }

    override fun destroy() {
        System.exit(0)
    }

    override fun openReadOnly(path: String?): ParcelFileDescriptor? {
        if (path.isNullOrBlank()) return null
        return try {
            val file = File(path)
            if (file.isFile) ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            else {
                recordRemoteLog('W', "openReadOnly missing file=$path")
                null
            }
        } catch (e: Exception) {
            recordRemoteLog('W', "openReadOnly failed path=$path", e)
            Log.w(TAG, "Cannot open $path read-only", e)
            null
        }
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 把 [source] 的字节提交到 [dest]。
     *
     * T07 之前这里是 `dest.outputStream().use { input.copyTo(it) }` —— 打开 [dest]
     * 就把它截断了，拷贝中途失败会留下一个半截的 `__data`，而调用方只看到 `false`。
     * 现在走 [AtomicFileWriter]：同目录暂存 → 校验 → 原子替换，失败时 [dest]
     * 保持旧内容。
     *
     * **一次调用 = 一次单文件提交。** [copyTree] 是逐文件调用的，所以一个目录 N 个
     * 文件是 N 次独立提交，第 k 个失败时前 k-1 个已经提交 —— 这是真实存在的
     * 「批次部分成功」，调用方按目标分别上报，**不**宣称整批事务。
     *
     * 校验只做**常数内存**的两件事（`__data` 单份是 26 MB 级，读进内存不是选项）：
     * 写完的字节数与源文件相等，且（[allowEmptySource] 为 false 时）非空。
     * 格式层面的完整校验仍在 app 侧过 Binder **之前**由
     * `MainViewModel.validateConvertedForInstall` 做（它要 Python，
     * 而 lambda 过不了 Binder）—— 见 `T07.md` §3.4。
     *
     * @param allowEmptySource 源是合法但 0 字节的文件时，是否照常拷成空文件。
     *
     *   **为什么这个开关存在（T07 二轮整改，编排者裁定 3）**：初版把「空源拒绝」
     *   无条件写在这里，而 [copyTree] 对树里**每个**文件都调这个方法 —— 于是树里
     *   任何一个合法的 0 字节文件（Android 上惯例的 `.nomedia` 就是 0 字节）都会让
     *   整个 `copyDirectory` 失败。复核者的对照实验（`T07.md` §8.9）：同设备同目录树，
     *   旧写法 `ok=true`（两个文件都落地）、新写法 `ok=false`（连非空的 `__data`
     *   都没落地）。可达路径很真实：`ShizukuManager:281` 的
     *   `copyDirectory(DOWNLOAD_SHARED_PATH, …)`，源是用户可写的 `Download/Shared`。
     *
     *   所以这条规则**收窄到单文件路径**：只有「一个文件直接顶掉游戏目录里那份
     *   `__data`」时才拒绝空源（那种情况下空源 = 把用户的 `__data` 清空却报成功，
     *   是必须挡的）；目录树拷贝里每个文件只是把源原样搬过去，空文件搬成空文件，
     *   没有「清空目标」这回事 —— 目标被截断这件事已由同目录暂存 + 原子替换挡掉。
     *
     *   判定本身仍然**只在这一处**，由调用方声明意图（[copyFile] 用默认的 false、
     *   [copyTree] 显式传 true），不散成多份 `if`。
     */
    private data class Owner(val uid: Int, val gid: Int)

    private fun ensureDirectory(dir: File): Owner {
        val missing = mutableListOf<File>()
        var ancestor = dir.absoluteFile
        while (true) {
            val stat = try {
                Os.stat(ancestor.path)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.ENOENT) throw e
                missing.add(ancestor)
                ancestor = ancestor.parentFile ?: throw IOException("No existing parent for $dir", e)
                continue
            }
            if (!OsConstants.S_ISDIR(stat.st_mode)) throw IOException("Not a directory: $ancestor")
            val owner = Owner(stat.st_uid, stat.st_gid)
            for (created in missing.asReversed()) {
                if (created.mkdir()) restoreOwner(created, owner)
                else if (!created.isDirectory) {
                    if (Os.getuid() != 0) {
                        throw IOException("游戏尚未下载该资源包，无线/ADB Shizuku 无权新建目录（请先进入游戏下载完整资源或查看对应角色）：$created")
                    }
                    throw IOException("Cannot create directory: $created")
                }
            }
            return owner
        }
    }

    private fun restoreOwner(dest: File, owner: Owner) {
        try {
            Os.chown(dest.absolutePath, owner.uid, owner.gid)
        } catch (e: ErrnoException) {
            val actual = Os.stat(dest.absolutePath)
            when (val action = decidePostChownAction(Os.getuid(), owner.uid, actual.st_uid, actual.st_mode)) {
                PostChownAction.KeepAsIs -> return
                is PostChownAction.EnsureReadableByGame -> {
                    val (chmodMode, isDirectory) = action
                    Log.w(TAG, "Non-root uid=${Os.getuid()} cannot chown ${dest.absolutePath} to ${owner.uid}:${owner.gid} (actual ${actual.st_uid}:${actual.st_gid}); ensuring readable mode=${chmodMode.toString(8)}")
                    runCatching { Os.chmod(dest.absolutePath, chmodMode) }
                    dest.setReadable(true, false)
                    if (isDirectory) dest.setExecutable(true, false)
                }
                PostChownAction.Fail -> throw IOException(
                    "Cannot preserve ownership: ${dest.absolutePath} (expected ${owner.uid}:${owner.gid}, actual ${actual.st_uid}:${actual.st_gid})",
                    e
                )
            }
        }
    }

    private fun copyStream(source: File, dest: File, allowEmptySource: Boolean = false) {
        val expectedSize = source.length()
        AtomicFileWriter(::probeFileOpenReadWrite).write(
            target = dest,
            verifyBeforeCommit = { staged ->
                val written = staged.length()
                if (written != expectedSize) {
                    throw IOException(
                        "暂存文件字节数与源不一致（源 $expectedSize，暂存 $written）：${source.path}"
                    )
                }
                if (written <= 0L && !allowEmptySource) {
                    throw IOException("暂存文件为空，拒绝提交：${source.path}")
                }
            }
        ) { output ->
            source.inputStream().use { input -> input.copyTo(output, FILE_COPY_BUFFER_BYTES) }
        }
    }

    /**
     * 递归复制目录树；单个文件失败即抛出（由调用方统一报告失败）。
     *
     * 树里的每个文件都按 [allowEmptySource] = **true** 提交：目录树拷贝必须允许
     * 合法的 0 字节文件（见 [copyStream] 的说明）。
     */
    private fun copyTree(source: File, dest: File) {
        val owner = ensureDirectory(dest)
        val children = source.listFiles()
            ?: throw IOException("Cannot list source directory (permission denied or missing): ${source.absolutePath}")
        children.forEach { file ->
            val target = File(dest, file.name)
            if (file.isDirectory) {
                copyTree(file, target)
            } else {
                try {
                    copyStream(file, target, allowEmptySource = true)
                    restoreOwner(target, owner)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to copy individual file: ${file.absolutePath} to ${target.absolutePath}", e)
                    throw e
                }
            }
        }
    }

    private companion object {
        const val TAG = "ShizukuFileService"
        const val MAX_RING_LINES = 200
    }
}

// FUSE can allow the shell to open a file writable even when faccessat(W_OK) denies it.
internal fun probeFileOpenReadWrite(file: File): Boolean = try {
    java.io.RandomAccessFile(file, "rw").use { true }
} catch (_: Exception) {
    false
}

internal fun probeDirCanCreate(dir: File, needSubdirectory: Boolean): Boolean {
    val probe = File(dir, ".bd2_probe_${System.nanoTime()}_${Thread.currentThread().id}")
    return try {
        val created = if (needSubdirectory) probe.mkdir() else probe.createNewFile()
        if (created) probe.delete()
        created || probe.exists().also { if (it) probe.delete() }
    } catch (_: Exception) {
        runCatching { probe.delete() }
        false
    }
}

internal fun canProcessWriteTarget(
    dest: File,
    processUid: Int,
    isFileWritable: (File) -> Boolean = ::probeFileOpenReadWrite,
    isDirCreatable: (File, Boolean) -> Boolean = ::probeDirCanCreate,
): Boolean {
    val target = dest.absoluteFile
    if (target.exists()) return target.isFile && (processUid == 0 || isFileWritable(target))
    var ancestor = target.parentFile
    while (ancestor != null && !ancestor.exists()) ancestor = ancestor.parentFile
    if (ancestor == null || !ancestor.isDirectory) return false
    if (processUid == 0) return true
    return isDirCreatable(ancestor, ancestor != target.parentFile)
}

internal sealed interface PostChownAction {
    data object KeepAsIs : PostChownAction
    data class EnsureReadableByGame(val chmodMode: Int, val isDirectory: Boolean) : PostChownAction
    data object Fail : PostChownAction
}

internal fun decidePostChownAction(
    processUid: Int,
    expectedUid: Int,
    actualUid: Int,
    actualMode: Int,
): PostChownAction {
    // FUSE may report a different GID even when the game already owns the entry.
    if (actualUid == expectedUid) return PostChownAction.KeepAsIs
    if (processUid == 0) return PostChownAction.Fail
    val isDirectory = (actualMode and 0xf000) == 0x4000
    val chmodMode = (actualMode and 0x1ff) or (if (isDirectory) 0b000_101_101 else 0b000_100_100)
    return PostChownAction.EnsureReadableByGame(chmodMode, isDirectory)
}

internal fun checkPackageRunning(packageName: String): Boolean {
    if (!LocalAdbBridgePolicy.isValidPackageName(packageName)) return false
    // Fast path: `pidof <pkg>` works cleanly under uid=2000 (shell) and uid=0 (root).
    val pidofResult = runShellCommandWithOutput(arrayOf("pidof", packageName), timeoutMs = 2_500L)
    if (pidofResult != null) {
        val (exitCode, output) = pidofResult
        if (exitCode == 0 && output.trim().any { it.isDigit() }) return true
        if (exitCode == 1) return false
    }
    // Fallback for ROMs without `pidof`: inspect `ps -A -o NAME` / `ps`.
    val psResult = runShellCommandWithOutput(arrayOf("ps", "-A", "-o", "NAME"), timeoutMs = 3_000L)
    if (psResult != null && psResult.first == 0) {
        return psResult.second.lineSequence().any { line ->
            val trimmed = line.trim()
            trimmed == packageName || trimmed.startsWith("$packageName:")
        }
    }
    return false
}

internal fun runForceStopPackage(packageName: String): Boolean {
    if (!LocalAdbBridgePolicy.isAllowedForceStopPackage(packageName)) return false
    val result = runShellCommandWithOutput(arrayOf("am", "force-stop", packageName), timeoutMs = 4_000L)
        ?: return false
    if (result.first != 0) return false
    // Give ActivityManager a brief moment to tear down the process.
    repeat(8) {
        if (!checkPackageRunning(packageName)) return true
        runCatching { Thread.sleep(150L) }
    }
    return !checkPackageRunning(packageName)
}

private fun runShellCommandWithOutput(command: Array<String>, timeoutMs: Long): Pair<Int, String>? {
    var process: Process? = null
    return try {
        process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { br ->
                    val buf = CharArray(1024)
                    while (true) {
                        val n = br.read(buf)
                        if (n < 0) break
                        synchronized(output) {
                            if (output.length < 32_768) output.append(buf, 0, n)
                        }
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            return null
        }
        reader.join(500L)
        process.exitValue() to synchronized(output) { output.toString() }
    } catch (_: Exception) {
        null
    } finally {
        runCatching { process?.destroy() }
    }
}
