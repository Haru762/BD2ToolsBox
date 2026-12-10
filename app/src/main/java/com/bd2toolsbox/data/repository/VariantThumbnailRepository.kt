package com.bd2toolsbox.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.ModVariantUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * 为多形态条目按需提取并缓存包内预览效果图或主贴图缩略图。
 *
 * 采用二级缓存（内存 LruCache + 本地 cacheDir/variant_thumbs/ 磁盘缓存），
 * 解码尺寸控制在长边 <= 640px，兼顾胶囊微缩图、卡片联动缩略图及对比弹窗清晰度。
 */
object VariantThumbnailRepository {

    private const val MAX_DECODE_EDGE = 640
    private val imageExts = setOf("png", "jpg", "jpeg", "webp")
    private val previewKeywords = listOf("preview", "预览", "效果", "示例", "thumb", "sample", "cover")

    private val memoryCache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = maxOf(1, value.byteCount / 1024)
    }

    private val negativeKeys = HashSet<String>()

    fun cacheKeyFor(mod: ModInfo): String {
        val raw = buildString {
            append(mod.uri.toString())
            append('|')
            append(mod.sourceSignature.orEmpty())
            append('|')
            append(mod.variantPreviewEntry.orEmpty())
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun peekMemory(mod: ModInfo): Bitmap? = synchronized(memoryCache) {
        memoryCache.get(cacheKeyFor(mod))
    }

    suspend fun loadThumbnail(context: Context, mod: ModInfo): Bitmap? {
        if (mod.kind != ModKind.PC_SOURCE) return null
        val key = cacheKeyFor(mod)
        synchronized(memoryCache) {
            memoryCache.get(key)?.let { return it }
            if (key in negativeKeys) return null
        }

        return withContext(Dispatchers.IO) {
            val diskDir = File(context.cacheDir, "variant_thumbs").apply { mkdirs() }
            val diskFile = File(diskDir, "$key.png")
            if (diskFile.isFile && diskFile.length() > 64L) {
                BitmapFactory.decodeFile(diskFile.absolutePath)?.let { bmp ->
                    synchronized(memoryCache) { memoryCache.put(key, bmp) }
                    return@withContext bmp
                }
            }

            val rawBytes = runCatching {
                if (mod.isDirectory) {
                    extractDirectoryImageBytes(context, mod)
                } else {
                    extractArchiveImageBytes(context, mod)
                }
            }.getOrNull()

            val decoded = rawBytes?.let { decodeSampledBitmap(it, MAX_DECODE_EDGE) }
            if (decoded != null) {
                runCatching {
                    diskFile.outputStream().buffered().use { out ->
                        decoded.compress(Bitmap.CompressFormat.PNG, 90, out)
                    }
                }
                synchronized(memoryCache) { memoryCache.put(key, decoded) }
            } else {
                synchronized(memoryCache) { negativeKeys.add(key) }
            }
            decoded
        }
    }

    private fun extractArchiveImageBytes(context: Context, mod: ModInfo): ByteArray? {
        val baseUri = ModVariantUri.baseUri(mod.uri)
        val preferredEntry = mod.variantPreviewEntry?.let(::normalizePath)
        val allowedSet = mod.variantEntryPaths.mapTo(HashSet(), ::normalizePath)

        val stream = context.contentResolver.openInputStream(baseUri) ?: return null
        var bestFallbackBytes: ByteArray? = null
        var bestFallbackScore = -1

        stream.buffered().use { buffered ->
            ZipInputStream(buffered, ModContentInspector.utf8OrGbk).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val norm = normalizePath(entry.name)
                        val leaf = norm.substringAfterLast('/').lowercase()
                        val ext = leaf.substringAfterLast('.', "")
                        if (ext in imageExts) {
                            if (preferredEntry != null && norm == preferredEntry) {
                                return readCappedBytes(zip)
                            }
                            val inScope = allowedSet.isEmpty() || norm in allowedSet ||
                                (mod.variantId != null && norm.startsWith("${normalizePath(mod.variantId)}/"))
                            if (inScope) {
                                val score = scoreImageLeaf(leaf, ext)
                                if (score > bestFallbackScore) {
                                    val candidate = readCappedBytes(zip)
                                    if (candidate != null) {
                                        bestFallbackBytes = candidate
                                        bestFallbackScore = score
                                    }
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        return bestFallbackBytes
    }

    private fun extractDirectoryImageBytes(context: Context, mod: ModInfo): ByteArray? {
        val baseUri = ModVariantUri.baseUri(mod.uri)
        val parentDocId = runCatching { DocumentsContract.getDocumentId(baseUri) }.getOrNull() ?: return null
        val targetRel = mod.variantPreviewEntry?.let(::normalizePath)
            ?: mod.variantEntryPaths.firstOrNull { it.substringAfterLast('.', "").lowercase() in imageExts }
                ?.let(::normalizePath)

        var currentDocId = parentDocId
        if (!targetRel.isNullOrEmpty()) {
            val segments = targetRel.split('/').filter { it.isNotEmpty() }
            for (seg in segments) {
                currentDocId = findChildDocumentId(context, baseUri, currentDocId, seg) ?: return null
            }
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(baseUri, currentDocId)
            return context.contentResolver.openInputStream(fileUri)?.use(::readCappedBytes)
        }

        // 单形态目录：直接枚举首张预览图或主贴图
        val bestDocId = findBestImageChildInDir(context, baseUri, parentDocId) ?: return null
        val fileUri = DocumentsContract.buildDocumentUriUsingTree(baseUri, bestDocId)
        return context.contentResolver.openInputStream(fileUri)?.use(::readCappedBytes)
    }

    private fun findChildDocumentId(context: Context, treeOrDocUri: Uri, parentDocId: String, targetName: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeOrDocUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (name.equals(targetName, ignoreCase = true)) return id
            }
        }
        return null
    }

    private fun findBestImageChildInDir(context: Context, treeOrDocUri: Uri, parentDocId: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeOrDocUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        var bestId: String? = null
        var bestScore = -1
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val leaf = (c.getString(1) ?: continue).lowercase()
                val ext = leaf.substringAfterLast('.', "")
                if (ext in imageExts) {
                    val s = scoreImageLeaf(leaf, ext)
                    if (s > bestScore) {
                        bestScore = s
                        bestId = id
                    }
                }
            }
        }
        return bestId
    }

    private fun scoreImageLeaf(leafLower: String, ext: String): Int {
        if (previewKeywords.any { leafLower.contains(it) }) return 100
        if (ext in setOf("jpg", "jpeg", "webp")) return 80
        val stem = leafLower.substringBeforeLast('.')
        if (!Regex("_\\d+$").containsMatchIn(stem)) return 60
        return 30
    }

    private fun readCappedBytes(input: java.io.InputStream, maxBytes: Int = 24 * 1024 * 1024): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > maxEdge * 2 || bounds.outHeight / sample > maxEdge * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val longest = maxOf(raw.width, raw.height)
        if (longest <= maxEdge) return raw
        val ratio = maxEdge.toFloat() / longest.toFloat()
        val targetW = maxOf(1, (raw.width * ratio).toInt())
        val targetH = maxOf(1, (raw.height * ratio).toInt())
        val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun normalizePath(p: String): String =
        p.replace('\\', '/').trim().trimStart('/').replace(Regex("/+"), "/")
}
