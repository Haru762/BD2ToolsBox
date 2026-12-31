package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.PcExclusiveCatalogResult
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.core.model.isPcExclusiveModUri
import com.bd2toolsbox.core.storage.CatalogSeedInstaller
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.storage.LocalCatalogCacheReader
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*

internal fun MainViewModel.refreshPcExclusiveActiveCountImpl() {
    viewModelScope.launch(Dispatchers.IO) {
        val records = installedModRepository.load()
        val states = bundleCleanStates
        val count = records.values.count { rec ->
            isPcExclusiveModUri(rec.modUri) &&
                (states.isEmpty() || states[rec.snapshotTargetHash] == BundleCleanState.MODIFIED)
        }
        _pcExclusiveActiveCount.value = count
    }
}

internal fun MainViewModel.openPcExclusiveDialogImpl(forceRefresh: Boolean) {
    if (hasActiveInstallTask()) {
        toast(appContext, "当前有装入或还原任务正在进行，请稍候")
        return
    }
    val loading = PcExclusivePlanState.Loading("正在同步官方目录与本地游戏状态...")
    val request = synchronized(bundleCleanLock) {
        if (forceRefresh) _pcExclusiveState.value = loading
        ++pcExclusiveDialogRequest
    }
    pcExclusiveDialogJob?.cancel()
    pcExclusiveDialogJob = viewModelScope.launch(Dispatchers.IO) {
        while (isActive) {
            val (version, cached) = synchronized(bundleCleanLock) {
                if (pcExclusiveDialogRequest != request) return@launch
                bundleCleanVersion() to if (forceRefresh) null else pcExclusiveCatalogFor(_selectedQuality.value)
            }
            val failure = try {
                val fromDisk = if (cached == null) {
                    CatalogSeedInstaller.ensureSeeded(appContext)
                    if (forceRefresh) null else {
                        LocalCatalogCacheReader.readLatestPcExclusiveCatalog(
                            appContext.filesDir, version.quality,
                        )
                    }
                } else null
                val catalog = cached ?: fromDisk ?: run {
                    synchronized(bundleCleanLock) {
                        if (pcExclusiveDialogRequest != request) return@launch
                        if (version.qualityGeneration == bundleQualityGeneration) _pcExclusiveState.value = loading
                    }
                    fetchPcExclusiveCatalog(appContext.filesDir.absolutePath, version, forceRefresh) { message ->
                        synchronized(bundleCleanLock) {
                            if (pcExclusiveDialogRequest == request &&
                                version.qualityGeneration == bundleQualityGeneration &&
                                _pcExclusiveState.value is PcExclusivePlanState.Loading) {
                                _pcExclusiveState.value = PcExclusivePlanState.Loading(message)
                            }
                        }
                    }
                }
                if (catalog != null) {
                    if (!displayPcExclusivePlan(request, version, catalog, forceStat = forceRefresh)) continue
                    // This IO job waits on the CDN only after the disk-backed plan is visible.
                    if (fromDisk != null && !revalidatePcExclusivePlan(request, version, fromDisk)) continue
                    return@launch
                }
                PcExclusivePlanState.Failed("无法读取官方资源目录，请检查网络后重试。")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e("MainViewModel", "加载 PC 独占资源列表失败", e)
                PcExclusivePlanState.Failed("加载失败：${e.message ?: "未知异常"}")
            }
            ensureActive()
            synchronized(bundleCleanLock) {
                if (pcExclusiveDialogRequest != request) return@launch
                if (version.qualityGeneration == bundleQualityGeneration) {
                    _pcExclusiveState.value = failure
                    return@launch
                }
            }
        }
    }
}

internal suspend fun MainViewModel.displayPcExclusivePlan(
    request: Long,
    requestedVersion: BundleCleanVersion,
    catalog: PcExclusiveCatalogResult,
    forceStat: Boolean,
    onlyIfReady: Boolean = false,
) : Boolean {
    fun canPublish() = pcExclusiveDialogRequest == request &&
        requestedVersion.qualityGeneration == bundleQualityGeneration &&
        (!onlyIfReady || _pcExclusiveState.value is PcExclusivePlanState.Ready)

    while (true) {
        currentCoroutineContext().ensureActive()
        val version = synchronized(bundleCleanLock) {
            if (!canPublish()) return false
            bundleCleanVersion()
        }
        val snapshot = statPcExclusiveBundles(catalog.targets, version, force = forceStat)
        if (snapshot.hashes.isNotEmpty()) {
            val otherQuality = if (version.quality == "HD") "SD" else "HD"
            val otherCatalog = synchronized(bundleCleanLock) { pcExclusiveCatalogFor(otherQuality) }
                ?: LocalCatalogCacheReader.readLatestPcExclusiveCatalog(appContext.filesDir, otherQuality)
            if (otherCatalog != null) {
                val curByName = catalog.targets.associateBy { it.bundleName }
                val othByName = otherCatalog.targets.associateBy { it.bundleName }
                val names = curByName.keys union othByName.keys
                val discriminatingNames = names.filter { curByName[it]?.bundleHash != othByName[it]?.bundleHash }
                val pool = if (discriminatingNames.isNotEmpty()) discriminatingNames else names
                fun pristineCount(targets: Map<String, PcExclusiveTarget>) = pool.count { name ->
                    val target = targets[name]
                    target != null && snapshot.hashes[name] == target.bundleHash &&
                        snapshot.sizes[name] == target.sizeBytes
                }
                fun hashCount(targets: Map<String, PcExclusiveTarget>) = pool.count { name ->
                    val target = targets[name]
                    target != null && snapshot.hashes[name] == target.bundleHash
                }
                val curPristine = pristineCount(curByName)
                val othPristine = pristineCount(othByName)
                // Pristine downloads are stronger evidence than leftover modded hash directories.
                if (othPristine > curPristine ||
                    (othPristine == curPristine && hashCount(othByName) > hashCount(curByName))
                ) {
                    synchronized(bundleCleanLock) {
                        if (canPublish() && version == bundleCleanVersion()) {
                            Log.i("MainViewModel", "PC独占画质自检：游戏资源匹配 $otherQuality（原设置 ${version.quality}），已自动切换")
                            setSelectedQuality(otherQuality)
                        }
                    }
                    return false
                }
            }
        }
        val probeConnection = if (snapshot.states.isNotEmpty() && GameFileAccess.get().isAvailable()) {
            ShizukuManager.acquireConnection()
        } else null
        val plan = try {
            val canCreateMissing = probeConnection == null ||
                ShizukuManager.canWriteGameBundleTarget("__bd2_probe_nonexistent__", "__probe__")
            buildPcExclusivePlan(catalog, snapshot, canCreateMissing = canCreateMissing)
        } finally {
            probeConnection?.let(ShizukuManager::releaseConnection)
        }
        currentCoroutineContext().ensureActive()
        synchronized(bundleCleanLock) {
            if (!canPublish()) return false
            if (version == bundleCleanVersion()) {
                _pcExclusiveActiveCount.value = plan.activeInstalledBundles.size
                _pcExclusiveState.value = plan.copy(
                    includeCensorCloud = pcExclusiveIncludeCensorCloud,
                    skipModdedBundles = pcExclusiveSkipModdedBundles,
                )
                return true
            }
        }
    }
}

internal suspend fun MainViewModel.revalidatePcExclusivePlan(
    request: Long,
    version: BundleCleanVersion,
    displayed: PcExclusiveCatalogResult,
) : Boolean {
    return try {
        val fresh = revalidatePcExclusiveCatalog(appContext.filesDir.absolutePath, version).await() ?: return true
        if (fresh.degraded || (fresh.version == displayed.version && fresh.targets == displayed.targets)) return true
        displayPcExclusivePlan(request, version, fresh, forceStat = true, onlyIfReady = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w("MainViewModel", "后台校验 PC 独占资源目录失败，继续使用本地目录", e)
        true
    }
}

internal fun MainViewModel.refreshPcExclusiveDialogImpl() = openPcExclusiveDialog(forceRefresh = true)

internal fun MainViewModel.pcExclusiveCatalogFor(quality: String) : PcExclusiveCatalogResult? =
    cachedPcExclusiveCatalog?.takeIf { it.first == quality }?.second

internal fun MainViewModel.revalidatePcExclusiveCatalog(outputDir: String, version: BundleCleanVersion) =
    synchronized(bundleCleanLock) {
        // The live check belongs to the session, not the dialog that first requested it.
        pcExclusiveCatalogRevalidation
            ?.takeIf { it.first == version.qualityGeneration && !it.second.isCompleted }
            ?.second
            ?: viewModelScope.async(Dispatchers.IO) { fetchPcExclusiveCatalog(outputDir, version) }.also {
                pcExclusiveCatalogRevalidation = version.qualityGeneration to it
            }
    }

internal suspend fun MainViewModel.fetchPcExclusiveCatalog(
    outputDir: String,
    version: BundleCleanVersion,
    force: Boolean = false,
    onProgress: (String) -> Unit = {},
) : PcExclusiveCatalogResult? = pcExclusiveCatalogFetch.withLock {
    synchronized(bundleCleanLock) {
        if (version.qualityGeneration != bundleQualityGeneration) return@withLock null
        if (!force) pcExclusiveCatalogFor(version.quality)?.let { return@withLock it }
    }
    PythonRuntime.ensureStarted(appContext)
    val (ok, result) = if (force) {
        modEngine.listPcExclusiveTargets(
            outputDir, version.quality, includeCensorCloud = true, onProgress = onProgress, forceRefresh = true,
        )
    } else {
        modEngine.listPcExclusiveTargets(outputDir, version.quality, includeCensorCloud = true, onProgress = onProgress)
    }
    currentCoroutineContext().ensureActive()
    if (!ok || result == null) return@withLock null
    synchronized(bundleCleanLock) {
        if (version.qualityGeneration == bundleQualityGeneration && !result.degraded) {
            cachedPcExclusiveCatalog = version.quality to result
        }
    }
    result
}

internal fun MainViewModel.prewarmPcExclusiveCatalog() {
    if (!initialized || pcExclusivePrewarmJob?.isActive == true) return
    val version = bundleCleanVersion()
    if (synchronized(bundleCleanLock) { pcExclusiveCatalogFor(version.quality) != null }) return
    pcExclusivePrewarmJob = viewModelScope.launch(Dispatchers.IO) {
        val outputDir = runCatching {
            appContext.filesDir.takeIf { it.exists() }?.absolutePath
        }.getOrNull() ?: return@launch
        try {
            revalidatePcExclusiveCatalog(outputDir, version).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A foreground open can still retry if startup prewarming fails.
        }
    }
}

internal suspend fun MainViewModel.buildPcExclusivePlan(
    catalog: PcExclusiveCatalogResult,
    snapshot: BundleCleanSnapshot,
    canCreateMissing: Boolean,
) : PcExclusivePlanState.Ready {
    val records = installedModRepository.load()
    val byBundle = records.values.groupBy { it.snapshotTargetHash }
    val states = snapshot.states
    val activeBundles = records.values
        .filter { isPcExclusiveModUri(it.modUri) }
        .map { it.snapshotTargetHash }
        // Unobserved bundles still rely on the ledger, including targets removed from the catalog.
        .filter { states[it] == null || states[it] == BundleCleanState.MODIFIED }
        .toSet()
    val enriched = catalog.targets.map { raw ->
        val name = raw.bundleName
        val bundleRecords = byBundle[name].orEmpty()
        val conflicts = if (states[name] == BundleCleanState.MODIFIED && bundleRecords.isEmpty()) {
            listOf("游戏资源已被外部修改")
        } else bundleRecords.filterNot { isPcExclusiveModUri(it.modUri) }.map { it.modName }
        raw.copy(
            displayTitle = resolvePcExclusiveDisplayTitle(raw),
            isInstalled = name in activeBundles,
            isLocallyCached = canEstimateLocalReuse(name, raw.bundleHash, snapshot),
            conflictingModNames = conflicts,
            requiresGameDownload = !canCreateMissing && states.isNotEmpty() &&
                snapshot.hashes[name] != raw.bundleHash &&
                !ShizukuManager.canWriteGameBundleTarget(name, raw.bundleHash),
        )
    }
    return PcExclusivePlanState.Ready(catalog.version, catalog.degraded, enriched, activeInstalledBundles = activeBundles)
}

internal fun MainViewModel.canEstimateLocalReuse(
    bundleName: String,
    targetHashDir: String,
    snapshot: BundleCleanSnapshot,
) : Boolean {
    val hashDir = targetHashDir.ifBlank { snapshot.meta?.get(bundleName)?.second.orEmpty() }
    return JournalMoveFacts.isSafeSegment(bundleName) && JournalMoveFacts.isSafeSegment(hashDir) &&
        backupRepository.hasTrustedReusableBackup(bundleName, hashDir, forRestore = false)
}

internal fun MainViewModel.dismissPcExclusiveDialogImpl() {
    synchronized(bundleCleanLock) {
        pcExclusiveDialogRequest++
        _pcExclusiveState.value = PcExclusivePlanState.Hidden
    }
    pcExclusiveDialogJob?.cancel()
}

internal fun MainViewModel.setPcExclusiveIncludeCensorCloudImpl(enabled: Boolean) {
    synchronized(bundleCleanLock) {
        val current = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
        pcExclusiveIncludeCensorCloud = enabled
        _pcExclusiveState.value = current.copy(includeCensorCloud = enabled)
    }
}

internal fun MainViewModel.setPcExclusiveSkipModdedBundlesImpl(enabled: Boolean) {
    synchronized(bundleCleanLock) {
        val current = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
        pcExclusiveSkipModdedBundles = enabled
        _pcExclusiveState.value = current.copy(skipModdedBundles = enabled)
    }
}

internal fun MainViewModel.startInstallPcExclusiveImpl(context: Context) {
    if (rejectActiveInstall(context)) return
    val ready = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
    val targets = ready.pendingTargets
    if (targets.isEmpty()) {
        val msg = when {
            ready.effectiveTargets.isNotEmpty() -> "所有可应用的 PC 独占资源均已生效，无需重复装入"
            ready.missingInGameTargets.isNotEmpty() ->
                "游戏目录尚未下载对应资源包，请先进入游戏下载完整资源或查看对应角色后再应用"
            else -> "当前没有可装入的目标项"
        }
        toast(context, msg)
        return
    }
    dismissPcExclusiveDialog()
    runWithGameClosedGuard(context, isRestore = false, bundleCount = targets.size) {
        processInstallJobs(context, targets.map { target ->
            InstallJob(
                job = RepackJob(target.bundleName, emptyList()),
                pcExclusive = true,
                pcExclusiveLabel = "[PC独占] ${target.displayTitle}",
            )
        })
    }
}

internal fun MainViewModel.startRestorePcExclusiveImpl(context: Context) {
    if (rejectActiveInstall(context)) return
    val ready = _pcExclusiveState.value as? PcExclusivePlanState.Ready
    val bundles = ready?.activeInstalledBundles?.takeIf { it.isNotEmpty() }
        ?: installedModRepository.load().values
            .filter { isPcExclusiveModUri(it.modUri) }
            .map { it.snapshotTargetHash }
            .toSet()
    if (bundles.isEmpty()) {
        toast(context, "当前没有已装入的 PC 独占资源需要还原")
        return
    }
    dismissPcExclusiveDialog()
    runWithGameClosedGuard(context, isRestore = true, bundleCount = bundles.size) {
        processInstallJobs(context, bundles.map { bundleName ->
            InstallJob(RepackJob(bundleName, emptyList()))
        })
    }
}

internal fun MainViewModel.resolvePcExclusiveDisplayTitle(target: PcExclusiveTarget) : String {
    val isEn = I18n.isEn()
    return when (target.category) {
        PcExclusiveCategory.CENSOR_CLOUD ->
            if (isEn) "Global Censor Light & Fog Removal (433 entries)"
            else "全局去圣光与反和谐白雾（433 处配置）"
        PcExclusiveCategory.GACHA ->
            if (isEn) "3.5th Anniversary Gacha Banner Illustrations (4 banners)"
            else "3.5 周年 UP 抽卡横幅原版立绘（4 幅）"
        PcExclusiveCategory.DATING -> {
            val meta = characterMetaRepository.forDatingId(target.fileId)
            val partSuffix = Regex("dating\\d+_(\\d+)", RegexOption.IGNORE_CASE)
                .find(target.fileId)?.groupValues?.getOrNull(1)
                ?.let { if (isEn) " · Stage $it" else " · 阶段 $it" }.orEmpty()
            if (meta != null) {
                val charLabel = if (isEn) meta.character.ifBlank { meta.characterCn } else meta.characterCn.ifBlank { meta.character }
                val cosLabel = if (isEn) meta.costume.ifBlank { meta.costumeCn } else meta.costumeCn.ifBlank { meta.costume }
                if (isEn) "$charLabel · $cosLabel (Fated Guest$partSuffix)"
                else "$charLabel · $cosLabel（心契之约$partSuffix）"
            } else {
                val fallback = characterRepository.findBestMatch(target.fileId.substringBeforeLast('_'), emptyList())
                    ?: characterRepository.findBestMatch(target.fileId, emptyList())
                if (fallback != null) {
                    "${fallback.character} · ${fallback.costume}$partSuffix"
                } else {
                    if (isEn) "${target.fileId} (Fated Guest$partSuffix)"
                    else "${target.fileId}（心契之约$partSuffix）"
                }
            }
        }
        PcExclusiveCategory.STANDING,
        PcExclusiveCategory.CUTSCENE,
        PcExclusiveCategory.BATTLE -> {
            val meta = characterMetaRepository.forFileId(target.fileId)
            val baseName = if (meta != null) {
                val charLabel = if (isEn) meta.character.ifBlank { meta.characterCn } else meta.characterCn.ifBlank { meta.character }
                val cosLabel = if (isEn) meta.costume.ifBlank { meta.costumeCn } else meta.costumeCn.ifBlank { meta.costume }
                "$charLabel · $cosLabel"
            } else {
                val fallback = characterRepository.findBestMatch(
                    target.fileId,
                    listOf(target.assetHint),
                )
                if (fallback != null && !isUnknownCharacter(fallback.character)) {
                    "${fallback.character} · ${fallback.costume}"
                } else {
                    target.fileId
                }
            }
            if (isEn) "$baseName (${target.category.localizedLabel(true)})"
            else "$baseName（${target.category.label}）"
        }
    }
}
