package com.bd2toolsbox

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.data.repository.SpineRuntimeRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.net.URLEncoder
import javax.inject.Inject

/**
 * Spine 动画预览页：WebView 跑 assets 里的 spine-viewer，加载 mod 的
 * skel/atlas。
 *
 * Spine 运行时不随包分发（专有许可与 GPLv3 不兼容），首次预览时从
 * npm CDN 取一次（SpineRuntimeRepository 管）；取到前先显示提示页。
 */
@AndroidEntryPoint // T16：接入 Hilt 对象图；T20 补上字段注入，不再经静态 get(context)
class SpinePreviewActivity : ComponentActivity() {

    @Inject lateinit var spineRuntimeRepository: SpineRuntimeRepository

    private var webView: WebView? = null

    /** 仅在退出预览时清理；配置变更后的 Activity 仍然要用。 */
    private var tempDir: File? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val skelPath = intent.getStringExtra("skelPath")
        val atlasPath = intent.getStringExtra("atlasPath")
        intent.getStringExtra("tempDirPath")?.let { tempDir = File(it) }

        if (skelPath == null || atlasPath == null) {
            finish()
            return
        }

        webView = WebView(this).apply {
            setContentView(this)
            settings.apply {
                javaScriptEnabled = true
                allowFileAccess = true
                // Local XHR only; runtime downloads are handled by the repository.
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = false
                blockNetworkLoads = true
            }
        }

        lifecycleScope.launch {
            val (pair, use42) = withContext(Dispatchers.IO) {
                val skel = File(skelPath)
                val atlas = File(atlasPath)
                val parent = skel.parentFile
                val selected = if (skel.isFile && atlas.isFile &&
                    PreviewCacheRepository.pairCandidates(listOf(skel.name, atlas.name)).any()
                ) {
                    skel to atlas
                } else {
                    parent?.let(PreviewCacheRepository::findPair)
                }
                val version = selected?.first?.let { readVersion(it) }
                selected to (version == "4.2" || version?.startsWith("4.2.") == true)
            }
            if (pair == null) {
                showMessage("找不到同名的 Spine 骨架与图集。")
                return@launch
            }
            val runtime = spineRuntimeRepository
            if (!(if (use42) runtime.isWebgl42Ready() else runtime.isReady())) {
                val size = if (use42) "约 216 KB" else "约 1.2 MB"
                showMessage("正在获取 Spine 运行时（$size）…\n\n该组件不随安装包分发，只需下载一次。")
                val error = if (use42) runtime.ensureWebgl42() else runtime.ensure()
                if (error != null) {
                    showMessage(error)
                    return@launch
                }
            }
            loadPreview(pair.first, pair.second)
        }
    }

    private fun readVersion(file: File): String? {
        if (file.name.endsWith(".json", true)) return PreviewCacheRepository.spineJsonVersion(file)
        // 4.x: 8-byte hash and a length-prefixed version (short ASCII string).
        return runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.skipBytes(8) != 8) return@use null
                val length = input.readUnsignedByte()
                if (length !in 2..127) return@use null
                val version = ByteArray(length - 1)
                input.readFully(version)
                String(version, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    private fun loadPreview(skeleton: File, atlas: File) {
        fun encode(file: File) = URLEncoder.encode(file.absolutePath, "UTF-8")
        val runtime = spineRuntimeRepository
        // T47：预览控制层与原生容器共享同一明暗模式
        webView?.loadUrl(
            "file:///android_asset/spine-viewer/preview.html" +
                "?skel=${encode(skeleton)}&atlas=${encode(atlas)}" +
                "&runtime=${encode(runtime.file)}&runtime42=${encode(runtime.webgl42File)}" +
                "&theme=${if (isDarkTheme()) "dark" else "light"}"
        )
    }

    private fun isDarkTheme(): Boolean =
        if (intent.hasExtra("dark_theme")) intent.getBooleanExtra("dark_theme", false)
        else (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** 运行时下载中的提示与失败原因都走这里。底色与预览页当前主题一致、不闪白。 */
    private fun showMessage(text: String) {
        val safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val dark = isDarkTheme()
        val bg = if (dark) "#1a1a1a" else "#f7f5fa"
        val fg = if (dark) "#ddd" else "#1d1b20"
        webView?.loadDataWithBaseURL(
            null,
            """
            <html><body style="margin:0;background:$bg">
            <div style="color:$fg;font:14px/1.7 sans-serif;padding:24px;white-space:pre-wrap">$safe</div>
            </body></html>
            """.trimIndent(),
            "text/html",
            "utf-8",
            null
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        // WebView 必须显式拆掉，否则渲染线程泄漏
        webView?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.removeAllViews()
            it.destroy()
        }
        webView = null
        if (isFinishing) tempDir?.deleteRecursively()
    }
}
