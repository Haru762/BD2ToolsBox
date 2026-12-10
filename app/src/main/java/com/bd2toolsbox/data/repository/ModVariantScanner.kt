package com.bd2toolsbox.data.repository

/**
 * 单压缩包 / 合集目录内的「多形态分支」与「Base 基底 + 差分覆盖补丁」结构识别器。
 *
 * 纯 Kotlin 实现（零 Android 依赖），可在 JVM 单测直接验证。
 *
 * 支持两类常见多形态组织结构：
 * 1. **并列完备形态子目录**：如 `01_常服/...`、`02_战损破衣/...`、`03_无遮挡/...`，
 *    每个子目录都包含一套可独立解析的 Mod 资源文件；
 * 2. **基底 + 差分补丁子目录**：外层（或 `Base/` 目录）放完整 `.skel/.json + .atlas + .png`，
 *    子目录（如 `黑丝/`、`裸足/`、`去圣光/`）只放需要覆盖的差分 `.png` 或差分 `.skel/.json`。
 *    扫描器会为基底生成「默认形态」，并为每个差分子目录合成「基底 + 差分覆盖」的完整虚拟文件列表
 *    （基底文件在前、差分同名覆盖文件在后），使其既能独立通过完整性检查与 Resolver 解析，
 *    又能在预览和重打包时按顺序精确提取合成。
 */
object ModVariantScanner {

    data class VariantSlice(
        /** 稳定的形态标识（取自归一化相对目录路径，用于拼 `#bd2variant=<id>`）。 */
        val variantId: String,
        /** 界面胶囊展示的简短形态名（无意义纯数字/默认文件夹名自动规整为 `形态 1`、`形态 2`）。 */
        val label: String,
        /** 该形态按提取先后顺序排列的包内相对路径（后者同名叶文件覆盖前者）。 */
        val entryPaths: List<String>,
        /** 用于交给 Resolver 的叶文件名列表（已按叶名去重合并）。 */
        val fileNames: List<String>,
        /** 该形态包含的 `.modfile` stem 列表。 */
        val modfileStems: List<String> = emptyList(),
        /** 原始相对目录标识（用于源路径溯源展示）。 */
        val originDir: String = "",
        /** 包内该形态最匹配的预览图或主贴图相对路径。 */
        val previewEntryPath: String? = null
    ) {
        val hasModfile: Boolean get() = modfileStems.isNotEmpty()
    }

    private data class DirBucket(
        val dir: String,
        val assets: List<String>,
        val modfiles: List<String>,
        val previews: List<String>,
        val leavesLower: Set<String>,
        val hasSkelOrJson: Boolean,
        val hasAtlas: Boolean,
        val hasPng: Boolean,
        val hasBd2Png: Boolean
    ) {
        val isCompleteSpine: Boolean get() = hasSkelOrJson && hasAtlas && hasPng
        val isStandaloneMod: Boolean
            get() = isCompleteSpine || modfiles.isNotEmpty() ||
                (!hasSkelOrJson && !hasAtlas && hasBd2Png)
    }

    private val ignoredDirNames = setOf(
        ".old", "old", "backup", "backups", "bak", "备份", "__macosx", ".git", ".svn"
    )
    private val baseDirAliases = setOf(
        "", "base", "default", "common", "original", "normal",
        "00_base", "0_base", "基础", "基底", "默认", "原版", "本体"
    )
    private val dedicatedPreviewKeywords = listOf("preview", "预览", "效果", "示例", "thumb", "sample", "cover")
    private val trailingPageRegex = Regex("_\\d+$")

    fun isMeaninglessRawLabel(label: String): Boolean =
        com.bd2toolsbox.data.model.ModVariantNaming.isMeaninglessRawLabel(label)

    /**
     * 分析一个归档或目录树内的全部有效相对路径。
     *
     * @return 当检测到 >= 2 个有效形态时返回有序的 [VariantSlice] 列表；
     *         若只是普通单形态包，返回 `emptyList()`（调用方保持原有单条 Mod 处理逻辑不变）。
     */
    fun analyzeEntries(
        assetEntryPaths: List<String>,
        modfileEntryPaths: List<String> = emptyList()
    ): List<VariantSlice> {
        if (assetEntryPaths.isEmpty() && modfileEntryPaths.isEmpty()) return emptyList()

        val normalizedAssets = assetEntryPaths
            .map(::normalizeRelPath)
            .filter { it.isNotEmpty() && !hasIgnoredDirectory(it) }
        val normalizedModfiles = modfileEntryPaths
            .map(::normalizeRelPath)
            .filter { it.isNotEmpty() && !hasIgnoredDirectory(it) }

        if (normalizedAssets.isEmpty() && normalizedModfiles.isEmpty()) return emptyList()

        // 合并 `textures/` 子目录到其所属父目录（好感度 .modfile + textures/*.png 是一个整体形态，不能把 textures 当独立形态）
        fun logicalDirOf(path: String): String {
            val rawDir = parentDirOf(path)
            val lastSeg = rawDir.substringAfterLast('/')
            return if (lastSeg.equals("textures", ignoreCase = true)) {
                parentDirOf(rawDir)
            } else {
                rawDir
            }
        }

        val dirAssets = LinkedHashMap<String, MutableList<String>>()
        val dirModfiles = LinkedHashMap<String, MutableList<String>>()
        val dirPreviews = LinkedHashMap<String, MutableList<String>>()
        for (p in normalizedAssets) {
            val dir = logicalDirOf(p)
            if (isDedicatedPreviewImage(p)) {
                dirPreviews.getOrPut(dir) { mutableListOf() }.add(p)
            } else {
                dirAssets.getOrPut(dir) { mutableListOf() }.add(p)
            }
        }
        for (m in normalizedModfiles) {
            dirModfiles.getOrPut(logicalDirOf(m)) { mutableListOf() }.add(m)
        }

        val allDirs = (dirAssets.keys + dirModfiles.keys).distinct()
        if (allDirs.size <= 1) return emptyList()

        val buckets = allDirs.map { dir ->
            val assets = dirAssets[dir].orEmpty()
            val modfiles = dirModfiles[dir].orEmpty()
            val previews = dirPreviews[dir].orEmpty()
            val leaves = assets.map(::leafLower)
            DirBucket(
                dir = dir,
                assets = assets,
                modfiles = modfiles,
                previews = previews,
                leavesLower = leaves.toSet(),
                hasSkelOrJson = leaves.any { isSkelName(it) || isSpineJsonCandidate(it) },
                hasAtlas = leaves.any(::isAtlasName),
                hasPng = leaves.any { it.endsWith(".png") },
                hasBd2Png = assets.any { leafLower(it).endsWith(".png") && ModContentInspector.looksLikeBd2AssetName(it) }
            )
        }

        val commonPrefix = commonDirPrefix(allDirs)

        // 1) 先检查「基底 Base + 差分覆盖子目录」模式：
        // 典型特征：存在一个完整 Spine 基底目录，且存在 >= 1 个非完备但包含同名/同角色替换贴图或骨骼的子目录。
        val completeSpines = buckets.filter { it.isCompleteSpine }
        val partialBuckets = buckets.filter {
            !it.isCompleteSpine && it.modfiles.isEmpty() && (it.hasPng || it.hasSkelOrJson || it.hasAtlas)
        }

        if (completeSpines.isNotEmpty() && partialBuckets.isNotEmpty()) {
            val baseBucket = pickBaseBucket(completeSpines, commonPrefix)
            if (baseBucket != null) {
                val baseStems = assetStemsOf(baseBucket.assets)
                val validPatches = partialBuckets.filter { patch ->
                    patch.dir != baseBucket.dir && isCompatiblePatch(baseBucket, baseStems, patch)
                }
                val otherStandalone = completeSpines.filter { it.dir != baseBucket.dir }
                if (validPatches.isNotEmpty()) {
                    val rawDirs = buildList {
                        add(baseBucket.dir)
                        otherStandalone.forEach { add(it.dir) }
                        validPatches.forEach { add(it.dir) }
                    }
                    val labels = buildCleanLabels(rawDirs, baseDir = baseBucket.dir)
                    val slices = ArrayList<VariantSlice>(rawDirs.size)

                    // (a) 基底默认形态
                    val (baseLbl, baseOrig) = labels.getValue(baseBucket.dir)
                    slices.add(
                        toSlice(
                            variantId = baseBucket.dir.ifEmpty { "__base__" },
                            label = baseLbl,
                            originDir = baseOrig,
                            orderedEntries = baseBucket.assets,
                            modfilePaths = baseBucket.modfiles,
                            previewEntryPath = selectBestPreviewEntry(baseBucket.previews, baseBucket.assets, emptyList())
                        )
                    )
                    // (b) 同包内其他完整独立形态（若有）
                    for (standalone in otherStandalone) {
                        val (sLbl, sOrig) = labels.getValue(standalone.dir)
                        slices.add(
                            toSlice(
                                variantId = standalone.dir.ifEmpty { "__root__" },
                                label = sLbl,
                                originDir = sOrig,
                                orderedEntries = standalone.assets,
                                modfilePaths = standalone.modfiles,
                                previewEntryPath = selectBestPreviewEntry(standalone.previews, standalone.assets, emptyList())
                            )
                        )
                    }
                    // (c) 基底 + 差分合成形态（基底未被覆盖文件在前，差分文件在后）
                    for (patch in validPatches) {
                        val (pLbl, pOrig) = labels.getValue(patch.dir)
                        val combined = mergeBaseAndPatch(baseBucket.assets, patch.assets)
                        slices.add(
                            toSlice(
                                variantId = patch.dir,
                                label = pLbl,
                                originDir = pOrig,
                                orderedEntries = combined,
                                modfilePaths = baseBucket.modfiles + patch.modfiles,
                                previewEntryPath = selectBestPreviewEntry(patch.previews, patch.assets, baseBucket.assets)
                            )
                        )
                    }
                    return slices
                }
            }
        }

        // 2) 再检查「并列完备形态子目录」模式：>= 2 个自完备形态目录
        val standaloneBuckets = buckets.filter { it.isStandaloneMod }
        if (standaloneBuckets.size >= 2) {
            val labels = buildCleanLabels(standaloneBuckets.map { it.dir }, baseDir = null)
            return standaloneBuckets.map { bucket ->
                val (lbl, orig) = labels.getValue(bucket.dir)
                toSlice(
                    variantId = bucket.dir.ifEmpty { "__root__" },
                    label = lbl,
                    originDir = orig,
                    orderedEntries = bucket.assets,
                    modfilePaths = bucket.modfiles,
                    previewEntryPath = selectBestPreviewEntry(bucket.previews, bucket.assets, emptyList())
                )
            }
        }

        return emptyList()
    }

    private fun pickBaseBucket(candidates: List<DirBucket>, commonRoot: String): DirBucket? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()
        return candidates.firstOrNull { it.dir.isEmpty() || it.dir == commonRoot }
            ?: candidates.firstOrNull { it.dir.substringAfterLast('/').lowercase() in baseDirAliases }
            ?: candidates.minByOrNull { it.dir.count { ch -> ch == '/' } }
    }

    private fun isCompatiblePatch(base: DirBucket, baseStems: Set<String>, patch: DirBucket): Boolean {
        val patchAssets = patch.assets.filter { path ->
            val l = leafLower(path)
            l.endsWith(".png") || isSkelName(l) || isAtlasName(l) || isSpineJsonCandidate(l)
        }
        if (patchAssets.isEmpty()) return false
        return patchAssets.any { path ->
            val leaf = leafLower(path)
            if (leaf in base.leavesLower) return@any true
            val stem = canonicalAssetStem(leaf)
            stem.isNotEmpty() && stem in baseStems
        }
    }

    private fun mergeBaseAndPatch(baseAssets: List<String>, patchAssets: List<String>): List<String> {
        val patchLeaves = patchAssets.mapTo(HashSet()) { leafLower(it) }
        val out = ArrayList<String>(baseAssets.size + patchAssets.size)
        for (b in baseAssets) {
            if (leafLower(b) !in patchLeaves) out.add(b)
        }
        out.addAll(patchAssets)
        return out
    }

    private fun selectBestPreviewEntry(
        dedicatedPreviews: List<String>,
        preferredAssets: List<String>,
        fallbackAssets: List<String>
    ): String? {
        if (dedicatedPreviews.isNotEmpty()) {
            return dedicatedPreviews.firstOrNull { path ->
                val l = leafLower(path)
                dedicatedPreviewKeywords.any { kw -> l.contains(kw) }
            } ?: dedicatedPreviews.first()
        }
        val preferredPngs = preferredAssets.filter { leafLower(it).endsWith(".png") }
        if (preferredPngs.isNotEmpty()) {
            return preferredPngs.firstOrNull { path ->
                val stem = leafLower(path).removeSuffix(".png")
                !trailingPageRegex.containsMatchIn(stem)
            } ?: preferredPngs.first()
        }
        return fallbackAssets.firstOrNull { leafLower(it).endsWith(".png") }
    }

    private fun isDedicatedPreviewImage(path: String): Boolean {
        val leaf = leafLower(path)
        val ext = leaf.substringAfterLast('.', "")
        if (ext in setOf("jpg", "jpeg", "webp")) return true
        if (ext == "png" && !ModContentInspector.looksLikeBd2AssetName(leaf)) {
            if (dedicatedPreviewKeywords.any { kw -> leaf.contains(kw) }) return true
        }
        return false
    }

    private fun toSlice(
        variantId: String,
        label: String,
        originDir: String,
        orderedEntries: List<String>,
        modfilePaths: List<String>,
        previewEntryPath: String?
    ): VariantSlice {
        val dedupedByLeaf = LinkedHashMap<String, String>()
        for (entry in orderedEntries) {
            dedupedByLeaf[leafLower(entry)] = displayLeaf(entry)
        }
        val stems = modfilePaths.mapNotNull { path ->
            val l = leafLower(path)
            if (l.endsWith(".modfile") && l != ".modfile") l.removeSuffix(".modfile") else null
        }.distinct()
        return VariantSlice(
            variantId = variantId,
            label = label,
            entryPaths = orderedEntries + modfilePaths,
            fileNames = dedupedByLeaf.values.toList(),
            modfileStems = stems,
            originDir = originDir,
            previewEntryPath = previewEntryPath
        )
    }

    private fun buildCleanLabels(dirs: List<String>, baseDir: String?): Map<String, Pair<String, String>> {
        val nonEmpty = dirs.filter { it.isNotEmpty() }
        val prefix = if (nonEmpty.size >= 2) commonDirPrefix(nonEmpty) else ""
        val rawList = ArrayList<Triple<String, String, String>>(dirs.size)

        dirs.forEachIndexed { idx, dir ->
            val stripped = when {
                dir.isEmpty() -> ""
                prefix.isNotEmpty() && dir == prefix -> ""
                prefix.isNotEmpty() && dir.startsWith("$prefix/") -> dir.removePrefix("$prefix/")
                else -> dir
            }
            val originDisplay = if (stripped.isEmpty()) "/" else "$stripped/"
            val prettified = prettifyVariantLabel(stripped, isBase = dir == baseDir, indexOneBased = idx + 1)
            rawList.add(Triple(dir, prettified, originDisplay))
        }

        val counts = rawList.groupingBy { it.second }.eachCount()
        val out = LinkedHashMap<String, Pair<String, String>>(dirs.size)
        val seenDup = HashMap<String, Int>()
        for ((dir, label, origin) in rawList) {
            val finalLabel = if ((counts[label] ?: 0) <= 1) {
                label
            } else {
                val seq = (seenDup[label] ?: 0) + 1
                seenDup[label] = seq
                val tail = dir.substringAfterLast('/').trim()
                if (tail.isNotEmpty() && !isMeaninglessRawLabel(tail)) "$label ($tail)" else "$label ($seq)"
            }
            out[dir] = finalLabel to origin
        }
        return out
    }

    internal fun prettifyVariantLabel(raw: String, isBase: Boolean, indexOneBased: Int = 1): String {
        val cleaned = raw.trim().trim('/').replace('/', ' ')
            .replace(Regex("[_]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return if (isBase) "默认原版" else "形态 $indexOneBased"
        if (isBase && cleaned.lowercase() in baseDirAliases) return "默认原版"
        if (isMeaninglessRawLabel(cleaned)) return "形态 $indexOneBased"
        return cleaned
    }

    private fun commonDirPrefix(dirs: List<String>): String {
        if (dirs.isEmpty()) return ""
        val split = dirs.map { if (it.isEmpty()) emptyList() else it.split('/') }
        val first = split.first()
        var len = 0
        while (len < first.size && split.all { len < it.size && it[len].equals(first[len], ignoreCase = true) }) {
            len++
        }
        return first.take(len).joinToString("/")
    }

    private fun assetStemsOf(paths: List<String>): Set<String> =
        paths.mapTo(HashSet()) { canonicalAssetStem(leafLower(it)) }.apply { remove("") }

    private fun canonicalAssetStem(leafLower: String): String {
        val base = when {
            leafLower.endsWith(".skel.bytes") -> leafLower.removeSuffix(".skel.bytes")
            leafLower.endsWith(".atlas.txt") -> leafLower.removeSuffix(".atlas.txt")
            else -> leafLower.substringBeforeLast('.', "")
        }
        return base.replace(trailingPageRegex, "")
    }

    private fun normalizeRelPath(path: String): String =
        path.replace('\\', '/').trim().trimStart('/').replace(Regex("/+"), "/")

    private fun parentDirOf(normalizedPath: String): String =
        normalizedPath.substringBeforeLast('/', "")

    private fun displayLeaf(normalizedPath: String): String =
        normalizedPath.substringAfterLast('/')

    private fun leafLower(normalizedPath: String): String =
        displayLeaf(normalizedPath).trim().lowercase()

    private fun hasIgnoredDirectory(normalizedPath: String): Boolean {
        val dir = parentDirOf(normalizedPath)
        if (dir.isEmpty()) return false
        return dir.split('/').any { seg ->
            seg.startsWith(".") || seg.lowercase() in ignoredDirNames
        }
    }

    private fun isSkelName(leafLower: String): Boolean =
        leafLower.endsWith(".skel") || leafLower.endsWith(".skel.bytes")

    private fun isAtlasName(leafLower: String): Boolean =
        leafLower.endsWith(".atlas") || leafLower.endsWith(".atlas.txt")

    private fun isSpineJsonCandidate(leafLower: String): Boolean =
        leafLower.endsWith(".json") &&
            !leafLower.equals("manifest.json", ignoreCase = true) &&
            !leafLower.equals("info.json", ignoreCase = true) &&
            !leafLower.equals("config.json", ignoreCase = true)
}
