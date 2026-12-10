package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 多形态自定义显示名称的本地持久化存储（纯 JVM，零 Android 依赖）。
 *
 * 绑定键优先使用 `源文件签名 + 形态相对标识`，重命名或移动归档、重新扫描目录后仍可保持映射；
 * 无源签名时回退至 URI 字符串绑定。仅在本地配置文件记录映射，不修改用户原始归档文件。
 */
class VariantAliasStore(
    val file: File,
    private val writer: AtomicFileWriter = AtomicFileWriter()
) {
    @Serializable
    private data class AliasPayload(
        val version: Int = SCHEMA_VERSION,
        val aliases: Map<String, String> = emptyMap()
    )

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadAll(): Map<String, String> = lock.withLock {
        readUnlocked()
    }

    fun getAlias(key: String): String? = lock.withLock {
        readUnlocked()[key]?.takeIf { it.isNotBlank() }
    }

    /**
     * 设置或清除指定形态的显示名称。
     * @param alias 非空白字符串时保存（截断至 [MAX_ALIAS_LENGTH] 字符）；null 或空白时移除映射恢复默认名称。
     */
    fun setAlias(key: String, alias: String?): Map<String, String> = lock.withLock {
        val normalizedKey = key.trim()
        if (normalizedKey.isEmpty()) return@withLock readUnlocked()
        val current = LinkedHashMap(readUnlocked())
        val cleaned = alias?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_ALIAS_LENGTH).orEmpty()
        if (cleaned.isEmpty()) {
            current.remove(normalizedKey)
        } else {
            current[normalizedKey] = cleaned
        }
        writeUnlocked(current)
        current.toMap()
    }

    private fun readUnlocked(): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return runCatching {
            val payload = json.decodeFromString(AliasPayload.serializer(), file.readText(Charsets.UTF_8))
            payload.aliases.filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    private fun writeUnlocked(map: Map<String, String>) {
        file.parentFile?.mkdirs()
        val payload = AliasPayload(version = SCHEMA_VERSION, aliases = map)
        val encoded = json.encodeToString(AliasPayload.serializer(), payload).toByteArray(Charsets.UTF_8)
        writer.write(file) { out -> out.write(encoded) }
    }

    companion object {
        const val FILENAME = "variant_aliases.json"
        const val SCHEMA_VERSION = 1
        const val MAX_ALIAS_LENGTH = 16

        fun bindingKey(
            sourceSignature: String?,
            variantId: String?,
            fallbackUri: String
        ): String {
            val sig = sourceSignature?.trim().orEmpty()
            val vid = variantId?.trim().orEmpty()
            return if (sig.isNotEmpty()) {
                "sig:$sig|var:${vid.ifEmpty { "__default__" }}"
            } else {
                "uri:${fallbackUri.trim()}"
            }
        }
    }
}
