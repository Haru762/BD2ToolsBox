package com.bd2toolsbox

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebViewClient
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
            setBackgroundColor(Color.parseColor(previewBackground(isDarkTheme())))
            setContentView(this)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = handlePreviewNavigation(request?.url)

                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                    handlePreviewNavigation(url?.let { android.net.Uri.parse(it) })
            }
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
                showMessage(
                    "正在下载 Spine 运行时（$size）。\n首次预览需要下载，之后可直接打开。",
                    loading = true
                )
                val error = if (use42) runtime.ensureWebgl42() else runtime.ensure()
                if (error != null) {
                    showMessage(error)
                    return@launch
                }
            }
            loadPreview(pair.first, pair.second)
        }
    }

    private fun handlePreviewNavigation(url: android.net.Uri?): Boolean {
        if (url?.scheme == "bd2preview") {
            when (url.host ?: url.pathSegments.firstOrNull()) {
                "close" -> finish()
                "rotate" -> requestedOrientation =
                    if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
            }
            return true
        }
        return url?.scheme != "file"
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

    private fun previewBackground(dark: Boolean): String = if (dark) "#101a23" else "#eef4f6"

    /** 运行时下载中的提示与失败原因都走这里。底色与预览页当前主题一致、不闪白。 */
    private fun showMessage(text: String, loading: Boolean = false) {
        val safe = TextUtils.htmlEncode(text)
        val dark = isDarkTheme()
        val theme = if (dark) "dark" else "light"
        val label = if (loading) "正在准备" else "暂时无法预览"
        val role = if (loading) "status" else "alert"
        webView?.loadDataWithBaseURL(
            null,
            """
            <!doctype html>
            <html lang="zh-CN" data-theme="$theme">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
              <title>Spine 动画预览</title>
              <style>
                :root {
                  color-scheme: light;
                  --ground: ${previewBackground(dark)};
                  --text: #202f36;
                  --accent: #155e71;
                  --frost: rgba(247, 253, 255, .70);
                  --rim: rgba(46, 92, 107, .23);
                  --shine: rgba(255, 255, 255, .88);
                  --glow-a: rgba(65, 168, 188, .30);
                  --glow-b: rgba(251, 190, 90, .26);
                }
                html[data-theme="dark"] {
                  color-scheme: dark;
                  --text: #edf7fa;
                  --accent: #a0e2eb;
                  --frost: rgba(29, 49, 61, .68);
                  --rim: rgba(168, 219, 234, .23);
                  --shine: rgba(226, 251, 255, .45);
                  --glow-a: rgba(43, 133, 164, .34);
                  --glow-b: rgba(168, 110, 64, .25);
                }
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  min-height: 100vh;
                  display: grid;
                  place-items: center;
                  padding: 24px;
                  padding: max(24px, env(safe-area-inset-top)) max(24px, env(safe-area-inset-right))
                           max(24px, env(safe-area-inset-bottom)) max(24px, env(safe-area-inset-left));
                  color: var(--text);
                  font: 16px/1.65 "Avenir Next", "Noto Sans CJK SC", sans-serif;
                  background: radial-gradient(ellipse at 10% 12%, var(--glow-a), transparent 57%),
                              radial-gradient(ellipse at 92% 100%, var(--glow-b), transparent 56%),
                              var(--ground);
                }
                main {
                  width: 100%;
                  max-width: 420px;
                  padding: clamp(20px, 6vw, 36px);
                  border: 1px solid var(--rim);
                  border-top-color: var(--shine);
                  border-radius: 28px;
                  background: linear-gradient(145deg, var(--shine), transparent 36%), var(--frost);
                  box-shadow: 0 20px 60px rgba(11, 26, 38, .16), inset 0 1px var(--shine);
                  -webkit-backdrop-filter: blur(20px) saturate(165%);
                  backdrop-filter: blur(20px) saturate(165%);
                }
                .state {
                  display: inline-flex;
                  align-items: center;
                  gap: 8px;
                  padding: 4px 12px;
                  border-radius: 999px;
                  border: 1px solid var(--rim);
                  background: var(--frost);
                  color: var(--accent);
                  font-size: .8rem;
                  font-weight: 650;
                }
                .state::before {
                  content: "";
                  width: 7px;
                  height: 7px;
                  border-radius: 50%;
                  background: currentColor;
                  box-shadow: 0 0 10px currentColor;
                }
                @media (prefers-reduced-motion: no-preference) {
                  [role="status"] .state::before { animation: glow 1.8s ease-in-out infinite alternate; }
                  @keyframes glow { to { opacity: .38; } }
                }
                h1 { margin: 14px 0 8px; font-size: clamp(1.4rem, 5vw, 1.85rem); line-height: 1.2; }
                p { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
              </style>
            </head>
            <body>
              <main>
                <div role="$role">
                  <span class="state">$label</span>
                  <h1>Spine 动画预览</h1>
                  <p>$safe</p>
                </div>
              </main>
            </body>
            </html>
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
