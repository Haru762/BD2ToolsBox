package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 多形态自定义显示名称与用户自定义标签胶囊的本地持久化存储（纯 JVM，零 Android 依赖）。
 *
 * 绑定键优先使用 `源文件签名 + 形态相对标识`，重命名或移动归档、重新扫描目录后仍可保持映射；
 * 无源签名时回退至 URI 字符串绑定。不预置任何官方标签，所有选项胶囊均由用户自主创建管理。
 */
class VariantAliasStore(
    val file: File,
    private val writer: AtomicFileWriter = AtomicFileWriter()
) {
    @Serializable
    private data class AliasPayload(
        val version: Int = SCHEMA_VERSION,
        val aliases: Map<String, String> = emptyMap(),
        val customTags: List<String> = emptyList()
    )

    data class StoreSnapshot(
        val aliases: Map<String, String>,
        val customTags: List<String>
    )

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadSnapshot(): StoreSnapshot = lock.withLock {
        val payload = readPayloadUnlocked()
        StoreSnapshot(payload.aliases, payload.customTags)
    }

    fun loadAll(): Map<String, String> = lock.withLock {
        readPayloadUnlocked().aliases
    }

    fun loadCustomTags(): List<String> = lock.withLock {
        readPayloadUnlocked().customTags
    }

    fun getAlias(key: String): String? = lock.withLock {
        readPayloadUnlocked().aliases[key]?.takeIf { it.isNotBlank() }
    }

    /**
     * 设置或清除指定形态的显示名称；非空名称同时沉淀至用户自定义标签列表（若尚不存在）。
     */
    fun setAlias(key: String, alias: String?, recordAsCustomTag: Boolean = true): StoreSnapshot = lock.withLock {
        val payload = readPayloadUnlocked()
        val normalizedKey = key.trim()
        if (normalizedKey.isEmpty()) return@withLock StoreSnapshot(payload.aliases, payload.customTags)

        val currentAliases = LinkedHashMap(payload.aliases)
        val currentTags = ArrayList(payload.customTags)
        val cleaned = cleanLabel(alias)
        if (cleaned.isEmpty()) {
            currentAliases.remove(normalizedKey)
        } else {
            currentAliases[normalizedKey] = cleaned
            if (recordAsCustomTag && currentTags.none { it == cleaned }) {
                currentTags.add(cleaned)
                if (currentTags.size > MAX_CUSTOM_TAGS) {
                    currentTags.removeAt(0)
                }
            }
        }
        writePayloadUnlocked(currentAliases, currentTags)
        StoreSnapshot(currentAliases.toMap(), currentTags.toList())
    }

    fun addCustomTag(tag: String): List<String> = lock.withLock {
        val cleaned = cleanLabel(tag)
        val payload = readPayloadUnlocked()
        if (cleaned.isEmpty() || payload.customTags.contains(cleaned)) {
            return@withLock payload.customTags
        }
        val next = ArrayList(payload.customTags)
        next.add(cleaned)
        while (next.size > MAX_CUSTOM_TAGS) {
            next.removeAt(0)
        }
        writePayloadUnlocked(payload.aliases, next)
        next.toList()
    }

    fun removeCustomTag(tag: String): List<String> = lock.withLock {
        val cleaned = cleanLabel(tag)
        val payload = readPayloadUnlocked()
        if (cleaned.isEmpty() || !payload.customTags.contains(cleaned)) {
            return@withLock payload.customTags
        }
        val next = payload.customTags.filterNot { it == cleaned }
        writePayloadUnlocked(payload.aliases, next)
        next
    }

    private fun cleanLabel(raw: String?): String =
        raw?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_ALIAS_LENGTH).orEmpty()

    private fun readPayloadUnlocked(): AliasPayload {
        if (!file.isFile) return AliasPayload()
        return runCatching {
            val raw = json.decodeFromString(AliasPayload.serializer(), file.readText(Charsets.UTF_8))
            val validAliases = raw.aliases.filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
            val validTags = raw.customTags.map(::cleanLabel).filter { it.isNotEmpty() }.distinct().takeLast(MAX_CUSTOM_TAGS)
            AliasPayload(version = SCHEMA_VERSION, aliases = validAliases, customTags = validTags)
        }.getOrDefault(AliasPayload())
    }

    private fun writePayloadUnlocked(aliases: Map<String, String>, customTags: List<String>) {
        file.parentFile?.mkdirs()
        val payload = AliasPayload(version = SCHEMA_VERSION, aliases = aliases, customTags = customTags)
        val encoded = json.encodeToString(AliasPayload.serializer(), payload).toByteArray(Charsets.UTF_8)
        writer.write(file) { out -> out.write(encoded) }
    }

    companion object {
        const val FILENAME = "variant_aliases.json"
        const val SCHEMA_VERSION = 1
        const val MAX_ALIAS_LENGTH = 16
        const val MAX_CUSTOM_TAGS = 24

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
