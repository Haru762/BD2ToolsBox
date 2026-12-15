package com.bd2toolsbox.core.python

import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.fileaccess.SafeArchivePaths
import com.bd2toolsbox.core.log.AppLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 带 ECDSA P-256 数字签名校验的 Python 脚本热补丁管理器。
 *
 * 安全与稳定性边界：
 * 1. 仅接受经内置公钥（X.509 SPKI ECDSA P-256，`SHA256withECDSA`）验签通过的 `manifest.json`；
 * 2. 严格绑定 `targetVersionCode == currentVersionCode`：升级新版 APK 后旧补丁自动失效清理；
 * 3. 仅允许 `.py` 脚本相对路径，拒绝路径穿越、拒绝覆盖 `vendor/` 第三方库、限制总体积防 Zip 炸弹；
 * 4. 挂载或运行自检失败时支持一键记入 `broken.json` 熔断黑名单并回退内置脚本，绝不卡死闪退。
 */
object PythonHotfixManager {

    private const val TAG = "PythonHotfix"
    private const val SCHEMA_VERSION = 1
    private const val HOTFIX_DIR_NAME = "python_hotfix"
    private const val ACTIVE_POINTER_FILE = "active.json"
    private const val BROKEN_LIST_FILE = "broken.json"
    private const val EMBEDDED_MANIFEST_FILE = ".hotfix_manifest.json"

    private const val MAX_ARCHIVE_BYTES = 4L * 1024L * 1024L
    private const val MAX_TOTAL_EXTRACTED_BYTES = 12L * 1024L * 1024L
    private const val MAX_ZIP_ENTRIES = 128

    /** 内置官方热更验签公钥（ECDSA P-256 / prime256v1 X.509 SubjectPublicKeyInfo Base64）。 */
    const val DEFAULT_PUBLIC_KEY_SPKI_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE9dLDo6l7nxDiHemR4mBT8ToCR0lYeqNgoJzIQVO5n799BsO9A01tlcyvN//rJLWodqenisAG/mGOa48v3Kkj7w=="

    /** Release 资产文件名契约：`BD2-ToolsBox-pypatch-vc<versionCode>-r<revision>.zip` */
    val PATCH_ASSET_REGEX = Regex(
        "^BD2-ToolsBox-pypatch-vc(\\d+)-r(\\d+)\\.zip$",
        RegexOption.IGNORE_CASE,
    )

    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

    data class PatchAssetDescriptor(
        val name: String,
        val url: String,
        val bytes: Long,
        val targetVersionCode: Long,
        val revision: Int,
        val sha256: String = "",
    )

    data class InstalledHotfix(
        val targetVersionCode: Long,
        val revision: Int,
        val overlayDir: File,
        val relativeFiles: Set<String>,
        val note: String = "",
    ) {
        val stamp: String get() = "$targetVersionCode:$revision"
    }

    private val lock = Any()

    private val ALLOWED_PATCH_URL_PREFIXES = listOf(
        "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/",
        "https://github.com/Haru762/BD2ToolsBox/",
    )

    fun parsePatchAssetName(
        name: String,
        url: String = "",
        bytes: Long = 0L,
        sha256: String = "",
    ): PatchAssetDescriptor? {
        val match = PATCH_ASSET_REGEX.matchEntire(name.trim()) ?: return null
        val vc = match.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
        val rev = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val normSha = sha256.trim().lowercase(java.util.Locale.ROOT)
        if (normSha.isNotEmpty() && !SHA256_HEX_REGEX.matches(normSha)) return null
        return PatchAssetDescriptor(name.trim(), url, bytes, vc, rev, normSha)
    }

    /**
     * 解析独立 `hotfix` 静态分支上的 `index.json`，仅放行本仓库官方域名下的签名补丁条目。
     */
    fun parseHotfixIndex(
        body: String,
        rawBaseUrl: String = "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/hotfix/",
    ): List<PatchAssetDescriptor> {
        return try {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val schema = (root["schemaVersion"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1
        if (schema != SCHEMA_VERSION) return emptyList()
        val arr = root["patches"] as? JsonArray ?: return emptyList()
        val normalizedBase = if (rawBaseUrl.endsWith("/")) rawBaseUrl else "$rawBaseUrl/"
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val rawUrl = (obj["url"] as? JsonPrimitive)?.content?.trim().orEmpty()
            val resolvedUrl = when {
                rawUrl.isEmpty() -> "${normalizedBase}patches/$name"
                rawUrl.startsWith("https://") -> rawUrl
                !rawUrl.contains("://") && !rawUrl.startsWith("/") && ".." !in rawUrl.split("/") ->
                    normalizedBase + rawUrl.trimStart('/')
                else -> return@mapNotNull null
            }
            if (ALLOWED_PATCH_URL_PREFIXES.none { resolvedUrl.startsWith(it) }) {
                return@mapNotNull null
            }
            val size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
            val sha = (obj["sha256"] as? JsonPrimitive)?.content.orEmpty()
            val parsed = parsePatchAssetName(name = name, url = resolvedUrl, bytes = size, sha256 = sha)
                ?: return@mapNotNull null
            val explicitVc = (obj["targetVersionCode"] as? JsonPrimitive)?.content?.toLongOrNull()
            val explicitRev = (obj["revision"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (explicitVc != null && explicitVc != parsed.targetVersionCode) return@mapNotNull null
            if (explicitRev != null && explicitRev != parsed.revision) return@mapNotNull null
            parsed
        }
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to parse hotfix index.json", e)
            emptyList()
        }
    }

    fun verifyEcdsaP256(
        payload: ByteArray,
        signatureBase64: String,
        publicKeySpkiBase64: String = DEFAULT_PUBLIC_KEY_SPKI_BASE64,
    ): Boolean = try {
        val cleanKey = publicKeySpkiBase64.trim()
        val cleanSig = signatureBase64.trim()
        if (cleanKey.isEmpty() || cleanSig.isEmpty()) {
            false
        } else {
            val keyBytes = Base64.getDecoder().decode(cleanKey)
            val sigBytes = Base64.getDecoder().decode(cleanSig)
            val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(pubKey)
                update(payload)
                verify(sigBytes)
            }
        }
    } catch (_: Exception) {
        false
    }

    /** 当前已落盘且匹配 [currentVersionCode] 的热补丁修订号（无激活补丁时返回 0）。 */
    fun activeRevision(filesDir: File, currentVersionCode: Long): Int =
        resolveActiveOverlay(filesDir, currentVersionCode)?.revision ?: 0

    /**
     * 供 `ModCacheKey` 使用的热补丁版本戳（如 `"45:1"`；未激活时为 `""`）。
     * 补丁安装或回退后戳值立即改变，自动触发 `mod_cache.json` 重解析。
     */
    fun activeStamp(filesDir: File, currentVersionCode: Long? = null): String = synchronized(lock) {
        if (currentVersionCode != null) {
            return resolveActiveOverlay(filesDir, currentVersionCode)?.stamp.orEmpty()
        }
        val activeFile = File(rootDir(filesDir), ACTIVE_POINTER_FILE)
        if (!activeFile.isFile) return ""
        return try {
            val obj = Json.parseToJsonElement(activeFile.readText()) as? JsonObject ?: return ""
            val vc = obj["targetVersionCode"]?.jsonPrimitive?.longOrNull ?: return ""
            val rev = obj["revision"]?.jsonPrimitive?.intOrNull ?: return ""
            val dirName = obj["dir"]?.jsonPrimitive?.content.orEmpty()
            if (vc <= 0L || rev <= 0 || dirName.isBlank()) return ""
            if (isRevisionBrokenLocked(filesDir, vc, rev)) return ""
            val dir = File(rootDir(filesDir), dirName)
            if (!dir.isDirectory) "" else "$vc:$rev"
        } catch (_: Exception) {
            ""
        }
    }

    fun isRevisionBroken(filesDir: File, versionCode: Long, revision: Int): Boolean =
        synchronized(lock) { isRevisionBrokenLocked(filesDir, versionCode, revision) }

    private fun isRevisionBrokenLocked(filesDir: File, versionCode: Long, revision: Int): Boolean =
        "$versionCode:$revision" in loadBrokenSetLocked(filesDir)

    /**
     * 解析并校验当前可用的热补丁覆盖目录。
     * - 若 APK 已升级（`active.targetVersionCode != currentVersionCode`），自动清理旧版补丁目录并返回 null；
     * - 逐文件复核 SHA-256，防止磁盘半截损坏。
     */
    fun resolveActiveOverlay(filesDir: File, currentVersionCode: Long): InstalledHotfix? = synchronized(lock) {
        if (currentVersionCode <= 0L) return null
        val root = rootDir(filesDir)
        val activeFile = File(root, ACTIVE_POINTER_FILE)
        if (!activeFile.isFile) return null

        val pointer = try {
            Json.parseToJsonElement(activeFile.readText()) as? JsonObject
        } catch (_: Exception) {
            null
        }
        if (pointer == null) {
            activeFile.delete()
            return null
        }

        val vc = pointer["targetVersionCode"]?.jsonPrimitive?.longOrNull ?: -1L
        val rev = pointer["revision"]?.jsonPrimitive?.intOrNull ?: -1
        val dirName = pointer["dir"]?.jsonPrimitive?.content.orEmpty()
        if (vc != currentVersionCode || rev <= 0 || dirName.isBlank() || '/' in dirName || '\\' in dirName) {
            // APK 升级或指针非法：清空旧版本补丁，回归当前 APK 内置脚本
            purgeAllOverlaysLocked(root)
            return null
        }
        if (isRevisionBrokenLocked(filesDir, vc, rev)) {
            activeFile.delete()
            File(root, dirName).deleteRecursively()
            return null
        }

        val overlayDir = File(root, dirName)
        val manifestFile = File(overlayDir, EMBEDDED_MANIFEST_FILE)
        if (!overlayDir.isDirectory || !manifestFile.isFile) {
            activeFile.delete()
            return null
        }

        return try {
            val parsed = parseManifestJson(manifestFile.readBytes())
            if (parsed.targetVersionCode != currentVersionCode || parsed.revision != rev) {
                purgeAllOverlaysLocked(root)
                return null
            }
            for ((relPath, expectedHash) in parsed.files) {
                val f = File(overlayDir, relPath)
                if (!f.isFile || sha256Hex(f.readBytes()) != expectedHash) {
                    AppLog.w(TAG, "Hotfix file hash mismatch on disk; discarding vc$vc-r$rev ($relPath)")
                    markRevisionBrokenLocked(filesDir, vc, rev, "disk_hash_mismatch:$relPath")
                    return null
                }
            }
            InstalledHotfix(
                targetVersionCode = vc,
                revision = rev,
                overlayDir = overlayDir,
                relativeFiles = parsed.files.keys,
                note = parsed.note,
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to validate active Python hotfix; falling back to built-in", e)
            activeFile.delete()
            null
        }
    }

    /**
     * 验签并原子安装一份热补丁压缩包。
     * 任一安全校验未通过即抛异常，不修改现有激活状态。
     */
    fun installVerifiedArchive(
        filesDir: File,
        zipFile: File,
        currentVersionCode: Long,
        publicKeySpkiBase64: String = DEFAULT_PUBLIC_KEY_SPKI_BASE64,
    ): InstalledHotfix = synchronized(lock) {
        require(currentVersionCode > 0L) { "Invalid currentVersionCode: $currentVersionCode" }
        if (!zipFile.isFile) throw IOException("Hotfix archive missing: ${zipFile.path}")
        val archiveSize = zipFile.length()
        if (archiveSize <= 0L || archiveSize > MAX_ARCHIVE_BYTES) {
            throw IOException("Hotfix archive size out of bounds: $archiveSize bytes")
        }

        var manifestBytes: ByteArray? = null
        var signatureText: String? = null
        val payloadFiles = linkedMapOf<String, ByteArray>()
        var totalExtracted = 0L
        var entryCount = 0

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw SecurityException("Too many entries in hotfix archive")
                }
                val rawName = entry.name.replace('\\', '/')
                SafeArchivePaths.entryNameRejectionReason(rawName)?.let { reason ->
                    throw SecurityException("Unsafe entry path '$rawName': $reason")
                }
                if (entry.isDirectory) continue

                val bytes = readBoundedBytes(zis, MAX_TOTAL_EXTRACTED_BYTES - totalExtracted)
                totalExtracted += bytes.size
                when {
                    rawName == "manifest.json" -> manifestBytes = bytes
                    rawName == "manifest.sig" -> signatureText = bytes.toString(Charsets.UTF_8).trim()
                    rawName.startsWith("files/") -> {
                        val rel = rawName.removePrefix("files/")
                        validateAllowedPythonRelPath(rel)
                        if (payloadFiles.put(rel, bytes) != null) {
                            throw SecurityException("Duplicate file entry in hotfix archive: $rel")
                        }
                    }
                    else -> throw SecurityException("Unexpected entry in hotfix archive: $rawName")
                }
            }
        }

        val rawManifest = manifestBytes ?: throw SecurityException("Missing manifest.json in hotfix archive")
        val rawSig = signatureText ?: throw SecurityException("Missing manifest.sig in hotfix archive")
        if (!verifyEcdsaP256(rawManifest, rawSig, publicKeySpkiBase64)) {
            throw SecurityException("ECDSA P-256 signature verification failed for Python hotfix")
        }

        val manifest = parseManifestJson(rawManifest)
        if (manifest.targetVersionCode != currentVersionCode) {
            throw IllegalArgumentException(
                "Hotfix targetVersionCode=${manifest.targetVersionCode} does not match installed $currentVersionCode"
            )
        }
        if (isRevisionBrokenLocked(filesDir, currentVersionCode, manifest.revision)) {
            throw IllegalStateException("Hotfix vc$currentVersionCode-r${manifest.revision} is marked broken")
        }
        val currentRev = resolveActiveOverlay(filesDir, currentVersionCode)?.revision ?: 0
        if (manifest.revision <= currentRev) {
            throw IllegalArgumentException(
                "Hotfix revision ${manifest.revision} is not newer than active revision $currentRev"
            )
        }
        if (payloadFiles.keys != manifest.files.keys) {
            throw SecurityException(
                "Hotfix payload files (${payloadFiles.keys}) do not match signed manifest (${manifest.files.keys})"
            )
        }
        for ((rel, expectedHash) in manifest.files) {
            val actualHash = sha256Hex(payloadFiles.getValue(rel))
            if (actualHash != expectedHash) {
                throw SecurityException("SHA-256 mismatch for '$rel': expected $expectedHash, got $actualHash")
            }
        }

        val root = rootDir(filesDir).apply { mkdirs() }
        val stagingDir = File(root, "staging_${UUID.randomUUID().toString().replace("-", "")}")
        val targetDirName = "vc${currentVersionCode}_r${manifest.revision}"
        val targetDir = File(root, targetDirName)

        try {
            if (!stagingDir.mkdirs()) throw IOException("Cannot create hotfix staging dir")
            for ((rel, content) in payloadFiles) {
                val dest = File(stagingDir, rel)
                dest.parentFile?.mkdirs()
                AtomicFileWriter().write(dest) { it.write(content) }
            }
            AtomicFileWriter().write(File(stagingDir, EMBEDDED_MANIFEST_FILE)) { it.write(rawManifest) }

            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                throw IOException("Failed to promote hotfix staging dir to ${targetDir.name}")
            }

            val pointerJson = buildJsonObject {
                put("schemaVersion", SCHEMA_VERSION)
                put("targetVersionCode", currentVersionCode)
                put("revision", manifest.revision)
                put("dir", targetDirName)
            }.toString()
            AtomicFileWriter().write(File(root, ACTIVE_POINTER_FILE)) {
                it.write(pointerJson.toByteArray(Charsets.UTF_8))
            }

            // 清理其余旧目录，只留当前激活目录与元数据文件
            root.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name != targetDirName) {
                    runCatching { child.deleteRecursively() }
                }
            }

            AppLog.i(
                TAG,
                "Installed verified Python hotfix vc$currentVersionCode-r${manifest.revision}",
                fields = mapOf("files" to manifest.files.keys.joinToString(",")),
            )
            return InstalledHotfix(
                targetVersionCode = currentVersionCode,
                revision = manifest.revision,
                overlayDir = targetDir,
                relativeFiles = manifest.files.keys,
                note = manifest.note,
            )
        } finally {
            if (stagingDir.exists()) runCatching { stagingDir.deleteRecursively() }
        }
    }

    /** 挂载或模块自检抛错时调用：拉黑该修订号并回退到 APK 内置脚本。 */
    fun markRevisionBroken(filesDir: File, versionCode: Long, revision: Int, reason: String) {
        synchronized(lock) {
            markRevisionBrokenLocked(filesDir, versionCode, revision, reason)
        }
    }

    private fun markRevisionBrokenLocked(filesDir: File, versionCode: Long, revision: Int, reason: String) {
        val root = rootDir(filesDir).apply { mkdirs() }
        val broken = loadBrokenSetLocked(filesDir).toMutableSet()
        broken.add("$versionCode:$revision")
        val arr = buildJsonArray { broken.sorted().forEach { add(JsonPrimitive(it)) } }
        runCatching {
            AtomicFileWriter().write(File(root, BROKEN_LIST_FILE)) {
                it.write(arr.toString().toByteArray(Charsets.UTF_8))
            }
        }
        File(root, ACTIVE_POINTER_FILE).delete()
        File(root, "vc${versionCode}_r$revision").deleteRecursively()
        AppLog.e(TAG, "Marked Python hotfix vc$versionCode-r$revision as broken ($reason); rolled back to built-in")
    }

    fun diagnosticSummary(filesDir: File, currentVersionCode: Long): String = synchronized(lock) {
        val active = resolveActiveOverlay(filesDir, currentVersionCode)
        val broken = loadBrokenSetLocked(filesDir).filter { it.startsWith("$currentVersionCode:") }
        return buildString {
            if (active != null) {
                append("active (vc${active.targetVersionCode}-r${active.revision}, files=${active.relativeFiles.sorted().joinToString(",")})")
            } else {
                append("built-in (none active)")
            }
            if (broken.isNotEmpty()) {
                append(" | rolledBack=${broken.joinToString(",")}")
            }
        }
    }

    private data class ParsedManifest(
        val targetVersionCode: Long,
        val revision: Int,
        val files: Map<String, String>,
        val note: String,
    )

    private fun parseManifestJson(rawBytes: ByteArray): ParsedManifest {
        val root = Json.parseToJsonElement(rawBytes.toString(Charsets.UTF_8)) as? JsonObject
            ?: throw SecurityException("Hotfix manifest is not a JSON object")
        val schema = root["schemaVersion"]?.jsonPrimitive?.intOrNull
        if (schema != SCHEMA_VERSION) {
            throw IllegalArgumentException("Unsupported hotfix manifest schemaVersion: $schema")
        }
        val vc = root["targetVersionCode"]?.jsonPrimitive?.longOrNull
            ?.takeIf { it > 0L }
            ?: throw SecurityException("Invalid targetVersionCode in hotfix manifest")
        val rev = root["revision"]?.jsonPrimitive?.intOrNull
            ?.takeIf { it > 0 }
            ?: throw SecurityException("Invalid revision in hotfix manifest")
        val filesObj = root["files"] as? JsonObject
            ?: throw SecurityException("Missing files map in hotfix manifest")
        if (filesObj.isEmpty()) {
            throw SecurityException("Hotfix manifest files map cannot be empty")
        }
        val files = linkedMapOf<String, String>()
        for ((rel, hashEl) in filesObj) {
            validateAllowedPythonRelPath(rel)
            val hash = (hashEl as? JsonPrimitive)?.content?.trim()?.lowercase().orEmpty()
            if (!SHA256_HEX_REGEX.matches(hash)) {
                throw SecurityException("Invalid SHA-256 digest for '$rel' in hotfix manifest")
            }
            files[rel] = hash
        }
        val note = (root["note"] as? JsonPrimitive)?.content.orEmpty()
        return ParsedManifest(vc, rev, files, note)
    }

    private fun validateAllowedPythonRelPath(relPath: String) {
        if (relPath.isBlank() || !relPath.endsWith(".py")) {
            throw SecurityException("Hotfix only allows .py files, got: '$relPath'")
        }
        SafeArchivePaths.entryNameRejectionReason(relPath)?.let { reason ->
            throw SecurityException("Unsafe hotfix relative path '$relPath': $reason")
        }
        val firstSeg = relPath.substringBefore('/').lowercase()
        if (firstSeg == "vendor") {
            throw SecurityException("Hotfix is not allowed to override vendored packages: '$relPath'")
        }
    }

    private fun readBoundedBytes(input: ZipInputStream, maxRemaining: Long): ByteArray {
        if (maxRemaining < 0L) throw SecurityException("Hotfix extracted size exceeds limit")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxRemaining) {
                throw SecurityException("Hotfix extracted size exceeds limit")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun rootDir(filesDir: File): File = File(filesDir, HOTFIX_DIR_NAME)

    private fun purgeAllOverlaysLocked(root: File) {
        if (!root.exists()) return
        File(root, ACTIVE_POINTER_FILE).delete()
        root.listFiles()?.forEach { child ->
            if (child.isDirectory) runCatching { child.deleteRecursively() }
        }
    }

    private fun loadBrokenSetLocked(filesDir: File): Set<String> {
        val f = File(rootDir(filesDir), BROKEN_LIST_FILE)
        if (!f.isFile) return emptySet()
        return try {
            val arr = Json.parseToJsonElement(f.readText()) as? JsonArray ?: return emptySet()
            arr.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }
}
