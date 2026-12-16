package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.storage.CatalogAnchor
import com.bd2toolsbox.core.storage.CatalogSeedInstaller
import com.bd2toolsbox.core.storage.PristineVerifier
import com.bd2toolsbox.core.storage.Verdict
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.BundleNameResolver
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.UNITYFS_MAGIC

/** 不重新扫描 mod 目录，只按最新的检测结果刷新状态徽章。 */
internal fun MainViewModel.refreshInstallStates() {
    _modsList.value = applyInstallState(_modsList.value)
    refreshPcExclusiveActiveCount()
}

internal fun MainViewModel.bundleCleanVersion() = synchronized(bundleCleanLock) {
    BundleCleanVersion(_selectedQuality.value, bundleQualityGeneration, bundleCleanGeneration)
}

internal fun MainViewModel.markBundleCleanStatesDirty() {
    synchronized(bundleCleanLock) {
        bundleCleanGeneration++
        pcExclusiveCleanStatesDirty = true
    }
}

internal fun MainViewModel.bundleCleanSnapshot() = synchronized(bundleCleanLock) {
    BundleCleanSnapshot(bundleCleanStates, gameBundleHashes, catalogBundleMeta, sizes = gameBundleSizes)
}

/** 正在还原的 bundle 名。装入游戏成功后据它清掉对应记账。 */

/**
 * 刷新干净检测。
 *
 * 把 catalog 的权威值（每个 bundle 的原版字节数 + 内容哈希）与游戏目录的实际值
 * （hash 目录名 + __data 大小）比对。这是客观判定，不依赖 app 自己的记账，因此
 * 也能发现旧版工具或手动装入造成的改动。
 *
 * 重打包产物沿用原版的路径结构，所以目录名对 mod 版和原版是一样的 —— 只有大小
 * 能区分两者，这也是当初给 listBundleDirectory 加 size 字段的原因。
 */
internal suspend fun MainViewModel.refreshBundleCleanStates() : Map<String, BundleCleanState> = withContext(Dispatchers.IO) {
    CatalogSeedInstaller.ensureSeeded(appContext)
    bundleCleanScan.withLock {
        var version: BundleCleanVersion
        var snapshot: BundleCleanSnapshot
        do {
            version = bundleCleanVersion()
            val local = ShizukuManager.listGameBundles()

            // 画质自检 + 取元数据：先按当前档位取，对不上时换另一档比对比对。
            // Shizuku 没开也要取 —— 扫描期校验（异常 mod 判定）依赖这张表。
            var metaHint: String? = null
            val progress: (String) -> Unit = { msg ->
                Log.d("MainViewModel", "bundleMeta: $msg")
                if (msg.contains("失败")) metaHint = msg
            }
            val meta = if (local != null) {
                detectQualityAndFetchMeta(appContext, local, version.quality, onProgress = progress) { other ->
                    synchronized(bundleCleanLock) {
                        if (version == bundleCleanVersion()) {
                            setSelectedQuality(other)
                            version = bundleCleanVersion()
                        }
                    }
                }
            } else {
                modEngine.getBundleMeta(appContext.filesDir.absolutePath, version.quality, progress)
            }
            val otherMeta = fetchOtherTierMeta(appContext, version.quality, meta)
            snapshot = populateBundleCleanStates(version, local, meta, metaHint, updateOtherTier = true, otherMeta = otherMeta)
        } while (version != bundleCleanVersion())
        snapshot.states
    }
}

internal suspend fun MainViewModel.statPcExclusiveBundles(
    targets: List<PcExclusiveTarget>,
    version: BundleCleanVersion,
    force: Boolean = false,
) : BundleCleanSnapshot {
    if (!force) synchronized(bundleCleanLock) {
        if (version == bundleCleanVersion()) {
            val cached = cachedPcExclusiveCleanStates
            if (cached?.version == version && cached.targets == targets &&
                (cached.snapshot.states.isNotEmpty() || !ShizukuManager.isRunning())
            ) {
                return cached.snapshot
            }
            if (!pcExclusiveCleanStatesDirty && (bundleCleanStates.isNotEmpty() || !ShizukuManager.isRunning()) &&
                targets.all { catalogBundleMeta?.get(it.bundleName) == (it.sizeBytes to it.bundleHash) }
            ) {
                return bundleCleanSnapshot()
            }
        }
    }

    // Keep the targeted result separate from the full scan used by install/uninstall.
    val anchors = targets.associate { it.bundleName to (it.sizeBytes to it.bundleHash) }
    val local = try {
        when {
            GameFileAccess.get().isAvailable() -> ShizukuManager.statGameBundles(targets.map { it.bundleName })
            ShizukuManager.isRunning() -> ShizukuManager.listGameBundles()
            else -> null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w("MainViewModel", "无法读取 PC 独占资源的本地状态", e)
        null
    }
    val snapshot = BundleCleanSnapshot(
        states = if (local != null) {
            val activeInstalledTargets = installedModRepository.load().values
                .flatMapTo(HashSet()) { LocalizedBundleSiblings.groupOrSelf(it.snapshotTargetHash) }
            classifyBundleListings(local, anchors, activeInstalledTargets)
        } else emptyMap(),
        hashes = local?.mapValues { it.value.first }.orEmpty(),
        meta = anchors,
        sizes = local?.mapValues { it.value.second }.orEmpty(),
    )
    currentCoroutineContext().ensureActive()
    synchronized(bundleCleanLock) {
        if (version == bundleCleanVersion()) {
            cachedPcExclusiveCleanStates = PcExclusiveCleanCache(version, targets, snapshot)
        }
    }
    return snapshot
}

internal suspend fun MainViewModel.populateBundleCleanStates(
    version: BundleCleanVersion,
    local: Map<String, Pair<String, Long>>?,
    metaResult: Pair<Map<String, Pair<Long, String>>, Boolean>?,
    metaHint: String?,
    updateOtherTier: Boolean = false,
    otherMeta: Map<String, Pair<Long, String>>? = null,
) : BundleCleanSnapshot {
    val meta = metaResult?.first
    val degraded = metaResult?.second == true
    if (degraded) {
        Log.i("MainViewModel", "bundle 元数据来自磁盘缓存（离线降级），判定结果可能基于旧版 catalog")
    }

    // 空表和「检测失败」必须分开：拿不到实际值就不做判断，而非假定干净。
    val states = if (local != null && meta != null) {
        val activeInstalledTargets = installedModRepository.load().values
            .flatMapTo(HashSet()) { LocalizedBundleSiblings.groupOrSelf(it.snapshotTargetHash) }
        classifyBundleListings(local, meta, activeInstalledTargets)
    } else emptyMap()
    val error = when {
        local == null -> "无法读取游戏目录。请确认 Shizuku 正在运行，然后在设置里点「重新检测 Shizuku」。"
        meta == null -> "无法获取官方资源清单，请检查网络后重试。"
        else -> null
    }
    val snapshot = BundleCleanSnapshot(
        states = states,
        hashes = local?.mapValues { it.value.first }.orEmpty(),
        meta = meta,
        sizes = local?.mapValues { it.value.second }.orEmpty(),
    )
    currentCoroutineContext().ensureActive()
    synchronized(bundleCleanLock) {
        if (version != bundleCleanVersion()) return snapshot
        if (updateOtherTier || catalogBundleMetaQuality != version.quality || catalogBundleMeta !== meta) {
            otherTierBundleMeta = otherMeta
        }
        catalogBundleMeta = meta
        catalogBundleMetaQuality = version.quality
        catalogMetaDegraded = degraded
        bundleCleanStates = states
        gameBundleHashes = snapshot.hashes
        gameBundleSizes = snapshot.sizes
        cleanScanError = error
        cleanScanDetail = if (local != null && meta == null) {
            "判断哪些资源被改过，要先从官方 CDN（cdn.bd2.pmang.cloud）" +
                "取到一份资源清单（catalog），这一步没成功。" + (metaHint?.let { "\n\n$it" } ?: "")
        } else null
        // An unavailable game directory can settle to ledger-only while Shizuku is offline.
        pcExclusiveCleanStatesDirty = local != null && meta == null
        if (local != null && meta != null) cachedPcExclusiveCleanStates = null
    }
    return snapshot
}

internal fun MainViewModel.classifyBundleListings(
    local: Map<String, Pair<String, Long>>,
    meta: Map<String, Pair<Long, String>>,
    activeInstalledTargets: Set<String> = emptySet(),
) : Map<String, BundleCleanState> {
    val states = HashMap<String, BundleCleanState>(meta.size)
    for ((name, expected) in meta) {
        val (expectedSize, expectedHash) = expected
        val actual = local[name]
        if (actual == null) {
            states[name] = BundleCleanState.ABSENT
            continue
        }
        // T09：判定收进 PristineVerifier.classifyListing —— 纯函数、可单测。
        //
        // 它**不再**拿「游戏目录里那份的大小 == 我们自己备份的大小」当原版判据
        // （旧实现在这里有一分支正是如此）。那条判据是循环自证：备份是我们自己
        // 存下来的，来源无从查证。现在备份要能当基准，必须带 sidecar 且其来源
        // 属于 BYTE_ANCHORED（从官方 CDN 下载、或由它确定性派生）——
        // 旧备份没有 sidecar，一律落 UNKNOWN，不会被当成原版。
        //
        // 注意这一层**只看得到 (目录名, 尺寸)** —— 游戏目录的字节这个 app 读不到
        // （在别的应用的 data 下，要 Shizuku 才读得了），所以扫描层能做到的上限
        // 就是「锚点一致」级。真正的字节级判定在使用点（tryUseLocalBundle /
        // tryUseBackup），那里读得到字节，走的是 classify() 的摘要比对。
        val catalogAnchor = CatalogAnchor(expectedHashDir = expectedHash, size = expectedSize)
        val hashDir = actual.first
        // A modded bundle can be the same size as a recompressed restore product.
        val backupBaseline = if (name in activeInstalledTargets) null
            else backupRepository.byteAnchoredBaseline(name, hashDir)
        states[name] = verifier.classifyListing(
            hashDir = hashDir,
            size = actual.second,
            catalog = catalogAnchor,
            backup = backupBaseline,
        ).toBundleCleanState()
    }
    Log.d("MainViewModel", "干净检测: ${states.size} 个 bundle，" +
            "其中被修改 ${states.count { it.value == BundleCleanState.MODIFIED }} 个")
    return states
}

/**
 * `PristineVerifier` 的 [Verdict] → UI 用的 [BundleCleanState]。
 *
 * 两个枚举**逐字对齐**（见 `PristineVerifier.kt` 的 Verdict 注释），所以这里是
 * 一次没做任何转换的直接映射 —— 保留成显式函数而不是 `valueOf`，是为了让
 * 「将来某一边加了取值」在编译期就红，而不是运行期抛。
 */
internal fun Verdict.toBundleCleanState() : BundleCleanState = when (this) {
    Verdict.PRISTINE -> BundleCleanState.PRISTINE
    Verdict.MODIFIED -> BundleCleanState.MODIFIED
    Verdict.VERSION_MISMATCH -> BundleCleanState.VERSION_MISMATCH
    Verdict.ABSENT -> BundleCleanState.ABSENT
    Verdict.UNKNOWN -> BundleCleanState.UNKNOWN
}

/**
 * 按游戏目录里实际存在的内容哈希推断资源档位，返回该用的 bundle 元数据。
 *
 * 游戏 Shared/<bundle>/<hash>/ 的 hash 来自游戏自己下载时用的那份 catalog
 * （HD / SD 各一份）。优先比对两档哈希不同的资源：先比原版大小和哈希均匹配
 * 的数量，再比仅哈希匹配的数量。推断出与设置不同的档位就顺手切换，避免
 * 干净检测和原版下载使用错误的资源清单。
 *
 * 游戏比 catalog 旧（更新后没进过游戏）时两档都对不上，保持现状 ——
 * 那种情况有「游戏资源需要更新」的提醒兜底。另一档的 catalog 只在真的
 * 需要判别时才下载（约 60MB，之后磁盘缓存复用）。
 */
internal suspend fun MainViewModel.detectQualityAndFetchMeta(
    context: Context,
    local: Map<String, Pair<String, Long>>,
    selected: String,
    onProgress: (String) -> Unit,
    onQualityDetected: (String) -> Unit,
) : Pair<Map<String, Pair<Long, String>>, Boolean>? {
    val selectedResult = modEngine.getBundleMeta(context.filesDir.absolutePath, selected, onProgress)
        ?: return null
    if (local.isEmpty()) return selectedResult
    val selectedMeta = selectedResult.first
    val commonWithSelected = local.keys intersect selectedMeta.keys
    if (commonWithSelected.isNotEmpty() &&
        commonWithSelected.all { name -> local[name]?.first == selectedMeta[name]?.second }
    ) {
        return selectedResult
    }

    val other = if (selected == "HD") "SD" else "HD"
    val otherResult = runCatching { modEngine.getBundleMeta(context.filesDir.absolutePath, other) { } }
        .onFailure { if (it is CancellationException) throw it }
        .getOrNull() ?: return selectedResult
    if (selectedResult.second || otherResult.second) return selectedResult

    val otherMeta = otherResult.first
    val discriminating = local.keys.filter { name ->
        val s = selectedMeta[name]
        val o = otherMeta[name]
        s != null && o != null && s.second != o.second
    }
    val pool = discriminating.ifEmpty { local.keys.filter { it in selectedMeta || it in otherMeta } }
    fun pristineCount(meta: Map<String, Pair<Long, String>>) = pool.count { name ->
        val expected = meta[name]
        val actual = local[name]
        expected != null && actual != null && actual.first == expected.second && actual.second == expected.first
    }
    fun hashCount(meta: Map<String, Pair<Long, String>>) = pool.count { name ->
        val expected = meta[name]
        expected != null && local[name]?.first == expected.second
    }
    val selectedPristine = pristineCount(selectedMeta)
    val otherPristine = pristineCount(otherMeta)
    if (otherPristine > selectedPristine ||
        (otherPristine == selectedPristine && hashCount(otherMeta) > hashCount(selectedMeta))
    ) {
        Log.i("MainViewModel", "画质自检：游戏资源是 $other（原设置 $selected），已自动切换")
        onQualityDetected(other)
        return otherResult
    }
    return selectedResult
}

/**
 * 取另一档画质（HD ↔ SD）的 bundle 元数据，只用于分辨「版本轮换」与「画质错配」。
 *
 * 只在当前档拿到**新鲜**表时才取：当前档是降级表（离线磁盘缓存）或压根没取到时，
 * 判断依据本身就不可信，没必要再花一次请求；另一档同样要求非降级 —— 两张旧表
 * 互相印证出的还是旧结论，反而可能把版本轮换的产物误判成画质错配。
 *
 * 取不到（离线 / 请求失败 / 只有降级缓存）就返回 null，由 validateMods 走保守分支：
 * hash 不符的一律按 STALE 拦住，不让「改到当前档哈希」发生在看不清画质的时候。
 * 不重试、不抛 —— 扫描链不能因为它挂掉。
 *
 * **阻塞调用（会走 python 取表），调用方必须已经在 IO 线程上。**
 */
internal fun MainViewModel.fetchOtherTierMeta(
    context: Context,
    quality: String,
    currentResult: Pair<Map<String, Pair<Long, String>>, Boolean>?
) : Map<String, Pair<Long, String>>? {
    if (currentResult == null || currentResult.second) return null
    val other = if (quality == "HD") "SD" else "HD"
    return try {
        val result = modEngine.getBundleMeta(context.filesDir.absolutePath, other) { }
        if (result == null || result.second) {
            Log.i("MainViewModel",
                "另一档（$other）catalog 本次不可用：hash 不符的产物分不出画质错配，一律保守拦住")
            null
        } else {
            result.first
        }
    } catch (e: Exception) {
        Log.w("MainViewModel", "取另一档（$other）catalog 失败", e)
        null
    }
}

/**
 * 对整份 mod 列表跑四道检查（截断名 / 文件头 / catalog 查表 / 结构非法），
 * 给确定无效的条目标上 [ModDefect]。
 *
 * 每次扫描都全量重算，缓存命中的条目也不例外 —— 游戏更新、画质切换后 catalog
 * 变了，这一遍就是「复查」：判出缺陷的进异常区，切回有效画质/版本的自动回正常区。
 * 顺带把「角色表刷新失败、游戏却已更新」时缓存里存活的过期 targetHash 也
 * 查了出来 —— 以前这种要拖到转换下载那一步才报错。
 *
 * **「hash 对不上」分三种，别混在一起**（实测：游戏更新后所有 bundle 的内容哈希
 * 都轮换，但 hex 目录名与内容逐字节不变；而同代 HD/SD 两档有 1412 个 hex 同名
 * 不同哈希）：
 *  · hex 名还在当前档、内层 hash 只是落后于版本 → 填
 *    [ModInfo.outdatedCurrentHash]，**不算缺陷**，进「待更新」区，改名即治愈；
 *  · hash 目录名对得上**另一档**画质 → [ModDefect.QUALITY_MISMATCH]，进异常区
 *    （改了等于把另一档画质的内容装进本档，游戏照读不误）；
 *  · hex 名压根不在 catalog（非标打包 / 已下架）→ STALE，真死，留在异常区。
 *
 * 判定优先级：当前档命中（正常）→ 降级表（只报不改）→ 另一档命中（画质错配）
 * → 另一档表缺失（分不清，保守拦住）→ hex 不在本档表（真死）→ 待更新。
 * 画质判定**必须排在「hex 不在表」之前**：另一档独有的 bundle 在本档表里查不到，
 * 顺序反了会被误判成「已从当前游戏移除」。
 *
 * 离线（[catalogBundleMeta] 为 null）只跳过查表那一道，其余三道是纯本地检查
 * 照跑；本该查表却没查成的条目数进 [unverifiedModCount]（顶栏无信号标识）。
 * 降级表（离线磁盘缓存）与「另一档没取到」这两种看不清的情形都不填「待更新」，
 * 且都计入未校验 —— 顶栏「无信号」点按的重试会把两张表一起重取，正是这两条
 * 的正解（见 [otherTierBundleMeta]）。
 */
internal fun MainViewModel.validateMods(context: Context, mods: List<ModInfo>) : List<ModInfo> {
    val meta = catalogBundleMeta
    // 降级表（离线磁盘缓存）：查表判定照做 —— 截断/损坏/需拆分与网络无关，
    // STALE 判定也比不判强。但降级表的「过期」可能是假阳性（缓存表是旧版、
    // 游戏刚更新），所以查过降级表的条目全部计入未验证，亮标识提醒。
    val degraded = catalogMetaDegraded
    val nameResolver = BundleNameResolver(context)
    var unverified = 0
    val out = mods.map { mod ->
        // 非空 = 「待更新」：hex 目标还在 catalog 里，只是内层 hash 目录名落后了。
        // 不是缺陷，进 Mods 列表的「待更新」区，改名即可治愈（见 updateOutdatedMod）。
        var outdated: String? = null
        val defect = when (mod.kind) {
            ModKind.CONVERTED_BUNDLE -> {
                val bundleName = mod.targetHash.orEmpty()
                when {
                    // ① 目录名残缺：路径对不上，装了也不生效
                    nameResolver.looksTruncated(bundleName) -> ModDefect.TRUNCATED
                    // ④ 文件头：半截/损坏的 __data 游戏照常加载 → 特定界面崩
                    checkUnityFsHeader(context, mod) == false -> ModDefect.CORRUPT
                    // ②③ 查表：先看 hex 名还在不在当前画质 catalog，再看内层 hash
                    meta != null -> {
                        val expected = meta[bundleName]
                        // 另一档画质下同一个 hex 的哈希：用来分辨版本轮换与画质错配
                        val otherHash = otherTierBundleMeta?.get(bundleName)?.second
                        when {
                            // 当前档命中 = 正常。这一条必须排在降级判断之前：降级表
                            // 也可能「通过」，那种情况按老规矩算正常但计未校验，
                            // 不能因为表旧就把好 mod 判成缺陷。
                            expected != null && expected.second == mod.convertedHashDir -> {
                                if (degraded) unverified++
                                null
                            }
                            // 降级表（离线磁盘缓存）：哈希可能整个是旧版的，拿它当
                            // 改名目标可能把好 mod 改坏 —— 只报不改，计未校验提醒
                            degraded -> {
                                unverified++
                                ModDefect.STALE
                            }
                            // 画质错配：本档哈希对不上，但对得上**另一档** —— 这个产物
                            // 本来就是按另一档转的。绝不能按待更新去改名：那是把另一档
                            // 画质（贴图尺寸都不对）的内容塞进本档哈希位，游戏照读不误，
                            // 静默装错画质比装不上更糟。**排在死目标判定之前**：
                            // 另一档独有的 bundle 在本档表里查不到，不先看另一档就会被
                            // 误判成「已从当前游戏移除」。
                            mod.convertedHashDir != null && otherHash == mod.convertedHashDir ->
                                ModDefect.QUALITY_MISMATCH
                            // 另一档的表没取到 → 分不清是版本轮换还是画质错配，
                            // 宁可不改。计未校验：顶栏「无信号」亮起来，点它重试正好
                            // 会把另一档也重取一遍，这条就能落到确定答案上。
                            otherTierBundleMeta == null -> {
                                unverified++
                                ModDefect.STALE
                            }
                            // hex 名不在本档表里、也不在另一档 = 这一档清单里确实
                            // 没有它（下架/移除）—— 无从更新，是死目标，留在异常区
                            expected == null -> ModDefect.STALE
                            // hash 目录名落后：内容与 hex 名都没变，改名即治愈。
                            // 不算缺陷 —— 它没有装不进去的问题，只是名字旧了。
                            else -> {
                                outdated = expected.second
                                null
                            }
                        }
                    }
                    // 本地两道过了，但离线没表可查
                    else -> { unverified++; null }
                }
            }
            ModKind.PC_SOURCE -> when {
                mod.sourceDefect != null -> mod.sourceDefect
                mod.defect?.isSourceContentDefect == true -> mod.defect
                // ⑤ 结构非法：一个文件夹混入了多个 bundle 的文件
                mod.resolutionState == ResolutionState.INVALID -> ModDefect.INVALID
                // ②③ 查表：已解析出目标 bundle 的，确认它还在当前 catalog 里
                mod.targetHash != null && (mod.resolutionState == ResolutionState.KNOWN ||
                        mod.resolutionState == ResolutionState.MISC) -> {
                    if (meta == null) { unverified++; null }
                    else {
                        if (degraded) unverified++         // 降级表的判定同样不算真验证
                        if (!meta.containsKey(mod.targetHash)) ModDefect.STALE
                        else null
                    }
                }
                // 没解析出目标（UNKNOWN）→ 「未识别」区，不判异常
                else -> null
            }
        }
        // 「待更新」只属于已转换产物：PC 源没有 hash 目录可改
        if (mod.kind != ModKind.CONVERTED_BUNDLE) outdated = null
        if (defect == mod.defect && outdated == mod.outdatedCurrentHash) mod
        else mod.copy(defect = defect, outdatedCurrentHash = outdated)
    }
    _unverifiedModCount.value = unverified
    val defective = out.count { it.defect != null }
    if (defective > 0 || unverified > 0) {
        Log.i("MainViewModel", "扫描期校验：异常 $defective 个，未校验 $unverified 个")
    }
    return out
}

/**
 * 读产物 __data 的文件头判损坏：魔数必须是 UnityFS，且头部声明的 bundle 总长度
 * 不得超过实际字节数（写了一半的文件：声明长度 > 实际长度）。
 *
 * 返回 true=完好 / false=损坏 / **null=读不出来不判**（SAF 开流失败、大小缺失、
 * 头部声明区没读全）。只把「确定坏」的判成 false —— 把好 mod 误标成损坏，
 * 用户会照着提示去删好文件。
 */
internal fun MainViewModel.checkUnityFsHeader(context: Context, mod: ModInfo) : Boolean? {
    val dataUri = mod.convertedDataUri ?: return null
    val actualSize = mod.convertedDataSize
    return try {
        context.contentResolver.openInputStream(Uri.parse(dataUri))?.use { ins ->
            val head = ByteArray(128)
            var len = 0
            while (len < head.size) {
                val r = ins.read(head, len, head.size - len)
                if (r < 0) break
                len += r
            }
            if (len < 16 || !head.copyOfRange(0, 8).contentEquals(UNITYFS_MAGIC)) {
                return@use false
            }
            // 头部布局：魔数(8) + 格式版本 int32 大端 + 两条 null 结尾字符串
            // + bundle 总长度 int64 大端
            var p = 12
            repeat(2) {
                while (p < len && head[p].toInt() != 0) p++
                p++
            }
            if (p + 8 > len) return@use null
            var declared = 0L
            for (i in 0 until 8) declared = (declared shl 8) or (head[p + i].toLong() and 0xFF)
            when {
                actualSize <= 0L -> null            // SAF 没报大小，比不了，不判
                // 只拒「声明长度超过实际字节数」= 确定的截断。反方向（声明 < 实际）
                // 实测存在于外部 repacker 的产物里、且游戏照常加载 —— 那种不判坏，
                // 否则用户会照着提示删掉能用的好 mod
                declared > actualSize -> false
                else -> true
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }
}

/**
 * 顶栏「无信号」标识的点按动作：重新联网取一次 catalog 元数据，对当前列表重跑校验。
 *
 * 不重扫源目录 —— 文件没变，变的只是「这次有没有表可查」：把离线时跳过的
 * 过期检查补上。取到表后未验证数归零，标识自然消失；仍然取不到就维持现状。
 */
internal fun MainViewModel.retryCatalogValidationImpl() {
    val context = appContext ?: return
    viewModelScope.launch(Dispatchers.IO) {
        try {
            bundleCleanScan.withLock {
                val version = bundleCleanVersion()
                val result = modEngine.getBundleMeta(context.filesDir.absolutePath, version.quality) { }
                    ?: return@launch
                // 与这张表成对更新：判画质错配要看另一档（见 otherTierBundleMeta）。
                val other = fetchOtherTierMeta(context, version.quality, result)
                synchronized(bundleCleanLock) {
                    if (version.qualityGeneration != bundleQualityGeneration) return@launch
                    markBundleCleanStatesDirty()
                    catalogBundleMeta = result.first
                    catalogBundleMetaQuality = version.quality
                    catalogMetaDegraded = result.second
                    otherTierBundleMeta = other
                }
            }
            val revalidated = applyInstallState(validateMods(context, _modsList.value))
            // 与扫描同一条回写路径，墓碑也要一起套用：不然「重试」这几秒里被乐观删掉的
            // 条目会被这一遍整表回写复活（它的文件同样还在磁盘上）
            val visible = revalidated.filterNot { deletingModUris.contains(it.uri.toString()) }
            // 这一遍可能把原本正常的条目判成异常/待更新（离线时表是旧的、看不出来），
            // 而选中集是上一轮的 —— 不清掉的话，批量转换会把已经失效的产物照单收下。
            val invalid = visible
                .filter { it.defect != null || it.outdatedCurrentHash != null }
                .map { it.uri }
                .toSet()
            withContext(Dispatchers.Main) {
                _modsList.value = visible
                if (invalid.isNotEmpty()) {
                    _selectedMods.value = _selectedMods.value - invalid
                }
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "重新校验失败", e)
        }
    }
}

/**
 * 给每个 mod 标上装入状态：干净检测的客观结果 × 装入记账。
 *
 * 用当前已有的 [bundleCleanStates]，不自己触发检测 —— 刷新时机由调用方掌握
 * （扫描后、装入后各刷一次，避免同一次操作里重复遍历游戏目录）。
 *
 * 记账里有 + bundle 已被修改 → 生效中
 * 记账里有 + bundle 是干净原版/版本不符 → 需重新应用（被还原过，或游戏更新了）
 * 记账里没有 + bundle 已被本 app 其他装入记录修改 → 未装入（避免同包多角色/多套 Mod 误标「被其他工具修改」）
 * 记账里没有且该 bundle 无本 app 任何装入记录 + bundle 已被修改 → 被其他工具修改（装入前会先取回官方原版做基底）
 */
internal fun MainViewModel.applyInstallState(mods: List<ModInfo>) : List<ModInfo> {
    val states = bundleCleanStates
    val records = installedModRepository.load()

    if (states.isEmpty()) {
        // 无法校验：记账里有的标 UNVERIFIED，其余保持未装
        return mods.map { mod ->
            val recorded = records.containsKey(mod.uri.toString())
            mod.copy(installState = if (recorded) ModInstallState.UNVERIFIED
                                    else ModInstallState.NOT_INSTALLED)
        }
    }

    val trackedTargetHashes: Set<String> = records.values
        .flatMapTo(HashSet(records.size)) { LocalizedBundleSiblings.groupOrSelf(it.snapshotTargetHash) }

    return mods.map { mod ->
        val targetHash = mod.targetHash
        val record = records[mod.uri.toString()]
        val recorded = record != null
        val localizedGroup = LocalizedBundleSiblings.groupOf(targetHash)
        val state = if (localizedGroup != null) {
            val recordedOnTarget = record != null &&
                (record.snapshotTargetHash.isBlank() || record.snapshotTargetHash in localizedGroup)
            val presentStates = localizedGroup.mapNotNull { hash ->
                states[hash]?.takeIf { it != BundleCleanState.ABSENT }
            }
            val allPresentModified = presentStates.isNotEmpty() &&
                presentStates.all { it == BundleCleanState.MODIFIED }
            val anyPresentModified = presentStates.any { it == BundleCleanState.MODIFIED }
            val anyPresentUnknown = presentStates.isEmpty() || presentStates.any { it == BundleCleanState.UNKNOWN }
            val modifiedByApp = localizedGroup.any { it in trackedTargetHashes }
            when {
                recordedOnTarget && allPresentModified -> ModInstallState.INSTALLED
                recorded -> ModInstallState.STALE
                anyPresentModified && modifiedByApp -> ModInstallState.NOT_INSTALLED
                anyPresentModified -> ModInstallState.MODIFIED_BY_OTHER
                anyPresentUnknown -> ModInstallState.UNVERIFIED
                else -> ModInstallState.NOT_INSTALLED
            }
        } else {
            val recordedOnTarget = record != null &&
                (record.snapshotTargetHash.isBlank() || record.snapshotTargetHash == targetHash)
            val clean = targetHash?.let { states[it] } ?: BundleCleanState.UNKNOWN
            val modifiedByApp = targetHash != null && targetHash in trackedTargetHashes
            when {
                recordedOnTarget && clean == BundleCleanState.MODIFIED -> ModInstallState.INSTALLED
                recorded -> ModInstallState.STALE
                clean == BundleCleanState.MODIFIED && modifiedByApp -> ModInstallState.NOT_INSTALLED
                clean == BundleCleanState.MODIFIED -> ModInstallState.MODIFIED_BY_OTHER
                clean == BundleCleanState.UNKNOWN -> ModInstallState.UNVERIFIED
                else -> ModInstallState.NOT_INSTALLED
            }
        }
        mod.copy(installState = state)
    }
}

internal fun MainViewModel.bridged_applyInstallState(mods: List<ModInfo>) : List<ModInfo> = applyInstallState(mods)
