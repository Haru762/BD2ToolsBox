package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.fileaccess.FILE_COPY_BUFFER_BYTES
import com.bd2toolsbox.core.fileaccess.SafeArchivePaths
import com.bd2toolsbox.core.fileaccess.decideBackupGate
import com.bd2toolsbox.core.model.ConvertedOverwritePlan
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.model.isPcExclusiveModUri
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.core.storage.ConvertedInstallPreparation
import com.bd2toolsbox.core.storage.ConvertedInstallStaging
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.storage.LedgerRecord
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.core.storage.PreparedConvertedInstall
import com.bd2toolsbox.core.storage.Verdict
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.BundleNameResolver
import com.bd2toolsbox.data.repository.ConvertedInstallSubmitter
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.zip.ZipInputStream
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.bundleWriteActive

// ---------------------------------------------------------------- T09：备份来源元数据

/**
 * 当前档位的 catalog 版本号，仅用于 sidecar 的 `catalogVersion` 追溯字段。
 *
 * **不参与任何判定**，所以拿不到就返回 null。取法是从磁盘缓存文件名反推
 * （`catalog_{画质}_{版本}.json`，见 `catalog_indexer.cache_file_name`）——
 * 这样不必给 `modEngine.getBundleMeta` 加返回值（那会把 T09 的范围
 * 扩到 `service/` 去，超出计划列的文件清单）。
 */
internal fun MainViewModel.currentCatalogVersion(quality: String) : String? {
    val normalized = if (quality == "SD") "SD" else "HD"
    return BundleNameResolver.catalogFile(appContext.filesDir, normalized)?.name
        ?.removePrefix("catalog_${normalized}_")?.removeSuffix(".json")
}

internal fun MainViewModel.bundleCatalogEntry(bundleName: String) : Pair<Long, String>? = synchronized(bundleCleanLock) {
    catalogBundleMeta?.get(bundleName) ?: pcExclusiveCatalogFor(_selectedQuality.value)?.targets
        ?.firstOrNull { it.bundleName == bundleName }
        ?.let { it.sizeBytes to it.bundleHash }
}

/** 采集一份备份的来源声明。三个调用点共用，保证 sidecar 字段形状一致。 */
internal fun MainViewModel.provenanceFor(
    source: BaselineSource,
    bundleName: String,
    hashDir: String,
    anchoredInputSize: Long? = null,
) : BackupProvenance = BackupProvenance(
    source = source,
    catalogSize = bundleCatalogEntry(bundleName)?.takeIf { it.second == hashDir }?.first,
    anchoredInputSize = anchoredInputSize,
    catalogVersion = currentCatalogVersion(selectedQuality.value),
    quality = selectedQuality.value,
)

internal fun MainViewModel.normalizeVariantPathKey(path: String) : String =
    path.replace('\\', '/').trim().trimStart('/').replace(Regex("/+"), "/")

internal fun MainViewModel.variantTargetRelativePath(normalizedEntryPath: String) : String {
    val parent = normalizedEntryPath.substringBeforeLast('/', "")
    val leaf = normalizedEntryPath.substringAfterLast('/')
    return if (parent.substringAfterLast('/').equals("textures", ignoreCase = true)) {
        "textures/$leaf"
    } else {
        leaf
    }
}

/**
 * 当 `mod.variantEntryPaths` 非空时，计算「源归档归一化路径 -> 输出相对路径」的最终胜出表：
 * 同一输出相对路径若同时出现在 Base 与差分补丁中，保留在 `variantEntryPaths` 里排在最后的那一个（差分覆盖基底），
 * 从而只需单次流式扫描 ZIP 即可精确提取，不受 ZIP 内部物理条目顺序影响。
 */
internal fun MainViewModel.buildWinningVariantEntryMap(entryPaths: List<String>) : Map<String, String> {
    val winnerByOutRel = LinkedHashMap<String, String>()
    for (raw in entryPaths) {
        val norm = normalizeVariantPathKey(raw)
        if (norm.isEmpty()) continue
        val outRel = variantTargetRelativePath(norm)
        winnerByOutRel[outRel.lowercase(java.util.Locale.ROOT)] = norm
    }
    val out = HashMap<String, String>(winnerByOutRel.size)
    for (norm in entryPaths.map(::normalizeVariantPathKey)) {
        if (norm.isEmpty()) continue
        val outRel = variantTargetRelativePath(norm)
        if (winnerByOutRel[outRel.lowercase(java.util.Locale.ROOT)] == norm) {
            out[norm] = outRel
        }
    }
    return out
}

internal fun MainViewModel.findNestedDocumentFile(root: DocumentFile, normalizedRelPath: String) : DocumentFile? {
    var current: DocumentFile = root
    val parts = normalizedRelPath.split('/').filter { it.isNotEmpty() }
    for (part in parts) {
        current = current.listFiles().firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
    }
    return current.takeIf { it.isFile }
}

/** 一个 mod 的源文件解到收集目录：目录 mod 整树拷入，zip mod 逐条解压（多形态按所选形态切片精确合成）。 */
internal fun MainViewModel.extractModInto(mod: ModInfo, context: Context, dest: File) {
    val rawUri = ModVariantUri.baseUri(mod.uri)
    val winningEntries = if (mod.variantEntryPaths.isNotEmpty()) {
        buildWinningVariantEntryMap(mod.variantEntryPaths)
    } else emptyMap()

    if (mod.isDirectory) {
        val source = DocumentFile.fromTreeUri(context, rawUri)
            ?: throw IOException("无法读取 Mod 目录：${mod.name}")
        if (winningEntries.isEmpty()) {
            copyDirectoryToCache(context, source, dest)
        } else {
            dest.mkdirs()
            for ((normSrc, outRel) in winningEntries) {
                val fileDoc = findNestedDocumentFile(source, normSrc) ?: continue
                val outFile = SafeArchivePaths.resolveInside(dest, outRel)
                outFile.parentFile?.mkdirs()
                val input = context.contentResolver.openInputStream(fileDoc.uri)
                    ?: throw IOException("无法读取 Mod 文件：$normSrc")
                input.use { stream -> outFile.outputStream().use { stream.copyTo(it, FILE_COPY_BUFFER_BYTES) } }
            }
        }
    } else {
        val input = context.contentResolver.openInputStream(rawUri)
            ?: throw IOException("无法读取 Mod 文件：${mod.name}")
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    if (winningEntries.isNotEmpty()) {
                        val norm = normalizeVariantPathKey(entry.name)
                        val outRel = winningEntries[norm]
                        if (outRel != null) {
                            val outFile = SafeArchivePaths.resolveInside(dest, outRel)
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { fos -> zis.copyTo(fos, FILE_COPY_BUFFER_BYTES) }
                        }
                    } else {
                        val leaf = entry.name.substringAfterLast('/').trim().lowercase()
                        val isNamedModfile = leaf.endsWith(".modfile") && leaf != ".modfile"
                        if (!shouldIgnoreModEntry(entry.name) || isNamedModfile) {
                            val outFile = SafeArchivePaths.resolveInside(dest, entry.name)
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { fos -> zis.copyTo(fos, FILE_COPY_BUFFER_BYTES) }
                        }
                    }
                }
                entry = zis.nextEntry
            }
        }
    }
    val skinToBake = mod.bakedSpineSkin?.trim()?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
    if (skinToBake != null) {
        dest.mkdirs()
        File(dest, ".bd2_bake_skin.txt").writeText(skinToBake, Charsets.UTF_8)
    }
    if (dest.walkTopDown().none { it.isFile && it.name != ".bd2_bake_skin.txt" }) {
        throw IOException("Mod 未提供可用的文件：${mod.name}")
    }
}

/** Convert CDN bytes without applying any mod. This is also the input to a pristine backup. */
internal fun MainViewModel.restoreBaseBundle(job: InstallJob, base: File, output: File) {
    output.parentFile?.mkdirs()
    val (ok, message) = modEngine.restoreBundle(base.absolutePath, output.absolutePath) { progress ->
        updateJobStatus(job.jobId, JobStatus.Installing(progress))
    }
    if (!ok || !output.isFile || output.length() <= 0L) throw IOException("官方原版还原失败：$message")
}

internal fun MainViewModel.backupRestoredBundle(
    hashedName: String,
    hashDir: String,
    output: File,
    provenance: BackupProvenance,
) {
    if (!backupOriginals.value) {
        Log.d("MainViewModel", "自动备份已关闭，跳过还原产物的备份：$hashedName")
        return
    }
    val saved = backupRepository.saveBackup(hashedName, hashDir, output, provenance, replaceExisting = true)
    // T07：与 processSingleJob 里那处同一条规则 —— 不在提交路径上，
    // 失败不中止还原（产物照样落到 Download/Shared），但要让用户看见。
    val gate = decideBackupGate(
        backupEnabled = true,
        backupSucceeded = saved,
        onCommitPath = false
    )
    if (gate.mustReport) {
        Log.w("MainViewModel", "备份还原产物失败，本次仍继续：$hashedName($hashDir)")
        reportBackupFailure(hashedName, "还原产物的备份失败：还原本身不受影响，但卸载后无法本地秒还原。")
    }
}

internal fun MainViewModel.bridged_backupRestoredBundle(hashedName: String, hashDir: String, output: File, provenance: BackupProvenance) = backupRestoredBundle(hashedName, hashDir, output, provenance)

internal fun MainViewModel.originalHashDir(bundleName: String) : String? =
    (bundleCatalogEntry(bundleName)?.second ?: gameBundleHashes[bundleName])
        ?.takeIf(JournalMoveFacts::isSafeSegment)

internal fun MainViewModel.localReuseBaseline(bundleName: String, hashDir: String) =
    if (bundleCleanStates[bundleName] == BundleCleanState.PRISTINE && gameBundleHashes[bundleName] == hashDir) {
        backupRepository.byteAnchoredBaseline(bundleName, hashDir)
    } else null

internal fun MainViewModel.canReuseOriginalLocally(
    bundleName: String,
    forRestore: Boolean,
    snapshot: BundleCleanSnapshot = bundleCleanSnapshot(),
) : Boolean {
    val hashDir = (snapshot.meta?.get(bundleName)?.second ?: snapshot.hashes[bundleName])
        ?.takeIf(JournalMoveFacts::isSafeSegment) ?: return false
    // A live candidate still needs a digest comparison after the copy; do not count
    // a listing-only PRISTINE as a reusable original.
    return backupRepository.hasVerifiedBackup(bundleName, hashDir, forRestore) ||
        (snapshot.states[bundleName] == BundleCleanState.PRISTINE &&
            snapshot.hashes[bundleName] == hashDir &&
            backupRepository.byteAnchoredBaseline(bundleName, hashDir) != null)
}

internal fun MainViewModel.tryUseBackup(context: Context, bundleName: String) : String? =
    tryUseBackup(context, bundleName, forRestore = false)

internal fun MainViewModel.bridged_tryUseBackup(context: Context, bundleName: String) : String? = tryUseBackup(context, bundleName)

internal fun MainViewModel.tryUseBackup(context: Context, bundleName: String, forRestore: Boolean) : String? {
    val hashDir = originalHashDir(bundleName) ?: return null
    val baseline = backupRepository.reuseBaseline(bundleName, hashDir, forRestore) ?: return null
    val dest = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(context.cacheDir, bundleName, hashDir)
    var verified = false
    try {
        backupRepository.backupFile(bundleName, hashDir)
            .copyTo(dest, overwrite = true, bufferSize = FILE_COPY_BUFFER_BYTES)
        verified = verifier.classifyBackup(dest, baseline) == Verdict.PRISTINE
        return dest.absolutePath.takeIf { verified }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w("MainViewModel", "无法复用原版备份：$bundleName/$hashDir", failure)
        return null
    } finally {
        if (!verified) runCatching { dest.delete() }
    }
}

internal fun MainViewModel.bridged_tryUseBackup(context: Context, bundleName: String, forRestore: Boolean) : String? = tryUseBackup(context, bundleName, forRestore)

internal suspend fun MainViewModel.tryUseLocalBundle(context: Context, bundleName: String) : String? {
    val hashDir = originalHashDir(bundleName) ?: return null
    val baseline = localReuseBaseline(bundleName, hashDir) ?: return null
    val cache = context.externalCacheDir ?: context.cacheDir
    val dest = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(
        File(cache, "local_original_stage"), bundleName, hashDir
    )
    var verified = false
    try {
        dest.parentFile?.mkdirs()
        if (!ShizukuManager.copyLocalBundleToCache(bundleName, hashDir, dest.absolutePath)) return null
        verified = verifier.classify(dest, baseline) == Verdict.PRISTINE
        return dest.absolutePath.takeIf { verified }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w("MainViewModel", "无法复用游戏目录中的原版：$bundleName/$hashDir", failure)
        return null
    } finally {
        if (!verified) runCatching { dest.delete() }
    }
}

internal suspend fun MainViewModel.bridged_tryUseLocalBundle(context: Context, bundleName: String) : String? = tryUseLocalBundle(context, bundleName)

// ------------------------------------------------ 已转换产物：直接装入（不跑转换）

/**
 * 把 SAF 的 documentId 还原成 Shizuku（shell UID）能读的真实路径。
 *
 * SAF 权限是系统授予 app 的，没法传递给独立进程的 shell 服务，所以 Shizuku 只认真实路径。
 * 好在用户的产物本来就躺在 /sdcard 下，shell 直接可读 —— 推导成功就能少拷一整趟。
 *
 * 只对 ExternalStorageProvider 的 `primary:` 前缀有把握；SD 卡、Downloads provider 或
 * 第三方文件管理器的 provider 一律返回 null，交给中转路径兜底。
 */
internal fun MainViewModel.resolveRealPath(uri: Uri) : String? = callResolveRealPath(uri)

internal fun MainViewModel.resolveRealPathImpl(uri: Uri) : String? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val docId = try {
        DocumentsContract.getDocumentId(uri)
    } catch (e: Exception) {
        return null
    }
    val parts = docId.split(':', limit = 2)
    if (parts.size != 2 || parts[0] != "primary") return null
    val rel = parts[1].trim('/')
    return if (rel.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$rel"
}

/**
 * 装入一批已转换好的产物。
 *
 * 这类条目本身就是打包完成的 bundle，只需放到游戏 Shared/ 下的正确位置，完全不经过
 * 下载与重打包 —— 所以比 PC mod 快一个数量级。
 */
/**
 * 把游戏目录里那份原版 bundle 备份下来，供日后卸载时本地还原。
 *
 * 只在干净检测判定 PRISTINE 时才做 —— 已经装着 mod 的那份不是原版，存下来会让
 * 「还原」把 mod 又盖回去。已有备份则跳过，不重复占空间。
 *
 * 用于「直接装入产物」这条路径：它覆盖式写游戏目录，写完原版就找不回来了，
 * 而它既不下载也不重打包，没有别的地方能顺手拿到原版。
 *
 * **T07 的改动：返回值从 `Unit` 变成 [BackupAttempt]。** 旧实现在备份失败时
 * 照样打印「已备份原版」（那是一条虚假记录），异常还被 `printStackTrace()` 吞掉。
 * 现在把结果带回调用方，由 `decideBackupGate` 判定 —— 这条**在提交路径上**，
 * 备份失败即中止本目标的写入（写完原版就没了，没有第二次机会）。
 *
 * 「不需要备份」与「备份成功」都返回 [BackupAttempt.NotNeeded]：
 * 两者对调用方的含义相同（可以继续写入），区分它们只会制造一个没人用的分支。
 */
internal suspend fun MainViewModel.backupPristineOriginal(bundleName: String) : BackupAttempt {
    if (bundleCleanStates[bundleName] != BundleCleanState.PRISTINE) return BackupAttempt.NotNeeded
    val hashDir = gameBundleHashes[bundleName] ?: return BackupAttempt.NotNeeded
    if (backupRepository.hasVerifiedBackup(bundleName, hashDir, forRestore = true)) return BackupAttempt.NotNeeded

    val cache = appContext.externalCacheDir ?: appContext.cacheDir
    val tmp = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(File(cache, "backup_stage"), bundleName, hashDir)
    val provenance = provenanceFor(BaselineSource.GAME_DIR, bundleName, hashDir)
    val baseline = backupRepository.byteAnchoredBaseline(bundleName, hashDir)
    return try {
        tmp.parentFile?.mkdirs()
        val ok = ShizukuManager.copyLocalBundleToCache(bundleName, hashDir, tmp.absolutePath)
        val originalMatches = if (baseline == null) tmp.length() == provenance.catalogSize
            else verifier.classify(tmp, baseline) == Verdict.PRISTINE
        if (!ok || !tmp.isFile || tmp.length() <= 0L ||
            !originalMatches) {
            Log.w("MainViewModel", "取原版失败，未备份：$bundleName($hashDir) copied=$ok")
            BackupAttempt.Failed("无法确认游戏目录中的原版内容")
        } else if (backupRepository.saveBackup(
                bundleName, hashDir, tmp, provenance, replaceExisting = true
            )
        ) {
            // 这条日志只许在备份**真的**成功时打印（旧实现在失败时也打）
            Log.d("MainViewModel", "已备份原版 $bundleName (${tmp.length()} 字节)")
            BackupAttempt.Saved
        } else {
            Log.w("MainViewModel", "写备份失败：$bundleName($hashDir)")
            BackupAttempt.Failed("写入备份文件失败")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        // 旧写法在这里 printStackTrace() 吞掉 —— 失败必须传播，不许吞
        Log.e("MainViewModel", "备份原版出错：$bundleName($hashDir)", e)
        BackupAttempt.Failed(e.message ?: "备份原版出错")
    } finally {
        try { tmp.delete() } catch (_: Exception) {}
    }
}

internal suspend fun MainViewModel.bridged_backupPristineOriginal(bundleName: String) : BackupAttempt = backupPristineOriginal(bundleName)

/**
 * 把一次备份失败挂到该任务的状态上，让用户**看得见**（T07）。
 *
 * 用 `JobStatus.Installing` 而不是 `Failed`：失败的是「顺手备份」这一步，
 * 不是这次转换/还原本身 —— 用 `Failed` 会把一个仍在正常进行的任务显示成失败，
 * 而那正是这一整项要消灭的「报虚假状态」的另一面。
 * [AtomicFileWriter] 那一侧同理：宁可多一条可见的警告，也不要一条不可见的丢失。
 *
 * **同时收进批次汇总**（T07 二轮整改，裁定 3 附加）：toast 一闪而过，任务随后被置成
 * [JobStatus.Finished]，用户在结果对话框里看不到这件事 —— 而「卸载时能不能本地还原」
 * 恰恰是他事后才会发现的事。所以除了即时提示，还要在收尾时单列一节。
 *
 * ## toast 必须自己切回主线程（二轮整改时由设备用例抓出来的真缺陷）
 *
 * 这个方法被 `processSingleJob`（跑在 `Dispatchers.IO`）与 `restoreBaseBundle` 调用，
 * 而 `Toast.makeText(...).show()` 在**没调过 `Looper.prepare()` 的线程**上直接抛
 * `NullPointerException: Can't toast on a thread that has not called Looper.prepare()`。
 * 那个异常会被 `processSingleJob` 的 `catch (e: Exception)` 接住 → 该 job 被标成
 * [JobStatus.Failed]，**整个转换连同已下载的基底一起中止**，用户看到的还是一条
 * 与真实原因无关的报错。
 *
 * 这与裁定 1（「非提交路径备份失败只警告、不中止」）**方向相反** —— 也就是说
 * 不修这一处，那条裁定在真机上根本不成立。统一由 [toast] 切回主线程，
 * 并兼容 JVM 测试中不存在 Looper 或 Toast 的情况。
 */
internal fun MainViewModel.reportBackupFailure(hashedName: String, message: String) {
    _installJobs.value.filter { it.job.hashedName == hashedName }
        .forEach { updateJobStatus(it.jobId, JobStatus.Installing(message)) }
    // 累加是纯内存操作，留在当前线程 —— 汇总不能因为切线程而被漏掉。
    recordUnfinishedBackup(hashedName, message)
    toast(appContext, message)
}

internal fun MainViewModel.bridged_reportBackupFailure(hashedName: String, message: String) = reportBackupFailure(hashedName, message)

/** 记下一条「没做成的备份」。同一个 [hashedName] 只留第一条（原因以首次为准）。 */
internal fun MainViewModel.recordUnfinishedBackup(hashedName: String, message: String) {
    synchronized(unfinishedBackups) {
        if (unfinishedBackups.none { it.hashedName == hashedName }) {
            val displayLabel = _installJobs.value.firstOrNull { it.job.hashedName == hashedName }?.readableTitle()
            unfinishedBackups.add(FailedJobInfo(hashedName, message, displayLabel = displayLabel))
        }
    }
}

/** 开新批次前清空上一批的备份失败记录。 */
internal fun MainViewModel.resetUnfinishedBackups() {
    synchronized(unfinishedBackups) { unfinishedBackups.clear() }
}

/** 收尾时取一份快照，交给 [FinalInstallResult]。 */
internal fun MainViewModel.unfinishedBackupsSnapshot() : List<FailedJobInfo> =
    synchronized(unfinishedBackups) { unfinishedBackups.toList() }

internal fun MainViewModel.dismissConvertedOverwritePlanImpl() {
    _convertedOverwritePlan.value = null
}

/**
 * 计划里的领域标识（uri 字符串）→ 当前列表里的 [ModInfo]。
 *
 * 这是「迁移完成前仅允许的显式 adapter」：计划模型不带 Android 对象，装入流程要
 * `ModInfo`，就在这一步按 uri 反查。查不到（用户在这期间重扫过、条目已不在）直接丢弃 ——
 * 它本来也装不了了。
 *
 * **这与迁出前不是同一件事**：旧实现把 `List<ModInfo>` 实例捕获在计划里，
 * 确认时直接搬运，**不可能丢**；改成按 uri 反查之后才出现这条丢弃路径。
 * 因此丢了多少要**说出来** —— 本函数只负责反查，报告由
 * [confirmConvertedOverwrite] 统一做（日志 + 可见提示），避免两处各说一套。
 */
internal fun MainViewModel.resolveModInfos(modUris: List<String>) : List<ModInfo> {
    val byUri = _modsList.value.associateBy { it.uri.toString() }
    return modUris.mapNotNull { byUri[it] }
}

/** 用户在预警框里点了「仍要装入」。 */
internal fun MainViewModel.confirmConvertedOverwriteImpl(context: Context) {
    if (!isConversionQueueOpen.value && rejectActiveInstall(context)) return
    val plan = _convertedOverwritePlan.value ?: return
    _convertedOverwritePlan.value = null
    val targets = resolveModInfos(plan.modUris)
    val lost = plan.modUris.size - targets.size
    if (targets.isEmpty()) {
        // 旧实现不可能走到这里（计划里存的是捕获好的 ModInfo 实例）。现在
        // 「弹窗到确认之间全部条目消失」会让这里空手而归 —— 不点出来就是
        // 「用户点了『仍要装入』，什么都没发生，也没有任何提示」。
        Log.w(
            "MainViewModel",
            "转换预警确认：计划里的 ${plan.modUris.size} 个条目都已不在当前列表，本次装入被跳过"
        )
        toast(context, "这些 mod 已不在当前列表（可能刚重扫过），本次装入已取消")
        return
    }
    if (lost > 0) {
        // 部分丢：还是装，但用户确认的是 N 个、实际装进去的是 N-lost 个，
        // 差额必须当面说，否则他会以为全装上了。
        Log.w(
            "MainViewModel",
            "转换预警确认：${plan.modUris.size} 个条目里有 $lost 个已不在当前列表，本次装入不含它们"
        )
        toast(context, "有 $lost 个 mod 已不在当前列表，本次装入不含它们")
    }
    if (isConversionQueueOpen.value) startRepackFor(context, targets, replaceConvertedTargets = true)
    else runWithGameClosedGuard(context, isRestore = false, bundleCount = targets.size) {
        doInstallConvertedBundles(context, targets)
    }
}

internal fun MainViewModel.installConvertedBundlesImpl(context: Context, mods: List<ModInfo>) {
    if (!isConversionQueueOpen.value && rejectActiveInstall(context)) return
    // defect 拦截与 startRepackFor 同款语义：UI 分区后本就选不到异常条目，
    // 这里兜一层，防选中集里混入校验前的旧 uri 直拷进游戏
    // 「待更新」同样拦：它的 hash 目录名落后于当前 catalog，直拷进游戏也是白拷，
    // 先更新（改名）再装。UI 也选不到它们（只读区）。
    val targets = mods.filter(::isInstallableConverted)
    if (targets.isEmpty() || rejectDuplicateConvertedTargets(context, targets)) return

    // 先看会不会覆盖掉同包里已装的别的 mod
    if (true) {
        val selectedUris = targets.map { it.uri.toString() }.toSet()
        val byUri = _modsList.value.associateBy { it.uri.toString() }
        val casualties = LinkedHashMap<String, List<String>>()
        val recoverable = HashSet<String>()
        for (hash in targets.mapNotNull { it.targetHash }.distinct()) {
            val victims = LocalizedBundleSiblings.groupOrSelf(hash)
                .flatMap(installedModRepository::listByTargetHash)
                .distinctBy { it.modUri }
                .filterNot { it.modUri in selectedUris || isPcExclusiveModUri(it.modUri) }
                .associate { it.modUri to it.modName }.toMutableMap()
            if (isConversionQueueOpen.value) {
                _installJobs.value.filter {
                    LocalizedBundleSiblings.sameGroup(it.job.hashedName, hash)
                }
                    .flatMap { it.job.modsToInstall }
                    .filter { it.kind == ModKind.PC_SOURCE && it.uri.toString() !in selectedUris }
                    .forEach { victims[it.uri.toString()] = it.name }
            }
            if (victims.isEmpty()) continue
            casualties[hash] = victims.values.toList()
            // 源文件都还在的话，改走「转换所选」就能靠重打包保住它们
            if (victims.keys.all { byUri.containsKey(it) }) recoverable.add(hash)
        }
        if (casualties.isNotEmpty()) {
            _convertedOverwritePlan.value =
                ConvertedOverwritePlan(targets.map { it.uri.toString() }, casualties, recoverable)
            return
        }
    }
    if (isConversionQueueOpen.value) startRepackFor(context, targets)
    else runWithGameClosedGuard(context, isRestore = false, bundleCount = targets.size) {
        doInstallConvertedBundles(context, targets)
    }
}

internal fun MainViewModel.rejectDuplicateConvertedTargets(context: Context, targets: List<ModInfo>) : Boolean {
    if (targets.distinctBy { it.targetHash }.size == targets.size) return false
    toast(context, "同一个资源包只可选择一个变体，请取消重复选择后再装入")
    return true
}

internal fun MainViewModel.isInstallableConverted(mod: ModInfo) : Boolean =
    mod.kind == ModKind.CONVERTED_BUNDLE && !mod.targetHash.isNullOrBlank() &&
        mod.defect == null && mod.outdatedCurrentHash == null

internal fun MainViewModel.doInstallConvertedBundles(context: Context, targets: List<ModInfo>) {
    if (targets.isEmpty() || rejectActiveInstall(context) || rejectDuplicateConvertedTargets(context, targets)) return
    if (!targets.all(::isInstallableConverted)) {
        toast(context, "所选产物已变更或不能装入，请重新选择")
        return
    }
    val jobs = targets.map { InstallJob(RepackJob(requireNotNull(it.targetHash), listOf(it)), producesDownload = false) }
    if (!tryAcquireBundleWrite(context)) return
    ProcessInstallRegistry.markActiveOwner(this)
    showInstallBatch(jobs, showModal = false)
    val targetUris = targets.map { it.uri }.toSet()
    _selectedMods.update { it - targetUris }
    _moveState.value = MoveState.Moving
    publishInstallSnapshot()

    installScope.launch(Dispatchers.Main.immediate) {
        var foreground = false
        var connection: Any? = null
        var ok = 0
        var reconcile = 0
        try {
            reconcileBeforeInstall()
            if (!InstallService.start(appContext, jobs.size)) {
                failAllJobsForRefusedForegroundService()
                return@launch
            }
            foreground = true
            connection = ShizukuManager.acquireConnection()
            withContext(Dispatchers.IO) {
                PythonRuntime.ensureStarted(appContext)
                refreshBundleCleanStates()
            }
            forEachPreparedConverted(jobs) { job, preparation ->
                val bundleName = job.job.hashedName
                val result = when (preparation) {
                    is ConvertedInstallPreparation.Failed ->
                        ConvertedSubmitResult(false, preparation.error, preparation.error.message, false)
                    is ConvertedInstallPreparation.Ready -> {
                        if (backupOriginals.value) {
                            val attempt = withContext(Dispatchers.IO) { backupPristineOriginal(bundleName) }
                            if (attempt is BackupAttempt.Failed) {
                                val message = "已跳过装入（未能备份原版）：${attempt.reason}"
                                recordUnfinishedBackup(bundleName, message)
                                updateJobStatus(job.jobId, JobStatus.Failed(message, "$message；目标未改动"))
                                return@forEachPreparedConverted
                            }
                        }
                        withContext(Dispatchers.IO) { submitOneConverted(preparation.prepared) }
                    }
                }
                if (result.completedSuccessfully) {
                    ok++
                    updateJobStatus(job.jobId, JobStatus.Finished(bundleName))
                } else {
                    if (result.requiresReconciliation) {
                        reconcile++
                        withContext(Dispatchers.IO) { refreshRecoveryStateAfterResolution() }
                        notifyLedgerNotice(result.message)
                    }
                    updateJobStatus(job.jobId, JobStatus.Failed(result.message, result.message))
                }
            }
            if (ok > 0) {
                try {
                    withContext(Dispatchers.IO) { refreshBundleCleanStates() }
                    refreshInstallStates()
                    refreshBackupUsage()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("MainViewModel", "直装已提交，状态刷新失败", failure)
                }
            }
        } catch (cancelled: CancellationException) {
            failUnfinishedJobs("直装已取消，请先核对装入记录", targetUnchanged = false)
            throw cancelled
        } catch (failure: Exception) {
            Log.e("MainViewModel", "直接装入失败", failure)
            val pending = withContext(Dispatchers.IO) {
                refreshRecoveryStateAfterResolution()
                _recoveryVerdict.value
            }
            val message = failure.message ?: "直接装入失败"
            if (pending !is OperationJournalStore.RecoveryVerdict.Consistent) {
                reconcile++
                notifyLedgerNotice("$message；请先核对游戏文件和装入记录")
            }
            failUnfinishedJobs(message, targetUnchanged = false)
        } finally {
            val failed = _installJobs.value.mapNotNull { job ->
                (job.status as? JobStatus.Failed)?.let {
                    FailedJobInfo(job.job.hashedName, it.detailedLog, displayLabel = job.readableTitle())
                }
            }
            // Publish the move outcome before the dialog can offer a second submission.
            _moveState.value = directInstallOutcome(ok, failed.size, reconcile.coerceAtMost(failed.size))
            _finalInstallResult.value = FinalInstallResult(
                successfulJobs = ok,
                failedJobs = failed.size,
                command = null,
                elapsedTimeMs = System.currentTimeMillis() - batchStartTimeMs,
                failedJobDetails = failed,
                unfinishedBackups = unfinishedBackupsSnapshot(),
                shizukuAvailable = ShizukuManager.isRunning(),
                alreadyInGame = true
            )
            publishInstallSnapshot()
            if (foreground) InstallService.stop(appContext)
            connection?.let(ShizukuManager::releaseConnection)
            if (!_showInstallDialog.value && !_showTaskCenter.value && !ProcessInstallRegistry.isAnyAttachedTaskUiVisible()) {
                val message = when (val outcome = _moveState.value) {
                    is MoveState.Success -> outcome.message
                    is MoveState.Failed -> outcome.error
                    else -> "后台装入结束：成功 $ok 项，失败 ${failed.size} 项"
                }
                toast(appContext, message)
            }
        }
    }.invokeOnCompletion {
        val filesReplaced = _moveState.value is MoveState.Success
        ProcessInstallRegistry.finishActiveOwner(this)
        bundleWriteActive.set(false)
        ProcessInstallRegistry.notifyBatchCompleted(this, filesReplaced = filesReplaced)
        runDeferredRescanIfReady()
    }
}

internal fun MainViewModel.bridged_doInstallConvertedBundles(context: Context, targets: List<ModInfo>) = doInstallConvertedBundles(context, targets)

/** Prepare at most one target ahead. The consumer still backs up and commits in request order. */
internal suspend fun MainViewModel.forEachPreparedConverted(
    jobs: List<InstallJob>,
    consume: suspend (InstallJob, ConvertedInstallPreparation) -> Unit,
) {
    val quality = _selectedQuality.value
    val astc = _useAstc.value
    val owned = Collections.synchronizedList(mutableListOf<PreparedConvertedInstall>())
    try {
        coroutineScope {
            fun stage(job: InstallJob) = async(Dispatchers.IO) {
                try {
                    val mod = job.job.modsToInstall.single()
                    updateJobStatus(job.jobId, JobStatus.Installing("准备装入 ${mod.name}"))
                    val preparation = prepareOneConverted(mod, job.job.hashedName, quality, astc)
                    if (preparation is ConvertedInstallPreparation.Ready) {
                        val prepared = preparation.prepared
                        // A cancelled await must not strand a receipt returned by an IO worker.
                        owned.add(prepared)
                        currentCoroutineContext().ensureActive()
                        val (valid, message) = modEngine.validateBundle(prepared.dataFile.absolutePath)
                        if (!valid) {
                            closeConvertedStaging(prepared)
                            owned.remove(prepared)
                            return@async Result.success(convertedPreparationFailure("校验未通过，已跳过：$message"))
                        }
                    }
                    Result.success(preparation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // Surface an unexpected preflight exception at this target's turn,
                    // not while an earlier target is replacing its game files.
                    Result.failure(failure)
                }
            }

            var next = stage(jobs.first())
            for ((index, job) in jobs.withIndex()) {
                val current = next
                if (index < jobs.lastIndex) next = stage(jobs[index + 1])
                val preparation = current.await().getOrThrow()
                try {
                    consume(job, preparation)
                } finally {
                    if (preparation is ConvertedInstallPreparation.Ready) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            closeConvertedStaging(preparation.prepared)
                            owned.remove(preparation.prepared)
                        }
                    }
                }
            }
        }
    } finally {
        // coroutineScope has joined its workers; only unconsumed staging remains here.
        if (owned.isNotEmpty()) {
            withContext(NonCancellable + Dispatchers.IO) {
                owned.forEach(::closeConvertedStaging)
            }
        }
    }
}

internal fun MainViewModel.convertedPreparationFailure(message: String) = ConvertedInstallPreparation.Failed(
    OperationError(OperationErrorKind.INVALID_INPUT, message)
)

internal fun MainViewModel.prepareOneConverted(
    mod: ModInfo,
    bundleName: String,
    quality: String,
    astc: Boolean,
) : ConvertedInstallPreparation {
    val hashDir = mod.convertedHashDir
    if (hashDir.isNullOrBlank()) {
        return convertedPreparationFailure("缺少 convertedHashDir，拒绝覆盖：$bundleName")
    }
    val cache = appContext.externalCacheDir
        ?: return convertedPreparationFailure("没有 externalCacheDir，Shizuku 读不到暂存")
    val stagingRoot = File(cache, "converted_staging_owned")
    val now = System.currentTimeMillis()
    val frozen = listOf(
        LedgerRecord(
            modUri = mod.uri.toString(),
            modName = mod.name,
            familyKey = mod.resolvedFamilyKey ?: bundleName,
            snapshotTargetHash = bundleName,
            quality = quality,
            usedAstc = astc,
            installedAt = now
        )
    )
    return ConvertedInstallStaging(stagingRoot).prepareSingleFileFromStream(bundleName, hashDir, frozen) {
        openConvertedSource(appContext, mod)
    }
}

internal suspend fun MainViewModel.submitOneConverted(prepared: PreparedConvertedInstall) : ConvertedSubmitResult {
    val bundleName = prepared.target.bundleName
    val frozen = requireNotNull(prepared.target.recoveryFacts).ledgerUpserts
    return ConvertedInstallSubmitter(installedModRepository).submit(
        operationId = "converted-${java.util.UUID.randomUUID()}",
        target = prepared.target,
        validateBeforeReplace = prepared::verifyUnchanged,
        replaceTarget = replace@{
            markBundleCleanStatesDirty()
            val result = try {
                ShizukuManager.installConvertedBundle(prepared.sourceDir.absolutePath, bundleName)
            } finally {
                markBundleCleanStatesDirty()
            }
            if (result.first) prepared.verifyUnchanged()?.let { return@replace false to it.message }
            result
        },
        commitLedger = {
            val write = installedModRepository.recordTargetOverwrites(mapOf(bundleName to frozen))
            reportLedgerWrite(write, "装入记账")
            (write as? LedgerWrite.Failed)?.error
        }
    )
}

internal fun MainViewModel.closeConvertedStaging(prepared: PreparedConvertedInstall) {
    try {
        prepared.close()
    } catch (e: Exception) {
        Log.w("MainViewModel", "关闭 converted 暂存失败：${prepared.target.bundleName}", e)
    }
}

internal fun MainViewModel.openConvertedSource(context: Context, mod: ModInfo) : InputStream? {
    val hashDir = requireNotNull(mod.convertedHashDir)
    val readable = resolveRealPath(mod.uri)?.let { real ->
        SafeArchivePaths.resolveInside(File(real), "$hashDir/__data").takeIf { it.isFile && it.canRead() }
    }
    if (readable != null) return readable.inputStream()

    val source = DocumentFileCopySource(context, mod.uri)
    val selected = source.listChildren(source.rootId).singleOrNull { it.isDirectory && it.name == hashDir }
        ?: return null
    val data = source.listChildren(selected.id).singleOrNull { !it.isDirectory && it.name == "__data" }
        ?: return null
    return source.openFile(data.id)
}
