package com.bd2toolsbox.data.repository

import com.bd2toolsbox.core.images.BoundedImageCache
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 角色头像 / 皮肤缩略图的下载与缓存。
 *
 * [CharacterMetaRepository] 给出随包记录的图源：优先用 GameKee，失败再尝试
 * myssal/Brown-Dust-2-Asset 的立绘。同一头像的候选地址共用一个缓存键。
 *
 * 三层，从快到慢：
 *   1. 内存 [decoded]  —— 来回滚动不重复解码
 *   2. 磁盘 avatars_v2/ —— 放 externalCacheDir：卸载随之清掉，也不进系统备份
 *   3. 网络
 *
 * 失败一律静默：拿不到图就返回 null，界面继续显示占位图标。头像是装饰，
 * 不该因为没网就让整屏角色列表看着像坏了 —— 但整趟预取都失败时界面会提示
 * 「请检查网络」（见 [SyncState] / [syncAll]），那是用户唯一能知道「为什么全是
 * 占位图标」的线索。失败过的记进 [failed] 不再重试 —— 否则用户上下滚动会对着
 * 一个 404 反复发请求；[syncAll] 每趟开头会清掉这些标记，所以重试是有路的。
 *
 * 不引第三方图片库（Coil / Glide）：需求就是这一处、百来张小图（立绘半身像约 75 KB），
 * 而它们会往 build 里拽一串新依赖。这点代码够用，并发数与降采样也都能自己定。
 */
@Singleton
class AvatarRepository @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val characterMetaRepository: CharacterMetaRepository,
) {

    /** 启动预取的状态，给界面判断「是不是网不通」。 */
    enum class SyncState {
        /** 还没跑过。 */
        IDLE,

        /** 正在补图。 */
        RUNNING,

        /** 补齐了（或图源本来就没有的那几张不算数）。 */
        DONE,

        /** 出现网络类异常且还有没下完的 —— 界面提示「请检查网络」。 */
        FAILED
    }

    companion object {
        /** 头像内存上限（T34）：列表里是几十 px，8 MB 够覆盖好几个屏幕。 */
        const val AVATAR_MEMORY_BUDGET_BYTES = 8L * 1024 * 1024

        private const val TAG = "AvatarRepository"

        /**
         * 解码目标宽度（像素）。头像位 40 dp，在 xxhdpi（3x）下约 120 px；
         * 卡片里的缩略图 56 dp 约 168 px。
         *
         * 立绘半身像是 256 px 见方，取 128 正好是对半降采样 —— 再往上多出来的像素
         * 一处也画不到，却要让内存里每张图多占 3 倍（256²×4=256 KB vs 128²×4=64 KB，
         * 整份角色表全滚一遍就是 20 MB 与 5 MB 的差别）。
         */
        private const val TARGET_WIDTH = 128
        private const val MAX_IMAGE_EDGE = 4096
        private const val MAX_IMAGE_BYTES = 8L * 1024 * 1024

        /** 并发下载上限，避免一起发请求时被限流。 */
        private const val MAX_PARALLEL_DOWNLOADS = 8
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 8_000

        /**
         * 预取时连续失败多少个就收手。
         *
         * 网不通时每个目标要等待所有候选超时；连续碰壁就把剩下的留给下一次。
         */
        private const val BAIL_AFTER_FAILURES = 12

        /**
         * 缓存目录的源版本号。
         *
         * 头像从「小人图标」换成「立绘」时换的目录名：两者文件名不同、观感也不同，
         * 混在一个目录里既分不清也白占空间。老目录（[LEGACY_CACHE_DIR]）在预取时
         * 删掉，升级后绝不会画出旧图。
         */
        private const val CACHE_DIR = "avatars_v2"
        private const val LEGACY_CACHE_DIR = "avatars"
    }

    private val meta get() = characterMetaRepository
    private val downloadGate = Semaphore(MAX_PARALLEL_DOWNLOADS)
    private val writer = AtomicFileWriter()
    private val cacheLocks = Array(32) { Mutex() }
    private fun lockFor(key: String) = cacheLocks[(key.hashCode() and Int.MAX_VALUE) % cacheLocks.size]

    /** 预取同一时刻只跑一趟；重复调用只是再扫一遍文件在不在，不会重复下。 */
    private val syncMutex = Mutex()

    private val _syncState = MutableStateFlow(SyncState.IDLE)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    /** 每次预取收尾或新图落地后递增，驱动界面上尚处于首字母占位的头像组件自动重读磁盘。 */
    private val _epoch = MutableStateFlow(0)
    val epoch: StateFlow<Int> = _epoch.asStateFlow()

    /**
     * 解码后的头像（T34）。
     *
     * 原来是**无上限**的 `ConcurrentHashMap<String, ImageBitmap>` —— 头像虽然小
     * （列表里是几十 px），但角色多、皮肤多，且换一次列表就全留在内存里。
     * 换成按字节计上限的 LRU 后，磁盘那一层（`avatars/`）不受影响：
     * 被淘汰的头像重新解码即可，不会重新下载。
     */
    private val decoded = BoundedImageCache(AVATAR_MEMORY_BUDGET_BYTES)

    /**
     * 已经尝试过且没有有效图片的候选地址，按缓存键记录。
     *
     * 上限 512 条：它的用途是「别让用户上下滚动时对着同一张坏图反复重试」，
     * 记最近 512 个足够覆盖滚动范围；如果同一键换了候选地址，仍可重新尝试。
     */
    private val failed = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 512
    }

    // Only packaged avatar targets are registered here; unrelated remote images keep their own URLs.
    private val targetUrls = ConcurrentHashMap<String, List<String>>()

    private val cacheDir: File
        get() = File(appContext.externalCacheDir ?: appContext.cacheDir, CACHE_DIR)

    // ---------------------------------------------------------------- 解析出 URL

    private data class AvatarTarget(val key: String, val urls: List<String>)

    /** 角色头像的缓存键和首选地址；[load] 会使用该目标的所有候选地址。 */
    fun avatarFor(character: String): Pair<String, String>? =
        meta.forCharacter(character)?.let(::targetOf)?.asLegacyPair()

    /**
     * 同 [avatarFor]，但**表未就绪时直接返回 null、不触发加载**。
     *
     * 建表要读并解析 assets json，放在 composition 里会卡首帧。
     * 列表第一行走协程那条路把表建起来，之后每一行都能同步命中，
     * 图也就能首帧直接画出来 —— 否则来回滚动时每张图都要先闪一下占位图。
     */
    fun peekAvatar(character: String): Pair<String, String>? =
        meta.peekCharacter(character)?.let(::targetOf)?.asLegacyPair()

    /** 角色表里每个有头像的角色的缓存键和首选地址。 */
    fun avatarTargets(): List<Pair<String, String>> =
        allAvatarTargets().map { it.asLegacyPair() }

    private fun allAvatarTargets(): List<AvatarTarget> =
        meta.allAvatarCharacters().mapNotNull(::targetOf)

    private fun targetOf(character: CharacterMetaRepository.CharacterMeta): AvatarTarget? {
        character.representative?.let { return targetOf(it) }
        if (character.avatarUrls.isEmpty()) return null
        return AvatarTarget("extra-avatar-${encodeKeyPart(character.name)}", character.avatarUrls)
    }

    private fun targetOf(costume: CharacterMetaRepository.Costume): AvatarTarget? {
        if (costume.fallbackUrls.isEmpty()) return null
        val key = costume.illustImage.takeIf(::isCleanCacheKey)
            ?: "costume-avatar-${encodeKeyPart(costume.costumeId)}"
        return AvatarTarget(key, costume.fallbackUrls)
    }

    private fun AvatarTarget.asLegacyPair(): Pair<String, String> {
        targetUrls[key] = urls
        return key to urls.first()
    }

    private fun encodeKeyPart(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun isCleanCacheKey(key: String): Boolean =
        key.isNotBlank() && key != "." && key != ".." && '/' !in key && '\\' !in key && '\u0000' !in key

    /** 某套皮肤的立绘缩略图，按 mod 的 file_id 反查。 */
    fun illustForFileId(fileId: String?): Pair<String, String>? {
        val c = meta.forFileId(fileId) ?: meta.forDatingId(fileId) ?: return null
        return targetOf(c)?.asLegacyPair()
    }

    // ---------------------------------------------------------------- 取图

    /** 内存里已有就立刻返回，供 Composable 首帧直接画、不闪占位图。 */
    fun peek(key: String?): ImageBitmap? = key?.let { decoded.get(it) }

    suspend fun load(key: String, url: String): ImageBitmap? =
        load(key, targetUrls[key]?.takeIf { it.firstOrNull() == url } ?: listOf(url))

    /**
     * 取图。内存 → 磁盘 → 依次尝试网络地址；都失败才返回 null。
     *
     * [key] 是稳定的缓存文件名，[urls] 按优先级排序。
     */
    suspend fun load(key: String, urls: List<String>): ImageBitmap? {
        if (!isCleanCacheKey(key)) return null
        decoded.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            lockFor(key).withLock {
                decoded.get(key)?.let { return@withLock it }
                val file = File(cacheDir, key)
                decodeFile(file)?.asImageBitmap()?.let {
                    decoded.put(key, it)
                    return@withLock it
                }
                val candidates = urls.map { it.trim() }.filter { it.isNotBlank() }.distinct()
                if (candidates.isEmpty() || synchronized(failed) { failed[key] == candidates }) {
                    return@withLock null
                }
                val outcome = downloadGate.withPermit { download(candidates, file) }
                val bitmap = if (outcome == Outcome.OK) decodeFile(file)?.asImageBitmap() else null
                if (bitmap != null) decoded.put(key, bitmap)
                else if (outcome != Outcome.NETWORK_ERROR) synchronized(failed) { failed[key] = candidates }
                bitmap
            }
        }
    }

    // ---------------------------------------------------------------- 启动预取

    /**
     * 把角色表里全部角色的头像补齐到本地磁盘（启动后跑一趟）。
     *
     * 预取只暂时解码校验，不保留位图。真正要画时由 [load] 读入内存缓存。
     *
     * 幂等可重入：[syncMutex] 保证同一时刻只跑一趟；已经下好的直接跳过，
     * 重复调用最多只是多扫一遍文件在不在（不发请求）。
     *
     * 失败的口径：**出现网络类异常、且仍有没下完的** —— 单纯的 404（图源里就没这张）
     * 不算：那是数据问题，对着它提示「请检查网络」只会把人引到错的方向。
     * 网络明显不通时连着 [BAIL_AFTER_FAILURES] 张就收手，不让用户白等二十分钟。
     */
    suspend fun syncAll() = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            purgeLegacyCache()
            val targets = allAvatarTargets().distinctBy { it.key }
            // 上一趟没网留下的「不再重试」不该拦住这一趟；404 那类也会被清掉，
            // 代价只是下次滚到它时多发一个请求，换来的是「重试」真的能重试。
            synchronized(failed) { failed.clear() }
            val missing = targets.filterNot { isCached(it.key) }
            if (missing.isEmpty()) {
                _syncState.value = SyncState.DONE
                _epoch.update { it + 1 }
                return@withLock
            }

            _syncState.value = SyncState.RUNNING
            val networkFailures = AtomicInteger(0)
            val consecutive = AtomicInteger(0)
            val nextIndex = AtomicInteger(0)

            try {
                coroutineScope {
                    List(minOf(MAX_PARALLEL_DOWNLOADS, missing.size)) {
                        async {
                            while (consecutive.get() < BAIL_AFTER_FAILURES) {
                                val target = missing.getOrNull(nextIndex.getAndIncrement()) ?: break
                                when (cacheOnly(target)) {
                                    Outcome.OK -> {
                                        consecutive.set(0)
                                        _epoch.update { it + 1 }
                                    }
                                    // 404/403 is a missing image, not an offline sync.
                                    Outcome.HTTP_ERROR -> consecutive.set(0)
                                    Outcome.NETWORK_ERROR -> {
                                        consecutive.incrementAndGet()
                                        networkFailures.incrementAndGet()
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            } catch (e: CancellationException) {
                _syncState.value = SyncState.IDLE
                throw e
            }

            val stillMissing = targets.count { !isCached(it.key) }
            _epoch.update { it + 1 }
            // 失败口径：网络类异常 **且仍有缺张** 才算失败。瞬时抖动（比如 83 张里
            // 1 张超时、滚动时又被 load() 补上了）不算 —— 只看 networkFailures 会把
            // 「其实已经齐了」挂成永久 FAILED，提示条压着列表还不会自动消失。单纯
            // 404 的缺口不算失败 —— 那是图源里没有，跟用户的网没关系。
            _syncState.value =
                if (networkFailures.get() > 0 && stillMissing > 0) SyncState.FAILED
                else SyncState.DONE
            Log.d(
                TAG,
                "头像预取：目标 ${targets.size}，本趟缺 ${missing.size}，" +
                        "网络异常 ${networkFailures.get()}，仍未补齐 $stillMissing"
            )
        }
    }

    /** 旧缓存里可能是 HTTP 200 的 HTML；不能仅凭文件长度跳过。 */
    private fun isCached(key: String): Boolean =
        isCleanCacheKey(key) && imageBounds(File(cacheDir, key)) != null

    /** 预取专用：只把图落到磁盘，不进内存。 */
    private suspend fun cacheOnly(target: AvatarTarget): Outcome = lockFor(target.key).withLock {
        val (key, urls) = target
        if (!isCleanCacheKey(key)) return@withLock Outcome.HTTP_ERROR
        if (decoded.contains(key) || isCached(key)) return@withLock Outcome.OK
        downloadGate.withPermit { download(urls, File(cacheDir, key)) }
    }

    /** 换源（小人图标 → 立绘）时留下的旧目录，删掉，别让它白占着磁盘。 */
    private fun purgeLegacyCache() {
        try {
            val legacy = File(appContext.externalCacheDir ?: appContext.cacheDir, LEGACY_CACHE_DIR)
            if (!legacy.exists()) return
            val n = legacy.listFiles()?.size ?: 0
            if (legacy.deleteRecursively()) {
                Log.d(TAG, "已清掉旧版（小人图标）头像缓存 $n 个文件")
            }
        } catch (e: Exception) {
            Log.w(TAG, "清理旧头像缓存失败", e)
        }
    }

    // ---------------------------------------------------------------- 解码与下载

    private fun imageBounds(file: File): BitmapFactory.Options? {
        if (!file.isFile || file.length() !in 1L..MAX_IMAGE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.takeIf { it.outWidth in 1..MAX_IMAGE_EDGE && it.outHeight in 1..MAX_IMAGE_EDGE }
    }

    private fun decodeFile(file: File): Bitmap? = try {
        imageBounds(file)?.let { bounds ->
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_WIDTH) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "解码失败: ${file.name}", e)
        null
    } catch (e: OutOfMemoryError) {
        // 图片解码是 OOM 高发处，而这只是个装饰性头像 —— 宁可不显示也不能崩
        Log.w(TAG, "解码内存不足: ${file.name}")
        null
    }

    /**
     * 一次下载的结局。
     *
     * 把「网络不通」和「图源没有这张」分开，是为了让界面能只说该说的那句：
     * 404 满屏时提示「请检查网络」等于让用户去修一个没坏的东西。
     */
    private enum class Outcome { OK, HTTP_ERROR, NETWORK_ERROR }

    private fun mirrorUrls(primaryUrl: String): List<String> {
        val rawPrefix = "https://raw.githubusercontent.com/myssal/Brown-Dust-2-Asset/refs/heads/master/"
        if (!primaryUrl.startsWith(rawPrefix)) return emptyList()
        val relPath = primaryUrl.removePrefix(rawPrefix)
        return listOf(
            "https://fastly.jsdelivr.net/gh/myssal/Brown-Dust-2-Asset@master/$relPath",
            "https://gcore.jsdelivr.net/gh/myssal/Brown-Dust-2-Asset@master/$relPath",
            "https://cdn.jsdelivr.net/gh/myssal/Brown-Dust-2-Asset@master/$relPath"
        )
    }

    private suspend fun download(urls: List<String>, dest: File): Outcome {
        val context = currentCoroutineContext()
        var sawNetworkError = false
        for (candidate in (urls + urls.flatMap(::mirrorUrls)).distinct()) {
            context.ensureActive()
            when (downloadSingleUrl(candidate, dest)) {
                Outcome.OK -> return Outcome.OK
                Outcome.HTTP_ERROR -> Unit
                Outcome.NETWORK_ERROR -> sawNetworkError = true
            }
        }
        // A 404 from one source must not mask a transient failure from another.
        return if (sawNetworkError) Outcome.NETWORK_ERROR else Outcome.HTTP_ERROR
    }

    private suspend fun downloadSingleUrl(url: String, dest: File): Outcome {
        val context = currentCoroutineContext()
        var conn: HttpURLConnection? = null
        return try {
            val remote = URL(url)
            if (remote.protocol != "https" && remote.protocol != "http") return Outcome.HTTP_ERROR
            conn = (remote.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BD2ToolsBox")
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "HTTP $code: $url")
                // 5xx 与 429/408 是「服务器现在给不了」，与连不上同类；其余
                // （404/403）是图源本来就没有这张，当数据问题，不报成网络失败。
                return if (code >= 500 || code == 408 || code == 429) Outcome.NETWORK_ERROR
                       else Outcome.HTTP_ERROR
            }
            writer.write(dest, verifyBeforeCommit = { staged ->
                context.ensureActive()
                val bitmap = decodeFile(staged) ?: throw InvalidAvatar()
                bitmap.recycle()
                context.ensureActive()
            }) { out ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        context.ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > MAX_IMAGE_BYTES) throw InvalidAvatar()
                        out.write(buffer, 0, count)
                    }
                }
            }
            Outcome.OK
        } catch (e: CancellationException) {
            throw e
        } catch (_: InvalidAvatar) {
            Log.w(TAG, "镜像未返回有效头像: $url")
            Outcome.HTTP_ERROR
        } catch (e: IOException) {
            Log.w(TAG, "下载失败（网络）: $url (${e.message})")
            Outcome.NETWORK_ERROR
        } catch (e: Exception) {
            Log.w(TAG, "下载失败: $url (${e.message})")
            Outcome.HTTP_ERROR
        } finally {
            conn?.disconnect()
        }
    }

    private class InvalidAvatar : Exception()
}
