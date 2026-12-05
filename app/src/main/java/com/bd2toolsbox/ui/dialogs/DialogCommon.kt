package com.bd2toolsbox.ui.dialogs

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.ui.viewmodel.MainViewModel

private val glassDialogShape = RoundedCornerShape(28.dp)
private val moveCardShape = RoundedCornerShape(16.dp)
private val manualCommandShape = RoundedCornerShape(12.dp)

@Composable
internal fun dialogContainerColor(): Color = MaterialTheme.colorScheme.surfaceContainerLow

private fun glassRimBrush(colors: ColorScheme): Brush = Brush.linearGradient(
    0f to lerp(colors.surfaceBright, colors.primary, 0.32f),
    0.42f to colors.outlineVariant.copy(alpha = 0.56f),
    0.74f to colors.outlineVariant.copy(alpha = 0.24f),
    1f to colors.primary.copy(alpha = 0.42f)
)

private fun Modifier.glassRim(shape: Shape, colors: ColorScheme): Modifier =
    border(1.dp, glassRimBrush(colors), shape)
        .clip(shape)
        .drawWithCache {
            val highlight = lerp(colors.surfaceBright, colors.primary, 0.25f)
            val inset = size.width * 0.14f
            val thickness = 1.dp.toPx()
            val top = 2.dp.toPx()
            val catchlight = Brush.horizontalGradient(
                0f to highlight.copy(alpha = 0f),
                0.34f to highlight.copy(alpha = 0.8f),
                1f to highlight.copy(alpha = 0f),
                startX = inset,
                endX = size.width - inset
            )
            onDrawWithContent {
                drawContent()
                if (size.width > 0f && size.height >= top + thickness) {
                    drawRoundRect(
                        brush = catchlight,
                        topLeft = Offset(inset, top),
                        size = Size(size.width - 2f * inset, thickness),
                        cornerRadius = CornerRadius(thickness / 2f)
                    )
                }
            }
        }

@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = glassDialogShape,
    color: Color = dialogContainerColor(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier.glassRim(shape, MaterialTheme.colorScheme),
        shape = shape,
        color = color,
        contentColor = contentColor
    ) {
        Box(propagateMinConstraints = true, content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
    content: @Composable BoxScope.() -> Unit
) {
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        properties = properties
    ) {
        GlassSurface(content = content)
    }
}

@Composable
internal fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties()
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier.glassRim(glassDialogShape, colors),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = glassDialogShape,
        containerColor = dialogContainerColor(),
        iconContentColor = colors.primary,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurfaceVariant,
        properties = properties
    )
}

@Composable
internal fun GlassPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        border = if (enabled) {
            BorderStroke(
                1.dp,
                Brush.linearGradient(
                    0f to colors.onPrimary.copy(alpha = 0.36f),
                    1f to colors.onPrimary.copy(alpha = 0f)
                )
            )
        } else {
            null
        },
        contentPadding = contentPadding,
        content = content
    )
}

@Composable
internal fun GlassSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface),
        border = if (enabled) {
            BorderStroke(1.dp, glassRimBrush(colors))
        } else {
            BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.12f))
        },
        contentPadding = contentPadding,
        content = content
    )
}

@Composable
internal fun GlassBadge(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onTertiaryContainer,
    content: @Composable BoxScope.() -> Unit
) {
    GlassSurface(
        modifier = modifier,
        shape = CircleShape,
        color = color,
        contentColor = contentColor
    ) {
        Box(contentAlignment = Alignment.Center, content = content)
    }
}

@Composable
internal fun GlassProgressIndicator(
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null
) {
    val colors = MaterialTheme.colorScheme
    val track = colors.primary.copy(alpha = 0.14f)
    val trackModifier = modifier.height(5.dp).clip(CircleShape)
    if (progress == null) {
        LinearProgressIndicator(
            modifier = trackModifier,
            color = colors.primary,
            trackColor = track,
            strokeCap = StrokeCap.Round
        )
    } else {
        LinearProgressIndicator(
            progress = progress,
            modifier = trackModifier,
            color = colors.primary,
            trackColor = track,
            strokeCap = StrokeCap.Round
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassSheetDragHandle() {
    val colors = MaterialTheme.colorScheme
    BottomSheetDefaults.DragHandle(
        width = 40.dp,
        height = 4.dp,
        shape = CircleShape,
        color = lerp(colors.onSurfaceVariant, colors.primary, 0.36f).copy(alpha = 0.60f)
    )
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun resetAndDismiss(onResetState: () -> Unit, onDismiss: () -> Unit) {
    onResetState()
    onDismiss()
}

@Composable
internal fun MoveToGameSection(
    command: String?,
    shizukuAvailable: Boolean,
    moveState: MoveState,
    onMoveToGame: () -> Unit,
    onRecheckShizuku: () -> Unit,
    showLaunchGameOnSuccess: Boolean = false
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (moveState) {
            is MoveState.Success -> {
                MoveStatusCard(
                    icon = Icons.Default.CheckCircle,
                    title = "装入成功",
                    message = moveState.message,
                    detail = "需重启游戏后生效。"
                )
                if (showLaunchGameOnSuccess) {
                    val gameIntent = remember(context) {
                        context.packageManager.getLaunchIntentForPackage("com.neowizgames.game.browndust2")
                    }
                    if (gameIntent != null) {
                        GlassPrimaryButton(
                            onClick = { context.startActivity(gameIntent) },
                            modifier = Modifier.fillMaxWidth()
                        ) { MoveActionLabel(Icons.Default.PlayArrow, "启动游戏") }
                    }
                }
            }

            is MoveState.Moving -> GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = moveCardShape,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("正在装入游戏目录...", style = MaterialTheme.typography.titleSmall)
                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            is MoveState.Failed -> {
                MoveStatusCard(
                    icon = Icons.Default.Error,
                    title = "装入失败",
                    message = moveState.error,
                    isError = true
                )
                ShizukuGuideButtons(onMoveToGame, onRecheckShizuku, canRetryDirectly = true)
                if (command != null) ManualInstallDetails(command, clipboardManager, context)
            }

            is MoveState.Idle -> {
                // command 为 null 表示 Download/Shared 已移空，不再提供装入入口。
                when {
                    command == null -> MoveStatusCard(
                        icon = Icons.Default.CheckCircle,
                        title = "已装入游戏目录，无待装内容。"
                    )
                    shizukuAvailable -> {
                        GlassPrimaryButton(
                            onClick = onMoveToGame,
                            modifier = Modifier.fillMaxWidth()
                        ) { MoveActionLabel(Icons.AutoMirrored.Filled.DriveFileMove, "一键装入游戏") }
                        ManualInstallDetails(command, clipboardManager, context)
                    }
                    else -> {
                        MoveStatusCard(
                            icon = Icons.Default.Warning,
                            title = "Shizuku 未运行，无法自动装入游戏目录。",
                            message = "启动 Shizuku 后回到这里点「重新检测」即可继续，无需重跑转换。",
                            detail = "转换产物已保存在 Download/Shared",
                            isError = true
                        )
                        ShizukuGuideButtons(onMoveToGame, onRecheckShizuku, canRetryDirectly = false)
                        ManualInstallDetails(command, clipboardManager, context)
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveStatusCard(
    icon: ImageVector,
    title: String,
    message: String? = null,
    detail: String? = null,
    isError: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = moveCardShape,
        color = colors.surface,
        contentColor = colors.onSurface
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            GlassBadge(
                modifier = Modifier.size(34.dp),
                color = if (isError) colors.errorContainer else colors.tertiaryContainer,
                contentColor = if (isError) colors.onErrorContainer else colors.onTertiaryContainer
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isError) colors.error else colors.onSurface
                )
                if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium)
                if (detail != null) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShizukuGuideButtons(
    onMoveToGame: () -> Unit,
    onRecheckShizuku: () -> Unit,
    canRetryDirectly: Boolean
) {
    val context = LocalContext.current
    val shizukuIntent = remember(context) {
        context.packageManager.getLaunchIntentForPackage(MainViewModel.SHIZUKU_PACKAGE)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (shizukuIntent != null) {
                GlassSecondaryButton(
                    onClick = { context.startActivity(shizukuIntent) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) { MoveActionLabel(Icons.AutoMirrored.Filled.OpenInNew, "打开 Shizuku") }
            }
            GlassPrimaryButton(
                onClick = if (canRetryDirectly) onMoveToGame else onRecheckShizuku,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) { MoveActionLabel(Icons.Default.Refresh, if (canRetryDirectly) "重试装入" else "重新检测") }
        }
        if (shizukuIntent == null) {
            Text(
                "未检测到 Shizuku 应用，请先安装并激活 Shizuku。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun MoveActionLabel(icon: ImageVector, label: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(label)
}

@Composable
internal fun ManualInstallDetails(
    command: String,
    clipboardManager: ClipboardManager,
    context: Context
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = moveCardShape,
        color = colors.surface,
        contentColor = colors.onSurface
    ) {
        Column {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth(),
                shape = moveCardShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("手动装入方法（需 root）", modifier = Modifier.weight(1f))
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "把 Download/Shared 里的内容合并到游戏目录：\n" +
                            "Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared/\n\n" +
                            "可用 MT 管理器等 root 文件管理器操作，或在 root shell 中执行：",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = manualCommandShape,
                        color = colors.surfaceContainerLow,
                        contentColor = colors.onSurface
                    ) {
                        SelectionContainer {
                            Text(
                                text = command,
                                softWrap = false,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp)
                            )
                        }
                    }
                    GlassSecondaryButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(command))
                            Toast.makeText(context, "命令已复制！", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) { MoveActionLabel(Icons.Default.ContentCopy, "复制命令") }
                }
            }
        }
    }
}
