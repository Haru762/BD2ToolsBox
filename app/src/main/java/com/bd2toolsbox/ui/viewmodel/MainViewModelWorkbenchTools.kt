package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.BackupPurge
import com.bd2toolsbox.core.model.PurgeOutcome
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.feature.preview.PrepackExecutor
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipInputStream
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.FGS_REFUSED_MESSAGE
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.bundleWriteActive

/** 重算备份占用（遍历备份目录，放 IO 线程）。 */
internal fun MainViewModel.refreshBackupUsageImpl() {
    if (!true) return
    viewModelScope.launch(Dispatchers.IO) {
        val usage = backupRepository.totalBytes() to backupRepository.count()
        _backupUsage.value = usage
    }
}

/**
 * 清空原版备份（T44）。
 *
 * 与旧实现的区别（都是真实缺陷，不是风格）：
 * - 旧版直接 `clearAll()`（裸 `deleteRecursively()`）+ `_backupUsage.value = 0L to 0`，
 *   **删除失败时也把用量报成 0**；
 * - 新版逐 bundle 删除、**重新统计**剩余量，并把真实结果写进 [backupPurgeResult]，
 *   由界面如实展示（成功/部分成功/全失败三种）。
 *
 * 确认步骤（数量/空间/后果 + 复核目标集合）在界面层，见 `BackupPurge`。
 */
internal fun MainViewModel.clearBackupsImpl() {
    val blocker = backupPurgeBlocker()
    if (blocker != null) {
        notifyLedgerNotice(blocker)
        return
    }
    if (!bundleWriteActive.compareAndSet(false, true)) return
    // Release even if the UI scope is cancelled before the purge starts.
    viewModelScope.launch(Dispatchers.IO) {
        val outcome = backupRepository.clearAllTracked()
        _backupUsage.value = backupRepository.totalBytes() to backupRepository.count()
        _backupPurgeResult.value = outcome
    }.invokeOnCompletion {
        bundleWriteActive.set(false)
    }
}

internal fun MainViewModel.clearBackupPurgeResultImpl() {
    _backupPurgeResult.value = null
}

/** 当前备份集合的指纹（确认后执行前复核用，T44）。 */
internal fun MainViewModel.backupFingerprintImpl() : String = backupRepository.fingerprint()

/**
 * 活跃任务与清空互斥（T44）：有任务在用时不允许清空。
 *
 * 返回阻塞原因，null 表示可以清。
 */
internal fun MainViewModel.backupPurgeBlockerImpl() : String? {
    val busy = hasActiveInstallTask() ||
        _isUninstallScanning.value || _pcExclusiveState.value is PcExclusivePlanState.Loading ||
        prepackProgress.value != null ||
        ShizukuManager.scanRunning
    return if (busy) BackupPurge.blockedByActiveTask("安装/卸载/PC 独占/扫描/预解包") else null
}

/**
 * 估算「把所有已转换产物都预解包」需要多少空间，并与剩余可用空间比对。
 *
 * 膨胀比优先用已有缓存实测出来的（解包后素材 ÷ 源 `__data`），没有样本时退回 1.6 ——
 * 这个数来自实测：4.0 MB 的产物解出约 6.4 MB 素材。拍系数不如量，但总比不提示好。
 */
internal fun MainViewModel.preparePrepackImpl() {
    val context = appContext ?: return
    viewModelScope.launch(Dispatchers.IO) {
        val free = try {
            (context.getExternalFilesDir(null) ?: context.filesDir).freeSpace
        } catch (e: Exception) {
            0L
        }
        // T24：计划与实际目标同源（PrepackExecutor），负缓存不再被算成待办。
        _prepackPlan.value = prepackExecutor.plan(_modsList.value, free)
    }
}

internal fun MainViewModel.dismissPrepackPlanImpl() {
    _prepackPlan.value = null
}

/**
 * 批量预解包：把所有还没缓存的产物依次解包填进缓存，之后预览都是秒开。
 *
 * 实际的解包循环在 [PrepackService] 里跑，本函数只负责挑出待办目标并把它交出去。
 * 之所以不留在 viewModelScope：那样用户一退出界面 ViewModel 就 onCleared、
 * 协程随之取消，十几分钟的任务几乎不可能跑完。前台服务才撑得住。
 *
 * 串行执行 —— 解包是 CPU 密集（要解 ASTC 再压 PNG），并行只会互相抢核，还更容易 OOM。
 * 缓存逐个提交，所以即便中途被杀，下次再点也会跳过已完成的接着做，不会白干。
 */
internal fun MainViewModel.startPrepackImpl() {
    val context = appContext ?: return
    val plan = _prepackPlan.value
    _prepackPlan.value = null
    if (plan == null || plan.todo == 0) return

    viewModelScope.launch(Dispatchers.IO) {
        try {
            // T24：目标筛选收进 PrepackExecutor，与计划同源；执行器产出的
            // PrepackTarget 直接就是服务要的类型（不再是两套同形类型互转）。
            val targets = prepackExecutor.selectTargets(_modsList.value)
            if (targets.isEmpty()) return@launch
            Log.d("MainViewModel", "交给前台服务预解包 ${targets.size} 个")
            if (!PrepackService.start(context, targets)) {
                withContext(Dispatchers.Main) { toast(context, FGS_REFUSED_MESSAGE) }
            }
        } catch (e: Exception) {
            // 这里抛过的最真实事故：大批量目标走 Intent 顶爆 Binder 上限
            // （TransactionTooLargeException）。目标已改进程内直传，但兜底要留 ——
            // 启动服务这条路再出任何意外，用户至少能看到一句话而不是无声无息。
            Log.e("MainViewModel", "预解包启动失败", e)
            withContext(Dispatchers.Main) {
                toast(context, "预解包没能启动：${e.message ?: "未知错误"}")
            }
        }
    }
}

internal fun MainViewModel.cancelPrepackImpl() {
    val context = appContext ?: return
    PrepackService.cancel(context)
    refreshPreviewCacheUsage()
}

internal fun MainViewModel.refreshPreviewCacheUsageImpl() {
    if (!true) return
    viewModelScope.launch(Dispatchers.IO) {
        _previewCacheUsage.value =
            previewCacheRepository.totalBytes() to previewCacheRepository.count()
    }
}

/**
 * 清空预览缓存（T29）。
 *
 * 与旧实现的区别（真实缺陷，不是风格）：
 * - 旧版 `clearAll()` 返回 `Unit`，删完**无条件**把用量置 `0L to 0` ——
 *   删除失败时界面上显示「已清空」，实际一个字节没删；
 * - 新版拿 `PurgeOutcome`，并**重新测量**剩余量（来自实际磁盘，
 *   不是从「应该删了多少」推出来的），由界面如实展示。
 *
 * 与活跃任务互斥：预解包正在往这个目录里写，边写边删会把在途产物弄坏。
 */
internal fun MainViewModel.clearPreviewCacheImpl() {
    previewCacheBlocker()?.let { reason ->
        notifyLedgerNotice(reason)
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        val outcome = previewCacheRepository.clearAll()
        _previewCacheUsage.value = outcome.remainingBytes to outcome.remainingCount
        _previewPurgeResult.value = outcome
    }
}

internal fun MainViewModel.clearPreviewPurgeResultImpl() {
    _previewPurgeResult.value = null
}

/**
 * 预览缓存清理与活跃任务互斥（T29）。
 *
 * 返回阻塞原因，null 表示可以清。预解包/预览正在跑时不能清 ——
 * 它们正在往这个目录里写。
 */
internal fun MainViewModel.previewCacheBlockerImpl() : String? {
    val busy = hasActiveInstallTask() ||
        prepackProgress.value != null ||
        previewState.value is PreviewState.Preparing
    return if (busy) "有任务正在进行（装入/预解包/预览），先等它收尾再清缓存。" else null
}

internal fun MainViewModel.refreshSpineRuntimeUsageImpl() {
    viewModelScope.launch(Dispatchers.IO) {
        _spineRuntimeUsage.value = spineRuntimeRepository.usage()
    }
}

/**
 * 清掉 Spine 运行时组件（T29）。
 *
 * 与旧实现一样要**如实反馈**：`clear()` 现在返回 `PurgeOutcome`，
 * 用量来自重新测量而不是「删过了就当 0」。
 */
internal fun MainViewModel.clearSpineRuntimeImpl() {
    viewModelScope.launch(Dispatchers.IO) {
        val outcome = spineRuntimeRepository.clear()
        _spineRuntimeUsage.value = outcome.remainingBytes
        _spinePurgeResult.value = outcome
    }
}

internal fun MainViewModel.clearSpinePurgeResultImpl() {
    _spinePurgeResult.value = null
}

internal fun MainViewModel.setUnpackInputFileImpl(uri: Uri?) {
    _unpackInputFile.value = uri
}

internal fun MainViewModel.initiateUnpackImpl(context: Context) {
    val inputUri = _unpackInputFile.value ?: return
    if (_unpackState.value is UnpackState.Unpacking) return
    _unpackState.value = UnpackState.Unpacking("正在准备解包...")
    viewModelScope.launch {
        try {
            withContext(Dispatchers.IO) {
                val jobContext = currentCoroutineContext()
                val tempDir = Files.createTempDirectory(context.cacheDir.toPath(), "unpack_").toFile()
                try {
                    val inputFile = File(tempDir, "input.bundle")
                    val input = context.contentResolver.openInputStream(inputUri)
                        ?: throw IOException("无法读取所选文件")
                    input.use { stream -> inputFile.outputStream().use { stream.copyTo(it) } }
                    val outputDir = File(tempDir, "outputs")
                    if (!outputDir.mkdir()) throw IOException("无法创建解包目录")
                    PythonRuntime.ensureStarted(context)
                    val (ok, message) = modEngine.unpackBundle(inputFile.absolutePath, outputDir.absolutePath) { progress ->
                        jobContext.ensureActive()
                        _unpackState.value = UnpackState.Unpacking(progress)
                        false
                    }
                    if (!ok) throw IOException(message)
                    val files = outputDir.walkTopDown().onFail { _, error -> throw error }.filter { it.isFile }.toList()
                    if (files.isEmpty()) throw IOException("解包未生成任何文件")
                    for (file in files) {
                        jobContext.ensureActive()
                        val relative = file.relativeTo(outputDir).invariantSeparatorsPath
                        if (saveFileToDownloads(context, file, relative, "outputs") == null) {
                            throw IOException("导出失败：$relative")
                        }
                    }
                } finally {
                    runCatching { tempDir.deleteRecursively() }
                }
            }
            _unpackState.value = UnpackState.Finished("解包完成，文件已保存到 Download/outputs。")
        } catch (cancelled: CancellationException) {
            _unpackState.value = UnpackState.Idle
            throw cancelled
        } catch (failure: Exception) {
            Log.w("MainViewModel", "解包失败", failure)
            _unpackState.value = UnpackState.Failed(failure.message ?: "解包失败")
        }
    }
}

internal fun MainViewModel.resetUnpackStateImpl() {
    _unpackState.value = UnpackState.Idle
    _unpackInputFile.value = null
}

/**
 * 图集合并入口：把选中的单个 mod 的文件拷到临时目录、跑 python 合并，
 * 然后把合并产物（png/atlas 与 .old 备份）写回 mod 源目录。
 * UI 入口当前未挂（转换时自动合并），保留供高级菜单复用。
 */
internal fun MainViewModel.initiateMergeImpl(context: Context) {
    if (selectedMods.value.size != 1) return
    val modUri = selectedMods.value.first()
    val modInfo = _modsList.value.find { it.uri == modUri } ?: return

    _showMergeDialog.value = true
    _mergeState.value = MergeState.Merging("Preparing files...")

    viewModelScope.launch {
        val tempDir = File(context.cacheDir, "temp_merge_${System.currentTimeMillis()}")
        try {
            withContext(Dispatchers.IO) {
                tempDir.apply { if (exists()) deleteRecursively(); mkdirs() }
                if (modInfo.isDirectory) {
                    DocumentFile.fromTreeUri(context, modInfo.uri)?.let {
                        copyDirectoryToCacheNonRecursive(context, it, tempDir)
                    }
                } else {
                    extractZipToFlatDir(context, modInfo.uri, tempDir)
                }
            }

            val (success, message) = withContext(Dispatchers.IO) {
                modEngine.mergeSpineAssets(tempDir.absolutePath) { progress ->
                    viewModelScope.launch(Dispatchers.Main) {
                        _mergeState.value = MergeState.Merging(progress)
                    }
                }
            }

            _mergeState.value = if (success) {
                writeMergeResultBack(context, modInfo, tempDir)
            } else {
                MergeState.Failed(message)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            _mergeState.value = MergeState.Failed(e.message ?: "An unknown error occurred.")
        } finally {
            withContext(Dispatchers.IO) {
                if (tempDir.exists()) tempDir.deleteRecursively()
            }
        }
    }
}

/** zip mod 解到目录（拍平：只取文件名段，忽略目录层级）。 */
internal fun MainViewModel.extractZipToFlatDir(context: Context, zipUri: Uri, destDir: File) {
    context.contentResolver.openInputStream(zipUri)?.use { fis ->
        ZipInputStream(fis).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val fileName = entry.name.substringAfterLast('/')
                if (!entry.isDirectory && !shouldIgnoreModEntry(fileName)) {
                    File(destDir, fileName).outputStream().use { zis.copyTo(it) }
                }
                entry = zis.nextEntry
            }
        }
    }
}

/** 合并产物写回 mod 源目录：先删旧的 png/atlas，再写入合并后的（含 .old 备份目录）。 */
internal fun MainViewModel.writeMergeResultBack(
    context: Context,
    modInfo: ModInfo,
    tempDir: File
) : MergeState {
    val modDoc = DocumentFile.fromTreeUri(context, modInfo.uri)
    if (modDoc == null || !modDoc.isDirectory) {
        return MergeState.Failed("Failed to access original mod directory.")
    }
    modDoc.listFiles()
        .filter { it.isFile && (it.name?.endsWith(".png") == true || it.name?.endsWith(".atlas") == true) }
        .forEach { it.delete() }

    tempDir.listFiles()?.forEach { file ->
        when {
            file.isFile && (file.name.endsWith(".png") || file.name.endsWith(".atlas")) -> {
                modDoc.createFile("application/octet-stream", file.name)?.let { doc ->
                    context.contentResolver.openOutputStream(doc.uri)?.use { output ->
                        file.inputStream().use { it.copyTo(output) }
                    }
                }
            }
            file.isDirectory && file.name == ".old" -> {
                modDoc.createDirectory(".old")?.let { oldDoc ->
                    copyDirectoryToSaf(context, file, oldDoc)
                }
            }
        }
    }
    return MergeState.Finished("Successfully merged mod in-place!")
}

internal fun MainViewModel.resetMergeStateImpl() {
    _mergeState.value = MergeState.Idle
    _showMergeDialog.value = false
}

/** SAF 目录的直接子文件拷进 cache 目录（不递归、跳过 .modfile 等噪音）。 */
internal fun MainViewModel.copyDirectoryToCacheNonRecursive(context: Context, sourceDir: DocumentFile, destinationDir: File) {
    if (!destinationDir.exists()) destinationDir.mkdirs()
    sourceDir.listFiles().forEach { file ->
        val fileName = file.name ?: return@forEach
        if (!file.isFile || shouldIgnoreModEntry(fileName)) return@forEach
        try {
            context.contentResolver.openInputStream(file.uri)?.use { input ->
                File(destinationDir, fileName).outputStream().use { input.copyTo(it) }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

/** 真实目录树整个拷进 SAF 目录（递归；合并产物回 mod 源目录时用）。 */
internal fun MainViewModel.copyDirectoryToSaf(context: Context, sourceDir: File, destinationDoc: DocumentFile) {
    sourceDir.listFiles()?.forEach { file ->
        when {
            file.isFile -> {
                if (shouldIgnoreModEntry(file.name)) return@forEach
                destinationDoc.createFile("application/octet-stream", file.name)?.let { doc ->
                    context.contentResolver.openOutputStream(doc.uri)?.use { output ->
                        file.inputStream().use { it.copyTo(output) }
                    }
                }
            }
            file.isDirectory ->
                destinationDoc.createDirectory(file.name)?.let { dirDoc ->
                    copyDirectoryToSaf(context, file, dirDoc)
                }
        }
    }
}
