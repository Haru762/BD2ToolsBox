package com.bd2toolsbox.data.repository

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.log.AppLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GitHub Releases 的更新检查。
 *
 * 发现新版本后支持应用内下载安装：按本机架构自动选 release 里对应的 APK，
 * 走系统 DownloadManager 下载（通知栏有进度），完成后弹「安装」由用户确认拉起
 * 系统安装器 —— 不弹架构选择，也不再跳浏览器。
 *
 * 接口是 GitHub 的公开 API（2026-09 实测）：
 *
 *   GET https://api.github.com/repos/Haru762/BD2ToolsBox/releases/latest
 *   → { tag_name: "v0.2.4", body: "<markdown 更新说明>", html_url: ".../releases/tag/v0.2.4" }
 *
 * - 未登录调用有速率上限（每 IP 每小时 60 次），超了返回 403；仓库还没发过 release
 *   时是 404。两种都算「没拿到」，提示文案与断网一致
 * - tag_name 带 v 前缀（本项目发版都带），比较前统一去掉
 *
 * 沿用全项目惯例：HttpURLConnection + kotlinx.serialization，不引网络库。
 */
@Singleton
class UpdateRepository @Inject constructor(@ApplicationContext private val appContext: Context) {

    companion object {
        private const val TAG = "UpdateRepository"

        /** GitHub 的「最新正式版 release」端点（仅 GA）。 */
        private const val ENDPOINT_LATEST =
            "https://api.github.com/repos/Haru762/BD2ToolsBox/releases/latest"

        /** GitHub 的 release 列表端点（含 Pre-release 测试版与正式版）。 */
        private const val ENDPOINT_LIST =
            "https://api.github.com/repos/Haru762/BD2ToolsBox/releases?per_page=10"

        /** 拿不到 html_url 时的兜底 —— 地址总得有个能打开的。 */
        private const val RELEASES_PAGE = "https://github.com/Haru762/BD2ToolsBox/releases"

        /** GitHub 要求带 UA，缺了会被拒；内容无所谓，报上自己是谁即可。 */
        private const val UA = "Mozilla/5.0 (Linux; Android) BD2ToolsBox"

        /** 下载 id、期望文件元信息及更新通道的 prefs 键。 */
        private const val KEY_DL_ID = "download_id"
        private const val KEY_DL_EXPECTED_BYTES = "download_expected_bytes"
        private const val KEY_DL_FILE_NAME = "download_file_name"
        private const val KEY_DL_VERSION = "download_version"
        private const val KEY_DL_INTERNAL = "download_internal"
        private const val KEY_DL_INVALIDATED = "download_invalidated"
        private const val KEY_BETA_CHANNEL = "beta_channel_enabled"
        /** 独立静态热更分支索引地址（走 raw.githubusercontent.com CDN，零 Release 污染且不占 GitHub API 60/h 配额）。 */
        private const val HOTFIX_RAW_BASE = "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/hotfix/"
        private const val HOTFIX_INDEX_URL = "${HOTFIX_RAW_BASE}index.json"
        /** 应用进程内直连流式下载（不经过系统 DownloadManager，继承本应用代理并直接落入内部 filesDir/updates）。 */
        internal const val DIRECT_DOWNLOAD_ID = Long.MAX_VALUE - 1L

        private val RELEASE_APK_NAME = Regex(
            "BD2-ToolsBox-(v?[0-9][a-z0-9.+-]*)-(?:arm64-v8a|x86_64|armeabi-v7a|universal)\\.apk",
            RegexOption.IGNORE_CASE
        )

        private fun cleanVersion(version: String) =
            version.trim().removePrefix("v").removePrefix("V").trim()

        /** SemVer precedence; build metadata does not affect ordering. */
        fun compare(a: String, b: String): Int {
            val cleanA = cleanVersion(a).substringBefore('+')
            val cleanB = cleanVersion(b).substringBefore('+')
            val pa = cleanA.substringBefore('-').split('.')
            val pb = cleanB.substringBefore('-').split('.')
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val x = pa.getOrNull(i).orEmpty().takeWhile { it in '0'..'9' }
                val y = pb.getOrNull(i).orEmpty().takeWhile { it in '0'..'9' }
                compareNumeric(x, y).takeIf { it != 0 }?.let { return it }
            }
            val preA = cleanA.substringAfter('-', "")
            val preB = cleanB.substringAfter('-', "")
            if (preA.isEmpty() && preB.isEmpty()) return 0
            if (preA.isEmpty()) return 1 // 正式版 > 同主版本预发布版
            if (preB.isEmpty()) return -1
            val idsA = preA.split('.')
            val idsB = preB.split('.')
            for ((x, y) in idsA.zip(idsB)) {
                val numericX = x.isNotEmpty() && x.all { it in '0'..'9' }
                val numericY = y.isNotEmpty() && y.all { it in '0'..'9' }
                val order = when {
                    numericX && numericY -> compareNumeric(x, y)
                    numericX -> -1
                    numericY -> 1
                    else -> x.compareTo(y)
                }
                if (order != 0) return order
            }
            return idsA.size.compareTo(idsB.size)
        }

        private fun compareNumeric(a: String, b: String): Int {
            val x = a.trimStart('0')
            val y = b.trimStart('0')
            return x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
        }
    }

    /** 一个 release 里 App 用得到的那点东西。 */
    data class Release(
        /** 去掉 v 前缀的版本号，如 "0.3.5" 或 "0.3.5-beta.1"。 */
        val version: String,
        /** release 正文，markdown 原文（展示前的轻量去语法在 UI 层做）。 */
        val notes: String,
        /** release 页地址，应用内下载失败时仍可人工兜底。 */
        val htmlUrl: String,
        /** 这个 release 附带的全部 APK 资产。 */
        val apkAssets: List<ApkAsset> = emptyList(),
        /** 是否为 Beta 预发布版本。 */
        val isPrerelease: Boolean = false,
        /** 随 Release 附带的 Python 签名热补丁包（按 targetVersionCode 精确匹配本机版本）。 */
        val pyPatchAssets: List<com.bd2toolsbox.core.python.PythonHotfixManager.PatchAssetDescriptor> = emptyList()
    )

    /** release 里的一个 APK 资产。 */
    data class ApkAsset(
        val name: String,
        val url: String,
        val bytes: Long
    )

    /**
     * 手机上这版的 versionName（发版时由 APP_VERSION_NAME 注入，debug 包是 build.gradle
     * 里的默认值）。读不到时返回 "?"，界面上照常显示，不至于整行消失。
     */
    fun installedVersion(): String = try {
        appContext.packageManager
            .getPackageInfo(appContext.packageName, 0).versionName?.trim().orEmpty()
            .ifEmpty { "?" }
    } catch (e: Exception) {
        Log.w(TAG, "读不到自身版本号", e)
        "?"
    }

    fun installedVersionCode(): Long = try {
        packageVersionCode(appContext.packageManager.getPackageInfo(appContext.packageName, 0))
    } catch (_: Exception) {
        -1L
    }

    private fun packageVersionCode(info: PackageInfo): Long = try {
        PackageInfoCompat.getLongVersionCode(info).takeIf { it > 0L } ?: -1L
    } catch (_: Exception) {
        -1L
    }

    /** [version] 是否比手机上装的这版更新。 */
    fun isNewerThanInstalled(version: String): Boolean = compare(version, installedVersion()) > 0

    /** 是否启用了 Beta 测试版更新通道（默认关闭，仅接收 GA 稳定版）。 */
    fun isBetaChannelEnabled(): Boolean =
        dlPrefs().getBoolean(KEY_BETA_CHANNEL, installedVersion().substringBefore('+').contains('-'))

    @Synchronized
    fun setBetaChannelEnabled(enabled: Boolean) {
        if (enabled != isBetaChannelEnabled()) {
            dlPrefs().edit().putBoolean(KEY_BETA_CHANNEL, enabled).putBoolean(KEY_DL_INVALIDATED, true).apply()
        }
    }

    /**
     * 拉最新 release。
     * - GA 通道（默认）：请求 `/releases/latest`；
     * - Beta 通道：请求 `/releases?per_page=10`，包含 `prerelease` 测试版与正式版，取版本号最高的一版。
     */
    suspend fun fetchLatest(includeBeta: Boolean = isBetaChannelEnabled()): Release? = withContext(Dispatchers.IO) {
        if (includeBeta) {
            val listBody = httpGet(ENDPOINT_LIST)
            val newest = listBody?.let { parseReleaseList(it) }
            if (newest != null) return@withContext newest
        }
        val body = httpGet(ENDPOINT_LATEST) ?: return@withContext null
        parseRelease(body)
    }

    internal fun parseReleaseList(body: String): Release? = try {
        val arr = Json.parseToJsonElement(body) as? JsonArray
        val parsed = arr?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val isDraft = obj.bool("draft") == true
            if (isDraft) null else parseReleaseObject(obj)
        }
        val newest = parsed?.maxWithOrNull { a, b -> compare(a.version, b.version) }
        if (newest == null) {
            null
        } else {
            val allPatches = parsed.flatMap { it.pyPatchAssets }
                .distinctBy { "${it.targetVersionCode}:${it.revision}" }
            newest.copy(pyPatchAssets = allPatches)
        }
    } catch (e: Exception) {
        Log.w(TAG, "releases 列表解析失败", e)
        null
    }

    private fun parseRelease(body: String): Release? = try {
        val root = Json.parseToJsonElement(body) as? JsonObject
        if (root == null) null else parseReleaseObject(root)
    } catch (e: Exception) {
        Log.w(TAG, "release 响应解析失败", e)
        null
    }

    private fun parseReleaseObject(root: JsonObject): Release? {
        val version = cleanVersion(root.text("tag_name").orEmpty())
        if (version.isEmpty()) {
            Log.w(TAG, "release 响应里没有可用的 tag_name")
            return null
        }
        val isPre = root.bool("prerelease") == true || version.substringBefore('+').contains('-')
        return Release(
            version = version,
            notes = root.text("body").orEmpty(),
            htmlUrl = root.text("html_url")
                ?.takeIf { it.startsWith("https://") } ?: RELEASES_PAGE,
            apkAssets = parseApkAssets(root),
            isPrerelease = isPre,
            pyPatchAssets = parsePyPatchAssets(root)
        )
    }

    /** 一次 GET。非 200 与网络异常都返回 null。 */
    private fun httpGet(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 15000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            val status = conn.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                AppLog.w(TAG, "Update check HTTP non-200", fields = mapOf("status" to status, "url" to url))
                return null
            }
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "Update check request failed: $url", e)
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ---------------------------------------------------------------- 应用内下载

    private fun dlPrefs() =
        appContext.getSharedPreferences("update_download", Context.MODE_PRIVATE)

    @Volatile
    private var directDownloadActive: Boolean = false

    /** 上一次排队的下载 id；-1 表示没有。进程死过也还在（DownloadManager 是系统的）。 */
    fun currentDownloadId(): Long = dlPrefs().getLong(KEY_DL_ID, -1L)

    /** id 对应的下载是否已成功完成。 */
    fun isDownloadSuccessful(id: Long): Boolean {
        if (id < 0) return false
        if (id == DIRECT_DOWNLOAD_ID) return !directDownloadActive
        return try {
            downloadStatus(id) == DownloadManager.STATUS_SUCCESSFUL
        } catch (e: Exception) {
            Log.w(TAG, "查询下载状态失败", e)
            false
        }
    }

    /** 本 app 发起的下载是否仍在进行（含排队/暂停）。 */
    @Synchronized
    fun hasActiveDownload(): Boolean {
        if (directDownloadActive) return true
        val id = currentDownloadId()
        if (id < 0L || id == DIRECT_DOWNLOAD_ID) return false
        return try {
            // A channel switch invalidates installation, not the system's ongoing file write.
            when (downloadStatus(id)) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> true
                else -> false
            }
        } catch (e: Exception) {
            Log.w(TAG, "无法确认更新下载已结束，暂保留 APK", e)
            true
        }
    }

    internal var downloadStatus: (Long) -> Int? = ::queryDownloadStatus

    private fun queryDownloadStatus(id: Long): Int? {
        val manager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: throw IOException("DownloadManager 不可用")
        val cursor = manager.query(DownloadManager.Query().setFilterById(id))
            ?: throw IOException("无法查询下载记录")
        return cursor.use { if (it.moveToFirst()) it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null }
    }

    /**
     * 排队下载与本机架构对应的 APK。返回资产（名与字节数给完成后的提示用）；
     * release 没带 APK 或已有下载在进行中返回 null，由调用方提示。
     */
    @Synchronized
    fun startApkDownload(release: Release, betaChannel: Boolean = isBetaChannelEnabled()): ApkAsset? {
        if (betaChannel != isBetaChannelEnabled() || (!betaChannel && release.isPrerelease)) return null
        val asset = pickApkAsset(release) ?: return null
        if (!isApkName(asset.name) || hasActiveDownload()) return null
        val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: return null
        val prefs = dlPrefs()
        val previousId = currentDownloadId()
        if (previousId >= 0) dm.remove(previousId)
        if (prefs.getBoolean(KEY_DL_INTERNAL, false)) {
            prefs.getString(KEY_DL_FILE_NAME, null)?.takeIf(::isApkName)?.let {
                File(File(appContext.filesDir, "updates"), it).delete()
            }
        }
        updateDir().listFiles()?.forEach { it.delete() }
        val externalAvailable = appContext.getExternalFilesDir(null) != null
        val req = DownloadManager.Request(Uri.parse(asset.url))
            .setTitle(asset.name)
            .setDescription("BD2 ToolsBox ${release.version}")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        // DownloadManager cannot write into filesDir. With no external volume, use its own
        // storage and copy the verified download into filesDir after it completes.
        if (externalAvailable) req.setDestinationInExternalFilesDir(appContext, null, "updates/${asset.name}")
        prefs.edit()
            .putLong(KEY_DL_ID, dm.enqueue(req))
            .putLong(KEY_DL_EXPECTED_BYTES, asset.bytes)
            .putString(KEY_DL_FILE_NAME, asset.name)
            .putString(KEY_DL_VERSION, release.version)
            .putBoolean(KEY_DL_INTERNAL, !externalAvailable)
            .putBoolean(KEY_DL_INVALIDATED, false)
            .apply()
        return asset
    }

    fun isApkDownloaded(release: Release): Boolean {
        val asset = pickApkAsset(release) ?: return false
        val prefs = dlPrefs()
        val recordedVersion = prefs.getString(KEY_DL_VERSION, null)?.takeIf(String::isNotBlank)
        if (recordedVersion?.let { compare(it, release.version) != 0 } == true ||
            prefs.getString(KEY_DL_FILE_NAME, null) != asset.name
        ) return false
        val file = downloadedApkFile() ?: return false
        return file.name == asset.name && validLength(file, asset.bytes)
    }

    /** 下载完成后的完整 APK 文件；下载未完成、空文件或字节数不符均返回 null。 */
    fun downloadedApkFile(): File? {
        val prefs = dlPrefs()
        val id = currentDownloadId()
        // An allocated file can already have its final length before the first bytes arrive.
        if (prefs.getBoolean(KEY_DL_INVALIDATED, false) || id < 0 || !isDownloadSuccessful(id)) return null
        val recordedVersion = prefs.getString(KEY_DL_VERSION, null)
        if (!recordedVersion.isNullOrBlank() && isVersionAlreadyInstalledOrOlder(recordedVersion)) {
            purgeStaleCompletedDownload(id, null)
            return null
        }

        val name = prefs.getString(KEY_DL_FILE_NAME, null)?.takeIf(::isApkName) ?: return null
        val internal = prefs.getBoolean(KEY_DL_INTERNAL, false)
        val target = downloadTarget(name, internal) ?: return null
        val expectedBytes = prefs.getLong(KEY_DL_EXPECTED_BYTES, -1L)
        val candidate = if (internal) materializeInternalApk(id, target, expectedBytes) ?: return null else target
        if (!validLength(candidate, expectedBytes) ||
            id != currentDownloadId() || prefs.getBoolean(KEY_DL_INVALIDATED, false)
        ) return null
        if (isCandidateAlreadyInstalledOrOlder(candidate, name, recordedVersion)) {
            purgeStaleCompletedDownload(id, candidate)
            return null
        }
        return candidate.takeIf {
            validLength(it, expectedBytes) && id == currentDownloadId() && !prefs.getBoolean(KEY_DL_INVALIDATED, false)
        }
    }

    internal fun extractVersionFromApkName(fileName: String): String? =
        RELEASE_APK_NAME.matchEntire(fileName)?.groupValues?.get(1)?.let(::cleanVersion)

    private fun isVersionAlreadyInstalledOrOlder(version: String): Boolean =
        installedVersion().let { it != "?" && compare(version, it) <= 0 }

    private fun isCandidateAlreadyInstalledOrOlder(
        candidate: File,
        expectedName: String,
        recordedVersion: String?
    ): Boolean {
        val recorded = recordedVersion?.takeIf(String::isNotBlank)
        if (recorded != null && isVersionAlreadyInstalledOrOlder(recorded)) return true

        val archive = runCatching {
            appContext.packageManager.getPackageArchiveInfo(candidate.absolutePath, 0)
        }.getOrNull()
        if (archive == null) {
            return recorded == null &&
                extractVersionFromApkName(expectedName)?.let(::isVersionAlreadyInstalledOrOlder) == true
        }
        val archivePackageName: String? = archive.packageName // May be absent in archive metadata or JVM stubs.
        if (archivePackageName != null && archivePackageName != appContext.packageName) return false
        if (archive.versionName?.takeIf(String::isNotBlank)?.let(::isVersionAlreadyInstalledOrOlder) == true) return true
        val archiveCode = packageVersionCode(archive)
        return archiveCode > 0L && installedVersionCode().let { it > 0L && archiveCode <= it }
    }

    @Synchronized
    fun purgeStaleCompletedDownload(id: Long, candidate: File?) {
        if (id < 0L || id != currentDownloadId() || hasActiveDownload()) return
        synchronized(internalApkLock) {
            dlPrefs().edit()
                .remove(KEY_DL_ID)
                .remove(KEY_DL_EXPECTED_BYTES)
                .remove(KEY_DL_FILE_NAME)
                .remove(KEY_DL_VERSION)
                .remove(KEY_DL_INTERNAL)
                .remove(KEY_DL_INVALIDATED)
                .apply()

            try {
                candidate?.takeIf { it.isFile && isApkName(it.name) }?.delete()
                // A download can have been stored internally before external storage became available.
                val baseDirs = listOfNotNull(appContext.getExternalFilesDir(null), appContext.filesDir).distinct()
                for (baseDir in baseDirs) {
                    File(baseDir, "updates").listFiles()?.forEach { file ->
                        if (file.isFile && isApkName(file.name)) file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to delete stale update APKs", e)
            }
        }
        try {
            if (id != DIRECT_DOWNLOAD_ID) {
                (appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager)?.remove(id)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to remove stale update download", e)
        }
    }

    private val internalApkLock = Any()

    private fun downloadTarget(name: String, internal: Boolean): File? {
        val baseDir = if (internal) appContext.filesDir else appContext.getExternalFilesDir(null)
        return baseDir?.let { File(File(it, "updates"), name) }
    }

    private fun materializeInternalApk(id: Long, target: File, expectedBytes: Long): File? =
        synchronized(internalApkLock) {
            if (id != currentDownloadId() || dlPrefs().getBoolean(KEY_DL_INVALIDATED, false)) return@synchronized null
            if (validLength(target, expectedBytes)) return@synchronized target
            val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return@synchronized null
            try {
                AtomicFileWriter().write(target, verifyBeforeCommit = { staged ->
                    if (!validLength(staged, expectedBytes) || id != currentDownloadId() ||
                        dlPrefs().getBoolean(KEY_DL_INVALIDATED, false)
                    ) throw IOException("APK 下载记录已失效或大小不符")
                }) { out ->
                    ParcelFileDescriptor.AutoCloseInputStream(dm.openDownloadedFile(id)).use { it.copyTo(out) }
                }
                target
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "无法读取已完成的更新包", e)
                null
            }
        }

    private fun validLength(file: File, expectedBytes: Long): Boolean =
        file.isFile && file.length() > 0 && (expectedBytes <= 0 || file.length() == expectedBytes)

    private fun isApkName(name: String): Boolean =
        name.endsWith(".apk", ignoreCase = true) && '/' !in name && '\\' !in name

    internal fun updateDir(): File =
        File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "updates").apply { mkdirs() }

    internal var supportedAbisProvider: () -> List<String> = {
        Build.SUPPORTED_ABIS?.toList().orEmpty()
    }

    /**
     * 按设备 ABI 优先序选包；没有明确匹配时不回退到未知架构资产。
     */
    fun pickInstallableAsset(release: Release): ApkAsset? =
        pickApkAsset(release)?.takeIf { isApkName(it.name) }

    private fun pickApkAsset(release: Release): ApkAsset? {
        return UpdateApkSelection.select(release.apkAssets, supportedAbisProvider())
    }

    /**
     * 在应用进程内直连流式下载更新 APK 到内部 `filesDir/updates/`。
     * - 完整继承本应用的分应用 VPN / 代理配置（规避系统 DownloadManager 不走代理的问题）；
     * - 直接落入 `<files-path>` 内部存储，规避 ColorOS / Realme 安装器对 `Android/data` 的拦截；
     * - 支持协程取消与实时字节进度回调。
     */
    suspend fun downloadApkDirect(
        release: Release,
        betaChannel: Boolean = isBetaChannelEnabled(),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        if (betaChannel != isBetaChannelEnabled() || (!betaChannel && release.isPrerelease)) {
            throw IOException("更新通道已变更，请重新检查更新")
        }
        val asset = pickInstallableAsset(release)
            ?: throw IOException("当前版本没有适配本设备架构的安装包")
        synchronized(this@UpdateRepository) {
            if (hasActiveDownload()) throw IOException("已有更新下载正在进行")
            directDownloadActive = true
        }
        try {
            val prefs = dlPrefs()
            val prevId = currentDownloadId()
            if (prevId >= 0L && prevId != DIRECT_DOWNLOAD_ID) {
                runCatching {
                    (appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager)?.remove(prevId)
                }
            }
            val internalUpdates = File(appContext.filesDir, "updates").apply { mkdirs() }
            internalUpdates.listFiles()?.forEach { file ->
                if (file.isFile && file.name != asset.name) file.delete()
            }
            updateDir().listFiles()?.forEach { file ->
                if (file.isFile && isApkName(file.name)) file.delete()
            }
            val target = File(internalUpdates, asset.name)
            prefs.edit()
                .putLong(KEY_DL_ID, DIRECT_DOWNLOAD_ID)
                .putLong(KEY_DL_EXPECTED_BYTES, asset.bytes)
                .putString(KEY_DL_FILE_NAME, asset.name)
                .putString(KEY_DL_VERSION, release.version)
                .putBoolean(KEY_DL_INTERNAL, true)
                .putBoolean(KEY_DL_INVALIDATED, false)
                .apply()

            var currentUrl = asset.url
            var redirects = 0
            var conn: HttpURLConnection? = null
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val opened = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 15000
                        readTimeout = 30000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", UA)
                        setRequestProperty("Accept", "application/octet-stream, */*")
                    }
                    val code = opened.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val location = opened.getHeaderField("Location")?.trim().orEmpty()
                        opened.disconnect()
                        if (location.isEmpty() || ++redirects > 6) {
                            throw IOException("下载链接重定向异常 (HTTP $code)")
                        }
                        currentUrl = URL(URL(currentUrl), location).toString()
                        continue
                    }
                    if (code != HttpURLConnection.HTTP_OK) {
                        opened.disconnect()
                        throw IOException("HTTP $code")
                    }
                    conn = opened
                    break
                }
                val activeConn = requireNotNull(conn)
                val headerLen = activeConn.contentLengthLong
                val totalBytes = when {
                    asset.bytes > 0L -> asset.bytes
                    headerLen > 0L -> headerLen
                    else -> 0L
                }
                val callerContext = currentCoroutineContext()
                onProgress(0L, totalBytes)
                AtomicFileWriter().write(target, verifyBeforeCommit = { staged ->
                    if (!validLength(staged, asset.bytes)) {
                        throw IOException("安装包字节校验未通过（已下载 ${staged.length()} / 期望 ${asset.bytes}）")
                    }
                }) { out ->
                    activeConn.inputStream.use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = 0L
                        var lastEmitMs = 0L
                        while (true) {
                            callerContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buffer, 0, n)
                            downloaded += n
                            val now = SystemClock.uptimeMillis()
                            if (now - lastEmitMs >= 80L) {
                                lastEmitMs = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        onProgress(downloaded, totalBytes)
                    }
                }
                target
            } finally {
                conn?.disconnect()
            }
        } catch (cancelled: CancellationException) {
            dlPrefs().edit().putBoolean(KEY_DL_INVALIDATED, true).apply()
            throw cancelled
        } catch (failure: Exception) {
            dlPrefs().edit().putBoolean(KEY_DL_INVALIDATED, true).apply()
            throw failure
        } finally {
            synchronized(this@UpdateRepository) {
                directDownloadActive = false
            }
        }
    }

    /**
     * 将已校验通过的更新 APK 另存一份到系统公共 `Download/` 目录（供 OEM 安装器受限机型手动点击安装）。
     */
    fun exportDownloadedApkToPublicDownloads(): String? {
        val apk = downloadedApkFile() ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, apk.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                val out = resolver.openOutputStream(uri) ?: throw IOException("无法打开 Download 输出流")
                out.use { sink -> apk.inputStream().use { src -> src.copyTo(sink) } }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                "Download/${apk.name}"
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                Log.w(TAG, "导出更新包到 Download 失败", e)
                null
            }
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val dest = File(dir, apk.name)
                apk.copyTo(dest, overwrite = true)
                "Download/${dest.name}"
            }.getOrNull()
        }
    }

    private fun parseApkAssets(root: JsonObject): List<ApkAsset> = try {
        (root["assets"] as? JsonArray)
            ?.mapNotNull { el ->
                val a = el as? JsonObject ?: return@mapNotNull null
                val name = a.text("name")?.takeIf(::isApkName) ?: return@mapNotNull null
                val url = a.text("browser_download_url")?.takeIf { it.startsWith("https://") }
                    ?: return@mapNotNull null
                ApkAsset(name, url, a.long("size") ?: 0L)
            }.orEmpty()
    } catch (e: Exception) {
        Log.w(TAG, "assets 解析失败", e)
        emptyList()
    }

    private fun parsePyPatchAssets(
        root: JsonObject
    ): List<com.bd2toolsbox.core.python.PythonHotfixManager.PatchAssetDescriptor> = try {
        (root["assets"] as? JsonArray)
            ?.mapNotNull { el ->
                val a = el as? JsonObject ?: return@mapNotNull null
                val name = a.text("name").orEmpty()
                val url = a.text("browser_download_url")?.takeIf { it.startsWith("https://") }
                    ?: return@mapNotNull null
                com.bd2toolsbox.core.python.PythonHotfixManager.parsePatchAssetName(
                    name = name,
                    url = url,
                    bytes = a.long("size") ?: 0L,
                )
            }.orEmpty()
    } catch (e: Exception) {
        Log.w(TAG, "pypatch assets 解析失败", e)
        emptyList()
    }

    fun activePythonHotfixRevision(): Int {
        val vc = installedVersionCode()
        if (vc <= 0L) return 0
        return com.bd2toolsbox.core.python.PythonHotfixManager.activeRevision(appContext.filesDir, vc)
    }

    private fun fetchHotfixIndexPatches(): List<com.bd2toolsbox.core.python.PythonHotfixManager.PatchAssetDescriptor> {
        var conn: HttpURLConnection? = null
        return try {
            val bust = System.currentTimeMillis() / 60_000L
            conn = (URL("$HOTFIX_INDEX_URL?t=$bust").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Cache-Control", "no-cache")
            }
            when (conn.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    com.bd2toolsbox.core.python.PythonHotfixManager.parseHotfixIndex(body, HOTFIX_RAW_BASE)
                }
                HttpURLConnection.HTTP_NOT_FOUND -> emptyList()
                else -> {
                    AppLog.d(TAG, "Hotfix index HTTP ${conn.responseCode}")
                    emptyList()
                }
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 从独立 `hotfix` 静态分支拉取 `index.json`，检查并静默安装适用于本机 `versionCode` 的最新签名 Python 热补丁。
     * 无需发布 GitHub Release，Release 下载页不挂载任何 `.zip`；返回新生效的补丁 `revision`（无新补丁返回 `0`）。
     */
    suspend fun syncPythonHotfix(release: Release? = null): Int = withContext(Dispatchers.IO) {
        val vc = installedVersionCode()
        if (vc <= 0L) return@withContext 0
        val filesDir = appContext.filesDir ?: return@withContext 0
        val branchPatches = fetchHotfixIndexPatches()
        val allPatches = (branchPatches + release?.pyPatchAssets.orEmpty())
            .distinctBy { "${it.targetVersionCode}:${it.revision}" }
        if (allPatches.isEmpty()) return@withContext 0

        val currentRev = com.bd2toolsbox.core.python.PythonHotfixManager.activeRevision(filesDir, vc)
        val candidate = allPatches
            .filter {
                it.targetVersionCode == vc &&
                    it.revision > currentRev &&
                    !com.bd2toolsbox.core.python.PythonHotfixManager.isRevisionBroken(filesDir, vc, it.revision)
            }
            .maxByOrNull { it.revision }
            ?: return@withContext 0

        val tmpZip = File(appContext.cacheDir, "pypatch_dl_${vc}_r${candidate.revision}.zip")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 20000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w(TAG, "Python hotfix download non-200: ${conn.responseCode} (${candidate.name})")
                return@withContext 0
            }
            val jobCtx = currentCoroutineContext()
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            AtomicFileWriter(canOverwriteInPlace = { true }).write(tmpZip) { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        jobCtx.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 4L * 1024L * 1024L) {
                            throw IOException("Python hotfix exceeds 4 MiB limit")
                        }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            if (candidate.sha256.isNotEmpty()) {
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(candidate.sha256, ignoreCase = true)) {
                    throw SecurityException("Hotfix outer zip SHA-256 mismatch for ${candidate.name}")
                }
            }
            val installed = com.bd2toolsbox.core.python.PythonHotfixManager.installVerifiedArchive(
                filesDir = filesDir,
                zipFile = tmpZip,
                currentVersionCode = vc,
            )
            com.bd2toolsbox.core.python.PythonRuntime.applyActiveHotfix(appContext, forceReload = true)
            // 复核挂载后未被自检熔断回退
            if (com.bd2toolsbox.core.python.PythonHotfixManager.activeRevision(filesDir, vc) == installed.revision) {
                installed.revision
            } else {
                0
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "Python hotfix sync skipped/failed (${candidate.name})", e)
            0
        } finally {
            conn?.disconnect()
            runCatching { tmpZip.delete() }
        }
    }

}

internal object UpdateApkSelection {
    fun tokensFor(abi: String): List<String> = when (val token = abi.trim().lowercase()) {
        "arm64-v8a", "arm64" -> listOf("arm64-v8a", "arm64")
        "armeabi-v7a", "armeabi" -> listOf("armeabi-v7a", "armeabi")
        "x86_64", "x64" -> listOf("x86_64", "x64")
        "x86" -> listOf("x86")
        "" -> emptyList()
        else -> listOf(token)
    }

    fun select(assets: List<UpdateRepository.ApkAsset>, supportedAbis: List<String>): UpdateRepository.ApkAsset? {
        for (abi in supportedAbis) {
            for (token in tokensFor(abi)) {
                val pattern = Regex("(?<![a-z0-9_])${Regex.escape(token)}(?![a-z0-9_])", RegexOption.IGNORE_CASE)
                assets.firstOrNull { pattern.containsMatchIn(it.name) }?.let { return it }
            }
        }
        return null
    }
}
