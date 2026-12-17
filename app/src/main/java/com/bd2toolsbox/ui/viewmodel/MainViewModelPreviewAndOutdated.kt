package com.bd2toolsbox.ui.viewmodel

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.SpinePreviewActivity
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.fileaccess.FILE_COPY_BUFFER_BYTES
import com.bd2toolsbox.core.fileaccess.SafeArchivePaths
import com.bd2toolsbox.core.model.HashRenameResult
import com.bd2toolsbox.core.model.PreviewAssets
import com.bd2toolsbox.core.model.isPcExclusiveModUri
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.feature.preview.PreparedPreviewPaths
import com.bd2toolsbox.feature.preview.PreviewVariantBridge
import com.bd2toolsbox.feature.preview.PreviewVariantOption
import com.bd2toolsbox.feature.preview.PreviewVariantSession
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.service.ShizukuManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*

/**
 * 单点更新：把一条「待更新」产物的内层 hash 目录改名成当前 catalog 的哈希。
 *
 * 成功后就地更新这一条（改成新 hash 名、清掉待更新标记），它会自动从「待更新」区
 * 回到正常分组 —— 不必为一条重扫整个源目录（重扫会让列表闪一下、还白跑一遍 python）。
 */
internal fun MainViewModel.updateOutdatedModImpl(context: Context, mod: ModInfo) {
    val newHash = mod.outdatedCurrentHash?.takeIf { it.isNotBlank() } ?: return
    if (outdatedUpdateBusy) return
    outdatedUpdateBusy = true
    _isUpdatingOutdated.value = true
    viewModelScope.launch(Dispatchers.IO) {
        val result = try {
            renameOutdatedHashDir(context, mod, newHash)
        } catch (e: Exception) {
            // 兜底：改名本身已逐段 try，但别让任何意外把 busy 卡住
            Log.w("MainViewModel", "更新意外失败: ${mod.uri}", e)
            HashRenameResult.Failed(e.message ?: e.javaClass.simpleName)
        }
        val snapshot = withContext(Dispatchers.Main) {
            outdatedUpdateBusy = false
            _isUpdatingOutdated.value = false
            when (result) {
                HashRenameResult.Renamed -> {
                    _modsList.value = _modsList.value.map { m ->
                        if (m.uri == mod.uri) {
                            m.copy(
                                convertedHashDir = newHash,
                                outdatedCurrentHash = null,
                                // 旧的 __data document uri 指向改名前的路径，
                                // 已经作废；置空等下次扫描重新发现（文件头校验
                                // 拿到 null 只会跳过，不会误判成损坏）
                                convertedDataUri = null
                            )
                        } else m
                    }
                    toast(context, "已更新「${mod.name}」，现在可以正常装入了")
                    return@withContext captureModListSnapshot(_modsList.value)
                }
                HashRenameResult.TargetExists ->
                    toast(context, "「${mod.name}」已有同版本目录，未改动")
                HashRenameResult.GameBehindCatalog ->
                    toast(context, "「${mod.name}」暂不能更新：游戏资源还是旧版本，请先打开游戏更新资源")
                is HashRenameResult.Failed ->
                    toast(context, "更新「${mod.name}」失败：${result.reason}")
            }
            null
        }
        if (snapshot != null) withContext(NonCancellable) { saveModListSnapshot(snapshot) }
    }
}

/**
 * 一键更新：把所有「待更新」条目逐个改名。
 *
 * 跑完统一重扫一次 —— 批量改名动的是磁盘上的目录名，列表得从源目录重新读一遍
 * （复用已有的扫描刷新机制，成功的条目自动回归正常分组）。
 */
internal fun MainViewModel.updateAllOutdatedModsImpl(context: Context) {
    if (outdatedUpdateBusy) return
    val targets = _modsList.value.filter {
        it.kind == ModKind.CONVERTED_BUNDLE && it.defect == null &&
                it.outdatedCurrentHash != null
    }
    if (targets.isEmpty()) return
    outdatedUpdateBusy = true
    _isUpdatingOutdated.value = true
    viewModelScope.launch(Dispatchers.IO) {
        var updated = 0
        var skipped = 0
        var gameBehind = 0
        val failures = ArrayList<String>()
        try {
            for (mod in targets) {
                val newHash = mod.outdatedCurrentHash?.takeIf { it.isNotBlank() } ?: continue
                when (val r = renameOutdatedHashDir(context, mod, newHash)) {
                    HashRenameResult.Renamed -> updated++
                    HashRenameResult.TargetExists -> skipped++
                    HashRenameResult.GameBehindCatalog -> gameBehind++
                    is HashRenameResult.Failed -> {
                        failures += "${mod.name}：${r.reason}"
                        Log.w("MainViewModel", "更新失败：${mod.name} —— ${r.reason}")
                    }
                }
            }
        } catch (e: Exception) {
            // 兜底同上：一条出意外不该让整批无声中断、busy 卡死
            Log.w("MainViewModel", "一键更新中断", e)
            failures += "意外中断：${e.message ?: e.javaClass.simpleName}"
        }
        withContext(Dispatchers.Main) {
            outdatedUpdateBusy = false
            _isUpdatingOutdated.value = false
            toast(context, buildUpdateSummary(updated, skipped, gameBehind, failures))
            if (updated > 0) rescanAllModSources()
        }
    }
}

/** 一键更新的结果文案。失败逐条进日志，Toast 里只带一条时的具体原因（多了放不下）。 */
internal fun MainViewModel.buildUpdateSummary(
    updated: Int,
    skipped: Int,
    gameBehind: Int,
    failures: List<String>
) : String {
    val parts = ArrayList<String>(4)
    if (updated > 0) parts += "已更新 $updated 个"
    if (skipped > 0) parts += "跳过 $skipped 个（已有同版本目录）"
    if (gameBehind > 0) {
        // 游戏目录还停在旧哈希上：现在改名游戏不会读，必须先把游戏资源更新到
        // catalog 这一版（打开游戏让它下载）再来更新，所以这里要说清先后顺序
        parts += "$gameBehind 个暂不能更新：先打开游戏更新资源后再更新 mod"
    }
    if (failures.isNotEmpty()) {
        parts += if (failures.size == 1) "1 个失败：${failures[0]}" else "${failures.size} 个失败"
    }
    return if (parts.isEmpty()) "没有需要更新的 mod" else parts.joinToString("，")
}

/**
 * 把一个产物的内层 hash 目录改名成 [newHash]。返回结果而不是抛异常，调用方按结果
 * 分别计数/提示。
 *
 * 为什么改名就够：游戏更新时 bundle 的内容与 hex 目录名都没变，变的只是 catalog 里
 * 的内容哈希（Unity 按哈希命名缓存目录），实测内容逐字节相同 —— 所以把旧哈希目录
 * 原地改名即可，零下载、零拷贝。
 *
 * SAF 层级（见 ModRepository.discoverMods）：条目 uri 指向 **bundle 那一层**
 * （hex 名目录），hash 目录是它的直接子目录，结构是 `<bundle>/<hash>/__data`。
 * 导航刻意不用 DocumentFile：条目 uri 是 document uri（buildDocumentUriUsingTree），
 * `fromSingleUri` 拿到的 SingleDocumentFile 的 listFiles/renameTo 都会抛
 * UnsupportedOperationException（拿不到子项、改不了名）。所以直接走 DocumentsContract ——
 * 与 ModRepository 遍历目录用的是同一套 API，深浅层级都正确。
 *（注：`fromTreeUri` 传 document uri 时其实解析到的是该条目本身，不是树根 ——
 * 1.0.1 的字节码里有一条 isDocumentUri 分支会改用 getDocumentId；但那条路要先反查
 * provider，不如直接用 DocumentsContract 明确。）
 *
 * 动手前还有一道**游戏目录校验**（[gameBundleHashes]）：游戏资源还停在旧哈希上时
 * 直接返回 [HashRenameResult.GameBehindCatalog] 不碰文件 —— 那种状态改名等于让 mod
 * 静默失效。详见函数内注释。
 */
internal fun MainViewModel.renameOutdatedHashDir(
    context: Context,
    mod: ModInfo,
    newHash: String
) : HashRenameResult {
    val oldHash = mod.convertedHashDir?.takeIf { it.isNotBlank() }
        ?: return HashRenameResult.Failed("读不到产物的 hash 目录名")
    if (oldHash == newHash) return HashRenameResult.Renamed   // 已经是对的了

    val bundleName = mod.targetHash?.takeIf { it.isNotBlank() }
        ?: return HashRenameResult.Failed("读不到产物的目标 bundle 名")

    // —— 游戏目录校验：游戏资源还落后于 catalog 时不许改 ——
    // gameBundleHashes 是干净检测（refreshBundleCleanStates）从游戏目录读到的
    // 「bundle 名 -> 实际 hash 目录名」，只在 Shizuku 可用时有内容。
    // 表里没有这个 bundle → 放行。两种情形都安全：游戏还没下载过它（预放在当前
    // 哈希位，游戏下次下载正好命中），或整表为空（Shizuku 没开、无从校验）。
    // 表里有、但不是 catalog 这一版 → 用户还没进游戏更新资源，此刻改名游戏根本
    // 不会读，mod 静默失效 —— 宁可不改，让用户先把游戏资源更新到这一版。
    val gameHash = gameBundleHashes[bundleName]
    if (gameHash != null && gameHash != newHash) return HashRenameResult.GameBehindCatalog

    val resolver = context.contentResolver
    val bundleDocId = try {
        DocumentsContract.getDocumentId(mod.uri)
    } catch (e: Exception) {
        Log.w("MainViewModel", "读不到产物目录的 document id: ${mod.uri}", e)
        null
    } ?: return HashRenameResult.Failed("读不到产物目录的标识")

    // bundle 目录的直接子项：找旧 hash 目录，并顺带看新名字是否已被占用
    var oldDirDocId: String? = null
    var targetNameTaken = false
    try {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(mod.uri, bundleDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val docId = cursor.getString(idCol) ?: continue
                val name = cursor.getString(nameCol) ?: continue
                val isDir = mimeCol >= 0 &&
                        cursor.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR
                if (!isDir) continue
                if (name == oldHash) oldDirDocId = docId
                if (name == newHash) targetNameTaken = true
            }
        }
    } catch (e: Exception) {
        Log.w("MainViewModel", "列出产物目录失败: ${mod.uri}", e)
        return HashRenameResult.Failed("读不到产物目录的内容")
    }
    val oldDirUri = oldDirDocId
        ?: return HashRenameResult.Failed("找不到 hash 目录 $oldHash")
    // 目标名已存在：同一个 bundle 目录里已经躺着一份对齐到新哈希的产物（更新前后
    // 两份堆在一起，或上次改名只成功了一半）。撞名硬改会失败，也可能留下半截状态 ——
    // 跳过，让用户去文件管理器自己收拾。
    if (targetNameTaken) return HashRenameResult.TargetExists

    val renamedUri = try {
        DocumentsContract.renameDocument(
            resolver,
            DocumentsContract.buildDocumentUriUsingTree(mod.uri, oldDirUri),
            newHash
        )
    } catch (e: Exception) {
        Log.w("MainViewModel", "hash 目录改名失败: ${mod.uri}", e)
        null
    }
    if (renamedUri == null) return HashRenameResult.Failed("改名失败，可能没有该目录的写入权限")

    // 预览缓存的键就是 hash 目录名，旧名下那份再也对不上（内容没变，但键变了），
    // 留着只会白占空间，直到用户手动清缓存。size 段拿产物的（改名不动内容，
    // size 不变）；拿不到就退无后缀槽（size<=0 的兼容路径）。
    if (true) {
        try {
            previewCacheRepository.delete(bundleName, oldHash, mod.convertedDataSize)
        } catch (e: Exception) {
            Log.w("MainViewModel", "清理旧哈希的预览缓存失败", e)
        }
    }
    Log.d("MainViewModel", "待更新治愈：$oldHash -> $newHash（${mod.name}）")
    return HashRenameResult.Renamed
}

internal fun MainViewModel.privateConversionSharedDir(context: Context = appContext) : File =
    File(context.getExternalFilesDir(null) ?: context.filesDir, "staged_shared")

/** 与 [privateConversionSharedDir] 位于同一分区的临时重打包目录，便于零拷贝原子移入暂存。 */
internal fun MainViewModel.repackedTempFile(context: Context, relativePath: String) : File =
    File(privateConversionSharedDir(context).parentFile ?: context.cacheDir, "repacked_tmp/$relativePath")

internal fun MainViewModel.saveFileToPrivateShared(
    context: Context,
    source: File,
    relativeDestPath: String,
    moveSource: Boolean = false,
) : Boolean = try {
    val destination = File(privateConversionSharedDir(context), relativeDestPath)
    destination.parentFile?.mkdirs()
    var moved = false
    if (moveSource && source.isFile) {
        moved = runCatching {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrElse {
            runCatching {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }.getOrDefault(false)
        }
    }
    if (!moved) {
        AtomicFileWriter(canOverwriteInPlace = { false }).write(destination) { output ->
            source.inputStream().use { it.copyTo(output, FILE_COPY_BUFFER_BYTES) }
        }
    }
    true
} catch (e: Exception) {
    Log.w("MainViewModel", "无法写入应用暂存文件：$relativeDestPath", e)
    false
}

internal fun MainViewModel.stageConversionOutput(context: Context, source: File, relativePath: String) {
    val needsDownloadsExport = !ShizukuManager.isAvailable()
    if (needsDownloadsExport && saveFileToDownloads(context, source, relativePath, "Shared") == null) {
        throw IOException("无法写入系统 Download/Shared 目录，请检查存储空间或权限")
    }
    if (!saveFileToPrivateShared(context, source, relativePath, moveSource = true)) {
        throw IOException("无法写入应用暂存目录，请检查手机剩余存储空间")
    }
}

/**
 * 把一个产物文件写进公共 Download 目录（MediaStore）。
 *
 * 同名覆盖的完整策略：先查已有条目直接覆写 → 写失败则删掉重建 →
 * 插入新条目 → 并发插入撞 UNIQUE 约束时退回复查（另一个写入者已建好）。
 * 全失败返回 null，由调用方按「保存失败」处理。
 */
internal fun MainViewModel.saveFileToDownloads(context: Context, file: File, relativeDestPath: String, rootDir: String) : Uri? =
    callSaveFileToDownloads(context, file, relativeDestPath, rootDir)

internal fun MainViewModel.saveFileToDownloadsImpl(context: Context, file: File, relativeDestPath: String, rootDir: String) : Uri? {
    val resolver = context.contentResolver
    val finalRelativePath = File(rootDir, relativeDestPath)
    val relativeDir = File(Environment.DIRECTORY_DOWNLOADS, finalRelativePath.parent).path + File.separator

    val queryUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val projection = arrayOf(MediaStore.MediaColumns._ID)
    val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
    val selectionArgs = arrayOf(relativeDir, finalRelativePath.name)

    fun findExistingUri(): Uri? {
        resolver.query(queryUri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idColumn = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                if (idColumn != -1) {
                    return ContentUris.withAppendedId(queryUri, cursor.getLong(idColumn))
                }
            }
        }
        return null
    }

    fun writeToUri(targetUri: Uri): Boolean = try {
        val stream = resolver.openOutputStream(targetUri, "wt")
        if (stream == null) false else {
            stream.use { output ->
                file.inputStream().use { it.copyTo(output, FILE_COPY_BUFFER_BYTES) }
            }
            true
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w("MainViewModel", "无法写入导出文件：$relativeDestPath", e)
        false
    }

    // 覆写已有条目；写坏了就删掉走重建
    findExistingUri()?.let { existing ->
        if (writeToUri(existing)) return existing
        runCatching { resolver.delete(existing, null, null) }
    }

    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, finalRelativePath.name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
    }
    try {
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            if (writeToUri(uri)) return uri
            runCatching { resolver.delete(uri, null, null) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        // 并发插入的 UNIQUE 冲突 —— 对方多半已建好条目，退回复查覆写
        Log.w("MainViewModel", "MediaStore insert conflict, falling back to overwrite: ${e.message}")
        findExistingUri()?.let { existing ->
            if (writeToUri(existing)) return existing
        }
    }
    return null
}

private val IGNORED_MOD_SUBDIRS = setOf("old", "backup", "backups", "bak", "备份", "__macosx")

internal fun MainViewModel.copyDirectoryToCache(
    context: Context,
    sourceDir: DocumentFile,
    destinationDir: File,
    depth: Int = 0,
) {
    if (depth == 0 && !sourceDir.exists()) {
        throw IOException("Mod 源文件夹不存在或已被移除：${sourceDir.name.orEmpty()}")
    }
    if (!destinationDir.isDirectory && !destinationDir.mkdirs()) {
        throw IOException("无法创建 Mod 暂存目录：$destinationDir")
    }
    sourceDir.listFiles().forEach { file ->
        val fileName = file.name ?: return@forEach
        if (file.isDirectory) {
            if (depth < 4 && !fileName.startsWith(".") && fileName.lowercase() !in IGNORED_MOD_SUBDIRS) {
                val subDest = SafeArchivePaths.resolveInside(destinationDir, fileName)
                copyDirectoryToCache(context, file, subDest, depth + 1)
            }
        } else if (file.isFile && (!shouldIgnoreModEntry(fileName) || fileName.endsWith(".modfile", ignoreCase = true))) {
            val destFile = SafeArchivePaths.resolveInside(destinationDir, fileName)
            val input = context.contentResolver.openInputStream(file.uri)
                ?: throw IOException("无法读取 Mod 文件：$fileName")
            input.use { stream -> destFile.outputStream().use { stream.copyTo(it) } }
        }
    }
}

internal fun MainViewModel.dismissPreviewStateImpl() {
    _previewState.value = PreviewState.Idle
}

/**
 * 把已转换产物解包成可预览的 Spine 素材。
 *
 * 产物里只有二进制 `__data`，得先解包才能拿到 skel/atlas/png。流程：
 * 1. 从 SAF 把 `<bundle>/<hash>/__data` 拷进 cache（Shizuku 不参与，产物在用户目录下）
 * 2. 交给 Python 的 unpack_bundle 解包（贴图走 libastcenc 解码，x86_64 也有）
 * 3. 在解包结果里找 skel + atlas
 *
 * 解包器只在**同名冲突**时才会给文件加 ` #<path_id>` 后缀，而单个 bundle 内不会有同名
 * 资源，所以导出的贴图名与 atlas 里的引用天然对得上，不需要额外改名。
 *
 * @return skel 与 atlas 的路径；任一缺失则返回 null
 */
internal suspend fun MainViewModel.unpackConvertedForPreview(
    context: Context,
    modInfo: ModInfo,
    tempDir: File
) : PreviewAssets? {
    val hashDir = modInfo.convertedHashDir ?: return null
    val srcSize = modInfo.convertedDataSize ?: -1L
    val bundleName = modInfo.targetHash ?: return null

    // 命中缓存就整段跳过解包 —— 这正是「批量预解包」的收益所在：
    // 预热过的 mod 再看只是读文件，不用再等那几秒。
    if (srcSize > 0 && previewCacheRepository.isValid(bundleName, hashDir, srcSize)) {
        previewCacheRepository.resolvePair(bundleName, hashDir, srcSize)?.let { cached ->
            Log.d("MainViewModel", "预览命中缓存: $bundleName")
            // 不能把缓存目录直接交给 SpinePreviewActivity —— 它 onDestroy 里会
            // deleteRecursively 传入的目录，那样看一次就把缓存删了。拷副本给它删。
            previewCacheRepository.entryDir(bundleName, hashDir, srcSize).listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?.forEach { it.copyTo(File(tempDir, it.name), overwrite = true) }
            return PreviewAssets(
                File(tempDir, File(cached.first).name).absolutePath,
                File(tempDir, File(cached.second).name).absolutePath,
                tempDir.listFiles()?.filter { it.name.endsWith(".png", true) }
                    ?.map { it.absolutePath }.orEmpty()
            )
        }
    }

    val dataDoc = DocumentFile.fromTreeUri(context, modInfo.uri)
        ?.findFile(hashDir)?.findFile("__data")
        ?: return null

    _previewState.value = PreviewState.Preparing("正在读取产物…")
    val bundleFile = File(tempDir, "__data")
    context.contentResolver.openInputStream(dataDoc.uri)?.use { input ->
        bundleFile.outputStream().use { input.copyTo(it) }
    } ?: return null

    PythonRuntime.ensureStarted(context)
    // 直接解到缓存位置，省掉「解到临时目录再整体拷进缓存」那一趟
    val outDir = previewCacheRepository.prepareDir(bundleName, hashDir, srcSize)
    val (ok, msg) = modEngine.unpackBundle(
        bundleFile.absolutePath, outDir.absolutePath, fast = true
    ) { p ->
        _previewState.value = PreviewState.Preparing(p)
        false   // 预览路径不提供中途取消
    }
    bundleFile.delete()
    if (!ok) {
        previewCacheRepository.delete(bundleName, hashDir, srcSize)   // 不留半成品当缓存
        _previewState.value = PreviewState.Failed("解包失败：$msg")
        return null
    }

    val files = outDir.listFiles()?.toList().orEmpty()
    val pair = PreviewCacheRepository.findPair(outDir)
    val pngs = files.filter { it.isFile && it.name.endsWith(".png", true) }
    if (pair == null) {
        // 有图没骨架：不算失败——静态查看兜底（预解包侧同样只认骨架，
        // 这里至少让用户当场看到贴图）
        if (pngs.isNotEmpty()) {
            return PreviewAssets(null, null, pngs.map { it.absolutePath })
        }
        previewCacheRepository.delete(bundleName, hashDir, srcSize)
        _previewState.value = PreviewState.Failed(
            "这个 bundle 里没有可预览的素材（解出 ${files.size} 个文件）"
        )
        return null
    }
    if (srcSize > 0) previewCacheRepository.commit(bundleName, hashDir, srcSize)

    files.filter { it.isFile && !it.name.startsWith(".") }
        .forEach { it.copyTo(File(tempDir, it.name), overwrite = true) }
    val (skel, atlas) = pair
    return PreviewAssets(
        File(tempDir, skel.name).absolutePath,
        File(tempDir, atlas.name).absolutePath,
        pngs.map { File(tempDir, it.name).absolutePath }
    )
}

/**
 * 装入单个 mod —— 按角色浏览的界面用这个入口。
 *
 * 内部自动判断走哪条路：已有产物就直接放进游戏目录（不必重打包），
 * 否则走转换流程。用户不该为了装一个 mod 先自己跨过「转换」这道门。
 *
 * 两条路都会把同包已装的其他 mod 一并处理：转换那条靠 [buildRepackJobs]，
 * 产物那条没法合并，所以 [installConvertedBundles] 会先弹预警。
 */
internal fun MainViewModel.installSingleImpl(context: Context, converted: ModInfo?, source: ModInfo?) {
    if (isConversionQueueOpen.value) {
        val hash = (converted ?: source)?.targetHash
        if (converted != null && isInstallableConverted(converted)) {
            val hasOtherMods = hash != null && (
                LocalizedBundleSiblings.groupOrSelf(hash)
                    .flatMap(installedModRepository::listByTargetHash)
                    .distinctBy { it.modUri }
                    .any {
                    it.modUri != converted.uri.toString() && !isPcExclusiveModUri(it.modUri)
                } || _installJobs.value.any {
                    LocalizedBundleSiblings.sameGroup(it.job.hashedName, hash) &&
                        it.job.modsToInstall.any { mod -> mod.kind == ModKind.PC_SOURCE }
                }
            )
            if (hasOtherMods && source != null) startRepackFor(context, listOf(source))
            else if (hasOtherMods) installConvertedBundles(context, listOf(converted))
            else startRepackFor(context, listOf(converted))
        } else if (source != null) {
            startRepackFor(context, listOf(source))
        }
        return
    }
    if (rejectActiveInstall(context)) return
    if (converted != null) installConvertedBundles(context, listOf(converted))
    else if (source != null) startRepackFor(context, listOf(source))
}

/**
 * 从预览页底部点击「装入此形态 / 秒切此形态」回传的直装入口（支持附带要烘焙进 default 的 Spine Skin）。
 */
internal fun MainViewModel.installFromPreviewRequestImpl(context: Context, uriString: String, bakedSpineSkin: String?) {
    val matched = _modsList.value.firstOrNull { it.uri.toString() == uriString } ?: return
    val cleanSkin = bakedSpineSkin?.trim()?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
    if (matched.kind == ModKind.CONVERTED_BUNDLE && cleanSkin == null) {
        installSingle(context, converted = matched, source = null)
    } else if (matched.kind == ModKind.PC_SOURCE) {
        installSingle(
            context,
            converted = null,
            source = if (cleanSkin != null) matched.copy(bakedSpineSkin = cleanSkin) else matched
        )
    } else {
        installSingle(context, converted = matched, source = null)
    }
}

/**
 * 长按预览入口：把 mod 的素材收集到临时目录，找到 skel+atlas 后拉起
 * SpinePreviewActivity。三类来源（产物 / 目录 mod / zip mod）统一收进
 * [collectPreviewFiles]，完成后走同一套启动逻辑。
 *
 * 当 [siblingVariants] 含有多形态（或单形态自身也注册为单条目会话）时，
 * 预览页底部可免退出瞬切不同形态实时对比，并支持选定 Spine Skin 后一键直装。
 */
internal fun MainViewModel.prepareAndShowPreviewImpl(context: Context, modInfo: ModInfo, siblingVariants: List<ModInfo>) {
    viewModelScope.launch(Dispatchers.IO) {
        val sessionRoot = File(context.cacheDir, "spine_preview_${System.currentTimeMillis()}")
        val initialSlot = File(sessionRoot, "slot_0")
        if (!initialSlot.mkdirs()) return@launch

        try {
            val preview = collectPreviewFiles(context, modInfo, initialSlot)
            if (preview.skelPath != null && preview.atlasPath != null) {
                val candidates = if (siblingVariants.isNotEmpty()) siblingVariants else listOf(modInfo)
                val fastSet = cachedFastSwitchUrisFor(candidates)
                val sessionId = java.util.UUID.randomUUID().toString()
                val byUri = candidates.associateBy { it.uri.toString() }
                val slotCounter = AtomicInteger(1)
                val title = listOf(modInfo.character.trim(), modInfo.costume.trim())
                    .filter { it.isNotEmpty() && !isUnknownCharacter(it) && it != "Unknown" }
                    .joinToString(" · ")
                    .ifEmpty { modInfo.name }

                PreviewVariantBridge.publishSession(
                    PreviewVariantSession(
                        sessionId = sessionId,
                        title = title,
                        activeUriString = modInfo.uri.toString(),
                        options = candidates.mapIndexed { idx, candidate ->
                            val customAlias = resolveVariantAlias(candidate)
                            val rawLabel = candidate.variantLabel?.takeIf { it.isNotBlank() }
                                ?: candidate.name.substringAfterLast('/').trim()
                            val label = when {
                                !customAlias.isNullOrBlank() -> customAlias
                                rawLabel.isBlank() || com.bd2toolsbox.data.repository.ModVariantScanner.isMeaninglessRawLabel(rawLabel) ->
                                    "形态 ${idx + 1}"
                                else -> rawLabel
                            }
                            PreviewVariantOption(
                                uriString = candidate.uri.toString(),
                                label = label,
                                isInstalled = candidate.installState == ModInstallState.INSTALLED,
                                isFastCached = candidate.uri.toString() in fastSet
                            )
                        },
                        loader = { targetUri ->
                            if (targetUri == modInfo.uri.toString() &&
                                File(preview.skelPath).isFile && File(preview.atlasPath).isFile
                            ) {
                                PreparedPreviewPaths(preview.skelPath, preview.atlasPath)
                            } else {
                                val targetMod = byUri[targetUri]
                                if (targetMod == null) {
                                    PreparedPreviewPaths(null, null, "找不到对应的形态条目")
                                } else {
                                    val slotDir = File(sessionRoot, "slot_${slotCounter.getAndIncrement()}")
                                    slotDir.mkdirs()
                                    runCatching {
                                        val assets = collectPreviewFiles(appContext, targetMod, slotDir)
                                        if (assets.skelPath != null && assets.atlasPath != null) {
                                            PreparedPreviewPaths(assets.skelPath, assets.atlasPath)
                                        } else {
                                            PreparedPreviewPaths(null, null, "该形态未包含可实时渲染的 Spine 骨骼与图集")
                                        }
                                    }.getOrElse { err ->
                                        PreparedPreviewPaths(null, null, err.message ?: "切换形态加载失败")
                                    }
                                }
                            }
                        }
                    )
                )

                withContext(Dispatchers.Main) {
                    val dark = when (themeMode.value) {
                        ThemeMode.DARK -> true
                        ThemeMode.LIGHT -> false
                        ThemeMode.SYSTEM ->
                            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                                Configuration.UI_MODE_NIGHT_YES
                    }
                    context.startActivity(Intent(context, SpinePreviewActivity::class.java).apply {
                        putExtra("skelPath", preview.skelPath)
                        putExtra("atlasPath", preview.atlasPath)
                        putExtra("tempDirPath", sessionRoot.absolutePath)
                        putExtra("previewSessionId", sessionId)
                        putExtra("dark_theme", dark)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    })
                }
                _previewState.value = PreviewState.Idle
            } else if (preview.pngPaths.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    _staticPreviewImages.value = preview.pngPaths
                    _staticPreviewTempDir.value = sessionRoot.absolutePath
                }
                _previewState.value = PreviewState.Idle
            } else {
                _previewState.value = PreviewState.Failed(
                    "没找到可预览的素材（动画需要 .skel/.json + .atlas；静态至少要有一张 .png）"
                )
                sessionRoot.deleteRecursively()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            _previewState.value = PreviewState.Failed(
                "预览准备失败：${e.message ?: e::class.java.simpleName}"
            )
            sessionRoot.deleteRecursively()
        }
    }
}

/**
 * 把 mod 素材收进临时目录，返回 (skel 路径, atlas 路径)。三类来源：
 * 产物（先解包）、目录 mod（逐文件拷）、zip mod（逐条解压）。
 */
internal suspend fun MainViewModel.collectPreviewFiles(
    context: Context,
    modInfo: ModInfo,
    tempDir: File
) : PreviewAssets {
    if (modInfo.kind == ModKind.CONVERTED_BUNDLE) {
        return unpackConvertedForPreview(context, modInfo, tempDir)
            ?: run {
                if (_previewState.value is PreviewState.Preparing) {
                    _previewState.value = PreviewState.Failed("无法从产物中取出可预览的素材")
                }
                tempDir.deleteRecursively()
                PreviewAssets(null, null, emptyList())
            }
    }

    var skel: File? = null
    var atlas: File? = null
    val jsonCandidates = mutableListOf<File>()
    val pngs = mutableListOf<String>()
    fun onExtracted(dest: File) {
        val fileName = dest.name
        when {
            fileName.endsWith(".json", ignoreCase = true) -> jsonCandidates.add(dest)
            PreviewCacheRepository.hasSkeleton(fileName) -> skel = dest
            PreviewCacheRepository.hasAtlas(fileName) -> {
                runCatching {
                    val normalized = dest.readLines().joinToString("\n") { line ->
                        val trimmed = line.trim()
                        if (trimmed.endsWith(".png", ignoreCase = true) &&
                            !trimmed.contains(':') &&
                            !line.startsWith(' ') &&
                            !line.startsWith('\t')
                        ) {
                            trimmed.lowercase(java.util.Locale.ROOT)
                        } else {
                            line
                        }
                    }
                    dest.writeText(normalized)
                }
                atlas = dest
            }
            fileName.endsWith(".png", ignoreCase = true) -> pngs.add(dest.absolutePath)
        }
    }

    fun isPreviewFile(name: String) = !shouldIgnoreModEntry(name) &&
        (PreviewCacheRepository.hasSkeleton(name) || PreviewCacheRepository.hasAtlas(name) ||
            name.endsWith(".png", ignoreCase = true))

    val rawUri = ModVariantUri.baseUri(modInfo.uri)
    val winningEntries = if (modInfo.variantEntryPaths.isNotEmpty()) {
        buildWinningVariantEntryMap(modInfo.variantEntryPaths)
    } else emptyMap()

    if (modInfo.isDirectory) {
        val rootDoc = DocumentFile.fromTreeUri(context, rawUri)
        if (rootDoc != null && winningEntries.isNotEmpty()) {
            for ((normSrc, outRel) in winningEntries) {
                val fileName = outRel.substringAfterLast('/')
                if (!isPreviewFile(fileName)) continue
                val fileDoc = findNestedDocumentFile(rootDoc, normSrc) ?: continue
                val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                context.contentResolver.openInputStream(fileDoc.uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                    onExtracted(dest)
                }
            }
        } else if (rootDoc != null) {
            fun extractDirectory(dir: DocumentFile, depth: Int) {
                for (file in dir.listFiles()) {
                    val fileName = file.name ?: continue
                    if (!JournalMoveFacts.isSafeSegment(fileName)) continue
                    if (file.isDirectory) {
                        if (depth < 3 && !shouldIgnoreModEntry(fileName)) extractDirectory(file, depth + 1)
                    } else if (file.isFile && isPreviewFile(fileName)) {
                        val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                        context.contentResolver.openInputStream(file.uri)?.use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                            onExtracted(dest)
                        }
                    }
                }
            }
            extractDirectory(rootDoc, 0)
        }
    } else {
        context.contentResolver.openInputStream(rawUri)?.use { fis ->
            ZipInputStream(fis).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        if (winningEntries.isNotEmpty()) {
                            val norm = normalizeVariantPathKey(entry.name)
                            val outRel = winningEntries[norm]
                            val fileName = outRel?.substringAfterLast('/')
                            if (fileName != null && isPreviewFile(fileName)) {
                                val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                                dest.outputStream().use { zis.copyTo(it) }
                                onExtracted(dest)
                            }
                        } else {
                            val fileName = entry.name.replace('\\', '/').substringAfterLast('/')
                            if (isPreviewFile(fileName)) {
                                val normalizedName = fileName.lowercase(java.util.Locale.ROOT)
                                val dest = File(tempDir, normalizedName)
                                dest.outputStream().use { zis.copyTo(it) }
                                onExtracted(dest)
                            }
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }
    }
    val pair = PreviewCacheRepository.findPair(tempDir)
    val skeleton = pair?.first ?: skel ?: jsonCandidates.firstOrNull {
        PreviewCacheRepository.spineJsonVersion(it) != null
    }
    return PreviewAssets(skeleton?.absolutePath, (pair?.second ?: atlas)?.absolutePath, pngs)
}

/** 关掉静态预览查看器，顺带清掉它的临时目录。 */
internal fun MainViewModel.dismissStaticPreviewImpl() {
    _staticPreviewImages.value = emptyList()
    _staticPreviewTempDir.value?.let { path ->
        viewModelScope.launch(Dispatchers.IO) {
            File(path).deleteRecursively()
        }
    }
    _staticPreviewTempDir.value = null
}
