package com.bd2toolsbox.ui.viewmodel

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.fileaccess.FILE_COPY_BUFFER_BYTES
import com.bd2toolsbox.core.fileaccess.decideBackupGate
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.AstcAdvisor
import com.bd2toolsbox.core.model.AstcRecommendationWarning
import com.bd2toolsbox.core.model.GameRunningWarning
import com.bd2toolsbox.core.model.InstalledModRef
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.model.PC_EXCLUSIVE_URI_PREFIX
import com.bd2toolsbox.core.model.PlannedMod
import com.bd2toolsbox.core.model.RepackPlanBuilder
import com.bd2toolsbox.core.model.UninstallPlan
import com.bd2toolsbox.core.model.isPcExclusiveModUri
import com.bd2toolsbox.core.model.pcExclusiveUriFor
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.storage.clearTargetLedger
import com.bd2toolsbox.core.storage.JournalTarget
import com.bd2toolsbox.core.storage.LedgerRecord
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.feature.install.MoveCommitRequest
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.FGS_REFUSED_MESSAGE
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.MANUAL_INSTALL_COMMAND
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.bundleWriteActive

internal fun MainViewModel.publishInstallSnapshot() {
    ProcessInstallRegistry.publishFrom(this)
}

/** 是否仍有尚未收尾的转换/装入任务在跑（已完成待关闭弹窗的列表不算活跃任务）。 */
internal fun MainViewModel.hasActiveInstallTask() : Boolean =
    bundleWriteActive.get() || _moveState.value is MoveState.Moving ||
        _uninstallState.value is UninstallState.Downloading || _installJobs.value.any {
        it.status !is JobStatus.Finished && it.status !is JobStatus.Failed
    }

internal fun MainViewModel.bridged_hasActiveInstallTask() : Boolean = hasActiveInstallTask()

internal fun MainViewModel.rejectActiveInstall(context: Context) : Boolean {
    if (!hasActiveInstallTask()) return false
    toast(context, "当前有装入、还原或备份清理任务正在进行，请稍候")
    return true
}

/**
 * 算一遍"要卸载什么、代价多大"，不动任何文件。
 *
 * 关键：判断依据是干净检测（游戏目录里 __data 的实际大小 ≠ catalog 记录的原版大小），
 * **不依赖装入记账**。所以用户手动拷进游戏目录的 mod 同样能被发现并卸掉 —— 这正是
 * "一键恢复原状"该有的语义。
 */
internal fun MainViewModel.prepareUninstallAllImpl() {
    if (_isUninstallScanning.value || rejectActiveInstall(appContext)) return
    viewModelScope.launch {
        _isUninstallScanning.value = true
        try {
            withContext(Dispatchers.IO) { refreshBundleCleanStates() }
            // 检测本身没跑成功就别给计划：0 个 bundle 的计划看起来跟「已经很干净」
            // 一模一样，而这两件事的后果完全相反。
            cleanScanError?.let { err ->
                // 分类与文案分开：文案给人看，类别给用例/UI 判「要不要让人重试」。
                // 这条路上的两种成因（Shizuku 拿不到游戏目录 / 取不到官方清单）
                // 都是「连接层面拿不到判定依据」，可重试；细分成具体信号要等
                // adapter 返回分类结果（见 T19/T23）。
                _uninstallPlan.value = UninstallPlan(
                    emptyList(), 0, 0, 0L,
                    failure = OperationError(
                        kind = OperationErrorKind.NOT_CONNECTED,
                        message = err,
                        detail = cleanScanDetail
                    )
                )
                return@launch
            }
            _uninstallPlan.value = withContext(Dispatchers.IO) {
                val modified = bundleCleanStates.filterValues { it == BundleCleanState.MODIFIED }.keys.toList()
                val needsDownload = modified.filterNot { canReuseOriginalLocally(it, forRestore = true) }
                UninstallPlan(
                    modified, modified.size - needsDownload.size, needsDownload.size,
                    needsDownload.sumOf { catalogBundleMeta?.get(it)?.first ?: 0L }
                )
            }
        } finally {
            _isUninstallScanning.value = false
        }
    }
}

internal fun MainViewModel.dismissUninstallPlanImpl() {
    _uninstallPlan.value = null
}

/**
 * 执行一键卸载：把所有被改过的 bundle 还原成官方原版。
 *
 * 复用装入那套流程 —— 每个 bundle 一个"空 mod 列表"的 RepackJob，[processSingleJob]
 * 见到空列表就跳过重打包、直接把原版落盘。于是并发调度、进度对话框、「装入游戏」按钮
 * 全部照用，不必另写一套。有备份的走本地拷贝（瞬间），没备份的才下载。
 *
 * 装入完成后清空装入记账 —— 卸载后 app 不该再声称任何 mod 生效中。
 */
internal fun MainViewModel.runWithGameClosedGuard(
    context: Context,
    isRestore: Boolean,
    bundleCount: Int,
    action: () -> Unit,
) {
    if (!runCatching { ShizukuManager.isAvailable() }.getOrDefault(false)) {
        action()
        return
    }
    viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        val running = runCatching { ShizukuManager.isGameRunning() }.getOrDefault(false)
        if (!running) {
            action()
        } else {
            pendingGameGuardAction = action
            _gameRunningWarning.value = GameRunningWarning(
                id = System.nanoTime(),
                isRestore = isRestore,
                bundleCount = bundleCount,
                canForceStop = true,
            )
        }
    }
}

internal fun MainViewModel.dismissGameRunningWarningImpl() {
    pendingGameGuardAction = null
    _gameRunningWarning.value = null
}

internal fun MainViewModel.proceedDespiteGameRunningImpl() {
    val action = pendingGameGuardAction
    pendingGameGuardAction = null
    _gameRunningWarning.value = null
    action?.invoke()
}

internal fun MainViewModel.forceStopGameAndProceedImpl(context: Context) {
    val action = pendingGameGuardAction ?: run {
        _gameRunningWarning.value = null
        return
    }
    pendingGameGuardAction = null
    _gameRunningWarning.value = null
    viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        val stopped = runCatching { ShizukuManager.forceStopGame() }.getOrDefault(false)
        if (stopped) {
            toast(context, "已关闭游戏，继续执行…")
        } else {
            toast(context, "未能自动关闭游戏，已继续执行；装入完成后请重启游戏")
        }
        action.invoke()
    }
}

internal fun MainViewModel.uninstallAllImpl(context: Context) {
    if (rejectActiveInstall(context)) return
    val plan = _uninstallPlan.value ?: return
    _uninstallPlan.value = null
    if (plan.bundles.isEmpty()) return
    runWithGameClosedGuard(context, isRestore = true, bundleCount = plan.bundles.size) {
        processInstallJobs(context, plan.bundles.map { InstallJob(RepackJob(it, emptyList())) })
    }
}

/**
 * 把一批要装的 mod 变成装入 job：按目标 bundle 分组，并**并入该包上已装的 mod**。
 *
 * 「同 bundle 的多个 MOD 要并成一个 job，并把已装入的一起带上」这条判定已经迁到
 * [RepackPlanBuilder]（纯函数，可 JVM 直测）。这里只负责喂输入、记日志，并用
 * [toRepackJob] 做一次显式 adapter —— 计划模型刻意不带 `android.net.Uri`。
 */
internal fun MainViewModel.buildRepackJobs(selected: List<ModInfo>) : List<RepackJob> {
    if (selected.isEmpty()) return emptyList()

    val byUri = (_modsList.value + selected).associateBy { it.uri.toString() }
    // Pull ledger rows from every language sibling, then let the plan see one logical bundle.
    val installed = selected.mapNotNull { it.targetHash }
        .flatMap(LocalizedBundleSiblings::groupOrSelf)
        .distinct()
        .flatMap(installedModRepository::listByTargetHash)
        .distinctBy { it.modUri }
        .map {
            InstalledModRef(
                it.modUri,
                LocalizedBundleSiblings.canonicalPrimary(it.snapshotTargetHash),
                it.modName,
            )
        }

    val availableByUri = byUri.values
        .filter { !it.targetHash.isNullOrBlank() }
        .associate {
            it.uri.toString() to it.toPlannedMod().copy(
                targetHash = LocalizedBundleSiblings.canonicalPrimary(requireNotNull(it.targetHash))
            )
        }

    val plan = RepackPlanBuilder.build(
        selected = selected.map {
            it.toPlannedMod().copy(targetHash = LocalizedBundleSiblings.canonicalPrimary(requireNotNull(it.targetHash)))
        },
        installed = installed,
        availableByUri = availableByUri
    )

    for (dropped in plan.droppedInstalled) {
        // 被丢弃有两种原因，**必须分开说**：`availableByUri` 的口径是
        // 「源文件仍在且解析得出 targetHash」，所以查不到不等于源文件没了。
        // 旧写法一律归因「源文件不在」，重扫后 targetHash 变空的条目会被冤枉 ——
        // 用户照着这条日志去外面找一个好端端躺着的文件。
        val reason = if (byUri.containsKey(dropped.modUri)) {
            "当前解析不出目标 hash（重扫后未解析或有缺陷）"
        } else {
            "源文件不在"
        }
        Log.w(
            "MainViewModel",
            "包 ${dropped.targetHash} 上已装的 ${dropped.modUri} $reason，本次重打包将不含它"
        )
    }

    val pickedPerHash = selected.groupingBy {
        LocalizedBundleSiblings.canonicalPrimary(requireNotNull(it.targetHash))
    }.eachCount()
    for (job in plan.jobs) {
        val picked = pickedPerHash[job.targetHash] ?: 0
        if (job.mods.size > picked) {
            Log.d(
                "MainViewModel",
                "包 ${job.targetHash} 并入已装 ${job.mods.size - picked} 个，本次选中 $picked 个"
            )
        }
    }

    // 计划只带领域标识：按 uri 反查回 ModInfo（计划模型不带 android.net.Uri）。
    return plan.jobs.map { it.toRepackJob(byUri) }
}

internal fun MainViewModel.expandLocalizedSiblingJobs(repackJob: RepackJob): List<InstallJob> {
    val targets = LocalizedBundleSiblings.targetsFor(
        repackJob.hashedName,
        gameBundleHashes.keys,
        catalogBundleMeta?.keys.orEmpty(),
    )
    return targets.mapIndexed { index, hash ->
        InstallJob(RepackJob(hash, repackJob.modsToInstall), ledgerMirror = index > 0)
    }
}

/** `ModInfo` → 计划里的领域引用。计划模型刻意不依赖 `android.net.Uri`。 */
internal fun ModInfo.toPlannedMod() : PlannedMod = PlannedMod(
    modUri = uri.toString(),
    name = name,
    targetHash = targetHash.orEmpty(),
    familyKey = resolvedFamilyKey,
    variantGroupKey = variantGroupKey ?: ModVariantUri.extractVariantId(uri)?.let {
        ModVariantUri.baseUriString(uri.toString())
    },
    assetKeys = resolvedTargets.mapNotNull { t ->
        t.resolvedAssetKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    }.toSet()
)

internal fun MainViewModel.initiateBatchRepackImpl(context: Context) {
    val allMods = _modsList.value
    startRepackFor(
        context,
        _selectedMods.value.mapNotNull { uri -> allMods.find { it.uri == uri } }
    )
}

internal fun MainViewModel.isInstallableSelection(mod: ModInfo) : Boolean =
    !mod.targetHash.isNullOrBlank() && mod.resolutionState == ResolutionState.KNOWN &&
        mod.defect == null && mod.outdatedCurrentHash == null

internal fun MainViewModel.buildInstallJobsForSelection(
    mods: List<ModInfo>,
    existingSessionJobs: List<InstallJob> = emptyList(),
) : List<InstallJob> {
    val valid = mods.filter(::isInstallableSelection)
    val converted = valid.filter { it.kind == ModKind.CONVERTED_BUNDLE }
    if (converted.distinctBy { it.targetHash }.size != converted.size) return emptyList()
    return valid.groupBy {
        LocalizedBundleSiblings.canonicalPrimary(requireNotNull(it.targetHash))
    }.flatMap { (groupHash, selected) ->
        val newPcMods = selected.filter { it.kind == ModKind.PC_SOURCE }
        val existingPcMods = existingSessionJobs
            .filter { LocalizedBundleSiblings.sameGroup(it.job.hashedName, groupHash) }
            .flatMap { it.job.modsToInstall }
            .filter { it.kind == ModKind.PC_SOURCE }
            .distinctBy { it.uri.toString() }
        if (newPcMods.isNotEmpty() || existingPcMods.isNotEmpty()) {
            // Re-selecting a source moves it last, so the most recent choice wins conflicts.
            val newUris = newPcMods.map { it.uri.toString() }.toSet()
            buildRepackJobs(existingPcMods.filterNot { it.uri.toString() in newUris } + newPcMods)
                .flatMap(::expandLocalizedSiblingJobs)
        } else {
            selected.filter { it.kind == ModKind.CONVERTED_BUNDLE }
                .groupBy { requireNotNull(it.targetHash) }
                .map { (exactHash, list) -> InstallJob(RepackJob(exactHash, listOf(list.last()))) }
        }
    }
}

/**
 * 按给定的一批 mod 启动「转换 + 装入」。
 *
 * 两个入口汇到这里：列表页用它自己的选中集，角色卡片用卡片内的多选。
 * 分组与合并（同一 bundle 的多个 mod 要并成一个 job，并把已装入的一起带上）
 * 只写一遍 —— 这段逻辑错一次就会出「装第二个把第一个顶掉」那类问题。
 */
internal fun MainViewModel.startRepackForImpl(context: Context, mods: List<ModInfo>) {
    startRepackFor(context, mods, replaceConvertedTargets = false)
}

internal fun MainViewModel.startRepackFor(context: Context, mods: List<ModInfo>, replaceConvertedTargets: Boolean) {
    val valid = mods.filter(::isInstallableSelection)
    if (valid.isEmpty() || rejectDuplicateConvertedTargets(
            context, valid.filter { it.kind == ModKind.CONVERTED_BUNDLE }
        )) return
    val pickedUris = valid.map { it.uri }.toSet()
    _selectedMods.update { it - pickedUris }

    val activeOwner = ProcessInstallRegistry.currentActiveOwner()
    if (activeOwner != null && activeOwner !== this && activeOwner.isConversionQueueOpen.value) {
        activeOwner.startRepackFor(context, valid, replaceConvertedTargets)
        return
    }

    val updatedTotal = synchronized(repackQueueLock) {
        val session = activeRepackSession?.takeIf { it.phase == RepackQueuePhase.OPEN }
            ?: return@synchronized null
        // Only an explicitly confirmed whole-bundle overwrite may discard queued PC sources.
        val convertedOnlyHashes = valid.groupBy { it.targetHash }.filterValues { selected ->
            selected.all { it.kind == ModKind.CONVERTED_BUNDLE }
        }.keys
        val existing = if (replaceConvertedTargets) {
            _installJobs.value.filterNot { job ->
                convertedOnlyHashes.any { h -> LocalizedBundleSiblings.sameGroup(job.job.hashedName, h) }
            }
        } else _installJobs.value
        val nextJobs = buildInstallJobsForSelection(
            valid, existing
        )
        for (newJob in nextJobs) {
            val oldJob = _installJobs.value.firstOrNull { it.job.hashedName == newJob.job.hashedName }
            if (oldJob == null) {
                _installJobs.update { it + newJob }
                session.pendingQueue.addLast(newJob)
            } else {
                if (session.pendingQueue.any { it.jobId == oldJob.jobId }) {
                    val pending = session.pendingQueue.map { if (it.jobId == oldJob.jobId) newJob else it }
                    session.pendingQueue.clear()
                    session.pendingQueue.addAll(pending)
                } else {
                    session.supersededJobIds.add(oldJob.jobId)
                    session.pendingQueue.addLast(newJob)
                }
                _installJobs.update { jobs -> jobs.map { if (it.jobId == oldJob.jobId) newJob else it } }
            }
        }
        ensureRepackWorkersLocked(session)
        publishInstallSnapshot()
        pushRepackQueueNotificationLocked()
    }
    if (updatedTotal != null) {
        toast(context, "已实时加入后台转换队列（共 ${updatedTotal} 项）")
        return
    }
    if (rejectActiveInstall(context)) return
    val initialJobs = buildInstallJobsForSelection(valid)
    if (initialJobs.isEmpty()) return
    runWithGameClosedGuard(context, isRestore = false, bundleCount = initialJobs.size) {
        runWithAstcGuard(context, initialJobs) {
            processInstallJobs(context, initialJobs, showModal = false, allowLiveAppend = true)
            toast(context, "已加入后台转换队列（共 ${initialJobs.size} 项），可继续添加")
        }
    }
}

internal fun MainViewModel.runWithAstcGuard(
    context: Context,
    jobs: List<InstallJob>,
    action: () -> Unit,
) {
    if (_useAstc.value || settingsRepository.astcPromptDecided()) {
        action()
        return
    }
    val pcMods = jobs.asSequence()
        .flatMap { it.job.modsToInstall.asSequence() }
        .filter { it.kind == ModKind.PC_SOURCE && !isPcExclusiveModUri(it.uri.toString()) }
        .distinctBy { it.uri }
        .toList()
    if (pcMods.isEmpty()) {
        action()
        return
    }
    val totalRamBytes = queryDeviceTotalRamBytes(context)
    if (totalRamBytes <= 0L || totalRamBytes >= AstcAdvisor.LOW_RAM_THRESHOLD_BYTES) {
        action()
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        val highResCount = countHighResModPngs(context, pcMods, limit = AstcAdvisor.MIN_HIGH_RES_TEXTURES)
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            if (AstcAdvisor.shouldSuggestAstc(
                    totalRamBytes = totalRamBytes,
                    useAstcEnabled = _useAstc.value,
                    userAlreadyDecided = settingsRepository.astcPromptDecided(),
                    highResTextureCount = highResCount,
                )
            ) {
                pendingAstcGuardAction = action
                _astcRecommendationWarning.value = AstcRecommendationWarning(
                    id = System.nanoTime(),
                    totalRamBytes = totalRamBytes,
                    highResTextureCount = highResCount,
                )
            } else {
                action()
            }
        }
    }
}

internal fun MainViewModel.enableAstcAndProceedImpl() {
    setUseAstcImpl(true)
    val action = pendingAstcGuardAction
    pendingAstcGuardAction = null
    _astcRecommendationWarning.value = null
    action?.invoke()
}

internal fun MainViewModel.keepAstcOffAndProceedImpl() {
    settingsRepository.setAstcPromptDecided(true)
    val action = pendingAstcGuardAction
    pendingAstcGuardAction = null
    _astcRecommendationWarning.value = null
    action?.invoke()
}

internal fun MainViewModel.dismissAstcRecommendationImpl() {
    pendingAstcGuardAction = null
    _astcRecommendationWarning.value = null
}

private fun queryDeviceTotalRamBytes(context: Context): Long = runCatching {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    info.totalMem
}.getOrDefault(0L)

private fun countHighResModPngs(context: Context, mods: List<ModInfo>, limit: Int): Int {
    var count = 0
    val header = ByteArray(24)

    fun readExact24(stream: java.io.InputStream): Boolean {
        var total = 0
        while (total < 24) {
            val n = stream.read(header, total, 24 - total)
            if (n <= 0) break
            total += n
        }
        return total == 24 && AstcAdvisor.isHighResPng(header, 24)
    }

    fun scanFileTree(dir: File, depth: Int) {
        if (count >= limit || depth > 4) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (count >= limit) return
            if (child.isDirectory) {
                scanFileTree(child, depth + 1)
            } else if (child.isFile && child.name.endsWith(".png", ignoreCase = true)) {
                val hit = runCatching { child.inputStream().use(::readExact24) }.getOrDefault(false)
                if (hit) count++
            }
        }
    }

    fun scanDocumentTree(doc: DocumentFile, depth: Int) {
        if (count >= limit || depth > 4) return
        val children = runCatching { doc.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (count >= limit) return
            if (child.isDirectory) {
                scanDocumentTree(child, depth + 1)
            } else if (child.isFile && (child.name?.endsWith(".png", ignoreCase = true) == true)) {
                val hit = runCatching {
                    context.contentResolver.openInputStream(child.uri)?.use(::readExact24) == true
                }.getOrDefault(false)
                if (hit) count++
            }
        }
    }

    fun scanZipStream(stream: java.io.InputStream, variantPrefix: String?) {
        java.util.zip.ZipInputStream(java.io.BufferedInputStream(stream)).use { zis ->
            while (count < limit) {
                val entry = zis.nextEntry ?: break
                val normName = entry.name.replace('\\', '/').trimStart('/')
                val inScope = variantPrefix == null ||
                    normName.equals(variantPrefix, ignoreCase = true) ||
                    normName.startsWith("$variantPrefix/", ignoreCase = true)
                if (!entry.isDirectory && inScope && normName.endsWith(".png", ignoreCase = true)) {
                    if (readExact24(zis)) count++
                }
                zis.closeEntry()
            }
        }
    }

    fun resolveSubFile(root: File, relPath: String?): File? {
        if (relPath.isNullOrEmpty()) return root
        var cur = root
        for (seg in relPath.split('/').filter { it.isNotEmpty() }) {
            val next = cur.listFiles()?.firstOrNull { it.name.equals(seg, ignoreCase = true) } ?: return null
            cur = next
        }
        return cur
    }

    fun resolveSubDoc(root: DocumentFile, relPath: String?): DocumentFile? {
        if (relPath.isNullOrEmpty()) return root
        var cur = root
        for (seg in relPath.split('/').filter { it.isNotEmpty() }) {
            val next = runCatching { cur.listFiles() }.getOrNull()
                ?.firstOrNull { it.name?.equals(seg, ignoreCase = true) == true } ?: return null
            cur = next
        }
        return cur
    }

    for (mod in mods) {
        if (count >= limit) break
        val rawUri = ModVariantUri.baseUri(mod.uri)
        val variantPrefix = (mod.variantId ?: ModVariantUri.extractVariantId(mod.uri))
            ?.replace('\\', '/')
            ?.trim('/')
            ?.takeIf { it.isNotEmpty() }
        if (rawUri.scheme == "file") {
            val f = rawUri.path?.let(::File) ?: continue
            if (f.isDirectory) {
                val scoped = resolveSubFile(f, variantPrefix)
                if (scoped != null && scoped.isDirectory) scanFileTree(scoped, 0)
            } else if (f.isFile && f.name.endsWith(".zip", ignoreCase = true)) {
                runCatching { f.inputStream().use { scanZipStream(it, variantPrefix) } }
            }
            continue
        }
        val rawStr = rawUri.toString().lowercase(java.util.Locale.ROOT)
        val nameHint = mod.name.lowercase(java.util.Locale.ROOT)
        if (!mod.isDirectory || nameHint.endsWith(".zip") || rawStr.endsWith(".zip")) {
            runCatching {
                context.contentResolver.openInputStream(rawUri)?.use { scanZipStream(it, variantPrefix) }
            }
        } else {
            val doc = runCatching {
                DocumentFile.fromTreeUri(context, rawUri) ?: DocumentFile.fromSingleUri(context, rawUri)
            }.getOrNull()
            val scoped = if (doc != null && doc.isDirectory) resolveSubDoc(doc, variantPrefix) else null
            if (scoped != null && scoped.isDirectory) {
                scanDocumentTree(scoped, 0)
            }
        }
    }
    return count
}

internal fun MainViewModel.showInstallBatch(jobs: List<InstallJob>, showModal: Boolean = false) {
    resetUnfinishedBackups()
    _moveState.value = MoveState.Idle
    batchStartTimeMs = System.currentTimeMillis()
    _installJobs.value = jobs
    _finalInstallResult.value = null
    _showInstallDialog.value = showModal
    publishInstallSnapshot()
}

// Kept for the platform test of denied foreground starts.
internal fun MainViewModel.processInstallJobs(context: Context) = processInstallJobs(context, _installJobs.value)

internal fun MainViewModel.bridged_processInstallJobs(context: Context) = processInstallJobs(context)

internal fun MainViewModel.processInstallJobs(context: Context, jobs: List<InstallJob>) =
    processInstallJobs(context, jobs, showModal = false, allowLiveAppend = false)

internal fun MainViewModel.bridged_processInstallJobs(context: Context, jobs: List<InstallJob>) = processInstallJobs(context, jobs)

internal fun pruneLocalizedSiblingJobs(
    jobs: List<InstallJob>,
    localGameBundles: Set<String>,
): List<InstallJob> {
    if (localGameBundles.isEmpty()) return jobs
    val localNorm = localGameBundles.mapTo(HashSet(localGameBundles.size)) { it.lowercase() }
    fun isLocal(hash: String) = hash.lowercase() in localNorm
    fun pureRestore(job: InstallJob) = job.job.modsToInstall.isEmpty() && !job.pcExclusive

    // Only prune an absent sibling when at least one OTHER job of the same group in THIS batch is local.
    val presentGroups = jobs.mapNotNull { job ->
        val group = LocalizedBundleSiblings.groupOf(job.job.hashedName)
        if (group != null && isLocal(job.job.hashedName)) group else null
    }.distinct()
    if (presentGroups.isEmpty()) return jobs

    val removed = jobs.filter { job ->
        val group = LocalizedBundleSiblings.groupOf(job.job.hashedName)
        group != null && group in presentGroups && !isLocal(job.job.hashedName)
    }
    if (removed.isEmpty()) return jobs

    val removedIds = removed.mapTo(HashSet()) { it.jobId }
    val remaining = jobs.filterNot { it.jobId in removedIds }.toMutableList()
    for (group in presentGroups) {
        val droppedOwner = removed.any {
            LocalizedBundleSiblings.sameGroup(it.job.hashedName, group.first()) &&
                !it.ledgerMirror && !pureRestore(it)
        }
        if (!droppedOwner) continue
        val siblingIndexes = remaining.indices.filter {
            LocalizedBundleSiblings.sameGroup(remaining[it].job.hashedName, group.first())
        }
        if (siblingIndexes.isNotEmpty() && siblingIndexes.none { !remaining[it].ledgerMirror }) {
            val first = siblingIndexes.first()
            remaining[first] = remaining[first].copy(ledgerMirror = false)
        }
    }
    return remaining
}

internal fun MainViewModel.processInstallJobs(
    context: Context,
    jobs: List<InstallJob>,
    showModal: Boolean = false,
    allowLiveAppend: Boolean = false,
) {
    if (jobs.isEmpty()) return
    if (jobs.distinctBy { it.job.hashedName }.size != jobs.size) {
        toast(context, "同一个资源包只可选择一个变体，请取消重复选择后再装入")
        return
    }
    if (!tryAcquireBundleWrite(context)) return
    ProcessInstallRegistry.markActiveOwner(this)
    userCancelledInstallBatch.set(false)
    val session = synchronized(repackQueueLock) {
        val live = if (allowLiveAppend) LiveRepackSession(jobs) else null
        showInstallBatch(jobs, showModal)
        activeRepackSession = live
        _isConversionQueueOpen.value = live != null
        live
    }
    _canCancelInstallBatch.value = true
    publishInstallSnapshot()
    val batchJob = installScope.launch(Dispatchers.Main.immediate) {
        val svcCtx = appContext
        var batchJobs = jobs
        var foreground = false
        var installConnectionToken: Any? = null
        try {
            if (!InstallService.start(svcCtx, _installJobs.value.size)) {
                _canCancelInstallBatch.value = false
                closeRepackSession(session)
                failAllJobsForRefusedForegroundService()
                summarizeResults()
                return@launch
            }
            foreground = true
            installConnectionToken = ShizukuManager.acquireConnection()
            withContext(Dispatchers.IO) {
                PythonRuntime.ensureStarted(svcCtx)
                refreshBundleCleanStates()
            }

            val scannedGameBundles = gameBundleHashes.keys
            if (scannedGameBundles.isNotEmpty()) {
                synchronized(repackQueueLock) {
                    if (session != null) {
                        val before = session.pendingQueue.toList()
                        val after = pruneLocalizedSiblingJobs(before, scannedGameBundles)
                        val beforeIds = before.mapTo(HashSet()) { it.jobId }
                        val afterById = after.associateBy { it.jobId }
                        session.pendingQueue.clear()
                        session.pendingQueue.addAll(after)
                        _installJobs.update { displayed ->
                            displayed.mapNotNull { current ->
                                if (current.jobId !in beforeIds) current
                                else afterById[current.jobId]?.let { current.copy(ledgerMirror = it.ledgerMirror) }
                            }
                        }
                    } else {
                        val beforeIds = batchJobs.mapTo(HashSet()) { it.jobId }
                        batchJobs = pruneLocalizedSiblingJobs(batchJobs, scannedGameBundles)
                        val afterById = batchJobs.associateBy { it.jobId }
                        _installJobs.update { displayed ->
                            displayed.mapNotNull { current ->
                                if (current.jobId !in beforeIds) current
                                else afterById[current.jobId]?.let { current.copy(ledgerMirror = it.ledgerMirror) }
                            }
                        }
                    }
                    publishInstallSnapshot()
                }
            }

            val batchCacheKey = jobs.first().jobId
            val baseFetch = Semaphore(6)
            val pythonRepack = Semaphore(2)
            val nextJob = AtomicInteger()
            coroutineScope {
                if (session != null) {
                    synchronized(repackQueueLock) {
                        session.workerScope = this
                        closeDrainedRepackQueueLocked(session)
                        ensureRepackWorkersLocked(session)
                    }
                } else {
                    // Bound the number of downloaded bundles waiting to be repacked.
                    repeat(minOf(batchJobs.size, 8)) {
                        launch(Dispatchers.IO) {
                            while (isActive) {
                                val installJob = batchJobs.getOrNull(nextJob.getAndIncrement()) ?: break
                                processSingleJob(svcCtx, installJob, batchCacheKey, baseFetch, pythonRepack)
                            }
                        }
                    }
                }
            }
            // Conversion phase finished; disable cancellation before entering atomic game commit.
            _canCancelInstallBatch.value = false
            summarizeResults()
            // Keep the original FGS alive through SHA calculation and the service commit.
            if (_finalInstallResult.value?.successfulJobs?.let { it > 0 } == true &&
                ShizukuManager.isAvailable()) {
                submitMoveToGame()
            }
        } catch (cancelled: CancellationException) {
            _canCancelInstallBatch.value = false
            closeRepackSession(session)
            failUnfinishedJobs("转换已取消", cancelled = true)
            if (userCancelledInstallBatch.get()) {
                summarizeResults()
                return@launch
            }
            throw cancelled
        } catch (failure: Exception) {
            _canCancelInstallBatch.value = false
            closeRepackSession(session)
            Log.e("MainViewModel", "转换失败", failure)
            failUnfinishedJobs(failure.message ?: "转换失败")
            summarizeResults()
        } finally {
            _canCancelInstallBatch.value = false
            closeRepackSession(session)
            if (foreground) InstallService.stop(svcCtx)
            installConnectionToken?.let(ShizukuManager::releaseConnection)
            notifyBackgroundRepackResult(svcCtx)
        }
    }
    activeInstallBatchJob = batchJob
    batchJob.invokeOnCompletion {
        // A scope cancelled before launch starts never enters the coroutine's finally.
        _canCancelInstallBatch.value = false
        if (activeInstallBatchJob === batchJob) activeInstallBatchJob = null
        closeRepackSession(session)
        val filesReplaced = _moveState.value is MoveState.Success && _finalInstallResult.value?.command == null
        ProcessInstallRegistry.finishActiveOwner(this)
        bundleWriteActive.set(false)
        ProcessInstallRegistry.notifyBatchCompleted(this, filesReplaced = filesReplaced)
        runDeferredRescanIfReady()
    }
}

internal fun MainViewModel.bridged_processInstallJobs(context: Context, jobs: List<InstallJob>, showModal: Boolean, allowLiveAppend: Boolean) = processInstallJobs(context, jobs, showModal, allowLiveAppend)

/**
 * 安全终止当前正在进行的转换/下载批次（仅在写入游戏目录前生效，绝不产生半截游戏文件）。
 */
internal fun MainViewModel.cancelInstallBatchImpl() {
    val activeOwner = ProcessInstallRegistry.currentActiveOwner()
    if (activeOwner != null && activeOwner !== this) {
        activeOwner.cancelInstallBatchImpl()
        return
    }
    if (!_canCancelInstallBatch.value) return
    userCancelledInstallBatch.set(true)
    _canCancelInstallBatch.value = false
    closeRepackSession(activeRepackSession)
    failUnfinishedJobs("转换已取消", cancelled = true)
    summarizeResults()
    publishInstallSnapshot()
    activeInstallBatchJob?.cancel(CancellationException("转换已取消"))
}

internal fun MainViewModel.ensureRepackWorkersLocked(session: LiveRepackSession) {
    val scope = session.workerScope ?: return
    if (session.phase != RepackQueuePhase.OPEN || !scope.isActive) return
    val runnableCount = session.pendingQueue.count { it.job.hashedName !in session.inFlightBundles }
    repeat(minOf(8 - session.activeWorkers, runnableCount)) {
        session.activeWorkers++
        scope.launch(Dispatchers.IO) {
            var countedWorker = true
            try {
                while (isActive) {
                    val current = synchronized(repackQueueLock) {
                        val next = session.pendingQueue.firstOrNull {
                            it.job.hashedName !in session.inFlightBundles
                        }
                        if (next != null) {
                            session.pendingQueue.remove(next)
                            session.inFlightBundles.add(next.job.hashedName)
                        } else {
                            session.activeWorkers--
                            countedWorker = false
                            closeDrainedRepackQueueLocked(session)
                        }
                        next
                    } ?: break
                    try {
                        processSingleJob(appContext, current, session.cacheKey, session.baseFetch, session.pythonRepack)
                    } finally {
                        synchronized(repackQueueLock) {
                            session.inFlightBundles.remove(current.job.hashedName)
                            ensureRepackWorkersLocked(session)
                        }
                    }
                }
            } finally {
                synchronized(repackQueueLock) {
                    if (countedWorker) session.activeWorkers--
                    closeDrainedRepackQueueLocked(session)
                }
            }
        }
    }
}

internal fun MainViewModel.closeDrainedRepackQueueLocked(session: LiveRepackSession) {
    if (session.pendingQueue.isEmpty() && session.activeWorkers == 0) {
        // Closing and the last worker retiring must be atomic with every append.
        session.phase = RepackQueuePhase.CLOSING
        _isConversionQueueOpen.value = false
        publishInstallSnapshot()
    }
}

internal fun MainViewModel.closeRepackSession(session: LiveRepackSession?) {
    if (session == null) return
    synchronized(repackQueueLock) {
        session.phase = RepackQueuePhase.CLOSING
        session.workerScope = null
        if (activeRepackSession === session) {
            activeRepackSession = null
            _isConversionQueueOpen.value = false
            publishInstallSnapshot()
        }
    }
}

internal fun MainViewModel.pushRepackQueueNotificationLocked() : Int {
    val jobs = _installJobs.value
    val done = jobs.count { it.status is JobStatus.Finished || it.status is JobStatus.Failed }
    InstallService.update(appContext, done, jobs.size, "队列已更新 ($done/${jobs.size})")
    return jobs.size
}

internal fun MainViewModel.removePendingInstallJobImpl(jobId: String) : Boolean {
    val activeOwner = ProcessInstallRegistry.currentActiveOwner()
    if (activeOwner != null && activeOwner !== this) {
        return activeOwner.removePendingInstallJobImpl(jobId)
    }
    return synchronized(repackQueueLock) {
        val session = activeRepackSession ?: return@synchronized false
        val pending = session.pendingQueue.firstOrNull { it.jobId == jobId && it.status is JobStatus.Pending }
            ?: return@synchronized false
        session.pendingQueue.remove(pending)
        _installJobs.update { jobs -> jobs.filterNot { it.jobId == jobId } }
        if (session.workerScope != null) closeDrainedRepackQueueLocked(session)
        publishInstallSnapshot()
        pushRepackQueueNotificationLocked()
        true
    }
}

internal fun MainViewModel.notifyBackgroundRepackResult(context: Context) {
    if (_showInstallDialog.value || _showTaskCenter.value || ProcessInstallRegistry.isAnyAttachedTaskUiVisible()) return
    when (val move = _moveState.value) {
        is MoveState.Success -> toast(context, move.message)
        is MoveState.Failed -> toast(context, move.error)
        else -> {
            val result = _finalInstallResult.value ?: return
            if (result.successfulJobs > 0 && !ShizukuManager.isAvailable()) {
                toast(context, "转换已完成，请点顶栏后台任务完成装入")
            } else if (result.failedJobs > 0) {
                toast(context, "后台转换结束：有 ${result.failedJobs} 项失败，可在顶栏任务中心查看")
            }
        }
    }
}

internal fun MainViewModel.tryAcquireBundleWrite(context: Context) : Boolean {
    if (bundleWriteActive.compareAndSet(false, true)) return true
    toast(context, "当前有装入、还原或备份清理任务正在进行，请稍候")
    return false
}

/**
 * 一个转换任务的完整流水：取基底（备份/游戏目录/CDN）→ 解包 mod 文件 →
 * 重打包（或纯还原）→ 应用暂存（无 Shizuku 时同时导出 Download/Shared）。任何一步失败即整任务失败，
 * 临时文件在 finally 里全部清掉。
 *
 * 空 modsToInstall = 纯还原任务（一键卸载走这条），不替换任何资源。
 */
internal suspend fun MainViewModel.processSingleJob(
    context: Context,
    installJob: InstallJob,
    cacheKey: String,
    baseFetch: Semaphore,
    pythonRepack: Semaphore,
) {
    val jobContext = currentCoroutineContext()
    val hashedName = installJob.job.hashedName
    val trace = "b#${cacheKey.takeLast(5)}|j#${installJob.jobId}|$hashedName"
    val jobStartMs = System.currentTimeMillis()
    val modSummary = installJob.job.modsToInstall.joinToString("|") {
        "${it.name}(var=${it.variantId ?: "-"},dir=${it.isDirectory},dll=${it.hasPcPluginDll})"
    }.ifEmpty { if (installJob.pcExclusive) "PC_EXCLUSIVE" else "RESTORE_ORIGINAL" }
    AppLog.i(
        "ModJob",
        "Job started",
        traceId = trace,
        fields = mapOf(
            "mods" to modSummary,
            "astc" to useAstc.value,
            "quality" to selectedQuality.value,
        ),
    )
    var originalDataCache: File? = null
    var restoredCleanBaseCache: File? = null
    var repackedDataCache: File? = null

    try {
        require(JournalMoveFacts.isSafeSegment(hashedName)) { "无效的资源包名称：$hashedName" }
        val singleConverted = installJob.job.modsToInstall.singleOrNull()
            ?.takeIf { !installJob.pcExclusive && it.kind == ModKind.CONVERTED_BUNDLE }
        if (singleConverted != null) {
            val hash = singleConverted.convertedHashDir?.takeIf(JournalMoveFacts::isSafeSegment)
                ?: throw IOException("缺少有效的 convertedHashDir：$hashedName")
            if (backupOriginals.value) {
                baseFetch.withPermit {
                    val attempt = backupPristineOriginal(hashedName)
                    if (attempt is BackupAttempt.Failed) reportBackupFailure(hashedName, attempt.reason)
                }
            }
            val relativePath = "$hashedName/$hash/__data"
            val repacked = repackedTempFile(context, relativePath)
            repackedDataCache = repacked
            repacked.parentFile?.mkdirs()
            jobContext.ensureActive()
            updateJobStatus(installJob.jobId, JobStatus.Installing("正在准备已转换产物..."))
            (openConvertedSource(context, singleConverted)
                ?: throw IOException("无法读取已转换产物：${singleConverted.name}")).use { input ->
                repacked.outputStream().use { output -> input.copyTo(output, FILE_COPY_BUFFER_BYTES) }
            }
            if (repacked.length() <= 0L) throw IOException("已转换产物为空：${singleConverted.name}")
            jobContext.ensureActive()
            stageConversionOutput(context, repacked, relativePath)
            updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
            return
        }
        val forRestore = installJob.job.modsToInstall.isEmpty() && !installJob.pcExclusive
        if (!forRestore && !installJob.pcExclusive) {
            val fastHashDir = originalHashDir(hashedName)
            val fastCacheInput = fastHashDir?.let {
                buildVariantCacheInput(hashedName, it, installJob.job.modsToInstall)
            }
            val fastCachedFile = fastCacheInput?.let { variantArtifactCache.getVerified(it) }
            if (fastHashDir != null && fastCachedFile != null) {
                if (backupOriginals.value &&
                    !backupRepository.hasVerifiedBackup(hashedName, fastHashDir, forRestore = true)
                ) {
                    baseFetch.withPermit {
                        val attempt = backupPristineOriginal(hashedName)
                        if (attempt is BackupAttempt.Failed) reportBackupFailure(hashedName, attempt.reason)
                    }
                }
                val relativePath = "$hashedName/$fastHashDir/__data"
                val repacked = repackedTempFile(context, relativePath)
                repackedDataCache = repacked
                repacked.parentFile?.mkdirs()
                jobContext.ensureActive()
                updateJobStatus(installJob.jobId, JobStatus.Installing("⚡ 已命中形态缓存，免重打包秒切中..."))
                fastCachedFile.inputStream().use { input ->
                    repacked.outputStream().use { output -> input.copyTo(output, FILE_COPY_BUFFER_BYTES) }
                }
                val outBytes = repacked.length()
                if (outBytes <= 0L) throw IOException("形态缓存读取为空：$hashedName")
                jobContext.ensureActive()
                stageConversionOutput(context, repacked, relativePath)
                AppLog.i(
                    "ModJob",
                    "Job finished via LRU variant cache",
                    traceId = trace,
                    fields = mapOf(
                        "hashDir" to fastHashDir,
                        "bytes" to outBytes,
                        "costMs" to (System.currentTimeMillis() - jobStartMs),
                    ),
                )
                updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
                return
            }
        }
        val (basePath, reusedLocal, reusedBackup) = baseFetch.withPermit {
            val fromBackup = if (forRestore) tryUseBackup(context, hashedName, forRestore = true)
                else tryUseBackup(context, hashedName)
            val fromLocal = fromBackup ?: tryUseLocalBundle(context, hashedName)
            val path = if (fromLocal != null) {
                updateJobStatus(installJob.jobId, JobStatus.Downloading("已复用本地原版资源，跳过下载"))
                fromLocal
            } else {
                updateJobStatus(installJob.jobId, JobStatus.Downloading("开始下载..."))
                val (ok, result) = modEngine.downloadBundle(
                    hashedName, selectedQuality.value, context.cacheDir.absolutePath, cacheKey
                ) { progress ->
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Downloading(progress))
                }
                if (!ok) throw IOException("官方原版基底下载失败：$result")
                result
            }
            Triple(path, fromLocal != null, fromBackup != null)
        }

        val base = File(basePath)
        originalDataCache = base
        jobContext.ensureActive()
        val hashDir = base.parentFile?.name
        require(JournalMoveFacts.isSafeSegment(hashDir) &&
            base.parentFile?.parentFile?.name == hashedName && base.name == "__data" &&
            base.isFile && base.length() > 0) { "无效的原版资源路径：$basePath" }
        val hash = requireNotNull(hashDir)
        val baseOrigin = when {
            reusedBackup -> "VERIFIED_BACKUP"
            reusedLocal -> "GAME_CLEAN_LOCAL"
            else -> "OFFICIAL_CDN"
        }
        AppLog.i(
            "ModJob",
            "Baseline acquired",
            traceId = trace,
            fields = mapOf("source" to baseOrigin, "hashDir" to hash, "baseBytes" to base.length()),
        )
        // The local copy may live on external storage. Preserve only the bundle layout,
        // not its absolute cache location, in the exported target path.
        val relativePath = "$hashedName/$hash/__data"
        val repacked = repackedTempFile(context, relativePath)
        repackedDataCache = repacked
        repacked.parentFile?.mkdirs()

        if (forRestore) {
            if (reusedLocal) {
                base.copyTo(repacked, overwrite = true, bufferSize = FILE_COPY_BUFFER_BYTES)
            } else {
                pythonRepack.withPermit {
                    jobContext.ensureActive()
                    restoreBaseBundle(installJob, base, repacked)
                }
            }
        }
        // A GAME_DIR backup may be ineligible for repacking but still protects restoration.
        if (backupOriginals.value && !reusedBackup &&
            !backupRepository.hasVerifiedBackup(hashedName, hash, forRestore = true)
        ) {
            val provenance = if (reusedLocal) {
                provenanceFor(BaselineSource.GAME_DIR, hashedName, hash)
            } else {
                provenanceFor(BaselineSource.RESTORE_PRODUCT, hashedName, hash, base.length())
            }
            when {
                reusedLocal -> backupRestoredBundle(hashedName, hash, base, provenance)
                forRestore -> backupRestoredBundle(hashedName, hash, repacked, provenance)
                else -> {
                    val clean = File(context.cacheDir, "original_restore_stage/$relativePath")
                    restoredCleanBaseCache = clean
                    try {
                        pythonRepack.withPermit {
                            jobContext.ensureActive()
                            restoreBaseBundle(installJob, base, clean)
                        }
                        backupRestoredBundle(hashedName, hash, clean, provenance)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w("MainViewModel", "原版备份转换失败：$hashedName", failure)
                        reportBackupFailure(hashedName, "原版备份失败：${failure.message.orEmpty()}")
                    } finally {
                        runCatching { clean.delete() }
                    }
                }
            }
        }

        if (installJob.pcExclusive) {
            val (ok, message) = pythonRepack.withPermit {
                jobContext.ensureActive()
                updateJobStatus(installJob.jobId, JobStatus.Installing("正在应用官方 PC 独占资源..."))
                modEngine.applyPcExclusiveBundle(
                    base.absolutePath,
                    repacked.absolutePath,
                ) { progress ->
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Installing(progress))
                }
            }
            if (!ok) throw Exception("PC 独占资源转换失败: $message")
            if (message == "NOOP") {
                updateJobStatus(installJob.jobId, JobStatus.Finished(""))
                return
            }
        } else if (!forRestore) {
            // 将 IO 密集型的 Mod 素材解压移出 pythonRepack 信号量，让多线程并行解压、不空占 Python 槽位
            jobContext.ensureActive()
            updateJobStatus(installJob.jobId, JobStatus.Installing("正在解压 Mod 素材..."))
            val assets = Files.createTempDirectory(context.cacheDir.toPath(), "mod_assets_").toFile()
            val (ok, message) = try {
                val modsToExtract = installJob.job.modsToInstall
                for ((modIdx, mod) in modsToExtract.withIndex()) {
                    jobContext.ensureActive()
                    val targetDir = if (modsToExtract.size > 1) File(assets, "mod_$modIdx") else assets
                    extractModInto(mod, context, targetDir)
                }
                pythonRepack.withPermit {
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Installing("正在重打包资源..."))
                    val repackStartMs = System.currentTimeMillis()
                    val res = AppLog.withTrace(trace) {
                        modEngine.repackBundle(
                            base.absolutePath, assets.absolutePath,
                            repacked.absolutePath, useAstc.value
                        ) { progress ->
                            jobContext.ensureActive()
                            updateJobStatus(installJob.jobId, JobStatus.Installing(progress))
                        }
                    }
                    AppLog.i(
                        "ModJob",
                        "Python repack returned",
                        traceId = trace,
                        fields = mapOf(
                            "ok" to res.first,
                            "repackMs" to (System.currentTimeMillis() - repackStartMs),
                            "outBytes" to (if (repacked.isFile) repacked.length() else -1L),
                        ),
                    )
                    res
                }
            } finally {
                runCatching { assets.deleteRecursively() }
            }
            if (!ok) throw IOException("重打包失败：$message")
            buildVariantCacheInput(hashedName, hash, installJob.job.modsToInstall)?.let { cacheInput ->
                if (variantArtifactCache.put(cacheInput, repacked)) {
                    _variantCacheEpoch.update { it + 1 }
                }
            }
        }

        val outBytes = repacked.length()
        jobContext.ensureActive()
        stageConversionOutput(context, repacked, relativePath)
        AppLog.i(
            "ModJob",
            "Job staged & completed",
            traceId = trace,
            fields = mapOf(
                "relativePath" to relativePath,
                "outBytes" to outBytes,
                "totalMs" to (System.currentTimeMillis() - jobStartMs),
            ),
        )
        updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
    } catch (cancelled: CancellationException) {
        AppLog.i("ModJob", "Job cancelled by user", traceId = trace, fields = mapOf("elapsedMs" to (System.currentTimeMillis() - jobStartMs)))
        throw cancelled
    } catch (e: Exception) {
        AppLog.e("ModJob", "转换任务失败：$hashedName", e, traceId = trace, fields = mapOf("elapsedMs" to (System.currentTimeMillis() - jobStartMs)))
        val fullError = e.message?.takeIf { it.isNotBlank() } ?: "发生未知错误"
        val displayError = summarizeJobErrorHeadline(fullError)
        updateJobStatus(installJob.jobId, JobStatus.Failed(displayMessage = displayError, detailedLog = fullError))
    } finally {
        // 逐一清理临时包，单项失败不掩盖其余清理
        originalDataCache?.takeIf { it.exists() }?.let { runCatching { it.delete() } }
        restoredCleanBaseCache?.takeIf { it.exists() }?.let { runCatching { it.delete() } }
        repackedDataCache?.takeIf { it.exists() }?.let { runCatching { it.delete() } }
    }
}

internal fun MainViewModel.summarizeJobErrorHeadline(fullError: String) : String {
    val prefix = listOf("重打包失败：", "官方原版基底下载失败：", "PC 独占资源转换失败: ", "官方原版还原失败：")
        .firstOrNull { fullError.startsWith(it) }.orEmpty()
    val reason = fullError.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "发生未知错误"
    val headline = prefix + reason.removePrefix(prefix)
    return if (headline.length > 120) headline.take(119).trimEnd() + "…" else headline
}

/**
 * 全部 job 收尾后的汇总：成功/失败计数、失败明细、总耗时，组装成
 * [FinalInstallResult] 给结果对话框。
 *
 * 转换成功且 Shizuku 在线就直接移进游戏，不等用户点「一键装入游戏」——
 * 那一步没有任何决策，用户点它只是因为程序要求点；转换完走开的人
 * 回来常忘了还有一下要点，mod 明明转好了却没生效。Shizuku 不可用时
 * 保持原样：那种情况确实需要用户处理（启动 Shizuku 或 root 手动拷），
 * 对话框里的引导和命令照给。
 */
internal fun MainViewModel.summarizeResults() {
    val jobs = _installJobs.value
    val successful = jobs.filter { it.status is JobStatus.Finished }
    val allFailed = jobs.filter { it.status is JobStatus.Failed }
    val cancelled = allFailed.filter { (it.status as JobStatus.Failed).cancelled }
    val realFailed = allFailed.filterNot { (it.status as JobStatus.Failed).cancelled }

    _finalInstallResult.value = FinalInstallResult(
        successfulJobs = successful.size,
        failedJobs = realFailed.size,
        command = if (successful.isNotEmpty()) MANUAL_INSTALL_COMMAND else null,
        elapsedTimeMs = System.currentTimeMillis() - batchStartTimeMs,
        failedJobDetails = realFailed.map {
            FailedJobInfo(
                hashedName = it.job.hashedName,
                error = (it.status as JobStatus.Failed).detailedLog,
                displayLabel = it.readableTitle()
            )
        },
        cancelledJobs = cancelled.size,
        // 备份失败的单独一节（T07 整改裁定 3 附加）：不改变 success/failed 计数，
        // 只告诉用户「这些 bundle 没做成备份，卸载时要重新下载」。
        unfinishedBackups = unfinishedBackupsSnapshot(),
        shizukuAvailable = ShizukuManager.isRunning()
    )
    publishInstallSnapshot()

}

internal fun MainViewModel.bridged_summarizeResults() = summarizeResults()

/** 前台服务被拒时本批未动任何目标。 */
internal fun MainViewModel.failAllJobsForRefusedForegroundService() =
    failUnfinishedJobs(FGS_REFUSED_MESSAGE, notifyService = false)

internal fun MainViewModel.failUnfinishedJobs(
    message: String,
    targetUnchanged: Boolean = true,
    notifyService: Boolean = true,
    cancelled: Boolean = false
) {
    val detail = if (targetUnchanged) "$message；目标未改动" else message
    _installJobs.value.forEach {
        updateJobStatus(it.jobId, JobStatus.Failed(message, detail, cancelled = cancelled), notifyService)
    }
}

internal fun MainViewModel.updateJobStatus(jobId: String, newStatus: JobStatus, notifyService: Boolean = true) {
    synchronized(repackQueueLock) {
        if (activeRepackSession?.supersededJobIds?.contains(jobId) == true) return
        _installJobs.update { jobs ->
            jobs.map { job ->
                if (job.jobId == jobId && job.status !is JobStatus.Finished && job.status !is JobStatus.Failed) {
                    job.copy(status = newStatus)
                } else job
            }
        }
        val jobs = _installJobs.value
        publishInstallSnapshot()
        if (notifyService && jobs.any { it.jobId == jobId && it.status === newStatus }) {
            // The service marshals its own Intent; no detached notification coroutine is needed.
            pushInstallNotification(jobs, newStatus)
        }
    }
}

/**
 * 把当前进度推给前台服务的通知栏。
 *
 * 这里是所有 job 状态的唯一汇聚点，所以通知也从这里更新 —— 不必在每个环节
 * （下载 / 重打包 / 装入）各插一次。
 */
internal fun MainViewModel.pushInstallNotification(jobs: List<InstallJob>, latest: JobStatus) {
    val ctx = appContext ?: return
    val done = jobs.count { it.status is JobStatus.Finished || it.status is JobStatus.Failed }
    val terminal = latest is JobStatus.Finished || latest is JobStatus.Failed
    val now = System.currentTimeMillis()
    // 有 job 收尾时不节流：进度条往前跳一格是用户最想看到的那一帧
    if (!terminal && now - lastInstallNotifyMs < 700L) return
    lastInstallNotifyMs = now

    val text = when (latest) {
        is JobStatus.Downloading -> latest.progressMessage
        is JobStatus.Installing -> latest.progressMessage
        is JobStatus.Finished -> "已完成 $done/${jobs.size}"
        is JobStatus.Failed -> latest.displayMessage
        JobStatus.Pending -> "等待中…"
    }
    InstallService.update(ctx, done, jobs.size, text)
}

internal fun MainViewModel.closeInstallDialogImpl() {
    if (bundleWriteActive.get() && _finalInstallResult.value == null &&
        (_moveState.value !is MoveState.Moving || _installJobs.value.any { !it.producesDownload })) return
    _showInstallDialog.value = false
    _installJobs.value = emptyList()
    _finalInstallResult.value = null
    _selectedMods.value = emptySet()
    resetMoveState()
    ProcessInstallRegistry.clearFrom(this)
}

internal fun MainViewModel.openTaskCenterImpl() { _showTaskCenter.value = true }

internal fun MainViewModel.closeTaskCenterImpl() { _showTaskCenter.value = false }

internal fun MainViewModel.hideInstallDialogImpl() { _showInstallDialog.value = false }

internal fun MainViewModel.clearCompletedInstallHistoryImpl() {
    synchronized(repackQueueLock) {
        if (hasActiveInstallTask()) return
        _showInstallDialog.value = false
        _installJobs.value = emptyList()
        _finalInstallResult.value = null
        _selectedMods.value = emptySet()
        resetMoveState()
        ProcessInstallRegistry.clearFrom(this)
    }
}

internal fun MainViewModel.moveFilesToGameImpl(silent: Boolean) {
    val executeMove = {
        installScope.launch(Dispatchers.Main.immediate) {
            if (if (silent) hasActiveInstallTask() else rejectActiveInstall(appContext)) return@launch
            if (!bundleWriteActive.compareAndSet(false, true)) return@launch
            ProcessInstallRegistry.markActiveOwner(this@moveFilesToGameImpl)
            try {
                submitMoveToGame()
            } finally {
                val filesReplaced = _moveState.value is MoveState.Success && _finalInstallResult.value?.command == null
                ProcessInstallRegistry.finishActiveOwner(this@moveFilesToGameImpl)
                bundleWriteActive.set(false)
                ProcessInstallRegistry.notifyBatchCompleted(this@moveFilesToGameImpl, filesReplaced = filesReplaced)
                runDeferredRescanIfReady()
            }
        }
        Unit
    }
    if (silent) {
        executeMove()
    } else {
        val count = _installJobs.value.count { it.status is JobStatus.Finished }.coerceAtLeast(1)
        val isRestore = _installJobs.value.isNotEmpty() && _installJobs.value.all {
            it.job.modsToInstall.isEmpty() && !it.pcExclusive
        }
        runWithGameClosedGuard(appContext, isRestore = isRestore, bundleCount = count, action = executeMove)
    }
}

internal suspend fun MainViewModel.submitMoveToGame() {
    _moveState.value = MoveState.Moving
    publishInstallSnapshot()
    // Capture on Main, before the first suspension. Closing the dialog or
    // changing settings must not change either the write set or its ledger.
    val displayedJobs = _installJobs.value
    if (displayedJobs.any { !it.producesDownload }) {
        _moveState.value = MoveState.Failed("这批产物已走直接装入流程，不能再次搬运；如有失败请先核对。")
        return
    }
    val jobs = displayedJobs
        .filter { it.status is JobStatus.Finished && (it.status as JobStatus.Finished).relativePath.isNotBlank() }
        .map {
            it.copy(job = it.job.copy(modsToInstall = it.job.modsToInstall.toList()))
        }
    val quality = _selectedQuality.value
    val astc = _useAstc.value
    val installedAt = System.currentTimeMillis()
    val backupEnabled = _backupOriginals.value
    val selectedBundles = jobs.map { it.job.hashedName }.toSet()
    val failedBackups = unfinishedBackupsSnapshot().filter { it.hashedName in selectedBundles }
    val cache = appContext.externalCacheDir
    if (jobs.isEmpty() && displayedJobs.isNotEmpty() && displayedJobs.none { it.status is JobStatus.Failed }) {
        _moveState.value = MoveState.Success("当前资源已是目标状态，无需覆盖游戏文件")
        return
    }
    if (jobs.isEmpty() || cache == null) {
        _moveState.value = MoveState.Failed("没有可提交的转换产物或无法访问外部暂存目录")
        return
    }
    if (!decideBackupGate(backupEnabled, failedBackups.isEmpty(), onCommitPath = true).allowsWrite) {
        _moveState.value = MoveState.Failed("原版备份未完成，未覆盖游戏文件：" +
            failedBackups.joinToString("、") { it.hashedName })
        return
    }

    val moveConnectionToken = ShizukuManager.acquireConnection()
    var commitRequested = false
    var usingLegacyShared = false
    try {
        reconcileBeforeInstall()
        // T22：**提交执行搬进 InstallService**。以前这里直接调 executor，
        // 协程挂在 viewModelScope 上 —— 用户退出界面时 onCleared 会取消它，
        // 在游戏目录留下半个 __data。现在服务持有自己的 scope，
        // 界面销毁不影响提交；ViewModel 只等结果、做 UI 收尾。
        val request = withContext(Dispatchers.IO) {
            val privateShared = privateConversionSharedDir()
            usingLegacyShared = !jobs.all { File(privateShared, (it.status as JobStatus.Finished).relativePath).isFile }
            val shared = if (usingLegacyShared) {
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Shared")
            } else privateShared
            val targets = journalTargetsForJobs(shared, jobs, quality, astc, installedAt)
            if (usingLegacyShared) {
                // File.isFile can hide an access denial as a missing file.
                for (target in targets.filter { it.dataBytes == 0L }) {
                    try {
                        Files.size(File(shared, "${target.bundleName}/${target.hashDir}/__data").toPath())
                    } catch (_: NoSuchFileException) {
                        // Keep the usual missing-output error from staging.
                    }
                }
            }
            val removals = targets.filter { it.recoveryFacts?.clearTargetLedger == true }
                .map { it.bundleName }.toSet()
            MoveCommitRequest(
                id = "move-" + java.util.UUID.randomUUID(),
                sharedPath = shared.absolutePath,
                stagingPath = File(cache, "move_staging_owned").absolutePath,
                targets = targets,
                removals = removals
            )
        }
        commitRequested = true
        markBundleCleanStatesDirty()
        val runResult = try {
            withContext(Dispatchers.IO) { commitHost.execute(request) }
        } finally {
            markBundleCleanStatesDirty()
        }
        if (runResult == null) {
            // 宿主没能开始跑（例如系统拒绝启动前台服务）：不能照常当成功
            _moveState.value = MoveState.Failed("系统拒绝启动前台服务，装入未开始；请保持应用在前台后重试")
            return
        }
        runResult.ledgerNotices.forEach { reportLedgerWrite(it.result, it.action) }
        if (runResult.failure != null || runResult.submission == null) {
            reportMoveExecutionFailure(runResult.failure ?: "提交未返回结果")
            return
        }
        val result = runResult.submission
        if (result.requiresReconciliation) {
            withContext(Dispatchers.IO) { refreshRecoveryStateAfterResolution() }
            notifyLedgerNotice(result.message)
        }
        if (result.filesReplaced) {
            _finalInstallResult.value = _finalInstallResult.value?.copy(command = null)
            (_uninstallState.value as? UninstallState.Finished)?.let {
                _uninstallState.value = it.copy(command = null)
            }
        }
        if (result.completedSuccessfully) {
            _moveState.value = MoveState.Success(result.message)
        } else {
            _moveState.value = MoveState.Failed(result.message)
        }
        if (result.filesReplaced) {
            try {
                withContext(Dispatchers.IO) { refreshBundleCleanStates() }
                refreshInstallStates()
                refreshBackupUsage()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (refreshFailure: Exception) {
                // The durable submission result is already known. A metadata
                // refresh failure is not a failed install or a reason to retry.
                Log.w("MainViewModel", "装入后状态刷新失败，保留实际提交结果", refreshFailure)
            }
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        if (_moveState.value is MoveState.Moving) {
            val message = if (commitRequested) "装入已取消，请先核对游戏文件和安装记录"
                else "装入已取消，未改动游戏文件"
            _moveState.value = MoveState.Failed(message)
        }
        throw cancelled
    } catch (failure: Exception) {
        if (commitRequested) {
            reportMoveExecutionFailure(failure.message.orEmpty())
        } else {
            val permissionDenied = usingLegacyShared && generateSequence<Throwable>(failure) { it.cause }.any {
                val detail = it.message.orEmpty()
                it is AccessDeniedException || detail.contains("EACCES", ignoreCase = true) ||
                    detail.contains("Permission denied", ignoreCase = true)
            }
            _moveState.value = if (permissionDenied) {
                MoveState.Failed("读取旧暂存文件被系统拦截（卸载重装残留权限冲突），请重新点击应用/转换即可自动修复")
            } else {
                MoveState.Failed("装入预检失败，未改动游戏文件：${failure.message.orEmpty()}")
            }
        }
    } finally {
        publishInstallSnapshot()
        ShizukuManager.releaseConnection(moveConnectionToken)
    }
}

internal suspend fun MainViewModel.reportMoveExecutionFailure(detail: String) {
    val needsRecovery = withContext(Dispatchers.IO) {
        // The host also reports staging failures here. Only durable evidence warrants recovery.
        refreshRecoveryStateAfterResolution()
        _recoveryVerdict.value !is OperationJournalStore.RecoveryVerdict.Consistent
    }
    val message = if (needsRecovery) "装入未完成，请先核对游戏文件和安装记录：$detail"
        else "装入未完成：$detail"
    _moveState.value = MoveState.Failed(message)
    if (needsRecovery) notifyLedgerNotice(message)
}

/** Runs on IO with a frozen Main-thread snapshot, never reads live UI state. */
internal fun MainViewModel.journalTargetsForJobs(
    downloadShared: File,
    jobs: List<InstallJob>,
    quality: String,
    astc: Boolean,
    installedAt: Long
) : List<JournalTarget> {
    fun buildTarget(installJob: InstallJob): JournalTarget {
        val hashedName = installJob.job.hashedName
        val relative = (installJob.status as JobStatus.Finished).relativePath
        val upserts = if (installJob.ledgerMirror) {
            emptyList()
        } else if (installJob.pcExclusive) {
            val modUri = pcExclusiveUriFor(hashedName)
            val label = installJob.pcExclusiveLabel?.takeIf { it.isNotBlank() } ?: "[PC独占] $hashedName"
            listOf(
                LedgerRecord(
                    modUri = modUri,
                    modName = label,
                    familyKey = "$PC_EXCLUSIVE_URI_PREFIX$hashedName",
                    snapshotTargetHash = hashedName,
                    quality = quality,
                    usedAstc = astc,
                    installedAt = installedAt,
                )
            )
        } else {
            installJob.job.modsToInstall.map { mod ->
                LedgerRecord(
                    modUri = mod.uri.toString(),
                    modName = mod.name,
                    familyKey = mod.resolvedFamilyKey ?: hashedName,
                    snapshotTargetHash = hashedName,
                    quality = quality,
                    usedAstc = astc,
                    installedAt = installedAt
                )
            }
        }
        return JournalMoveFacts.target(downloadShared, hashedName, relative, upserts.map { it.modUri }, upserts)
    }
    if (jobs.size <= 2) return jobs.map(::buildTarget)
    val pool = Executors.newFixedThreadPool(minOf(4, jobs.size))
    return try {
        val futures = jobs.map { job -> pool.submit(Callable { buildTarget(job) }) }
        futures.map { f ->
            try {
                f.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    } finally {
        pool.shutdownNow()
    }
}

internal fun MainViewModel.resetMoveStateImpl() {
    if (!bundleWriteActive.get()) {
        _moveState.value = MoveState.Idle
        if (_installJobs.value.isNotEmpty() || _finalInstallResult.value != null) {
            publishInstallSnapshot()
        }
    }
}

internal fun MainViewModel.removeSingleModImpl(context: Context, mod: ModInfo) {
    if (rejectActiveInstall(context)) return
    val uriKey = mod.uri.toString()
    val recordedHash = installedModRepository.load()[uriKey]?.snapshotTargetHash?.takeIf { it.isNotBlank() }
    val targetHash = recordedHash ?: mod.targetHash ?: return
    removeModUrisFromBundle(context, targetHash, setOf(uriKey))
}

internal fun MainViewModel.removeModUrisFromBundleImpl(context: Context, targetHash: String, urisToRemove: Set<String>) {
    if (urisToRemove.isEmpty() || rejectActiveInstall(context)) return
    val byUri = _modsList.value.associateBy { it.uri.toString() }
    val installed = LocalizedBundleSiblings.groupOrSelf(targetHash)
        .flatMap(installedModRepository::listByTargetHash)
        .distinctBy { it.modUri }
    if (installed.none { it.modUri in urisToRemove }) return
    val rawRemaining = installed.filterNot { it.modUri in urisToRemove }
    // 若同包旧账本记录在升级重扫后已解析到另一个 targetHash（历史错配残留），一并从本包剥离，不阻塞本包还原
    val remaining = rawRemaining.filterNot { record ->
        val current = byUri[record.modUri]
        current != null && current.resolutionState == ResolutionState.KNOWN &&
            !current.targetHash.isNullOrBlank() &&
            !LocalizedBundleSiblings.sameGroup(current.targetHash, targetHash)
    }
    val ordinary = remaining.filterNot { isPcExclusiveModUri(it.modUri) }
    val pcExclusive = remaining.firstOrNull { it.modUri == pcExclusiveUriFor(targetHash) }
    if (ordinary.isEmpty() && pcExclusive == null) {
        initiateUninstall(context, targetHash)
        return
    }
    val keep = ordinary.mapNotNull { record ->
        byUri[record.modUri]?.takeIf {
            it.kind == ModKind.PC_SOURCE && LocalizedBundleSiblings.sameGroup(it.targetHash, targetHash) &&
                it.resolutionState == ResolutionState.KNOWN && it.defect == null && it.outdatedCurrentHash == null
        }
    }
    if (keep.size != ordinary.size) {
        toast(context, "无法读取部分需要保留的 Mod，未修改游戏文件或装入记录")
        return
    }
    // Only the commit for this replacement may remove the old ledger rows.
    val keepPcExclusive = keep.isEmpty() && pcExclusive != null
    val replacement = InstallJob(
        RepackJob(targetHash, keep), pcExclusive = keepPcExclusive,
        pcExclusiveLabel = pcExclusive?.modName?.takeIf { keepPcExclusive }
    )
    val jobs = if (keep.isNotEmpty() && !keepPcExclusive) {
        expandLocalizedSiblingJobs(replacement.job)
    } else listOf(replacement)
    runWithGameClosedGuard(context, isRestore = keep.isEmpty(), bundleCount = jobs.size) {
        processInstallJobs(context, jobs)
    }
}

/** Restore one bundle using the same backup and journal path as batch uninstall. */
internal fun MainViewModel.initiateUninstallImpl(context: Context, hashedName: String) {
    if (rejectActiveInstall(context)) return
    val targets = LocalizedBundleSiblings.restoreTargetsFor(
        hashedName = hashedName,
        modifiedBundles = bundleCleanStates.filterValues { it == BundleCleanState.MODIFIED }.keys,
        localGameBundles = gameBundleHashes.keys,
        catalogBundles = catalogBundleMeta?.keys.orEmpty(),
        hasCleanStates = bundleCleanStates.isNotEmpty(),
    )
    runWithGameClosedGuard(context, isRestore = true, bundleCount = targets.size) {
        processInstallJobs(context, targets.map { InstallJob(RepackJob(it, emptyList())) })
    }
}

internal fun MainViewModel.resetUninstallStateImpl() {
    _uninstallState.value = UninstallState.Idle
}
