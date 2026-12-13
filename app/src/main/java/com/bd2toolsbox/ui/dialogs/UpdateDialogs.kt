package com.bd2toolsbox.ui.dialogs

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.repository.UpdateRepository
import com.bd2toolsbox.feature.update.UpdateDownloadProgress
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateDialog(
    release: UpdateRepository.Release?,
    downloadProgress: UpdateDownloadProgress? = null,
    onDownload: (UpdateRepository.Release) -> Unit,
    onCancelDownload: (() -> Unit)? = null,
    onIgnore: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (release == null) return

    val context = LocalContext.current
    val unknownVer = tr("未知", "Unknown")
    val installedVersion = remember(context, unknownVer) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0)
                .versionName?.trim().orEmpty().ifEmpty { unknownVer }
        } catch (_: Exception) {
            unknownVer
        }
    }
    val notes = remember(release.notes) { releaseNotesText(release.notes) }
    val isDownloading = downloadProgress != null

    key(release.version) {
        GlassDetailDialog(
            title = if (isDownloading) tr("正在下载更新", "Downloading Update") else tr("发现新版本", "Update Available"),
            subtitle = tr("应用更新", "App Update"),
            icon = Icons.Default.SystemUpdate,
            onDismissRequest = onDismiss,
            actions = {
                val compactActionPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                if (isDownloading) {
                    if (onCancelDownload != null) {
                        GlassDetailAction(
                            tr("取消下载", "Cancel"),
                            onClick = onCancelDownload,
                            prominent = false,
                            contentPadding = compactActionPadding
                        )
                    }
                    GlassDetailAction(
                        tr("后台下载", "Hide"),
                        onClick = onDismiss,
                        contentPadding = compactActionPadding
                    )
                } else {
                    GlassDetailAction(
                        tr("忽略此版", "Skip"),
                        onClick = { onIgnore(release.version) },
                        prominent = false,
                        contentPadding = compactActionPadding
                    )
                    GlassDetailAction(
                        tr("取消", "Cancel"),
                        onDismiss,
                        prominent = false,
                        contentPadding = compactActionPadding
                    )
                    GlassDetailAction(
                        tr("下载安装", "Update"),
                        onClick = { onDownload(release) },
                        contentPadding = compactActionPadding
                    )
                }
            },
            body = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GlassDetailPill(tr("当前 $installedVersion", "Current $installedVersion"))
                    GlassDetailPill(tr("新版 ${release.version}", "New ${release.version}"), tone = GlassDetailTone.Accent)
                    if (release.isPrerelease) {
                        GlassDetailPill("Beta", tone = GlassDetailTone.Success)
                    }
                }
                if (downloadProgress != null) {
                    val fraction = if (downloadProgress.totalBytes > 0L) {
                        (downloadProgress.downloadedBytes.toFloat() / downloadProgress.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else null
                    val dlMb = String.format(Locale.US, "%.1f", downloadProgress.downloadedBytes / 1_048_576.0)
                    val totalLabel = if (downloadProgress.totalBytes > 0L) {
                        val totalMb = String.format(Locale.US, "%.1f", downloadProgress.totalBytes / 1_048_576.0)
                        val pct = ((fraction ?: 0f) * 100f).toInt()
                        "$pct% · $dlMb / $totalMb MB"
                    } else {
                        "$dlMb MB"
                    }
                    GlassDetailPanel {
                        Text(
                            downloadProgress.fileName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (fraction != null) {
                            GlassProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            totalLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                GlassDetailAction(
                    tr("在浏览器打开发布页", "Open Release Page in Browser"),
                    onClick = { openReleasePage(context, release.htmlUrl) },
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    prominent = false,
                )
                GlassDetailPanel {
                    Text(
                        tr("更新说明", "Release Notes"),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        notes.ifBlank {
                            tr("这个版本没有写更新说明，可以打开发布页查看。", "No release notes provided. Open the release page for details.")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }
}

@Composable
fun UpdateReadyDialog(
    apkName: String?,
    onInstall: () -> Unit,
    onExportToDownloads: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    if (apkName == null) return
    GlassDetailDialog(
        title = tr("更新包已就绪", "Update Ready"),
        subtitle = tr("下载完成", "Download Complete"),
        icon = Icons.Default.CheckCircle,
        tone = GlassDetailTone.Success,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("稍后", "Later"), onDismiss, prominent = false)
            GlassDetailAction(tr("立即安装", "Install"), onInstall)
        },
        body = {
            GlassDetailPanel {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassDetailBadge(Icons.AutoMirrored.Filled.InsertDriveFile, size = 40.dp)
                    Text(
                        apkName.ifBlank { tr("APK 安装包", "APK Package") },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    if (onExportToDownloads != null) {
                        GlassSecondaryButton(
                            onClick = onExportToDownloads,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                tr("另存", "Save"),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun openReleasePage(context: Context, url: String) {
    val uri = Uri.parse(url.trim()).normalizeScheme()
    if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
        Toast.makeText(context, I18n.tr("发布页链接无效", "Invalid release page URL"), Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, I18n.tr("未找到可打开发布页的浏览器", "No browser found to open release page"), Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, I18n.tr("无法打开发布页", "Unable to open release page"), Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun ImageViewerDialog(
    imagePaths: List<String>,
    onDismiss: () -> Unit
) {
    if (imagePaths.isEmpty()) return
    var selectedIndex by rememberSaveable(imagePaths) { mutableIntStateOf(0) }
    val index = selectedIndex.coerceIn(imagePaths.indices)
    val hasNext = index < imagePaths.lastIndex
    val colors = MaterialTheme.colorScheme

    val paneLabel = tr("贴图预览", "Texture Preview")
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        ConfigureGlassPopupWindow()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // 宽对话框的透明留白仍在窗口内，保留点框外关闭。
            Box(Modifier.matchParentSize().pointerInput(onDismiss) {
                detectTapGestures { onDismiss() }
            })
            GlassSurface(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .widthIn(max = 880.dp)
                    .heightIn(max = 760.dp)
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { } }
                    .semantics { paneTitle = paneLabel },
                color = glassPopupContainerColor(),
                contentColor = colors.onSurface,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            paneLabel,
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        GlassDetailPill("${index + 1} / ${imagePaths.size}", tone = GlassDetailTone.Accent)
                        ViewerControl(Icons.Default.Close, tr("关闭", "Close"), onDismiss)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.verticalGradient(listOf(Color(0xFF22242B), Color(0xFF101115)))),
                    ) {
                        ViewerImage(
                            path = imagePaths[index],
                            actionLabel = if (hasNext) tr("查看下一张", "Next texture") else tr("关闭预览", "Close preview"),
                            onClick = { if (hasNext) selectedIndex = index + 1 else onDismiss() },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (imagePaths.size > 1) {
                            ViewerControl(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                tr("上一张", "Previous"),
                                onClick = { selectedIndex = index - 1 },
                                enabled = index > 0,
                            )
                        }
                        Text(
                            if (hasNext) tr("点按贴图查看下一张", "Tap image for next") else tr("点按贴图关闭预览", "Tap image to close"),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (imagePaths.size > 1) {
                            ViewerControl(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                tr("下一张", "Next"),
                                onClick = { selectedIndex = index + 1 },
                                enabled = hasNext,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    GlassSecondaryButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        contentPadding = PaddingValues(0.dp),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
    }
}

private sealed interface ViewerImageState {
    data object Loading : ViewerImageState
    data object Unavailable : ViewerImageState
    data class Ready(val bitmap: ImageBitmap) : ViewerImageState
}

@Composable
private fun ViewerImage(
    path: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().clickable(
            role = Role.Button,
            onClickLabel = actionLabel,
            onClick = onClick
        ),
        contentAlignment = Alignment.Center
    ) {
        val width = constraints.maxWidth.coerceIn(1, 2048)
        val height = constraints.maxHeight.coerceIn(1, 2048)
        var image by remember(path, width, height) { mutableStateOf<ViewerImageState>(ViewerImageState.Loading) }
        LaunchedEffect(path, width, height) {
            val bitmap = withContext(Dispatchers.IO) { decodeViewerImage(path, width, height) }
            image = if (bitmap == null) ViewerImageState.Unavailable else ViewerImageState.Ready(bitmap)
        }
        val loadingDesc = tr("正在加载贴图", "Loading texture")
        when (val state = image) {
            ViewerImageState.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(28.dp).semantics { contentDescription = loadingDesc },
                color = Color.White,
                strokeCap = StrokeCap.Round,
            )
            ViewerImageState.Unavailable -> Text(
                tr("无法读取贴图", "Unable to load texture"),
                modifier = Modifier.padding(horizontal = 56.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            is ViewerImageState.Ready -> Image(
                bitmap = state.bitmap,
                contentDescription = tr("贴图", "Texture"),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        }
    }
}

private fun decodeViewerImage(path: String, width: Int, height: Int): ImageBitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // ContentScale.Fit 由较紧的一边决定，横图和竖图都按实际预览区域降采样。
        val ratio = maxOf(bounds.outWidth / width, bounds.outHeight / height, 1)
        val options = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(ratio) }
        BitmapFactory.decodeFile(path, options)?.asImageBitmap()
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private val MD_LINK = Regex("""\[([^\[\]]*)\]\(([^()\s]*)\)""")

/**
 * release 正文的轻量去 markdown。
 *
 * 「轻量」是刻意的：弹窗里只要可读，不需要还原格式。标题去掉井号、列表换成中点、
 * 行内链接展开成「文字（地址）」、去掉 `**` 与反引号。表格、图片这些一概不处理 ——
 * 认不出的语法原样留着，至少信息不丢。
 */
private fun releaseNotesText(raw: String): String = raw
    .lineSequence()
    .joinToString("\n") { line ->
        val linked = MD_LINK.replace(line) { m ->
            val label = m.groupValues[1].trim()
            val url = m.groupValues[2].trim()
            if (label.isEmpty()) url else "$label（$url）"
        }
        val trimmed = linked.trimStart()
        when {
            trimmed.startsWith("### ") -> trimmed.removePrefix("### ")
            trimmed.startsWith("## ") -> trimmed.removePrefix("## ")
            trimmed.startsWith("# ") -> trimmed.removePrefix("# ")
            trimmed.startsWith("* ") || trimmed.startsWith("- ") -> "· " + trimmed.drop(2)
            else -> linked
        }.replace("**", "").replace("`", "")
    }
