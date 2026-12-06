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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.data.repository.UpdateRepository
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateDialog(
    release: UpdateRepository.Release?,
    onDownload: (UpdateRepository.Release) -> Unit,
    onIgnore: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (release == null) return

    val context = LocalContext.current
    val installedVersion = remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0)
                .versionName?.trim().orEmpty().ifEmpty { "未知" }
        } catch (_: Exception) {
            "未知"
        }
    }
    val notes = remember(release.notes) { releaseNotesText(release.notes) }

    key(release.version) {
        GlassDetailDialog(
            title = "发现新版本",
            subtitle = "应用更新",
            icon = Icons.Default.SystemUpdate,
            onDismissRequest = onDismiss,
            actions = {
                GlassDetailAction("忽略此版本", onClick = { onIgnore(release.version) }, prominent = false)
                GlassDetailAction("取消", onDismiss, prominent = false)
                GlassDetailAction("下载并安装", onClick = { onDownload(release) })
            },
            body = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GlassDetailPill("当前 $installedVersion")
                    GlassDetailPill("新版 ${release.version}", tone = GlassDetailTone.Accent)
                    if (release.isPrerelease) {
                        GlassDetailPill("Beta", tone = GlassDetailTone.Success)
                    }
                }
                GlassDetailAction(
                    "在浏览器打开发布页",
                    onClick = { openReleasePage(context, release.htmlUrl) },
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    prominent = false,
                )
                GlassDetailPanel {
                    Text(
                        "更新说明",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        notes.ifBlank { "这个版本没有写更新说明，可以打开发布页查看。" },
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
    onDismiss: () -> Unit
) {
    if (apkName == null) return
    GlassDetailDialog(
        title = "更新包已就绪",
        subtitle = "下载完成",
        icon = Icons.Default.CheckCircle,
        tone = GlassDetailTone.Success,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction("取消", onDismiss, prominent = false)
            GlassDetailAction("安装", onInstall)
        },
        body = {
            GlassDetailPanel {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassDetailBadge(Icons.AutoMirrored.Filled.InsertDriveFile)
                    Text(
                        apkName.ifBlank { "APK 安装包" },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
    )
}

private fun openReleasePage(context: Context, url: String) {
    val uri = Uri.parse(url.trim()).normalizeScheme()
    if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
        Toast.makeText(context, "发布页链接无效", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "未找到可打开发布页的浏览器", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "无法打开发布页", Toast.LENGTH_SHORT).show()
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
                    .semantics { paneTitle = "贴图预览" },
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
                            "贴图预览",
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        GlassDetailPill("${index + 1} / ${imagePaths.size}", tone = GlassDetailTone.Accent)
                        ViewerControl(Icons.Default.Close, "关闭", onDismiss)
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
                            actionLabel = if (hasNext) "查看下一张" else "关闭预览",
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
                                "上一张",
                                onClick = { selectedIndex = index - 1 },
                                enabled = index > 0,
                            )
                        }
                        Text(
                            if (hasNext) "点按贴图查看下一张" else "点按贴图关闭预览",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (imagePaths.size > 1) {
                            ViewerControl(
                                Icons.AutoMirrored.Filled.ArrowForward,
                                "下一张",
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
        when (val state = image) {
            ViewerImageState.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(28.dp).semantics { contentDescription = "正在加载贴图" },
                color = Color.White,
                strokeCap = StrokeCap.Round,
            )
            ViewerImageState.Unavailable -> Text(
                "无法读取贴图",
                modifier = Modifier.padding(horizontal = 56.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            is ViewerImageState.Ready -> Image(
                bitmap = state.bitmap,
                contentDescription = "贴图",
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
