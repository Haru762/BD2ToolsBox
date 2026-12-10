package com.bd2toolsbox.feature.settings

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.bd2toolsbox.core.i18n.I18n
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer

/**
 * 开源许可页（T38）。
 *
 * 用 AboutLibraries 的 Material3 `LibrariesContainer` 替换手写展示：数据来自
 * **构建期生成、随 APK 分发的 `res/raw/aboutlibraries.json`**（见 T37），所以
 * **离线可读**，无需网络；长列表自带滚动；配色与文字样式跟随当前 `MaterialTheme`
 * （明暗/主题切换自动生效）。
 *
 * 非 Maven 组件（Python/原生/JS）的定义与全文见
 * `config/aboutlibraries/libraries/`、`licenses/` 与 `THIRD-PARTY-NOTICES.md`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    ConfigureGlassPopupWindow()
    var selectedLibrary by remember { mutableStateOf<Library?>(null) }
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val containerColor = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> colors.surfaceContainerLow.copy(alpha = 0.90f)
        dark -> colors.surfaceContainerLow.copy(alpha = 0.56f)
        else -> lerp(Color.White, colors.surface, 0.15f).copy(alpha = 0.62f)
    }
    val panelColor = if (dark) colors.surfaceContainerHigh.copy(alpha = 0.36f) else Color.White.copy(alpha = 0.44f)
    val rim = Brush.linearGradient(
        0f to Color.White.copy(alpha = if (dark) 0.34f else 0.82f),
        0.5f to Color.White.copy(alpha = if (dark) 0.06f else 0.20f),
        1f to colors.primary.copy(alpha = if (dark) 0.24f else 0.35f),
    )
    fun Modifier.licenseGlass(shape: Shape) = clip(shape)
        .background(panelColor)
        .border(1.dp, rim, shape)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = containerColor,
        contentColor = colors.onSurface,
        topBar = {
            TopAppBar(
                title = { Text(I18n.tr("开源许可", "Open Source Licenses"), modifier = Modifier.semantics { heading() }) },
                modifier = Modifier.licenseGlass(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = I18n.tr("返回", "Back")
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        MaterialTheme(colorScheme = colors.copy(background = Color.Transparent)) {
            LibrariesContainer(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .licenseGlass(RoundedCornerShape(24.dp)),
                onLibraryClick = { library ->
                    if (library.licenses.isNotEmpty()) selectedLibrary = library
                },
            )
        }
    }

    selectedLibrary?.let { library ->
        LicenseDetailsDialog(library, containerColor, rim, onDismiss = { selectedLibrary = null })
    }
}

@Composable
private fun LicenseDetailsDialog(library: Library, containerColor: Color, rim: Brush, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(1.dp, rim, shape),
        shape = shape,
        containerColor = containerColor,
        tonalElevation = 0.dp,
        title = {
            ConfigureGlassPopupWindow()
            Text(library.name)
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                library.licenses.forEach { license ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(license.name, style = MaterialTheme.typography.titleSmall)
                        license.licenseContent?.takeIf { it.isNotBlank() }?.let { content ->
                            SelectionContainer { Text(content) }
                        }
                        license.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }?.let { url ->
                            TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                                Text(I18n.tr("查看许可原文", "View Full License"))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(I18n.tr("关闭", "Close")) } },
    )
}

@Composable
private fun ConfigureGlassPopupWindow() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    var parent = LocalView.current.parent
    while (parent != null && parent !is DialogWindowProvider) parent = parent.parent
    val window = (parent as? DialogWindowProvider)?.window ?: return
    val density = LocalDensity.current
    val behind = with(density) { 26.dp.roundToPx() }
    val background = with(density) { 34.dp.roundToPx() }
    val clear = remember(window) { ColorDrawable(android.graphics.Color.TRANSPARENT) }
    SideEffect { runCatching { window.applyLicenseWindowBlur(clear, behind, background) } }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun Window.applyLicenseWindowBlur(clear: ColorDrawable, behind: Int, background: Int) {
    setBackgroundDrawable(clear)
    val flags = WindowManager.LayoutParams.FLAG_BLUR_BEHIND or WindowManager.LayoutParams.FLAG_DIM_BEHIND
    if ((attributes.flags and flags) != flags) addFlags(flags)
    if (attributes.dimAmount != 0.16f) setDimAmount(0.16f)
    if (attributes.blurBehindRadius != behind) attributes = attributes.apply { blurBehindRadius = behind }
    setBackgroundBlurRadius(background)
}
