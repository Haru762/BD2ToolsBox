package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.operations.OperationRecovery
import com.bd2toolsbox.core.storage.ModSnapshotStore
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.data.repository.RecoveryApplyResult
import com.bd2toolsbox.core.storage.TargetObservation
import com.bd2toolsbox.core.storage.TargetObservations
import com.bd2toolsbox.core.storage.RecoveryObservationLayout
import com.bd2toolsbox.core.storage.PendingWrite
import com.bd2toolsbox.core.storage.SnapshotCommit
import com.bd2toolsbox.core.storage.SnapshotEntry
import com.bd2toolsbox.core.storage.SnapshotLoad
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*

/**
 * 启动时核对一次「文件已换、账本未存」的窗口，并把结论交给 UI。
 *
 * 先只读判断；Shizuku 可用时尝试后台核对，不重新装入。
 */
internal fun MainViewModel.checkRecoveryOnStartup() {
    if (!true) return
    val verdict = try {
        installedModRepository.checkRecovery()
    } catch (e: Exception) {
        // 核对本身抛了也不能挡住启动：降级成 Unknown，如实告诉上层「不知道」，
        // 而不是悄悄当成「没问题」。
        Log.w("MainViewModel", "启动核对失败", e)
        OperationJournalStore.RecoveryVerdict.Unknown(
            OperationError(
                kind = OperationErrorKind.UNKNOWN,
                message = "装入核对异常：" + e.message.orEmpty(),
                detail = e.toString()
            )
        )
    }
    _recoveryVerdict.value = verdict
    // T25：同一次启动检查里再给一份按操作细分的处置（只读 journal，不重放）。
    _recoveryDispositions.value = try {
        OperationRecovery(installedModRepository).classify()
    } catch (e: Exception) {
        Log.w("MainViewModel", "启动恢复分类失败", e)
        emptyList()
    }
    val autoReconcile = verdict is OperationJournalStore.RecoveryVerdict.PendingReconciliation &&
        ShizukuManager.isAvailable()
    when (verdict) {
        is OperationJournalStore.RecoveryVerdict.PendingReconciliation -> {
            Log.w(
                "MainViewModel",
                "启动核对：上次装入可能有「文件已换、账本未存」的窗口 —— " +
                    "bundle=${verdict.bundleNames} mod=${verdict.modUris}"
            )
            // 与账本提示共用一条通道：都是「装入记录出了一件你必须知道的事」，
            // 分成两个对话框只会让用户要连着关两次。
            if (!autoReconcile) {
                notifyLedgerNotice(
                    "上次装入可能没有完整收尾：游戏里的文件已经换成新的，但装入记录没来得及更新" +
                        "（涉及 ${verdict.bundleNames.size} 个资源包：" +
                        verdict.bundleNames.take(3).joinToString("、") +
                        (if (verdict.bundleNames.size > 3) " 等" else "") +
                        "）。请用「核对并修复记录」按目标内容补账，不要重新安装。"
                )
            }
        }
        is OperationJournalStore.RecoveryVerdict.Unknown -> {
            // 不打扰用户：journal 读不出来不损失用户数据（真实事实在游戏目录与账本里），
            // 但也不能当成「没问题」—— 记日志留痕。
            Log.w("MainViewModel", "启动核对：操作日志读不出来，本次无法确认：${verdict.error.message}")
        }
        OperationJournalStore.RecoveryVerdict.Consistent -> Unit
    }
    if (autoReconcile) launchAutomaticReconciliation()
}

internal fun MainViewModel.bridged_checkRecoveryOnStartup() = checkRecoveryOnStartup()

/**
 * 快照的磁盘访问点。
 *
 * **必须是「每个 filesDir 一个实例」的缓存，不能是每次现算**：`capture` 分配的
 * `revision` 是 [ModSnapshotStore] 的**实例状态**，`commit` 拿它做闸门。若 `capture`
 * 与 `commit` 落在两个不同的实例上，后者的计数器还是 0，**每一次提交都会被判成过期**、
 * 快照永远写不出去 —— 而且 debug 下完全看不出来（没有异常、只有一条 `Log.i`）。
 *
 * 缓存的是「上一次给的 filesDir → 那个 Store」，不是 `Context`：测试会换 `filesDir`
 * （`ModSnapshotTest` 用 `ContextWrapper`），换了就得换实例，按目录判等正好覆盖这个
 * 场景，同时不会把一个已经作废的 Context 留在这里。
 */
internal fun MainViewModel.snapshotStore() : ModSnapshotStore? {
    val filesDir = appContext?.filesDir ?: return null
    if (snapshotStoreDir != filesDir) {
        snapshotStoreInstance = ModSnapshotStore(File(filesDir, ModSnapshotStore.SNAPSHOT_FILENAME))
        snapshotStoreDir = filesDir
    }
    return snapshotStoreInstance
}

/** 在列表提交时编号，旧 IO 任务即使较晚完成也不能盖掉较新的结果。 */
internal fun MainViewModel.captureModListSnapshot(mods: List<ModInfo>) : PendingWrite? =
    snapshotStore()?.capture(
        entries = mods.map(::toSnapshotEntry),
        sourceDirs = _modSourceDirs.value.map { it.toString() }
    )

/**
 * `ModInfo` → 磁盘条目。
 *
 * 落盘时刻意**不写** `resolvedTargets` / `unresolvedFiles` / `convertedDataUri`
 * —— 它们是转换路径的数据，整个 Kotlin 侧没有消费者，却是体积大头。
 *
 * 改动前靠一个只作用于序列化的 `ExclusionStrategy` 按字段名排除它们。T10 首版把这段
 * 注释写成「那条策略在 release 包里**是坏的**（`FieldAttributes.getName()` 拿到 R8
 * 改名后的名字）」—— **二轮复核用本任务自己的夹具反证了它，这句是错的**：`ModInfo` 有
 * `data.model.**` 的包级 keep（自 0.1 就在），历史 release 的字段名原样未改，那条策略
 * **当年确实在生效**；夹具里这三个键本来就不存在，就是它生效的产物（详见
 * `ModSnapshotStore` 的类注释与 `T10.md` §11.1）。
 *
 * 现在改成 DTO 里根本没有这三个字段，**收益不是「修一个失效的策略」，而是判据不再依赖
 * 反射字段名** —— 与 0.2.16 里 `ModListSnapshot` 字段被改成 `a`/`b`/`c` 是同一类契约
 * 脆弱性（"持久化格式不许依赖会被改的东西"，T09 二轮那条教训的同型）。
 *
 * 代价（读侧）与旧行为**完全相同**：三个字段读回来分别是空表 / 空表 / null，
 * 见 [fromSnapshotEntry]。
 */
internal fun MainViewModel.toSnapshotEntry(mod: ModInfo) = SnapshotEntry(
    name = mod.name,
    character = mod.character,
    costume = mod.costume,
    type = mod.type,
    isEnabled = mod.isEnabled,
    uri = mod.uri.toString(),
    targetHashedName = mod.targetHashedName,
    isDirectory = mod.isDirectory,
    resolutionState = mod.resolutionState.name,
    targetHash = mod.targetHash,
    resolvedFamilyKey = mod.resolvedFamilyKey,
    errorReason = mod.errorReason,
    installState = mod.installState.name,
    kind = mod.kind.name,
    convertedHashDir = mod.convertedHashDir,
    convertedDataSize = mod.convertedDataSize,
    defect = mod.defect?.name,
    outdatedCurrentHash = mod.outdatedCurrentHash
)

/**
 * 磁盘条目 → `ModInfo`。结构完整性已由 [ModSnapshotStore] 在读侧判过
 * （8 个非空字段逐个相同），这里剩下的只有「字符串 → 枚举」的解析：
 * 枚举名对不上说明文件来自别的 schema，**整条丢掉**（[mapNotNull]），
 * 不猜一个默认值 —— 猜出来的状态会在 UI 上显示成一条像真的假信息。
 */
internal fun MainViewModel.fromSnapshotEntry(entry: SnapshotEntry) : ModInfo? {
    val uri = entry.uri ?: return null
    val name = entry.name ?: return null
    val character = entry.character ?: return null
    val costume = entry.costume ?: return null
    val type = entry.type ?: return null
    val resolutionState = enumOrNull<ResolutionState>(entry.resolutionState) ?: return null
    val installState = enumOrNull<ModInstallState>(entry.installState) ?: return null
    val kind = enumOrNull<ModKind>(entry.kind) ?: return null
    val parsedDefect = enumOrNull<ModDefect>(entry.defect)
    val parsedUri = Uri.parse(uri)
    val snapVariantId = ModVariantUri.extractVariantId(parsedUri)
    val snapVariantLabel = if (snapVariantId != null && name.contains(" · ")) {
        name.substringAfterLast(" · ").trim().ifEmpty { null }
    } else null
    val snapGroupKey = if (snapVariantId != null) ModVariantUri.baseUriString(uri) else null
    return ModInfo(
        name = name,
        character = character,
        costume = costume,
        type = type,
        isEnabled = entry.isEnabled,
        uri = parsedUri,
        targetHashedName = entry.targetHashedName,
        isDirectory = entry.isDirectory,
        resolutionState = resolutionState,
        targetHash = entry.targetHash,
        resolvedFamilyKey = entry.resolvedFamilyKey,
        // 落盘时被丢掉的三个字段，读回来与旧实现给的值一致：空表 / 空表 / null。
        // 这不是「丢了数据」，而是「本来就没存」（旧实现靠 Gson 的 Unsafe 造实例，
        // 读回来同样是这三个值）。
        resolvedTargets = emptyList(),
        unresolvedFiles = emptyList(),
        errorReason = entry.errorReason,
        installState = installState,
        kind = kind,
        convertedHashDir = entry.convertedHashDir,
        convertedDataSize = entry.convertedDataSize,
        convertedDataUri = null,
        defect = parsedDefect,
        outdatedCurrentHash = entry.outdatedCurrentHash,
        sourceDefect = parsedDefect?.takeIf { it.isSourceContentDefect },
        variantId = snapVariantId,
        variantLabel = snapVariantLabel,
        variantGroupKey = snapGroupKey
    )
}

/** 按名字取枚举；不认识的名字（或 null）返回 null。 */
internal inline fun <reified T : Enum<T>> enumOrNull(name: String?) : T? =
    name?.let { n -> enumValues<T>().firstOrNull { it.name == n } }

/** 源目录被清空时把快照一并抹掉（**只删快照文件本身**，绝不碰账本/配置）。 */
internal fun MainViewModel.clearModListSnapshot() {
    val store = snapshotStore() ?: return
    viewModelScope.launch(Dispatchers.IO) {
        if (!store.discard()) {
            Log.w("MainViewModel", "快照失效失败（不影响功能）：${store.file.path}")
        }
    }
}

/**
 * 落快照。写在 IO 上、失败只记日志：宁可下次启动回到「没有快照」的老路径，
 * 也不能因为一个缓存文件写不进去影响扫描收尾。
 *
 * 原子提交与失败回退都在 [ModSnapshotStore.commit]（走 T07 的 `AtomicFileWriter`）。
 * 调用方**不需要**再判 revision/源目录 —— 那两道闸在 Store 里，且能如实回报
 * 「为什么这次没落盘」（[SnapshotCommit.Skipped]）；改动前这里是静默 `return`，
 * 「这份快照为什么没写进去」在测试里只能靠间接推断。
 */
internal fun MainViewModel.saveModListSnapshot(write: PendingWrite?) {
    // null = 这次没有可写的快照（`appContext` 还没挂上，或扫描在提交前就被源目录变化
    // 判废）。与「写了但被闸门拒绝」不是一回事，所以在这里就返回，不进 Store。
    val store = snapshotStore() ?: return
    if (write == null) return
    when (val result = store.commit(write, _modSourceDirs.value.map { it.toString() })) {
        is SnapshotCommit.Written -> Unit
        is SnapshotCommit.Skipped -> Log.i("MainViewModel", "本次不落快照：${result.reason}")
        is SnapshotCommit.Failed ->
            Log.w("MainViewModel", "写入冷启动快照失败（不影响功能）", null)
    }
}

/**
 * 冷启动把快照灌进列表。跑在 IO 上，读完才回主线程。
 *
 * installState 用账本重算一遍（[applyInstallState]）：快照里那份是上次扫描时的判断，
 * 账本才是「装过什么」的事实。此刻干净检测还没跑过（bundleCleanStates 还是空的），
 * 算出来的是「账本里有 → 未校验 / 没有 → 未装」——这是诚实的：游戏目录还没看过，
 * 扫描跑完自然会落回生效中/需重新应用那些真实状态。
 *
 * defect/outdated 按快照原样显示（它们依赖 catalog，冷启动时还没有更新的依据）。
 *
 * ## 分态处置（T10）
 *
 * - [SnapshotLoad.Loaded]：按旧口径灌列表（下面那套闸不变）。
 * - [SnapshotLoad.StaleVersion] / [SnapshotLoad.Corrupt]：**显式失效** —— 只删快照
 *   文件本身，重建即可。这是计划第 2 条要的「明确重新加载」，而不是让一份读不回来的
 *   文件永远躺在那里、每次冷启动都空转一次。
 * - [SnapshotLoad.SourceDirsChanged]：**不删**。表是好的，只是属于另一组源目录；
 *   用户可能只是临时切走再切回来，下一次扫描收尾会正常覆盖它。
 * - [SnapshotLoad.Absent] / [SnapshotLoad.IoError]：什么都不做。
 */
internal fun MainViewModel.restoreModListSnapshot() {
    viewModelScope.launch {
        val store = snapshotStore()
        val sources = _modSourceDirs.value
        val restored = withContext(Dispatchers.IO) {
            if (store == null) return@withContext emptyList()
            when (val loaded = store.loadAndMigrate(sources.map { it.toString() })) {
                is SnapshotLoad.Loaded -> {
                    if (loaded.droppedEntries > 0) {
                        // 「表读出来了」与「表读出来了但少了几条」是两件事，必须分开可见。
                        // 旧实现的 mapNotNull 把后者静默吞了。
                        Log.w(
                            "MainViewModel",
                            "快照有 ${loaded.droppedEntries} 条结构不完整，已跳过"
                        )
                    }
                    val hidden = loadHidden()
                    val mods = loaded.entries.mapNotNull(::fromSnapshotEntry)
                    if (mods.isEmpty()) emptyList()
                    else applyInstallState(mods.filterNot { it.uri.toString() in hidden })
                }
                is SnapshotLoad.StaleVersion -> {
                    Log.i(
                        "MainViewModel",
                        "快照版本 ${loaded.version} 不是 ${ModSnapshotStore.SCHEMA_VERSION}，丢弃重建"
                    )
                    store.discard()
                    emptyList()
                }
                is SnapshotLoad.Corrupt -> {
                    Log.w("MainViewModel", "冷启动快照损坏（${loaded.reason}），丢弃重建", null)
                    store.discard()
                    emptyList()
                }
                is SnapshotLoad.SourceDirsChanged -> {
                    Log.i("MainViewModel", "快照属于另一组源目录，本次不用（不删）")
                    emptyList()
                }
                is SnapshotLoad.Absent -> emptyList()
                is SnapshotLoad.IoError -> {
                    Log.w("MainViewModel", "冷启动快照读取失败，按没有快照处理", null)
                    emptyList()
                }
            }
        }
        // 扫描已经出过结果时不许覆盖：那份才是真的（见 scanSettled）。
        // 没有源目录时也不灌：那种情况下列表本就该是空的（欢迎页 / 授权被撤销），
        // 快照只会显出一批再也扫不到、也点不动的幽灵条目
        if (restored.isNotEmpty() && !scanSettled && _modsList.value.isEmpty() &&
            sources.isNotEmpty() && sources == _modSourceDirs.value
        ) {
            _modsList.value = restored
        }
    }
}

/**
 * 核对并修复安装记录：只读拷出游戏 __data、按冻结 SHA 补账，不重新安装。
 */
internal fun MainViewModel.reconcilePendingInstallsImpl() {
    installScope.launch { performReconciliation(silentWhenSettled = false) }
}

internal fun MainViewModel.launchAutomaticReconciliation() {
    installScope.launch { performReconciliation(silentWhenSettled = true) }
}

internal suspend fun MainViewModel.reconcileBeforeInstall() {
    if (hasPendingReconciliation() && ShizukuManager.isAvailable()) {
        performReconciliation(silentWhenSettled = true)
    }
}

internal suspend fun MainViewModel.hasPendingReconciliation() : Boolean = withContext(Dispatchers.IO) {
    installedModRepository.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation
}

internal suspend fun MainViewModel.performReconciliation(silentWhenSettled: Boolean) {
    // An install must wait for an automatic recovery already triggered by Shizuku.
    // A duplicate manual request can return without starting another observation.
    if (silentWhenSettled) reconciliationMutex.lock()
    else if (!reconciliationMutex.tryLock()) return
    try {
        if (silentWhenSettled && !hasPendingReconciliation()) return
        markBundleCleanStatesDirty()
        val connection = ShizukuManager.acquireConnection()
        val unreadableTargets = AtomicInteger(0)
        val confirmedUntouchedTargets = AtomicInteger(0)
        var settledMessage: String? = null
        try {
            val result = withContext(Dispatchers.IO) {
                try {
                    val recovered = installedModRepository.recoverContent { targets ->
                        val cache = appContext.externalCacheDir ?: appContext.cacheDir
                        val root = Files.createTempDirectory(cache.toPath(), "recovery-obs-").toFile()
                        try {
                            targets.map { observeRecoveryTarget(root, it, unreadableTargets, confirmedUntouchedTargets) }
                        } finally {
                            runCatching { root.deleteRecursively() }
                        }
                    }
                    if (recovered is RecoveryApplyResult.NotApplied && unreadableTargets.get() == 0 &&
                        confirmedUntouchedTargets.get() > 0 &&
                        installedModRepository.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation
                    ) {
                        // Matching targets have already been saved by recoverContent.
                        val clearErr = installedModRepository.discardPendingJournal()
                        if (clearErr != null) return@withContext RecoveryApplyResult.NotApplied(clearErr)
                        settledMessage = "核对完成：已按游戏目录实际内容同步记录（其中 ${confirmedUntouchedTargets.get()} 个目标未写入游戏目录，已自动清理中断记录）。"
                    }
                    recovered
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    RecoveryApplyResult.NotApplied(OperationError(
                        OperationErrorKind.IO, "核对失败：${failure.message.orEmpty()}"
                    ))
                }
            }
            withContext(Dispatchers.Main) {
                refreshRecoveryStateAfterResolution()
                runCatching { refreshInstallStates() }
                val settled = settledMessage != null || result is RecoveryApplyResult.Applied
                _ledgerResetNotice.value = if (silentWhenSettled && settled &&
                    _recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.Consistent
                ) null else settledMessage ?: when (result) {
                    is RecoveryApplyResult.Applied -> "核对完成：已按游戏文件内容同步装入记录。"
                    is RecoveryApplyResult.NotApplied -> result.error.message +
                        "\n\n请确认 Shizuku 已启动并授权后重试。若决定放弃核对，可手动选择「忽略并清除记录」。"
                }
            }
        } finally {
            markBundleCleanStatesDirty()
            ShizukuManager.releaseConnection(connection)
        }
    } finally {
        reconciliationMutex.unlock()
    }
}

internal suspend fun MainViewModel.observeRecoveryTarget(
    root: File,
    ref: com.bd2toolsbox.data.repository.RecoveryTargetRef,
    unreadableTargets: AtomicInteger,
    confirmedUntouchedTargets: AtomicInteger,
) : TargetObservation {
    val target = ref.target
    fun failed(reason: String) = TargetObservation.ReadFailed(ref.operationId, target.bundleName, target.hashDir, reason)
    return try {
        val copy = RecoveryObservationLayout.destFile(root, ref.operationId, target.bundleName, target.hashDir)
        copy.parentFile?.mkdirs()
        if (ShizukuManager.copyGameDataForRecovery(target.bundleName, target.hashDir, copy.absolutePath)) {
            val obs = TargetObservations.observeFile(ref.operationId, target.bundleName, target.hashDir, copy)
            when (obs) {
                is TargetObservation.Observed -> {
                    val expectedSha = target.recoveryFacts?.expectedContentSha256
                    if (expectedSha != null && obs.actualSha256 != expectedSha) confirmedUntouchedTargets.incrementAndGet()
                }
                is TargetObservation.ReadFailed -> unreadableTargets.incrementAndGet()
            }
            obs
        } else {
            val stats = if (ShizukuManager.isAvailable()) ShizukuManager.statGameBundles(listOf(target.bundleName)) else null
            if (stats != null) {
                val actualHash = stats[target.bundleName]?.first
                if (actualHash == null || (!target.hashDir.isNullOrBlank() && actualHash != target.hashDir)) {
                    confirmedUntouchedTargets.incrementAndGet()
                    return failed("目标资源包在游戏目录中不存在")
                }
            }
            unreadableTargets.incrementAndGet()
            failed("无法读取游戏文件")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        unreadableTargets.incrementAndGet()
        failed(failure.message ?: "读取游戏文件失败")
    }
}

/** 用户显式选择忽略上次未收尾的中断日志并解除装入限制。 */
internal fun MainViewModel.discardPendingRecoveryImpl() {
    viewModelScope.launch(Dispatchers.IO) {
        val err = installedModRepository.discardPendingJournal()
        withContext(Dispatchers.Main) {
            if (err == null) {
                markBundleCleanStatesDirty()
                refreshRecoveryStateAfterResolution()
                runCatching { refreshInstallStates() }
                _ledgerResetNotice.value = "已清除上次未完成的中断记录，现在可以正常装入。"
            } else {
                _ledgerResetNotice.value = err.message
            }
        }
    }
}

internal fun MainViewModel.refreshRecoveryStateAfterResolution() {
    _recoveryVerdict.value = runCatching { installedModRepository.checkRecovery() }
        .getOrElse {
            OperationJournalStore.RecoveryVerdict.Unknown(
                OperationError(OperationErrorKind.IO, "无法读取装入恢复状态：${it.message.orEmpty()}")
            )
        }
    _recoveryDispositions.value = runCatching { OperationRecovery(installedModRepository).classify() }
        .getOrDefault(emptyList())
}
