package com.bd2toolsbox.ui.dialogs

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val CardShape = RoundedCornerShape(24.dp)
private val InsetShape = RoundedCornerShape(16.dp)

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
    val colors = MaterialTheme.colorScheme
    val installedVersion = remember(context) {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0)
                .versionName?.trim().orEmpty().ifEmpty { "未知" }
        } catch (_: Exception) {
            "未知"
        }
    }
    val notes = remember(release.notes) { releaseNotesText(release.notes) }
    val notesScroll = key(release.version) { rememberScrollState() }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = CardShape,
        containerColor = dialogContainerColor(),
        title = {
            UpdateHeading(
                title = "发现新版本",
                subtitle = "应用更新",
                icon = Icons.Default.SystemUpdate,
                containerColor = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DialogPill("当前 $installedVersion", colors.surfaceVariant, colors.onSurfaceVariant)
                    DialogPill("新版 ${release.version}", colors.primaryContainer, colors.onPrimaryContainer)
                    if (release.isPrerelease) {
                        DialogPill("Beta", colors.tertiaryContainer, colors.onTertiaryContainer)
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = InsetShape,
                    color = colors.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 240.dp)
                            .verticalScroll(notesScroll)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "更新说明",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            notes.ifBlank { "这个版本没有写更新说明，可以打开发布页查看。" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth()) {
                TextButton(onClick = { openReleasePage(context, release.htmlUrl) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("在浏览器打开发布页")
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                ) {
                    TextButton(onClick = { onIgnore(release.version) }) { Text("忽略此版本") }
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Button(onClick = { onDownload(release) }) { Text("下载并安装") }
                }
            }
        }
    )
}

@Composable
fun UpdateReadyDialog(
    apkName: String?,
    onInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    if (apkName == null) return
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = CardShape,
        containerColor = dialogContainerColor(),
        title = {
            UpdateHeading(
                title = "更新包已就绪",
                subtitle = "下载完成",
                icon = Icons.Default.CheckCircle,
                containerColor = colors.tertiaryContainer,
                contentColor = colors.onTertiaryContainer
            )
        },
        text = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = InsetShape,
                color = colors.surfaceContainerLow
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(max = 120.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null, tint = colors.primary)
                    Text(
                        apkName.ifBlank { "APK 安装包" },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = { Button(onClick = onInstall) { Text("安装") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun UpdateHeading(
    title: String,
    subtitle: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(shape = InsetShape, color = containerColor, contentColor = contentColor) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null)
            }
        }
        Column {
            Text(
                subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() }
            )
        }
    }
}

@Composable
private fun DialogPill(text: String, color: Color, contentColor: Color) {
    Surface(shape = CircleShape, color = color, contentColor = contentColor) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium
        )
    }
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
    val controls = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = Color.Black.copy(alpha = 0.78f),
        contentColor = Color.White,
        disabledContainerColor = Color.Black.copy(alpha = 0.65f),
        disabledContentColor = Color.White.copy(alpha = 0.48f)
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(contentAlignment = Alignment.Center) {
            // 宽对话框的透明留白仍在窗口内，保留点框外关闭。
            Box(Modifier.matchParentSize().pointerInput(onDismiss) {
                detectTapGestures { onDismiss() }
            })
            Surface(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .widthIn(max = 880.dp)
                    .heightIn(max = 760.dp)
                    .fillMaxSize()
                    .semantics { paneTitle = "贴图预览" },
                shape = CardShape,
                color = Color.Black,
                contentColor = Color.White
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        DialogPill(
                            "${index + 1} / ${imagePaths.size}",
                            Color.White.copy(alpha = 0.16f),
                            Color.White
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterEnd)) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        ViewerImage(
                            path = imagePaths[index],
                            actionLabel = if (hasNext) "查看下一张" else "关闭预览",
                            onClick = { if (hasNext) selectedIndex = index + 1 else onDismiss() }
                        )
                        if (imagePaths.size > 1) {
                            FilledTonalIconButton(
                                onClick = { selectedIndex = index - 1 },
                                enabled = index > 0,
                                colors = controls,
                                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一张")
                            }
                            FilledTonalIconButton(
                                onClick = { selectedIndex = index + 1 },
                                enabled = hasNext,
                                colors = controls,
                                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "下一张")
                            }
                        }
                    }
                }
            }
        }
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
                color = Color.White
            )
            ViewerImageState.Unavailable -> Text(
                "无法读取贴图",
                modifier = Modifier.padding(horizontal = 56.dp),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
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
