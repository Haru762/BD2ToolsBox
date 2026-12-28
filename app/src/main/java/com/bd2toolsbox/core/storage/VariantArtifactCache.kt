package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import java.io.File
import java.security.MessageDigest

/**
 * 多形态 / 已重打包产物的本地秒切缓存（纯 JVM File 实现，零 Android 依赖）。
 *
 * 解决痛点：
 * `staged_shared/<bundle>/<hash>/__data` 按目标 bundle 唯一命名，只能保留最后一次转换产物；
 * 同一套皮肤在形态 A / B / C 之间来回切换时，以往每次都要重新跑数十秒的 ASTC 重打包。
 *
 * 本缓存按「目标 bundle + 当前官方 hash 目录名 + 画质 + ASTC 开关 + 包内合成的所有 mod 指纹有序列表」
 * 计算确定性 SHA-256 键：
 * 1. 游戏版本更新导致 [officialHashDir] 变化时天然 miss，绝不会把旧版基底打出的包误装进新版；
 * 2. Mod 源文件被编辑或替换导致 `sourceSignature` / `bakedSkin` 变化时天然 miss；
 * 3. 多角色共用立绘 bundle 时，键完整覆盖同包并入的所有 mod 指纹，既能秒切又不丢同包其他角色；
 * 4. 内置 `UnityFS\0` 文件头校验与双阈值 LRU 淘汰（条数 + 总字节数），防止占满手机空间。
 */
data class ModVariantFingerprint(
    val modUri: String,
    val sourceSignature: String = "",
    val bakedSkin: String = ""
)

data class VariantCacheKeyInput(
    val bundleName: String,
    val officialHashDir: String,
    val quality: String,
    val useAstc: Boolean,
    val mods: List<ModVariantFingerprint>,
    val engineStamp: String = "",
) {
    fun cacheId(): String {
        val canonical = buildString {
            append("v1|")
            append(bundleName.trim()).append('|')
            append(officialHashDir.trim()).append('|')
            append(if (quality.equals("SD", ignoreCase = true)) "SD" else "HD").append('|')
            append(if (useAstc) "astc1" else "astc0").append('|')
            val trimmedStamp = engineStamp.trim()
            if (trimmedStamp.isNotEmpty()) {
                append("engine:").append(trimmedStamp).append('|')
            }
            for (mod in mods) {
                append(mod.modUri.length).append(':').append(mod.modUri).append(';')
                append(mod.sourceSignature.length).append(':').append(mod.sourceSignature).append(';')
                append(mod.bakedSkin.length).append(':').append(mod.bakedSkin).append('|')
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

class VariantArtifactCache(
    private val rootDir: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES
) {
    companion object {
        const val DEFAULT_MAX_ENTRIES = 28
        const val DEFAULT_MAX_TOTAL_BYTES = 640L * 1024L * 1024L
        private const val ENTRY_SUFFIX = ".unityfs"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private val UNITY_FS_MAGIC = byteArrayOf(
            'U'.code.toByte(), 'n'.code.toByte(), 'i'.code.toByte(), 't'.code.toByte(),
            'y'.code.toByte(), 'F'.code.toByte(), 'S'.code.toByte(), 0
        )

        fun isValidUnityFsFile(file: File): Boolean {
            if (!file.isFile || file.length() <= UNITY_FS_MAGIC.size) return false
            return runCatching {
                val head = ByteArray(UNITY_FS_MAGIC.size)
                val read = file.inputStream().use { it.read(head) }
                read == UNITY_FS_MAGIC.size && head.contentEquals(UNITY_FS_MAGIC)
            }.getOrDefault(false)
        }
    }

    private val lock = Any()

    private fun fileForId(id: String): File = File(rootDir, "$id$ENTRY_SUFFIX")

    fun hasCached(input: VariantCacheKeyInput): Boolean = synchronized(lock) {
        val f = fileForId(input.cacheId())
        if (!f.isFile) return false
        if (!isValidUnityFsFile(f)) {
            runCatching { f.delete() }
            return false
        }
        true
    }

    /**
     * 读取已验证的缓存文件并刷新 LRU 时间戳；若不存在或损坏则返回 null。
     */
    fun getVerified(input: VariantCacheKeyInput): File? = synchronized(lock) {
        val f = fileForId(input.cacheId())
        if (!f.isFile) return null
        if (!isValidUnityFsFile(f)) {
            runCatching { f.delete() }
            return null
        }
        runCatching { f.setLastModified(System.currentTimeMillis()) }
        f
    }

    /**
     * 将重打包产出的 `__data` 原子存入形态缓存，并触发 LRU 容量裁剪。
     */
    fun put(input: VariantCacheKeyInput, sourceFile: File): Boolean = synchronized(lock) {
        if (!isValidUnityFsFile(sourceFile)) return false
        return runCatching {
            rootDir.mkdirs()
            val dest = fileForId(input.cacheId())
            AtomicFileWriter(canOverwriteInPlace = { false }).write(dest) { out ->
                sourceFile.inputStream().use { it.copyTo(out, COPY_BUFFER_BYTES) }
            }
            dest.setLastModified(System.currentTimeMillis())
            evictIfNeededLocked(keepId = dest.name)
            true
        }.getOrDefault(false)
    }

    fun totalBytes(): Long = synchronized(lock) {
        rootDir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.name.endsWith(ENTRY_SUFFIX) }
            ?.sumOf { it.length() }
            ?: 0L
    }

    fun clearAll(): Int = synchronized(lock) {
        var removed = 0
        rootDir.listFiles()?.forEach { f ->
            if (runCatching { f.deleteRecursively() }.getOrDefault(false)) removed++
        }
        removed
    }

    private fun evictIfNeededLocked(keepId: String) {
        val entries = rootDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(ENTRY_SUFFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        var keptCount = 0
        var keptBytes = 0L
        for (file in entries) {
            val isJustWritten = file.name == keepId
            val len = file.length()
            val withinLimits = keptCount < maxEntries && (keptBytes + len <= maxTotalBytes || isJustWritten)
            if (withinLimits) {
                keptCount++
                keptBytes += len
            } else {
                runCatching { file.delete() }
            }
        }
    }
}
