package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.model.ModScanProgress
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.python.PythonHotfixManager
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.SafMediaExclusion
import com.bd2toolsbox.core.storage.ModVariantFingerprint
import com.bd2toolsbox.core.storage.VariantAliasStore
import com.bd2toolsbox.core.storage.VariantArtifactCache
import com.bd2toolsbox.core.storage.VariantCacheKeyInput
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.BundleNameResolver
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.LedgerTake
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.utils.SafManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*

internal fun MainViewModel.variantAliasKeyForImpl(mod: ModInfo) : String =
    VariantAliasStore.bindingKey(
        sourceSignature = mod.sourceSignature,
        variantId = mod.variantId ?: ModVariantUri.extractVariantId(mod.uri),
        fallbackUri = mod.uri.toString()
    )

internal fun MainViewModel.resolveVariantAliasImpl(mod: ModInfo, aliases: Map<String, String>) : String? {
    val primaryKey = variantAliasKeyFor(mod)
    return aliases[primaryKey] ?: aliases["uri:${mod.uri}"]
}

internal fun MainViewModel.updateVariantAliasImpl(mod: ModInfo, alias: String?) {
    val key = variantAliasKeyFor(mod)
    var snapshot = variantAliasStore.setAlias(key, alias)
    if (key.startsWith("sig:") && alias.isNullOrBlank()) {
        snapshot = variantAliasStore.setAlias("uri:${mod.uri}", null)
    }
    _variantAliases.value = snapshot.aliases
    _customVariantTags.value = snapshot.customTags
}

internal fun MainViewModel.addCustomVariantTagImpl(tag: String) {
    _customVariantTags.value = variantAliasStore.addCustomTag(tag)
}

internal fun MainViewModel.removeCustomVariantTagImpl(tag: String) {
    _customVariantTags.value = variantAliasStore.removeCustomTag(tag)
}

internal fun MainViewModel.buildVariantCacheInput(
    bundleName: String,
    officialHashDir: String,
    mods: List<ModInfo>
) : VariantCacheKeyInput? {
    if (mods.isEmpty() || mods.any { it.kind != ModKind.PC_SOURCE }) return null
    val engineStamp = currentEngineCacheStamp()
    return VariantCacheKeyInput(
        bundleName = bundleName,
        officialHashDir = officialHashDir,
        quality = selectedQuality.value,
        useAstc = useAstc.value,
        mods = mods.map { mod ->
            ModVariantFingerprint(
                modUri = mod.uri.toString(),
                sourceSignature = mod.sourceSignature.orEmpty(),
                bakedSkin = mod.bakedSpineSkin.orEmpty()
            )
        },
        engineStamp = engineStamp,
    )
}

private fun MainViewModel.currentEngineCacheStamp(): String {
    val filesDir = runCatching { appContext.filesDir }.getOrNull()
    val vc = runCatching {
        val pm = appContext.packageManager ?: return@runCatching 0L
        val pkg = appContext.packageName?.takeIf { it.isNotBlank() } ?: return@runCatching 0L
        PackageInfoCompat.getLongVersionCode(pm.getPackageInfo(pkg, 0))
    }.getOrDefault(0L)
    if (vc > 0L) {
        val rev = if (filesDir != null) PythonHotfixManager.activeRevision(filesDir, vc) else 0
        return "vc$vc:r$rev"
    }
    return filesDir?.let { PythonHotfixManager.activeStamp(it) }.orEmpty()
}

/**
 * 判断某个 PC 形态 Mod 当前是否可直接命中本地 `VariantArtifactCache` 秒切（免 ASTC 重转）。
 */
internal fun MainViewModel.isFastSwitchCachedImpl(mod: ModInfo) : Boolean {
    if (mod.kind != ModKind.PC_SOURCE) return true
    val hash = mod.targetHash?.takeIf { it.isNotBlank() } ?: return false
    val officialHash = originalHashDir(hash) ?: return false
    val plannedJob = buildRepackJobs(listOf(mod)).firstOrNull { it.hashedName == hash } ?: return false
    val input = buildVariantCacheInput(hash, officialHash, plannedJob.modsToInstall) ?: return false
    return variantArtifactCache.hasCached(input)
}

/** 批量计算一组候选形态中已命中秒切缓存的 URI 集合。 */
internal fun MainViewModel.cachedFastSwitchUrisForImpl(mods: List<ModInfo>) : Set<String> {
    if (mods.isEmpty()) return emptySet()
    val out = HashSet<String>()
    for (m in mods) {
        if (m.kind == ModKind.CONVERTED_BUNDLE || isFastSwitchCached(m)) {
            out.add(m.uri.toString())
        }
    }
    return out
}

/**
 * 添加一个 mod 源目录。返回 false 表示这个目录已经被覆盖、列表没有变化。
 *
 * 嵌套目录要处理，但**方向只能是一个**：新目录是某个已记住目录的下级时，什么都不做
 * （它的 mod 本来就已经在列表里了）；反过来新目录是上级时，把它下面那几条收掉。
 * 早先两个方向一起剔，于是「加了 BD2mods/pc_test」会把「BD2mods」顶掉 ——
 * 用户本想再添一个目录，眼前 50 个 mod 反而缩成几个。往小的方向改列表永远是错的。
 */
internal fun MainViewModel.addModSourceDirImpl(context: Context, uri: Uri?) : Boolean {
    if (uri == null) return false
    val grantFlags = SafManager.consumeDirectoryGrant(uri)
    val incoming = SafManager.treeIdentity(uri) ?: return false
    val existing = _modSourceDirs.value
    val coveredBy = existing.firstOrNull { old ->
        SafManager.treeIdentity(old)?.contains(incoming) == true
    }
    try {
        if ((coveredBy == null || coveredBy == uri) && grantFlags != 0) {
            context.contentResolver.takePersistableUriPermission(uri, grantFlags)
        }
    } catch (e: Exception) {
        Log.w("MainViewModel", "目录未能取得持久权限: $uri", e)
    }

    if (coveredBy != null) {
        Log.d("MainViewModel", "目录已被覆盖，不重复添加: $uri（已有 $coveredBy）")
        rescanAllModSources()
        return false
    }

    val kept = existing.filterNot { old -> SafManager.treeIdentity(old)?.let(incoming::contains) == true }
    _modSourceDirs.value = kept + uri
    persistModSourceDirs()
    rescanAllModSources()

    // T62：给这个 MOD 专用目录放一个 `.nomedia`，否则解出来的贴图会进系统相册。
    // 这是 SAF（content URI）路径 —— 以前只实现了普通目录（java.io.File）那一半，
    // 用户通过目录选择器加的 MOD 目录**从来没有**被保护过。
    // 混合用途根默认拒绝（往 BD2mods 这种根上放标记会连带影响别的东西）。
    val exclusion = SafMediaExclusion.ensureMarker(context, uri)
    SafMediaExclusion.message(exclusion)?.let { message ->
        Log.w("MainViewModel", "媒体隔离：$message")
        _mediaExclusionNotice.value = message
    }
    return true
}

internal fun MainViewModel.clearMediaExclusionNoticeImpl() {
    _mediaExclusionNotice.value = null
}

/** 移除一个目录，并把它的持久权限一并放掉（不然会一直占着配额）。 */
internal fun MainViewModel.removeModSourceDirImpl(uri: Uri) {
    _modSourceDirs.value = _modSourceDirs.value.filterNot { it == uri }
    persistModSourceDirs()
    val flags = if (uri == _wallpaperUri.value) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else SafManager.ACCESS_FLAGS
    releasePersistedPermission(uri, flags)
    if (_modSourceDirs.value.isEmpty()) {
        _modsList.value = emptyList()
        _selectedMods.value = emptySet()
        _stateFilter.value = null
        // 一个目录都不剩：快照里的条目再也扫不到了，留着只会在下次冷启动显出一批
        // 点不动的幽灵行
        clearModListSnapshot()
    } else {
        rescanAllModSources()
    }
}

internal fun MainViewModel.releasePersistedPermission(uri: Uri, modes: Int) {
    try {
        val resolver = appContext.contentResolver
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        val read = if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
        val write = if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        val grantedModes = (read or write) and modes
        if (grantedModes != 0) resolver.releasePersistableUriPermission(uri, grantedModes)
    } catch (failure: Exception) {
        Log.w("MainViewModel", "释放文件权限失败: $uri", failure)
    }
}

internal fun MainViewModel.persistModSourceDirs() {
    // 换行分隔而不是 JSON：URI 规范要求换行必须转义，所以它绝不会出现在值里，
    // 这么写就不必为一个字符串列表专门养一个 Gson 实例。
    settingsRepository.setSourceDirs(_modSourceDirs.value.map { it.toString() })
}

// ------------------------------------------------ mod 目录管理 / 隐藏 / 删除

/**
 * 换一个 mod 文件夹。
 *
 * 之前只有欢迎页有选目录的入口，而目录一旦持久化就再也回不到欢迎页 —— 等于没法换目录，
 * 也没法从选错的目录里退出来。这里把入口独立出来，随时可用。
 */
internal fun MainViewModel.clearModSourceDirectoryImpl() {
    _modSourceDirs.value.forEach { uri ->
        val modes = if (uri == _wallpaperUri.value) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else SafManager.ACCESS_FLAGS
        releasePersistedPermission(uri, modes)
    }
    _modSourceDirs.value = emptyList()
    persistModSourceDirs()
    _modsList.value = emptyList()
    _selectedMods.value = emptySet()
    _stateFilter.value = null
    // 源目录没了，快照也该没了（否则下次冷启动会显出一批再也扫不到的条目）
    clearModListSnapshot()
}

internal fun MainViewModel.hiddenFile() : File? =
    appContext?.let { File(it.filesDir, "hidden_mods.json") }

internal fun MainViewModel.loadHidden() : Set<String> {
    val f = hiddenFile() ?: return emptySet()
    if (!f.exists()) return emptySet()
    return try {
        val arr = org.json.JSONArray(f.readText())
        buildSet { for (i in 0 until arr.length()) add(arr.optString(i)) }
    } catch (e: Exception) {
        emptySet()
    }
}

internal fun MainViewModel.saveHidden(set: Set<String>) {
    val f = hiddenFile() ?: return
    try {
        f.writeText(org.json.JSONArray(set.toList()).toString())
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

/** 把一个条目从列表里藏起来。只记一个 uri，不动手机上的文件。 */
internal fun MainViewModel.hideModImpl(mod: ModInfo) {
    val next = loadHidden() + mod.uri.toString()
    saveHidden(next)
    _hiddenMods.value = next
    _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
}

internal fun MainViewModel.clearHiddenImpl() {
    saveHidden(emptySet())
    _hiddenMods.value = emptySet()
    if (modSourceDirs.value.isNotEmpty()) rescanAllModSources()
}

/**
 * 这个 uri 是不是某个 mod 源文件夹的**根本身**。
 *
 * 源文件夹根级直接摆着 skel/png 时，扫出来的条目就是树根（见 ModRepository.discoverMods），
 * 删它等于把整个源文件夹连同里面别的 mod 一起删掉，所以这种条目到哪都不给删。
 */
internal fun MainViewModel.isModSourceRootImpl(uri: Uri) : Boolean {
    val rawUri = ModVariantUri.baseUri(uri)
    val tree = SafManager.treeIdentity(rawUri)
    val document = SafManager.documentIdentity(rawUri) ?: tree ?: return false
    return document == tree || containsModSourceRoot(document)
}

internal fun MainViewModel.containsModSourceRoot(document: SafManager.DocumentIdentity) : Boolean =
    _modSourceDirs.value.any { tree -> SafManager.treeIdentity(tree)?.let(document::contains) == true }

/**
 * 从手机上真正删除这个 mod 的源文件。
 *
 * **乐观更新**：SAF 删一个目录要几秒（provider 在递归删子项），原先等删完才动列表，
 * 这几秒里界面毫无反应、看着像没点上。现在确认后立刻把条目摘掉、账本同步销账，
 * 真删在后台跑；失败再把条目放回原位并报错（[restoreDeletedMods]）。
 *
 * 删除前向 provider 复核实际的 documentId，只删除与预期一致的非根文档。
 *
 * 这是整个 app 里唯一会动用户文件的操作，不可恢复，调用方必须先做二次确认。
 * 源文件夹根本身（`_modSourceDirs` 里某个树的根 document）一律不删，见 [isModSourceRoot]。
 */
internal fun MainViewModel.deleteModFolderImpl(context: Context, mod: ModInfo, onDone: (Boolean, String) -> Unit) {
    // 源文件夹根条目不能删：删它等于把整个源目录（可能还有别的 mod）一起删掉。
    // 界面上有一道同样的守卫（异常区的确认框），但卡片菜单那条入口没有 —— 收在这里，
    // 任何调用方都绕不过去。
    if (isModSourceRoot(mod.uri)) {
        onDone(false, "「${mod.name}」就是 mod 源文件夹本身，删不得；要处理请到文件管理器里操作")
        return
    }
    val key = mod.uri.toString()
    // 同一条正在删（删除期间重扫又把它扫了回来，用户再点一次）→ 不并发删第二遍
    if (!deletingModUris.add(key)) {
        onDone(false, "「${mod.name}」正在删除，请稍候")
        return
    }
    val index = _modsList.value.indexOfFirst { it.uri == mod.uri }
    // —— 乐观：条目立刻消失，不等 SAF ——
    _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
    _selectedMods.value = _selectedMods.value - mod.uri

    viewModelScope.launch {
        var ok = false
        var take: LedgerTake = LedgerTake.Absent
        try {
            // 账本先销账。源文件都没了，这条记录留着只会让状态推导继续把它算成「生效中」，
            // 而重打包时又找不到文件。注意这里只销账，不动游戏里的实际内容 ——
            // 那需要重打包，属于「移除 mod」的动作，不是「删源文件」该做的事。
            // 失败要把它放回去，所以让 removeAndReturn 把记录交回来。
            take = withContext(Dispatchers.IO) { takeLedgerRecord(key) }
            // 销账本身出的事（写失败 / 账本损坏被重建）必须让用户看见 ——
            // 这条路径跑在后台，不处置就等于静默（复核真缺陷 1）。
            withContext(Dispatchers.IO) { reportLedgerWrite(take.write, "删除时销账") }
            ok = withContext(Dispatchers.IO) { deleteModSourceFile(context, mod) }
        } catch (t: Throwable) {
            // 兜底（含协程被取消）：任何意外都要把列表、账本、防重入状态收拾干净，
            // 不能留下一个「条目不在了、文件还在、也没人管」的中间态
            Log.w("MainViewModel", "删除中断: $key", t)
        } finally {
            if (ok) {
                // 删除期间若用户重扫过，条目会被扫回来 —— 结果落定时再摘一次。
                // 墓碑留在 deletingModUris 里（见那里的说明），由下一次扫描收尾统一清。
                _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
                val snapshot = captureModListSnapshot(_modsList.value)
                withContext(NonCancellable + Dispatchers.IO) { saveModListSnapshot(snapshot) }
                onDone(true, "已从手机删除「${mod.name}」")
            } else {
                // 失败/中断：墓碑必须摘掉，否则以后每次扫描都会把它挡在外面，
                // 这个其实还在的 mod 就再也扫不回来了
                deletingModUris.remove(key)
                restoreDeletedMods(listOf(mod to index))
                withContext(NonCancellable + Dispatchers.IO) { putLedgerRecord(take.record) }
                onDone(false, "删除失败，可能没有该目录的写入权限")
            }
        }
    }
}

/**
 * 一键删除异常 mod 的源文件（「异常mod」区头的按钮）。
 *
 * 目标是**当前区里看得见的那几条**（[targets]）：搜索/状态筛选会把区头计数收窄，
 * 按「全部异常」删会和用户看到的数字对不上。
 *
 * 整批一次性从列表消失，而不是逐条消失：逐条的话剩下的会不断往上跳，用户还得盯着
 * 它一条条走完；整批清空后只有一句结果 toast。真删在后台**串行**跑（每个目录都要
 * 几秒，并发反而容易被 provider 限流），失败的条目在结束时放回列表。
 */
internal fun MainViewModel.deleteAbnormalModsImpl(context: Context, targets: List<ModInfo>) {
    if (abnormalDeleteBusy) return          // 防重入
    abnormalDeleteBusy = true
    _isDeletingAbnormal.value = true

    // 源文件夹根条目不能删（删它等于删整个源目录），指给用户去文件管理器处理
    val (roots, deletable) = targets.partition { isModSourceRoot(it.uri) }
    val pending = deletable.filter { deletingModUris.add(it.uri.toString()) }
    if (pending.isEmpty()) {
        abnormalDeleteBusy = false
        _isDeletingAbnormal.value = false
        toast(
            context,
            if (roots.isNotEmpty()) "这些条目就是 mod 源文件夹本身，请到文件管理器里处理"
            else "当前没有可删除的条目"
        )
        return
    }

    val before = _modsList.value
    val positions = pending.associate { it.uri.toString() to before.indexOfFirst { m -> m.uri == it.uri } }
    val removedUris = pending.map { it.uri }.toSet()
    // —— 乐观：整批立刻消失 ——
    _modsList.value = before.filterNot { it.uri in removedUris }
    _selectedMods.value = _selectedMods.value - removedUris

    viewModelScope.launch(Dispatchers.IO) {
        var removed = 0
        val failed = ArrayList<ModInfo>()
        val deleted = ArrayList<String>()
        var i = 0
        try {
            while (i < pending.size) {
                val mod = pending[i]
                val key = mod.uri.toString()
                val take = takeLedgerRecord(key)
                // 销账出的事同样要上报（写失败 / 账本损坏被重建）——
                // 批量删除跑在 IO 上，不处置就是静默（复核真缺陷 1）。
                reportLedgerWrite(take.write, "批量删除销账")
                val ok = deleteModSourceFile(context, mod)
                if (ok) {
                    removed++
                    // 墓碑留着（见 deletingModUris 的说明），下一次扫描收尾统一清
                    deleted += key
                } else {
                    failed += mod
                    deletingModUris.remove(key)     // 没删成 → 别再挡着以后的重扫
                    putLedgerRecord(take.record)    // 账本同理，原样放回
                }
                i++
            }
        } catch (t: Throwable) {
            // 兜底（含协程被取消）：一条出意外不该让整批无声中断、busy 卡死
            Log.w("MainViewModel", "批量删除中断", t)
        } finally {
            // 中断时还没轮到的条目：它们只是被乐观地摘掉了，文件还在 —— 一并算失败放回，
            // 不能让它们就这么从列表里消失
            while (i < pending.size) {
                deletingModUris.remove(pending[i].uri.toString())
                failed += pending[i]
                i++
            }
            // 收尾一律跑在 NonCancellable 上：取消（清后台、VM 销毁）也不能把这些
            // 「防重入」状态留在原地，否则这个界面就再也删不动了
            val snapshot = withContext(NonCancellable + Dispatchers.Main) {
                abnormalDeleteBusy = false
                _isDeletingAbnormal.value = false
                // 删成功的再摘一次：这期间若正好有一次扫描把条目扫了回来（墓碑被清），
                // 结果落定时仍要保证它们不在列表里
                if (deleted.isNotEmpty()) {
                    _modsList.value = _modsList.value.filterNot { it.uri.toString() in deleted }
                }
                if (failed.isNotEmpty()) {
                    restoreDeletedMods(failed.map { it to (positions[it.uri.toString()] ?: -1) })
                }
                val parts = mutableListOf("已删除 $removed 个")
                if (failed.isNotEmpty()) parts += "失败 ${failed.size} 个"
                if (roots.isNotEmpty()) parts += "${roots.size} 个是源文件夹，未删"
                toast(context, parts.joinToString("，"))
                captureModListSnapshot(_modsList.value)
            }
            // 列表变了，快照跟着刷新，免得下次冷启动又把这些条目显出来
            withContext(NonCancellable + Dispatchers.IO) { saveModListSnapshot(snapshot) }
        }
    }
}

/** 真删一个条目的源文件。跑在 IO 上；任何异常都算失败（delete 本身返回 false）。 */
internal fun MainViewModel.deleteModSourceFile(context: Context, mod: ModInfo) : Boolean {
    val rawUri = ModVariantUri.baseUri(mod.uri)
    val expected = SafManager.documentIdentity(rawUri) ?: return false
    if (isModSourceRoot(rawUri)) return false
    return try {
        val resolver = context.contentResolver
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val actualId = resolver.query(rawUri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && cursor.count == 1) cursor.getString(0) else null
        } ?: return false
        val actual = expected.copy(documentId = actualId)
        if (actual != expected || actual == SafManager.treeIdentity(rawUri) || containsModSourceRoot(actual)) {
            return false
        }
        DocumentsContract.deleteDocument(resolver, rawUri)
    } catch (e: Exception) {
        Log.w("MainViewModel", "删除源文件失败: $rawUri", e)
        false
    }
}

/**
 * 从账本里销掉一条并把它交回来（删除失败要原样放回）。跑在 IO 上。
 * 读改写是仓库里一次上锁的 [InstalledModRepository.removeAndReturn] —— 分开调
 * load()+remove() 会让并发的另一次写入从中间插进来。
 *
 * **返回结局而不是裸记录**（T08 二轮整改，复核真缺陷 1）：裸 `null` 会把
 * 「本来就没这条」「账本写失败、记录还在」「账本损坏、原件被搬走」三件事混成一个值，
 * 后两种在这条路径上完全静默。现在把 [LedgerTake] 交回调用方，
 * 由它经 [reportLedgerWrite] 处置 —— **与其它写入口同一个处置点**。
 */
internal fun MainViewModel.takeLedgerRecord(modUri: String) : LedgerTake {
    if (!true) return LedgerTake.Absent
    return try {
        installedModRepository.removeAndReturn(modUri)
    } catch (e: Exception) {
        Log.w("MainViewModel", "销账失败: $modUri", e)
        LedgerTake.Blocked(
            OperationError(
                kind = OperationErrorKind.UNKNOWN,
                message = "装入记录销账异常：" + e.message.orEmpty(),
                detail = e.toString(),
                target = modUri
            )
        )
    }
}

/** 把销掉的账放回去（删除失败时）。跑在 IO 上。 */
internal fun MainViewModel.putLedgerRecord(record: InstalledModRecord?) {
    if (record == null || !true) return
    try {
        reportLedgerWrite(installedModRepository.put(record), "账本复原")
    } catch (e: Exception) {
        Log.w("MainViewModel", "账本复原失败: ${record.modUri}", e)
    }
}

/**
 * 账本写入结果的**唯一**处置点（T08）。
 *
 * 改动前 `InstalledModRepository` 的写方法返回 `Unit`、失败只 `printStackTrace()` ——
 * 调用方无从知道写失败了，账本可以静默地与游戏目录脱节。现在写方法回传
 * `LedgerWrite`（Written / Repaired / Failed），本函数把它落成**用户能看见的东西**：
 *
 * | 结局 | 处置 |
 * |---|---|
 * | `Written` | 什么都不做（正常路径零噪音） |
 * | `Repaired` | 记日志 + 走 [notifyLedgerNotice] 提示（**不是错误**：账本已可用，只是重建过） |
 * | `Failed` | 记日志 + 提示（账本没写成功，旧账本仍在） |
 *
 * **切主线程**这件事由 [notifyLedgerNotice] 负责 —— 这些调用点大多跑在
 * `Dispatchers.IO` 上，直接 `Toast` 会抛「Can't toast on a thread that has not
 * called Looper.prepare()」，那正是 T07 真缺陷 #3 的形态（见 `T07.md` §8.11）。
 *
 * @param what 这次写的是什么（「装入记账」「账本复原」…），拼进提示文案里让用户知道
 *   是哪一步出的问题。
 */
internal fun MainViewModel.reportLedgerWrite(result: LedgerWrite, what: String) {
    when (result) {
        is LedgerWrite.Written -> Unit
        is LedgerWrite.Repaired -> {
            Log.w("MainViewModel", "${what}：账本损坏已重建（原件保留为 ${result.preservedAs}）")
            notifyLedgerNotice("${what}时发现装入记录无法读取，已将原文件保留为 " +
                "${result.preservedAs}，并重建了一份新记录。游戏里的文件没有动。")
        }
        is LedgerWrite.Failed -> {
            Log.w("MainViewModel", "${what}失败：${result.error.message}")
            notifyLedgerNotice("${what}失败：${result.error.message}")
        }
    }
}

/**
 * 把一条需要用户知道的账本事实送到 UI。
 *
 * 复用既有的 [ledgerResetNotice] 通道（`MainActivity` 已有 `LedgerResetDialog` 渲染它），
 * 不新开一条 StateFlow —— 两者都是「账本出了一件你必须知道的事」，
 * 分成两个通道只会让 UI 需要同时看两处。
 *
 * 后台线程调用是**现实情况**：本函数的调用点跑在 `Dispatchers.IO` 上，
 * 而 `MutableStateFlow` 本身线程安全、UI 侧 `collectAsState` 会切回主线程，
 * 所以这里不需要额外的调度 —— 真正需要切线程的是 `Toast`，
 * 而本函数不 `Toast`。
 */
internal fun MainViewModel.notifyLedgerNotice(message: String) {
    // 旧的提示还没被用户消掉时不覆盖：先发生的那条更重要（它更接近根因）。
    if (_ledgerResetNotice.value == null) _ledgerResetNotice.value = message
}

/**
 * 把乐观删掉的条目放回列表原来的位置（[index] 为 -1 表示放在末尾）。
 *
 * 按 uri 去重：删除失败前若正好有一次扫描结束，那条会被扫回来，别再插一份。
 */
internal fun MainViewModel.restoreDeletedMods(entries: List<Pair<ModInfo, Int>>) {
    if (entries.isEmpty()) return
    val current = _modsList.value.toMutableList()
    entries.sortedBy { it.second }.forEach { (mod, index) ->
        if (current.any { it.uri == mod.uri }) return@forEach
        val at = if (index < 0) current.size else index.coerceIn(0, current.size)
        current.add(at, mod)
    }
    _modsList.value = current
}

/** 读某个 bundle 当前的自定义名（没设过则为空串）。 */
internal fun MainViewModel.aliasOfImpl(bundleName: String) : String =
    appContext?.let { BundleNameResolver(it).aliasOf(bundleName) } ?: ""

/** 设置/清除自定义名，并就地刷新列表里该条目的显示。 */
internal fun MainViewModel.setModAliasImpl(mod: ModInfo, alias: String) {
    val context = appContext ?: return
    val bundleName = mod.targetHash ?: return
    // 全程走 IO：这里每次都是**新建** BundleNameResolver 实例，实例级的
    // 「拉过就不重试」保护跨实例无效 —— 别名没设成时 displayName 会落到
    // catalog 兜底命名路，冷缓存就是一次 60MB 下载 + 数秒解析，放主线程
    // 必定 ANR。
    viewModelScope.launch(Dispatchers.IO) {
        val resolver = BundleNameResolver(context)
        resolver.setAlias(bundleName, alias)
        val shown = resolver.displayName(bundleName)
        withContext(Dispatchers.Main) {
            _modsList.value = _modsList.value.map {
                if (it.uri == mod.uri) it.copy(name = shown) else it
            }
        }
    }
}

/**
 * 重扫**全部** mod 源目录并合并成一个列表。
 *
 * 原先是「扫哪个目录就只显示哪个」，签名也带着一个 dirUri。现在目录是一组，
 * 所以这里不再收参数 —— 想扫某个目录就先 [addModSourceDir] 把它加进来。
 *
 * `pendingScan` 那套防抖保留：扫描期间又被触发（加了新目录、下拉刷新）时
 * 不并发跑第二遍，而是记一个标记、当前这轮结束后再扫一次。
 */
/** 从文件管理器返回时重扫；正在装入、更新或预解包时不插入额外任务。 */
internal fun MainViewModel.refreshModSourcesOnReturnImpl() {
    if (!initialized || _modSourceDirs.value.isEmpty() || _isUpdatingCharacters.value ||
        _showInstallDialog.value || hasActiveInstallTask() || _isUpdatingOutdated.value ||
        _isDeletingAbnormal.value || prepackProgress.value != null
    ) return
    rescanAllModSources(preserveSelection = true)
}

internal fun MainViewModel.rescanAllModSourcesImpl(preserveSelection: Boolean) {
    if (!preserveSelection) clearSelectionForNextScan.set(true)
    if (hasActivePythonOrInstallTask()) {
        deferredRescanAfterActiveTask = true
        Log.i("MainViewModel", "后台转换或索引任务进行中，目录扫描已延后至任务完成")
        return
    }
    markBundleCleanStatesDirty()
    pendingScan = true
    if (scanJob?.isActive == true) return

    scanJob = viewModelScope.launch(Dispatchers.IO) {
        while (true) {
            if (!pendingScan) break
            pendingScan = false

            val clearSelection = clearSelectionForNextScan.getAndSet(false)
            val sources = _modSourceDirs.value
            val dirs = sources.distinctBy { SafManager.treeIdentity(it) ?: it }
            if (dirs.isEmpty()) break

            isUpdatingCharacters.first { !it }
            if (hasActivePythonOrInstallTask()) {
                deferredRescanAfterActiveTask = true
                Log.i("MainViewModel", "后台转换或索引任务进行中，目录扫描已延后至任务完成")
                break
            }

            withContext(Dispatchers.Main) {
                _isLoading.value = true
                _modScanProgress.value = ModScanProgress(0, dirs.size, "准备扫描")
            }

            try {
                refreshBundleCleanStates()
                withContext(Dispatchers.Main) { prewarmPcExclusiveCatalog() }
                val scanQuality = _selectedQuality.value
                val catalogHashes = catalogBundleMeta.orEmpty().mapValues { it.value.second }
                val hidden = loadHidden()
                val seen = HashSet<Pair<SafManager.DocumentIdentity, String?>>()
                val seenWithoutId = HashSet<String>()
                val mods = ArrayList<ModInfo>()
                for ((dirIndex, dir) in dirs.withIndex()) {
                    withContext(Dispatchers.Main) {
                        _modScanProgress.value = ModScanProgress(
                            doneDirs = dirIndex,
                            totalDirs = dirs.size,
                            stage = "扫描目录 ${dirIndex + 1}/${dirs.size}"
                        )
                    }
                    val found = try {
                        modRepository.scanMods(dir, scanQuality, catalogHashes)
                    } catch (e: ModRepository.IncompleteScanException) {
                        throw e
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 单个目录出问题（权限被撤、被删）不该让整次扫描失败，
                        // 否则用户会以为所有 mod 都不见了。
                        Log.w("MainViewModel", "扫描目录失败，跳过: $dir", e)
                        emptyList()
                    }
                    for (m in found) {
                        val key = m.uri.toString()
                        if (key in hidden || ModVariantUri.baseUriString(key) in hidden) continue
                        val document = SafManager.documentIdentity(ModVariantUri.baseUri(m.uri))
                        val variantTag = m.variantId ?: ModVariantUri.extractVariantId(m.uri)
                        if (document?.let { seen.add(it to variantTag) } ?: seenWithoutId.add(key)) {
                            mods.add(m)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        _modScanProgress.value = ModScanProgress(
                            doneDirs = dirIndex + 1,
                            totalDirs = dirs.size,
                            stage = "已发现 ${mods.size} 个 mod"
                        )
                    }
                }
                // 用户在扫描期间移除/重选目录，旧任务不再覆盖当前列表。
                if (sources != _modSourceDirs.value || scanQuality != _selectedQuality.value) {
                    pendingScan = true
                    continue
                }
                Log.d("MainViewModel", "扫描 ${dirs.size} 个目录，合计 ${mods.size} 个 mod")
                withContext(Dispatchers.Main) {
                    _modScanProgress.value = ModScanProgress(
                        doneDirs = dirs.size, totalDirs = dirs.size, stage = "校验 mod 状态"
                    )
                }
                // 四道检查在扫描链尾全量跑一遍（缓存命中的条目也重判）—— 每次扫描
                // 即复查：游戏更新/画质切换后 catalog 变了，这遍重新分四类 ——
                // 判出缺陷的进异常区、hash 目录名落后的进待更新区、看清画质后
                // 依然有效的摘回正常分组（判定表见 validateMods）。
                val validated = appContext?.let { validateMods(it, mods) } ?: mods
                val withState = applyInstallState(validated)
                // 正在删的条目不要被这轮扫描「复活」：一个目录 SAF 删要几秒，
                // 这期间的重扫读到的还是删除前的状态，扫回来会让刚消失的行又跳出来
                // 校验会联网；在主线程提交时再次核对来源，不能把已移除目录扫回来。
                val published = withContext(Dispatchers.Main) {
                    if (sources != _modSourceDirs.value || scanQuality != _selectedQuality.value) {
                        pendingScan = true
                        return@withContext null
                    }
                    val visible = withState.filterNot { deletingModUris.contains(it.uri.toString()) }
                    _modsList.value = visible
                    if (clearSelection) {
                        _selectedMods.value = emptySet()
                    } else {
                        val selectableUris = visible.filter {
                            it.resolutionState == ResolutionState.KNOWN && it.defect == null &&
                                    it.outdatedCurrentHash == null && !isUnknownCharacter(it.character)
                        }.map { it.uri }.toSet()
                        _selectedMods.value = _selectedMods.value intersect selectableUris
                    }
                    scanSettled = true
                    // 墓碑只挡「本轮扫描」这一个时间窗：结果已经落定，之后还能出现的
                    // 条目就是真的还在（比如删除失败又扫了回来）。不清的话，那些删不掉的
                    // 条目会被永久挡在扫描结果之外，用户再也看不到它们。
                    deletingModUris.clear()
                    captureModListSnapshot(visible)
                }
                // 只给实际提交的列表写快照，失效扫描不覆盖快照。
                if (published != null) saveModListSnapshot(published)
            } catch (e: ModRepository.IncompleteScanException) {
                Log.w("MainViewModel", "扫描未完成，保留上次列表", e)
                withContext(Dispatchers.Main) {
                    appContext?.let { toast(it, "扫描未完成：${e.message}") }
                }
            } finally {
                withContext(Dispatchers.Main) {
                    _isLoading.value = false
                    _modScanProgress.value = null
                }
            }

            if (!pendingScan) break
        }
    }
}
