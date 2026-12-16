package com.bd2toolsbox.ui.dialogs

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.ShizukuQuickGuideCard
import com.bd2toolsbox.ui.components.ShizukuStepState
import com.bd2toolsbox.ui.components.ShizukuWizardSheet
import com.bd2toolsbox.ui.components.bouncyPress
import com.bd2toolsbox.ui.components.glassCardContainerColor
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.components.glassSpecularFinish
import com.bd2toolsbox.ui.components.glassSpecularRim
import com.bd2toolsbox.ui.components.rememberAccessReadyState
import com.bd2toolsbox.ui.components.rememberShizukuStepState
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntimeOrNull

private val glassDialogShape = RoundedCornerShape(28.dp)
private val moveCardShape = RoundedCornerShape(16.dp)
private val manualCommandShape = RoundedCornerShape(12.dp)

@Composable
internal fun dialogContainerColor(): Color = glassPopupContainerColor()

@Composable
internal fun dialogPanelContainerColor(tint: Color = Color.Unspecified): Color =
    glassCardContainerColor(MaterialTheme.colorScheme, tint)

@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = glassDialogShape,
    color: Color = dialogPanelContainerColor(),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable BoxScope.() -> Unit
) {
    Surface(
        modifier = modifier.glassSpecularFinish(shape, MaterialTheme.colorScheme),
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
        ConfigureGlassPopupWindow()
        GlassSurface(color = dialogContainerColor(), content = content)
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
        confirmButton = {
            // This required slot runs inside the dialog window even with an empty action.
            ConfigureGlassPopupWindow()
            confirmButton()
        },
        modifier = modifier.glassSpecularFinish(glassDialogShape, colors),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = glassDialogShape,
        containerColor = dialogContainerColor(),
        tonalElevation = 0.dp,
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
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        modifier = modifier.bouncyPress(interactionSource, enabled = enabled, pressedScale = 0.95f),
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
        interactionSource = interactionSource,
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
    val interactionSource = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.bouncyPress(interactionSource, enabled = enabled, pressedScale = 0.95f),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.onSurface.copy(alpha = 0.08f)),
        border = if (enabled) {
            BorderStroke(1.dp, glassSpecularRim(colors))
        } else {
            BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.12f))
        },
        contentPadding = contentPadding,
        interactionSource = interactionSource,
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
    val accessState by rememberAccessReadyState(onBecameReady = onRecheckShizuku)
    val liveStep = accessState.shizukuStep
    var showWizard by rememberSaveable { mutableStateOf(false) }
    val canMove = accessState.ready || (shizukuAvailable && liveStep == ShizukuStepState.READY)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (moveState) {
            is MoveState.Success -> {
                MoveStatusCard(
                    icon = Icons.Default.CheckCircle,
                    title = tr("装入成功", "Installed Successfully"),
                    message = trRuntimeOrNull(moveState.message),
                    detail = tr("需重启游戏后生效。", "Restart the game to take effect.")
                )
                if (showLaunchGameOnSuccess) {
                    val gameIntent = remember(context) {
                        context.packageManager.getLaunchIntentForPackage("com.neowizgames.game.browndust2")
                    }
                    if (gameIntent != null) {
                        GlassPrimaryButton(
                            onClick = {
                                runCatching { context.startActivity(gameIntent) }.onFailure {
                                    Toast.makeText(
                                        context,
                                        I18n.tr("无法启动游戏，请从桌面打开", "Failed to launch game. Please open it from your home screen."),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { MoveActionLabel(Icons.Default.PlayArrow, tr("启动游戏", "Launch Game")) }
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
                    Text(tr("正在装入游戏目录...", "Installing into game directory..."), style = MaterialTheme.typography.titleSmall)
                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            is MoveState.Failed, is MoveState.Idle -> {
                val failure = moveState as? MoveState.Failed
                // command 为 null 表示 Download/Shared 已移空，不再提供装入入口。
                if (failure == null && command == null) {
                    MoveStatusCard(
                        icon = Icons.Default.CheckCircle,
                        title = tr("已装入游戏目录，无待装内容。", "Installed to game directory. Nothing pending.")
                    )
                } else {
                    if (failure != null) {
                        MoveStatusCard(
                            icon = Icons.Default.Error,
                            title = tr("装入失败", "Installation Failed"),
                            message = trRuntimeOrNull(failure.error),
                            isError = true
                        )
                    }
                    if (!canMove || failure?.error?.isShizukuConnectionError() == true) {
                        val canRetry = failure != null && accessState.ready
                        if (failure == null) {
                            Text(
                                tr(
                                    "转换产物已保存至应用暂存目录，连接内置无线调试或 Shizuku 后即可直接装入，无需重新转换。",
                                    "Converted bundles are staged in the app directory. Connect Built-in Wireless ADB or Shizuku to install directly."
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        ShizukuQuickGuideCard(
                            state = liveStep,
                            onRecheck = onRecheckShizuku,
                            onOpenFullWizard = { showWizard = true },
                            primaryRetryLabel = if (canRetry) tr("重试装入", "Retry Install") else null,
                            onPrimaryRetry = if (canRetry) onMoveToGame else null
                        )
                    } else {
                        GlassPrimaryButton(
                            onClick = onMoveToGame,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (failure == null) {
                                MoveActionLabel(Icons.AutoMirrored.Filled.DriveFileMove, tr("一键装入游戏", "Install to Game"))
                            } else {
                                MoveActionLabel(Icons.Default.Refresh, tr("重试装入", "Retry Install"))
                            }
                        }
                    }
                    if (command != null) ManualInstallDetails(command, clipboardManager, context)
                }
            }
        }
    }
    if (showWizard) ShizukuWizardSheet(onDismiss = { showWizard = false })
}

internal fun String.isShizukuConnectionError(): Boolean =
    contains("Shizuku", ignoreCase = true) ||
        contains("无线调试") ||
        contains("wireless", ignoreCase = true) ||
        contains("未连接") ||
        contains("not connected", ignoreCase = true)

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

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (expanded) {
                    tr("收起手动装入说明", "Hide manual install")
                } else {
                    tr("手动装入（Root）", "Manual install (Root)")
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant.copy(alpha = 0.56f)
            )
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = colors.onSurfaceVariant.copy(alpha = 0.50f),
                modifier = Modifier.size(14.dp)
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = moveCardShape,
                color = colors.surface,
                contentColor = colors.onSurface
            ) {
                val isDark = colors.surface.luminance() < 0.5f
                val warnInk = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(manualCommandShape)
                            .background(Color(0xFFF59E0B).copy(alpha = if (isDark) 0.12f else 0.10f), manualCommandShape)
                            .border(0.8.dp, warnInk.copy(alpha = 0.35f), manualCommandShape)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = warnInk,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = tr("操作风险与免责声明", "Risk Warning & Disclaimer"),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = warnInk
                            )
                        }
                        Text(
                            text = tr(
                                "手动覆盖游戏目录属于高风险操作，将绕过本工具的完整性校验与自动备份保护。请确认您熟悉 Root 文件管理或终端操作后再行尝试，切勿盲目执行；因手动操作不当引发的游戏异常、崩溃或数据损坏均由操作者自行承担，与本工具箱无关。",
                                "Manually overwriting game files bypasses built-in integrity checks and automatic backup protection. Proceed only if you are experienced with root file operations; BD2 ToolsBox assumes no responsibility for game crashes, malfunctions, or data corruption resulting from manual modifications."
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Text(
                        tr(
                            "使用 MT 管理器等 Root 文件管理器将源目录内容合并覆盖至目标目录，或在 Root 终端中执行下方命令：",
                            "Merge files from the source directory into the target directory with a root file manager, or run the command below in a root shell:"
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = manualCommandShape,
                        color = colors.surfaceContainerLow,
                        contentColor = colors.onSurface
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    tr("暂存源目录", "Staging Source"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primary
                                )
                                SelectionContainer {
                                    Text(
                                        text = "Android/data/com.bd2toolsbox/files/staged_shared/",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurfaceVariant
                                    )
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    tr("游戏目标目录", "Game Target"),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.tertiary
                                )
                                SelectionContainer {
                                    Text(
                                        text = "Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared/",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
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
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                    GlassSecondaryButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(command))
                            Toast.makeText(context, I18n.tr("命令已复制！", "Command copied!"), Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) { MoveActionLabel(Icons.Default.ContentCopy, tr("复制命令", "Copy Command")) }
                }
            }
        }
    }
}
