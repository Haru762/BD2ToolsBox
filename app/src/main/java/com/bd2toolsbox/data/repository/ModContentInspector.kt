package com.bd2toolsbox.data.repository

import com.bd2toolsbox.data.model.ModDefect
import com.bd2toolsbox.data.model.ResolutionState
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CharsetEncoder
import java.nio.charset.CoderResult
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Content checks independent of Android, the character table and the resource index. */
object ModContentInspector {
    data class ZipInspection(
        val fileNames: List<String> = emptyList(),
        val modfileStems: List<String> = emptyList(),
        val modfilePaths: List<String> = emptyList(),
        val hasModfile: Boolean = modfileStems.isNotEmpty(),
        val defect: ModDefect? = null,
        val reason: String? = null
    )

    data class StructureDefect(val defect: ModDefect, val reason: String)

    private val bd2AssetName = Regex(
        "^(?:char\\d{4,}|cutscene_|illust_|specialillust|sepcialillust|npc\\d+|" +
            "storypack|pack\\d+|rhythm|ui_|icon_|bg_|monster|skill|guild|lobby|" +
            "minigame|event|atlas_|title|spine|skeleton)",
        RegexOption.IGNORE_CASE
    )
    private val archiveExtensions = setOf("zip", "rar", "7z", "tar", "gz")

    fun looksLikeBd2AssetName(name: String): Boolean = bd2AssetName.containsMatchIn(leaf(name))

    fun inspectZipStream(
        rawInput: InputStream,
        shouldIgnoreEntry: (String) -> Boolean,
        entryRejectionReason: (String) -> String?
    ): ZipInspection {
        try {
            rawInput.buffered().use { input ->
                input.mark(8)
                val header = mutableListOf<Int>()
                repeat(8) {
                    val byte = input.read()
                    if (byte >= 0) header.add(byte)
                }
                input.reset()
                fun startsWith(vararg bytes: Int) =
                    header.size >= bytes.size && bytes.indices.all { header[it] == bytes[it] }

                when {
                    header.isEmpty() -> return zipDefect(
                        ModDefect.CORRUPT_ARCHIVE, "文件大小为 0 字节（空文件）"
                    )
                    startsWith(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07) -> return zipDefect(
                        ModDefect.UNSUPPORTED_ARCHIVE,
                        "文件头为 RAR 格式（52 61 72 21），只是后缀被改成了 .zip"
                    )
                    startsWith(0x37, 0x7a, 0xbc, 0xaf, 0x27, 0x1c) -> return zipDefect(
                        ModDefect.UNSUPPORTED_ARCHIVE,
                        "文件头为 7z 格式（37 7A BC AF），只是后缀被改成了 .zip"
                    )
                    startsWith(0x55, 0x6e, 0x69, 0x74, 0x79, 0x46, 0x53, 0) -> return zipDefect(
                        ModDefect.PACKED_BUNDLE_ARCHIVE,
                        "文件本身是裸 UnityFS 产物（__data），后缀被误改成了 .zip"
                    )
                    startsWith(0x50, 0x4b, 0x05, 0x06) -> return zipDefect(
                        ModDefect.CORRUPT_ARCHIVE, "这是一个空的 ZIP 压缩包，内部没有任何文件"
                    )
                    !startsWith(0x50, 0x4b, 0x03, 0x04) -> return zipDefect(
                        ModDefect.CORRUPT_ARCHIVE, "文件头不是标准 ZIP（可能未下载完整或后缀错误）"
                    )
                }
                if (header.size > 6 && header[6] and 1 != 0) return encryptedZip()

                val fileNames = mutableListOf<String>()
                val modfileStems = mutableListOf<String>()
                val modfilePaths = mutableListOf<String>()
                val nestedArchives = mutableListOf<String>()
                var hasModfile = false
                var hasUnityDataEntry = false
                val trackedInput = ZipTailInputStream(input)
                ZipInputStream(trackedInput, utf8OrGbk).use { zip ->
                    var entries = 0L
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        if (!entry.isDirectory && entryRejectionReason(entry.name) == null) {
                            val name = leaf(entry.name)
                            when {
                                name.endsWith(".modfile") -> {
                                    // The repository ignores markers as assets; inspect them first.
                                    hasModfile = true
                                    modfilePaths.add(entry.name)
                                    name.removeSuffix(".modfile").takeIf { it.isNotEmpty() }
                                        ?.let(modfileStems::add)
                                }
                                shouldIgnoreEntry(entry.name) -> Unit
                                name == "__data" -> hasUnityDataEntry = true
                                name.substringAfterLast('.', "") in archiveExtensions ->
                                    nestedArchives.add(displayLeaf(entry.name))
                                else -> fileNames.add(entry.name)
                            }
                        }
                        // Drain even ignored entries: CRC/truncation errors must not pass as UNKNOWN.
                        zip.closeEntry()
                    }
                    trackedInput.requireCompleteZip(entries)
                }

                val hasSpine = fileNames.any { isSkel(leaf(it)) || isAtlas(leaf(it)) }
                val nestedSample = nestedArchives.take(2).joinToString("、")
                when {
                    fileNames.isEmpty() && !hasModfile -> return when {
                        hasUnityDataEntry -> zipDefect(
                            ModDefect.PACKED_BUNDLE_ARCHIVE,
                            "检测到安卓产物文件 __data 被封装在 ZIP 内，请解压出 <bundle>/<hash>/__data 目录结构"
                        )
                        nestedArchives.isNotEmpty() -> zipDefect(
                            ModDefect.NESTED_ARCHIVE,
                            "内含子压缩包：$nestedSample，未直接包含可识别的 Mod 资源"
                        )
                        else -> zipDefect(
                            ModDefect.NOT_MOD_CONTENT,
                            "压缩包内没有找到任何 .skel / .atlas / .png / .modfile 资源文件"
                        )
                    }
                    hasUnityDataEntry && !hasSpine && !hasModfile -> return zipDefect(
                        ModDefect.PACKED_BUNDLE_ARCHIVE,
                        "检测到安卓产物文件 __data 被封装在 ZIP 内，请解压为文件夹放入"
                    )
                    nestedArchives.isNotEmpty() && !hasSpine && !hasModfile &&
                        fileNames.none { leaf(it).endsWith(".png") && looksLikeBd2AssetName(it) } ->
                        return zipDefect(
                            ModDefect.NESTED_ARCHIVE,
                            "内含子压缩包：$nestedSample（外层仅有预览图或说明文件）"
                        )
                }
                return ZipInspection(
                    fileNames = fileNames.toList(),
                    modfileStems = modfileStems.toList(),
                    modfilePaths = modfilePaths.toList(),
                    hasModfile = hasModfile
                )
            }
        } catch (e: ZipException) {
            if (e.message?.let {
                    it.contains("encrypted", ignoreCase = true) || it.contains("password", ignoreCase = true)
                } == true
            ) return encryptedZip()
            return corruptZip(e)
        } catch (e: EOFException) {
            return corruptZip(e)
        } catch (e: IllegalArgumentException) {
            return corruptZip(e)
        }
    }

    fun inspectModStructure(
        fileNames: List<String>,
        hasModfile: Boolean,
        resolutionState: ResolutionState
    ): StructureDefect? {
        // Indexed mods may intentionally override just one component. Keep resolver INVALID too.
        if (resolutionState != ResolutionState.UNKNOWN) return null
        val names = fileNames.map(::leaf)
        val hasSkel = names.any(::isSkel)
        val hasAtlas = names.any(::isAtlas)
        val hasJson = names.any { it.endsWith(".json") }
        val hasPng = names.any { it.endsWith(".png") }
        val completeSpine = (hasSkel || hasJson) && hasAtlas && hasPng
        if ((hasSkel || hasAtlas) && !completeSpine) {
            val components = listOf(
                "骨骼（.skel/.json）" to (hasSkel || hasJson),
                "图集（.atlas）" to hasAtlas,
                "贴图（.png）" to hasPng
            )
            val present = components.filter { it.second }.joinToString("、") { it.first }
            val missing = components.filterNot { it.second }.joinToString("、") { it.first }
            return StructureDefect(
                ModDefect.INCOMPLETE_SPINE,
                "检测到 $present，但缺少配套的 $missing，无法构成完整 Spine 动画"
            )
        }
        if (hasModfile || completeSpine) return null
        if (!hasPng && names.any { it.endsWith(".jpg") || it.endsWith(".jpeg") }) {
            return StructureDefect(
                ModDefect.NOT_MOD_CONTENT,
                "仅包含 JPG 图片（${sampleFiles(fileNames)}），BD2 贴图与立绘 Mod 必须为 PNG 或完整 Spine 组件"
            )
        }
        if (names.any { it.endsWith(".png") && looksLikeBd2AssetName(it) }) return null
        if (names.any { it.endsWith(".dll") }) {
            return StructureDefect(
                ModDefect.NOT_MOD_CONTENT,
                "这是纯 PC 端 BepInEx 代码插件（.dll），不含可替换资源，无法在安卓端运行"
            )
        }
        return StructureDefect(
            ModDefect.NOT_MOD_CONTENT,
            "仅检测到 ${sampleFiles(fileNames)}，未发现 Spine 骨骼图集（.skel/.atlas）或符合 BD2 命名规范的贴图"
        )
    }

    fun describeGenuineUnknownMod(
        fileNames: List<String>,
        hasModfile: Boolean,
        resolverReason: String?
    ): String {
        val skeleton = fileNames.firstOrNull { isSkel(leaf(it)) || leaf(it).endsWith(".json") }
        val atlas = fileNames.firstOrNull { isAtlas(leaf(it)) }
        val png = fileNames.firstOrNull { leaf(it).endsWith(".png") }
        val proof = when {
            skeleton != null && atlas != null && png != null ->
                "已验证包含完整 Spine 组件（${sampleFiles(listOf(skeleton, atlas, png))} 等共 ${fileNames.size} 个文件）"
            hasModfile -> if (png != null) {
                "已验证包含 .modfile 配置与贴图（${sampleFiles(fileNames)}，资源文件共 ${fileNames.size} 个）"
            } else {
                "已验证包含 .modfile 配置（资源文件共 ${fileNames.size} 个）"
            }
            else -> "已验证包含 BD2 命名贴图（${sampleFiles(fileNames.filter {
                leaf(it).endsWith(".png") && looksLikeBd2AssetName(it)
            })}）"
        }
        val explanation = if (resolverReason?.contains("Resolver failed", ignoreCase = true) == true) {
            "，但本次资源索引解析未完成"
        } else {
            "，但当前资源索引未匹配到目标包"
        }
        return "$proof$explanation；若游戏刚更新，请在设置中点「重建资源索引」"
    }

    private fun leaf(name: String) = displayLeaf(name).trim().lowercase()
    private fun displayLeaf(name: String) = name.substringAfterLast('/').substringAfterLast('\\')
    private fun isSkel(name: String) = name.endsWith(".skel") || name.endsWith(".skel.bytes")
    private fun isAtlas(name: String) = name.endsWith(".atlas") || name.endsWith(".atlas.txt")
    private fun sampleFiles(names: List<String>) =
        names.take(3).joinToString("、", transform = ::displayLeaf).ifEmpty { "空目录或无资源文件" }

    private fun zipDefect(defect: ModDefect, reason: String) = ZipInspection(defect = defect, reason = reason)
    private fun encryptedZip() = zipDefect(
        ModDefect.CORRUPT_ARCHIVE, "压缩包带有密码加密，无法自动读取，请先手动解压"
    )
    private fun corruptZip(e: Exception) = zipDefect(
        ModDefect.CORRUPT_ARCHIVE,
        "压缩包结构损坏或下载不完整（${e.message?.take(60) ?: "读取中断"}）"
    )

    // ZIP supplies each whole filename to its decoder. Retry only malformed UTF-8 names as GBK,
    // without buffering/reopening the entire archive. The ZIP UTF-8 flag still takes precedence.
    internal val utf8OrGbk = object : Charset("ZIP-UTF8-or-GBK", emptyArray()) {
        private val gbk = Charset.forName("GBK")
        override fun contains(cs: Charset): Boolean = Charsets.UTF_8.contains(cs) || gbk.contains(cs)
        override fun newEncoder(): CharsetEncoder = Charsets.UTF_8.newEncoder()
        override fun newDecoder(): CharsetDecoder = object : CharsetDecoder(this, 1f, 1f) {
            override fun decodeLoop(input: ByteBuffer, output: CharBuffer): CoderResult {
                val decoded = try {
                    Charsets.UTF_8.newDecoder().decode(input.asReadOnlyBuffer())
                } catch (_: CharacterCodingException) {
                    try {
                        gbk.newDecoder().decode(input.asReadOnlyBuffer())
                    } catch (_: CharacterCodingException) {
                        return CoderResult.malformedForLength(1)
                    }
                }
                if (output.remaining() < decoded.remaining()) return CoderResult.OVERFLOW
                output.put(decoded)
                input.position(input.limit())
                return CoderResult.UNDERFLOW
            }
        }
    }

    // ZipInputStream accepts missing central directories. Keep only the bounded EOCD/comment
    // tail so even an archive truncated after its last valid local entry is rejected.
    private class ZipTailInputStream(private val source: InputStream) : InputStream() {
        private val tail = ByteArray(22 + 65535)
        private var position = 0
        private var total = 0L

        override fun read(): Int {
            val value = source.read()
            if (value >= 0) remember(byteArrayOf(value.toByte()), 0, 1)
            return value
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(bytes, offset, length)
            if (count > 0) remember(bytes, offset, count)
            return count
        }

        override fun close() = source.close()

        private fun remember(bytes: ByteArray, offset: Int, count: Int) {
            var start = offset
            var remaining = count
            while (remaining > 0) {
                val chunk = minOf(remaining, tail.size - position)
                bytes.copyInto(tail, position, start, start + chunk)
                position = (position + chunk) % tail.size
                start += chunk
                remaining -= chunk
            }
            total += count
        }

        fun requireCompleteZip(entries: Long) {
            val buffer = ByteArray(8192)
            while (read(buffer) != -1) { /* Include central-directory bytes not read by ZIP. */ }
            val size = minOf(total, tail.size.toLong()).toInt()
            val start = if (total >= tail.size) position else 0
            fun byte(index: Int) = tail[(start + index) % tail.size].toInt() and 0xff
            fun short(index: Int) = byte(index) or (byte(index + 1) shl 8)
            fun int(index: Int) = short(index).toLong() or (short(index + 2).toLong() shl 16)
            for (index in size - 22 downTo 0) {
                if (int(index) != 0x06054b50L || index + 22 + short(index + 20) != size) continue
                val count = short(index + 10)
                val directorySize = int(index + 12)
                val directoryOffset = int(index + 16)
                val endOffset = total - size + index
                if (entries == 0L || (count != 0xffff && count.toLong() != entries)) break
                if (directorySize != 0xffffffffL && directoryOffset != 0xffffffffL &&
                    directoryOffset + directorySize > endOffset
                ) break
                return
            }
            throw ZipException("ZIP end record is missing or incomplete")
        }
    }
}

/**
 * Include `.modfile` target names in resolver inputs when asset names do not already
 * identify a character or a special illustration. Paths are retained so callers can
 * use this for both ZIP entries and folder contents.
 */
internal fun buildModfileResolverFileNames(
    assetFileNames: List<String>,
    modfileStems: List<String>,
    existingFileId: String?,
): List<String> {
    if (modfileStems.isEmpty()) return assetFileNames

    val primaryStem = modfileStems.first()
    if (primaryStem.endsWith("_atlas_eventpackgui", ignoreCase = true) ||
        Regex("^pack\\d+_title\\d+$", RegexOption.IGNORE_CASE).matches(primaryStem)
    ) {
        return listOf("$primaryStem.png")
    }

    if (existingFileId != null) return assetFileNames

    val hasSpecialIllustTexture = assetFileNames.any { name ->
        val leaf = name.substringAfterLast('/').substringAfterLast('\\')
        leaf.startsWith("specialillust", ignoreCase = true) ||
            leaf.startsWith("sepcialillust", ignoreCase = true)
    }
    return if (hasSpecialIllustTexture) assetFileNames
    else assetFileNames + modfileStems.map { "$it.png" }
}

/**
 * Combine top-level mod asset files with files under `textures/` for a directory mod that has
 * both `.modfile` and a `textures/` subdirectory (e.g. Spine cutscene mods carrying extra
 * background PNGs in `textures/`, as well as `.modfile` + `textures/` wallpaper/affection mods).
 */
internal fun buildFolderModfileAssetNames(
    ownFileNames: List<String>,
    texturesDirName: String,
    textureFileNames: List<String>,
    isModAsset: (String) -> Boolean,
    isNonAssetAuxiliary: (String) -> Boolean,
): List<String> {
    val topAssets = ownFileNames.filter { isModAsset(it) && !isNonAssetAuxiliary(it) }
    val texAssets = textureFileNames.map { "$texturesDirName/$it" }
    return topAssets + texAssets
}
