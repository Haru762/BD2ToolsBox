package com.bd2toolsbox.data.repository

import android.content.Context
import android.util.Log
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.PurgeOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Spine 运行时（pixi-spine / spine-webgl）的按需下载。
 *
 * **为什么不打包进 APK。** 两种运行时都使用 Esoteric Software 的 SPINE-LICENSE，
 * 那是一份专有的 source-available 许可：要求每个使用者自己持有 Spine Editor 授权。
 * 本项目按 GPLv3 分发，而 GPL 不允许对下游接收者附加这类额外条件 —— 两者不兼容。
 * 所以 APK 里不带它，改成首次用「预览动画」时从 npm CDN 取一份放进私有目录：
 * 我们分发的是 GPL 代码，Spine 运行时是用户自己从上游获取的。
 *
 * 这和 Linux 发行版不打包专有编解码器、让用户自行安装是同一个路子。
 *
 * 放 filesDir 而不是 cacheDir：它是 1.2 MB 的必需组件，被系统清缓存清掉的话
 * 用户得重新下一次（而这个 CDN 在国内未必通），不值当省这点空间。
 */
@Singleton
class SpineRuntimeRepository @Inject constructor(@ApplicationContext private val appContext: Context) {

    companion object {
        private const val TAG = "SpineRuntime"

        /** 跟原先随包那份对齐。换版本要连带验一次预览，pixi-spine 的 API 跨大版本会变。 */
        private const val VERSION = "3.1.2"

        private const val PIXI_MIN_BYTES = 900_000L
        private const val WEBGL42_VERSION = "4.2.120"
        private const val MIN_BYTES = 180_000L
        private const val WEBGL42_BYTES = 221_638L

        private val MIRRORS = listOf(
            "https://fastly.jsdelivr.net/npm/",
            "https://gcore.jsdelivr.net/npm/",
            "https://cdn.jsdelivr.net/npm/",
            "https://unpkg.com/"
        )
    }

    private data class Runtime(
        val destination: File,
        val packagePath: String,
        val minBytes: Long,
        val expectedBytes: Long? = null
    ) {
        fun isReady(): Boolean {
            if (!destination.isFile) return false
            val length = destination.length()
            return length >= minBytes && (expectedBytes == null || length == expectedBytes)
        }
    }

    private val downloadMutex = Mutex()

    /** 落地路径带版本号：换版本时不会拿旧文件当新的用。 */
    val file: File
        get() = File(appContext.filesDir, "spine-runtime/pixi-spine-$VERSION.js")

    val webgl42File: File
        get() = File(appContext.filesDir, "spine-runtime/spine-webgl-$WEBGL42_VERSION.min.js")

    private fun pixi() = Runtime(file, "pixi-spine@$VERSION/dist/pixi-spine.umd.js", PIXI_MIN_BYTES)
    private fun webgl42() = Runtime(
        webgl42File,
        "@esotericsoftware/spine-webgl@$WEBGL42_VERSION/dist/iife/spine-webgl.min.js",
        MIN_BYTES, WEBGL42_BYTES
    )

    fun isReady(): Boolean = pixi().isReady()
    fun isWebgl42Ready(): Boolean = webgl42().isReady()

    /**
     * 确保运行时就绪。
     *
     * @return null 表示可以用了；非 null 是一句**给用户看**的失败原因。
     *   这里不能像头像那样静默失败 —— 没有运行时，预览就是一片白，
     *   必须把「为什么」和「怎么办」直接说出来。
     */
    suspend fun ensure(): String? = ensure(pixi())
    suspend fun ensureWebgl42(): String? = ensure(webgl42())

    private suspend fun ensure(runtime: Runtime): String? {
        if (runtime.isReady()) return null
        return withContext(Dispatchers.IO) {
            downloadMutex.withLock {
                if (runtime.isReady()) null else download(runtime)
            }
        }
    }

    private suspend fun download(runtime: Runtime): String? {
        val context = currentCoroutineContext()
        val dest = runtime.destination
        val part = File(dest.parentFile, dest.name + ".part")
        for (mirror in MIRRORS) {
            context.ensureActive()
            val source = mirror + runtime.packagePath
            var conn: HttpURLConnection? = null
            try {
                dest.parentFile?.mkdirs()
                conn = (URL(source).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "BD2ToolsBox")
                }
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                if (conn.contentType?.contains("text/html", ignoreCase = true) == true) {
                    throw IOException("Unexpected HTML response")
                }
                val limit = runtime.expectedBytes ?: runtime.minBytes * 3
                val length = conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            context.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > limit) throw IOException("Runtime file too large")
                            out.write(buffer, 0, count)
                        }
                        total
                    }
                }
                if (length < runtime.minBytes || runtime.expectedBytes?.let { length != it } == true ||
                    (conn.contentLengthLong > 0 && conn.contentLengthLong != length)
                ) throw IOException("Incomplete runtime file ($length bytes)")
                context.ensureActive()
                Files.move(part.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
                Log.i(TAG, "Spine runtime ready: ${dest.name} ($length bytes)")
                return null
            } catch (e: IOException) {
                Log.w(TAG, "$source: ${e.message}")
            } finally {
                conn?.disconnect()
                part.delete()
            }
        }
        return I18n.tr(
            "所有 Spine 运行时镜像均下载失败。\n" +
                "请检查网络和存储空间，或从上游取得对应的 JavaScript 文件并放到：\n" +
                dest.absolutePath,
            "Failed to download Spine runtime from all mirrors.\n" +
                "Check your network and storage, or manually place the upstream JavaScript file at:\n" +
                dest.absolutePath
        )
    }

    /** 占用字节数，给设置页显示。没下过就是 0。 */
    fun usage(): Long = listOf(file, webgl42File).filter { it.isFile }.sumOf { it.length() }

    /**
     * 清掉运行时组件（T29）。
     *
     * **返回真实结果**：旧实现是 `forEach { it.delete() }`，返回值被丢掉 ——
     * 删不掉（文件被占、权限）时调用方照样把用量显示成 0。
     * 与 [PreviewCacheRepository.clearAll] 同一类问题。
     */
    fun clear(): PurgeOutcome {
        val dir = file.parentFile
        val entries = dir?.listFiles()?.toList() ?: emptyList()
        var deleted = 0
        var failed = 0
        for (entry in entries) {
            if (entry.deleteRecursively()) deleted++ else failed++
        }
        val remaining = dir?.listFiles()?.toList() ?: emptyList()
        val remainingBytes = dir?.walkBottomUp()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        return PurgeOutcome(
            attempted = entries.size,
            deleted = deleted,
            failed = failed,
            remainingCount = remaining.size,
            remainingBytes = remainingBytes
        )
    }
}
