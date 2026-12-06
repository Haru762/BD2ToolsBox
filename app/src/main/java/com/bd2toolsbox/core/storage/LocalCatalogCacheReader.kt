package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.model.PcExclusiveCatalogResult
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusiveTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException

internal enum class CatalogCacheTable(val stem: String) {
    PC_EXCLUSIVE_TARGETS("pc_exclusive_targets"),
    BUNDLE_META("bundle_meta");

    fun prefix(quality: String): String = "${stem}_${quality}_"
}

/** Reads derived catalog tables directly from filesDir, without starting the Python engine. */
object LocalCatalogCacheReader {
    fun normalizeQuality(quality: String): String = if (quality == "FHD") "HD" else quality

    fun readLatestPcExclusiveCatalog(filesDir: File, quality: String): PcExclusiveCatalogResult? =
        findLatest(filesDir, CatalogCacheTable.PC_EXCLUSIVE_TARGETS.prefix(normalizeQuality(quality)), decode = ::readTargets)
            ?.let { (version, targets) ->
                PcExclusiveCatalogResult(version = version, degraded = false, targets = targets)
            }

    fun readLatestBundleMeta(filesDir: File, quality: String): Pair<String, Map<String, Pair<Long, String>>>? =
        findLatest(filesDir, CatalogCacheTable.BUNDLE_META.prefix(normalizeQuality(quality)), decode = ::readBundleMeta)

    internal fun hasValidVersionAtLeast(
        filesDir: File, table: CatalogCacheTable, quality: String, seedVersion: String,
    ): Boolean {
        val prefix = table.prefix(quality)
        return when (table) {
            CatalogCacheTable.PC_EXCLUSIVE_TARGETS -> findLatest(filesDir, prefix, seedVersion, ::readTargets) != null
            CatalogCacheTable.BUNDLE_META -> findLatest(filesDir, prefix, seedVersion, ::readBundleMeta) != null
        }
    }

    private fun <T : Any> findLatest(
        filesDir: File,
        prefix: String,
        minVersion: String = "",
        decode: (JsonObject) -> T,
    ): Pair<String, T>? {
        val files = try {
            filesDir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return null

        // CDN versions are timestamp strings, so lexical order is also chronological.
        return files.asSequence()
            .mapNotNull { file ->
                val name = file.name
                if (!name.startsWith(prefix) || !name.endsWith(".json")) return@mapNotNull null
                val version = name.removeSuffix(".json").removePrefix(prefix)
                if (version.isBlank() || version < minVersion) null else version to file
            }
            .sortedWith(compareByDescending<Pair<String, File>> { it.first }.thenByDescending { it.second.lastModified() })
            .firstNotNullOfOrNull { (version, file) ->
                readTable(file, decode)?.let { version to it }
            }
    }

    private fun <T : Any> readTable(file: File, decode: (JsonObject) -> T): T? = try {
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        val schemaVersion = root["schemaVersion"] as? JsonPrimitive
        if (schemaVersion != null && !schemaVersion.isString && schemaVersion.intOrNull == 1) decode(root) else null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun readTargets(root: JsonObject): List<PcExclusiveTarget> =
        requireNotNull((root["targetsMap"] as? JsonObject)?.get("items")).jsonArray.map { item ->
            val target = item.jsonObject
            val bundleName = target["bundleName"].requireString()
            require(bundleName.isNotBlank())
            PcExclusiveTarget(
                bundleName = bundleName,
                bundleHash = target["bundleHash"].requireString(),
                sizeBytes = target["sizeBytes"].requireSize(),
                category = PcExclusiveCategory.fromWire(target["category"].requireString()),
                fileId = target["fileId"].requireString().ifBlank { bundleName },
                assetHint = target["assetHint"].requireString(),
            )
        }

    private fun readBundleMeta(root: JsonObject): Map<String, Pair<Long, String>> =
        requireNotNull(root["bundleMeta"]).jsonObject.mapValues { (name, value) ->
            val fields = value.jsonArray
            require(name.isNotBlank() && fields.size == 2)
            val hash = fields[1].requireString()
            require(hash.isNotBlank())
            fields[0].requireSize() to hash
        }

    private fun JsonElement?.requireString(): String =
        requireNotNull((this as? JsonPrimitive)?.takeIf { it.isString }).content

    private fun JsonElement?.requireSize(): Long =
        requireNotNull((this as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 })
}
