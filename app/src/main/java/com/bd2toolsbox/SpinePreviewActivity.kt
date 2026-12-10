package com.bd2toolsbox

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.data.repository.SpineRuntimeRepository
import com.bd2toolsbox.feature.preview.PreviewVariantBridge
import com.bd2toolsbox.feature.preview.PreviewVariantOption
import com.bd2toolsbox.ui.i18n.LocalEffectiveLanguage
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime
import com.bd2toolsbox.ui.i18n.trVariant
import com.bd2toolsbox.ui.theme.BD2ModManagerTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.DataInputStream
import java.io.File
import java.net.URLEncoder
import javax.inject.Inject

/**
 * Spine 动画预览页：WebView 跑 assets 里的 spine-viewer，底部悬浮原生多形态瞬切对比与一键直装控制坞。
 */
@AndroidEntryPoint
class SpinePreviewActivity : ComponentActivity() {

    @Inject lateinit var spineRuntimeRepository: SpineRuntimeRepository

    private var webView: WebView? = null
    private var tempDir: File? = null
    private var previewSessionId: String? = null
    private var currentBasePreviewUrl: String? = null

    private val availableSkins = MutableStateFlow<List<String>>(emptyList())
    private val activeSpineSkin = MutableStateFlow<String?>(null)
    private val switchingVariant = MutableStateFlow(false)
    private val switchError = MutableStateFlow<String?>(null)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val skelPath = intent.getStringExtra("skelPath")
        val atlasPath = intent.getStringExtra("atlasPath")
        previewSessionId = intent.getStringExtra("previewSessionId")
        intent.getStringExtra("tempDirPath")?.let { tempDir = File(it) }

        if (skelPath == null || atlasPath == null) {
            finish()
            return
        }

        val dark = isDarkTheme()
        val root = FrameLayout(this).apply {
            setBackgroundColor(AndroidColor.parseColor(previewBackground(dark)))
        }

        val wv = WebView(this).apply {
            setBackgroundColor(AndroidColor.parseColor(previewBackground(dark)))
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
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = false
                blockNetworkLoads = true
            }
        }
        webView = wv
        root.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val dockCompose = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val effectiveLang = I18n.effective()
                CompositionLocalProvider(LocalEffectiveLanguage provides effectiveLang) {
                    BD2ModManagerTheme(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) {
                        val session by PreviewVariantBridge.session.collectAsStateWithLifecycle()
                        val skins by availableSkins.collectAsStateWithLifecycle()
                        val selectedSkin by activeSpineSkin.collectAsStateWithLifecycle()
                        val isSwitching by switchingVariant.collectAsStateWithLifecycle()
                        val errText by switchError.collectAsStateWithLifecycle()

                        val activeSession = session?.takeIf {
                            previewSessionId == null || it.sessionId == previewSessionId
                        }
                        if (activeSession != null) {
                            PreviewVariantFloatingDock(
                                title = activeSession.title,
                                options = activeSession.options,
                                activeUriString = activeSession.activeUriString,
                                spineSkins = skins,
                                selectedSpineSkin = selectedSkin,
                                isSwitching = isSwitching,
                                errorMessage = errText,
                                dark = dark,
                                onSelectVariant = { opt -> switchVariantInPlace(activeSession.sessionId, opt) },
                                onSelectSpineSkin = { skin -> selectSpineSkinInViewer(skin) },
                                onApplyInstall = { uri, skinToBake ->
                                    PreviewVariantBridge.requestInstall(uri, skinToBake)
                                    finish()
                                }
                            )
                        }
                    }
                }
            }
        }
        root.addView(
            dockCompose,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        setContentView(root)
        prepareAndLoadPair(skelPath, atlasPath)
    }

    private fun prepareAndLoadPair(skelPath: String, atlasPath: String) {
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
                showMessage(I18n.tr("找不到同名的 Spine 骨架与图集。", "Matching Spine skeleton and atlas files were not found."))
                return@launch
            }
            val runtime = spineRuntimeRepository
            if (!(if (use42) runtime.isWebgl42Ready() else runtime.isReady())) {
                val size = if (use42) {
                    I18n.tr("约 216 KB", "~216 KB")
                } else {
                    I18n.tr("约 1.2 MB", "~1.2 MB")
                }
                showMessage(
                    I18n.tr(
                        "正在下载 Spine 运行时（$size）。\n首次预览需要下载，之后可直接打开。",
                        "Downloading Spine runtime ($size).\nRequired once on first preview; subsequent previews open offline."
                    ),
                    loading = true
                )
                val error = if (use42) runtime.ensureWebgl42() else runtime.ensure()
                if (error != null) {
                    showMessage(I18n.localizeRuntimeNonNull(error))
                    return@launch
                }
            }
            availableSkins.value = emptyList()
            activeSpineSkin.value = null
            loadPreview(pair.first, pair.second)
        }
    }

    private fun switchVariantInPlace(sessionId: String, option: PreviewVariantOption) {
        if (switchingVariant.value) return
        val currentActive = PreviewVariantBridge.session.value?.activeUriString
        if (currentActive == option.uriString && switchError.value == null) return

        switchingVariant.value = true
        switchError.value = null
        lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                PreviewVariantBridge.prepareVariant(sessionId, option.uriString)
            }
            switchingVariant.value = false
            if (prepared.skelPath != null && prepared.atlasPath != null) {
                prepareAndLoadPair(prepared.skelPath, prepared.atlasPath)
            } else {
                switchError.value = prepared.error?.let { I18n.localizeRuntimeNonNull(it) }
                    ?: I18n.tr("无法加载该形态的 Spine 素材", "Unable to load Spine assets for this variant")
            }
        }
    }

    private fun selectSpineSkinInViewer(skinName: String) {
        val base = currentBasePreviewUrl ?: return
        activeSpineSkin.value = skinName
        val encoded = URLEncoder.encode(skinName, "UTF-8")
        webView?.loadUrl("$base#skin=$encoded")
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
                "skins" -> {
                    val rawList = url.getQueryParameter("list").orEmpty()
                    val active = url.getQueryParameter("active")?.takeIf { it.isNotBlank() }
                    val parsed = runCatching {
                        val arr = JSONArray(rawList)
                        buildList {
                            for (i in 0 until arr.length()) {
                                val s = arr.optString(i).trim()
                                if (s.isNotEmpty()) add(s)
                            }
                        }
                    }.getOrDefault(emptyList())
                    availableSkins.value = parsed
                    activeSpineSkin.value = active ?: parsed.firstOrNull()
                }
            }
            return true
        }
        return url?.scheme != "file"
    }

    private fun readVersion(file: File): String? {
        if (file.name.endsWith(".json", true)) return PreviewCacheRepository.spineJsonVersion(file)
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
        val lang = if (I18n.isEn()) "en" else "zh"
        val url = "file:///android_asset/spine-viewer/preview.html" +
            "?skel=${encode(skeleton)}&atlas=${encode(atlas)}" +
            "&runtime=${encode(runtime.file)}&runtime42=${encode(runtime.webgl42File)}" +
            "&theme=${if (isDarkTheme()) "dark" else "light"}" +
            "&lang=$lang"
        currentBasePreviewUrl = url
        webView?.loadUrl(url)
    }

    private fun isDarkTheme(): Boolean =
        if (intent.hasExtra("dark_theme")) intent.getBooleanExtra("dark_theme", false)
        else (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun previewBackground(dark: Boolean): String = if (dark) "#101a23" else "#eef4f6"

    private fun showMessage(text: String, loading: Boolean = false) {
        val safe = TextUtils.htmlEncode(text)
        val dark = isDarkTheme()
        val theme = if (dark) "dark" else "light"
        val isEn = I18n.isEn()
        val htmlLang = if (isEn) "en" else "zh-CN"
        val pageTitle = if (isEn) "Spine Preview" else "Spine 动画预览"
        val label = if (loading) {
            if (isEn) "Preparing" else "正在准备"
        } else {
            if (isEn) "Preview Unavailable" else "暂时无法预览"
        }
        val role = if (loading) "status" else "alert"
        currentBasePreviewUrl = null
        webView?.loadDataWithBaseURL(
            null,
            """
            <!doctype html>
            <html lang="$htmlLang" data-theme="$theme">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
              <title>$pageTitle</title>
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
                  <h1>$pageTitle</h1>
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
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.removeAllViews()
            it.destroy()
        }
        webView = null
        if (isFinishing) {
            PreviewVariantBridge.clearSession(previewSessionId)
            tempDir?.deleteRecursively()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewVariantFloatingDock(
    title: String,
    options: List<PreviewVariantOption>,
    activeUriString: String,
    spineSkins: List<String>,
    selectedSpineSkin: String?,
    isSwitching: Boolean,
    errorMessage: String?,
    dark: Boolean,
    onSelectVariant: (PreviewVariantOption) -> Unit,
    onSelectSpineSkin: (String) -> Unit,
    onApplyInstall: (uriString: String, bakedSkin: String?) -> Unit
) {
    val hasMultiVariants = options.size >= 2
    val hasBakeableSkins = spineSkins.count { !it.equals("default", ignoreCase = true) } >= 1 && spineSkins.size >= 2
    val activeOption = options.firstOrNull { it.uriString == activeUriString } ?: options.firstOrNull() ?: return
    val nonDefaultSkin = selectedSpineSkin?.takeIf { !it.equals("default", ignoreCase = true) }

    // 普通已装入的单形态且无额外 Spine Skin 时，无需常驻占用底部空间
    if (!hasMultiVariants && !hasBakeableSkins && activeOption.isInstalled) return

    var collapsed by remember { mutableStateOf(false) }

    val panelBg = if (dark) Color(0xEB152430) else Color(0xF0F4FAFC)
    val sectionBg = if (dark) Color(0x880A131A) else Color(0xCCE6F1F5)
    val rimColor = if (dark) Color(0x47A0E2EB) else Color(0x38155E71)
    val accentCyan = if (dark) Color(0xFFA0E2EB) else Color(0xFF155E71)
    val emerald = if (dark) Color(0xFF6EE7B7) else Color(0xFF059669)
    val textMain = if (dark) Color(0xFFEDF7FA) else Color(0xFF1A2B32)
    val textSub = if (dark) Color(0xFF9ABAC4) else Color(0xFF526D78)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        if (collapsed) {
            val activeLabel = trVariant(activeOption.label)
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(panelBg, CircleShape)
                    .border(1.dp, rimColor, CircleShape)
                    .clickable(role = Role.Button) { collapsed = false }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (hasMultiVariants) {
                        tr("展开形态面板 ($activeLabel)", "Show Variants ($activeLabel)")
                    } else {
                        tr("展开装入面板", "Show Install Panel")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = accentCyan
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(panelBg, RoundedCornerShape(24.dp))
                    .border(1.dp, rimColor, RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (hasMultiVariants) tr("$title · 形态对比", "$title · Variants") else title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = textMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isSwitching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = accentCyan
                            )
                        }
                    }
                    Text(
                        text = tr("折叠", "Collapse"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = textSub,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { collapsed = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                if (hasMultiVariants || hasBakeableSkins) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(sectionBg, RoundedCornerShape(14.dp))
                            .border(1.dp, rimColor.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (hasMultiVariants) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    tr("归档形态", "Variants"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = textSub,
                                    modifier = Modifier.align(Alignment.CenterVertically).padding(end = 2.dp)
                                )
                                options.forEach { opt ->
                                    val selected = opt.uriString == activeOption.uriString
                                    val optLabel = trVariant(opt.label)
                                    val activeSuffix = tr(" · 已生效", " · Active")
                                    PreviewDockCapsule(
                                        label = buildString {
                                            append(optLabel)
                                            if (opt.isInstalled) append(activeSuffix)
                                            else if (opt.isFastCached) append(" ⚡")
                                        },
                                        selected = selected,
                                        installed = opt.isInstalled,
                                        accent = accentCyan,
                                        emerald = emerald,
                                        textMain = textMain,
                                        textSub = textSub,
                                        dark = dark,
                                        enabled = !isSwitching,
                                        onClick = { onSelectVariant(opt) }
                                    )
                                }
                            }
                        }

                        if (hasMultiVariants && hasBakeableSkins) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(rimColor.copy(alpha = 0.2f))
                            )
                        }

                        if (hasBakeableSkins) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    tr("内置皮肤", "Spine Skins"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = textSub,
                                    modifier = Modifier.align(Alignment.CenterVertically).padding(end = 2.dp)
                                )
                                spineSkins.forEach { skinName ->
                                    val selected = skinName == (selectedSpineSkin ?: spineSkins.firstOrNull())
                                    PreviewDockCapsule(
                                        label = skinName,
                                        selected = selected,
                                        installed = false,
                                        accent = accentCyan,
                                        emerald = emerald,
                                        textMain = textMain,
                                        textSub = textSub,
                                        dark = dark,
                                        enabled = !isSwitching,
                                        onClick = { onSelectSpineSkin(skinName) }
                                    )
                                }
                            }
                        }
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = trRuntime(errorMessage),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val alreadyLiveWithSameSkin = activeOption.isInstalled && nonDefaultSkin == null
                val fastReady = activeOption.isFastCached && nonDefaultSkin == null
                val conciseStatus = when {
                    nonDefaultSkin != null -> tr("内置皮肤：$nonDefaultSkin", "Spine Skin: $nonDefaultSkin")
                    alreadyLiveWithSameSkin -> tr("● 已生效", "● Active")
                    else -> null
                }
                if (conciseStatus != null || !alreadyLiveWithSameSkin) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (conciseStatus != null) Arrangement.SpaceBetween else Arrangement.End
                    ) {
                        if (conciseStatus != null) {
                            Text(
                                text = conciseStatus,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (alreadyLiveWithSameSkin) emerald else textSub,
                                modifier = Modifier.weight(1f).padding(end = 10.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (!alreadyLiveWithSameSkin) {
                            val btnText = when {
                                fastReady && hasMultiVariants -> tr("⚡ 快速切换", "⚡ Fast Switch")
                                hasMultiVariants -> tr("切换装入", "Switch & Install")
                                fastReady -> tr("⚡ 快速装入", "⚡ Fast Install")
                                else -> tr("装入", "Install")
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(listOf(accentCyan, emerald)),
                                        CircleShape
                                    )
                                    .clickable(enabled = !isSwitching, role = Role.Button) {
                                        onApplyInstall(activeOption.uriString, nonDefaultSkin)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = btnText,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (dark) Color(0xFF072227) else Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewDockCapsule(
    label: String,
    selected: Boolean,
    installed: Boolean,
    accent: Color,
    emerald: Color,
    textMain: Color,
    textSub: Color,
    dark: ColorSchemeFlag,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        selected -> accent
        installed -> emerald.copy(alpha = 0.16f)
        else -> textMain.copy(alpha = 0.07f)
    }
    val border = when {
        selected -> accent
        installed -> emerald.copy(alpha = 0.50f)
        else -> textSub.copy(alpha = 0.28f)
    }
    val fg = when {
        selected -> if (dark) Color(0xFF08232C) else Color.White
        installed -> emerald
        else -> textMain.copy(alpha = 0.88f)
    }
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 30.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, border, CircleShape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (installed && !selected) {
            Box(Modifier.size(6.dp).background(emerald, CircleShape))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected || installed) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private typealias ColorSchemeFlag = Boolean
