package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.UninstallPlan
import com.bd2toolsbox.data.model.MergeState
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.data.model.UninstallState

@Composable
fun UninstallAllDialog(
    plan: UninstallPlan?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (plan == null) return
    val error = plan.error
    val detail = plan.detail
    val canUninstall = error == null && plan.bundles.isNotEmpty()
    val colors = MaterialTheme.colorScheme

    GlassDetailDialog(
        title = when {
            error != null -> "卸载失败"
            canUninstall -> "一键卸载全部 mod"
            else -> "没有需要卸载的 mod"
        },
        subtitle = "游戏资源",
        icon = when {
            error != null -> Icons.Default.Error
            canUninstall -> Icons.Default.RestartAlt
            else -> Icons.Default.CheckCircle
        },
        tone = when {
            error != null -> GlassDetailTone.Danger
            canUninstall -> GlassDetailTone.Accent
            else -> GlassDetailTone.Success
        },
        onDismissRequest = onDismiss,
        actions = {
            if (canUninstall) {
                GlassDetailAction("取消", onDismiss, prominent = false)
                GlassDetailAction("开始卸载", onConfirm, tone = GlassDetailTone.Danger)
            } else {
                GlassDetailAction("好", onDismiss)
            }
        },
        body = {
            when {
                error != null -> {
                    // 检测失败不代表游戏目录已经是原版。
                    GlassDetailPanel(tone = GlassDetailTone.Danger) {
                        Text(error, style = MaterialTheme.typography.bodyMedium)
                        Text("没有对游戏目录做任何改动。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (detail != null) {
                        var expanded by remember(detail) { mutableStateOf(false) }
                        GlassDetailAction(
                            if (expanded) "收起详细原因" else "详细原因",
                            onClick = { expanded = !expanded },
                            prominent = false,
                            icon = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        )
                        if (expanded) {
                            GlassDetailPanel {
                                SelectionContainer {
                                    Text(detail, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                !canUninstall -> GlassDetailPanel {
                    Text(
                        "游戏目录里所有资源都是官方原版，没有检测到被修改的 bundle。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                else -> {
                    GlassDetailPanel(tone = GlassDetailTone.Accent) {
                        GlassDetailPill("${plan.bundles.size} 个已修改资源", tone = GlassDetailTone.Accent)
                        Text("将全部还原成官方原版。", style = MaterialTheme.typography.bodyMedium)
                        if (plan.fromBackup > 0) {
                            Text(
                                "${plan.fromBackup} 个可用本地备份直接还原（无需下载）",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (plan.needDownload > 0) {
                            Text(
                                "${plan.needDownload} 个没有备份，需从官方 CDN 下载" +
                                    if (plan.downloadBytes > 0) "（约 ${formatBytes(plan.downloadBytes)}）" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Text(
                        "还原完成后需要再点一次「装入游戏」，并重启游戏才生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

@Composable
fun RenameModDialog(
    mod: ModInfo?,
    currentAlias: String,
    onConfirm: (ModInfo, String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (mod == null) return
    var text by remember(mod.uri) { mutableStateOf(currentAlias) }
    val colors = MaterialTheme.colorScheme

    GlassDetailDialog(
        title = "重命名",
        subtitle = "编辑 mod",
        icon = Icons.Default.Edit,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction("取消", onDismiss, prominent = false)
            GlassDetailAction("保存", onClick = { onConfirm(mod, text) })
        },
        body = {
            GlassDetailPanel {
                Text("自动识别的名字", style = MaterialTheme.typography.labelMedium)
                Text("${mod.character} - ${mod.costume}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "目标：${mod.targetHash}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text("自定义名称") },
                supportingText = { Text("留空则用自动识别的名字") },
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = dialogPanelContainerColor(colors.primaryContainer).copy(alpha = 0.48f),
                    unfocusedContainerColor = dialogPanelContainerColor(),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

@Composable
fun DeleteFolderConfirmationDialog(
    mod: ModInfo?,
    onConfirm: (ModInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    if (mod == null) return

    GlassDetailDialog(
        title = "从手机删除？",
        subtitle = "删除文件",
        icon = Icons.Default.DeleteForever,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction("取消", onDismiss, prominent = false)
            GlassDetailAction("永久删除", onClick = { onConfirm(mod) }, tone = GlassDetailTone.Danger)
        },
        body = {
            GlassDetailPanel(tone = GlassDetailTone.Danger) {
                Text("将永久删除「${mod.name}」在手机上的文件，无法恢复。")
            }
            Text(
                "如果只是不想在列表里看到它，请改用「从列表隐藏」，那不会删任何文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
fun RemoveModConfirmationDialog(
    mod: ModInfo?,
    onConfirm: (ModInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    if (mod == null) return

    GlassDetailDialog(
        title = "移除这个 mod？",
        subtitle = "游戏资源",
        icon = Icons.Default.RemoveCircleOutline,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction("取消", onDismiss, prominent = false)
            GlassDetailAction("移除", onClick = { onConfirm(mod) }, tone = GlassDetailTone.Danger)
        },
        body = {
            GlassDetailPanel {
                Text("将把「${mod.name}」从游戏里移除。", style = MaterialTheme.typography.titleSmall)
                Text(
                    "如果同一个目标还装着其他 mod，会重新打包一次只保留它们；" +
                        "否则会取回官方原版盖回去。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                "完成后需再点一次「装入游戏」，并重启游戏才生效。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}

@Composable
fun UninstallConfirmationDialog(
    targetHash: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (targetHash == null) return

    GlassDetailDialog(
        title = "确认还原",
        subtitle = "原版文件",
        icon = Icons.Default.Warning,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction("取消", onDismiss, prominent = false)
            GlassDetailAction("确认", onClick = { onConfirm(targetHash) }, tone = GlassDetailTone.Danger)
        },
        body = {
            Text("确定要还原这一组文件的原版内容吗？", style = MaterialTheme.typography.bodyMedium)
            GlassDetailPanel {
                Text("目标", style = MaterialTheme.typography.labelMedium)
                Text(targetHash, style = MaterialTheme.typography.bodyMedium)
            }
        },
    )
}

@Composable
fun UninstallDialog(
    state: UninstallState,
    moveState: MoveState,
    onMoveToGame: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, icon, tone) = when (state) {
        is UninstallState.Downloading -> Triple("正在还原原版文件", Icons.Default.Download, GlassDetailTone.Accent)
        is UninstallState.Finished -> Triple(
            if (state.command == null) "还原成功" else "原版文件已就绪",
            Icons.Default.CheckCircle,
            GlassDetailTone.Success,
        )
        is UninstallState.Failed -> Triple("还原失败", Icons.Default.Error, GlassDetailTone.Danger)
        else -> return
    }
    val busy = state is UninstallState.Downloading
    GlassDetailDialog(
        title = title,
        subtitle = "游戏资源",
        icon = icon,
        tone = tone,
        onDismissRequest = onDismiss,
        dismissible = !busy,
        actions = if (busy) null else {
            { GlassDetailAction("确定", onDismiss) }
        },
        body = {
            when (state) {
                is UninstallState.Downloading -> GlassDetailPanel(tone = GlassDetailTone.Accent) {
                    Text("正在下载原版文件", style = MaterialTheme.typography.labelMedium)
                    Text(state.hashedName, style = MaterialTheme.typography.bodyMedium)
                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (state.progressMessage.isNotBlank()) {
                        Text(state.progressMessage, style = MaterialTheme.typography.bodySmall)
                    }
                }
                is UninstallState.Finished -> {
                    GlassDetailPanel(tone = GlassDetailTone.Success) {
                        Text(
                            if (state.command == null) "原版资源已装回游戏目录。"
                            else "原版文件已保存到下载（Download）目录。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        MoveToGameSection(
                            command = state.command,
                            shizukuAvailable = state.shizukuAvailable,
                            moveState = moveState,
                            onMoveToGame = onMoveToGame,
                            onRecheckShizuku = onRecheckShizuku,
                        )
                    }
                }
                is UninstallState.Failed -> GlassDetailPanel(tone = GlassDetailTone.Danger) {
                    Text(state.error, style = MaterialTheme.typography.bodyMedium)
                }
                else -> Unit
            }
        },
    )
}

@Composable
fun MergeSpineDialog(state: MergeState, onDismiss: () -> Unit) {
    val (title, icon, tone) = when (state) {
        is MergeState.Merging -> Triple("正在合并 Spine 资源", Icons.Default.Merge, GlassDetailTone.Accent)
        is MergeState.Finished -> Triple("合并成功", Icons.Default.CheckCircle, GlassDetailTone.Success)
        is MergeState.Failed -> Triple("合并失败", Icons.Default.Error, GlassDetailTone.Danger)
        else -> return
    }
    val busy = state is MergeState.Merging
    GlassDetailDialog(
        title = title,
        subtitle = "Spine 资源",
        icon = icon,
        tone = tone,
        onDismissRequest = onDismiss,
        dismissible = !busy,
        actions = if (busy) null else {
            { GlassDetailAction("确定", onDismiss) }
        },
        body = {
            GlassDetailPanel(tone = tone) {
                when (state) {
                    is MergeState.Merging -> {
                        GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            state.progressMessage.ifBlank { "正在读取并合并资源。" },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    is MergeState.Finished -> Text(state.message, style = MaterialTheme.typography.bodyMedium)
                    is MergeState.Failed -> Text(state.error, style = MaterialTheme.typography.bodyMedium)
                    else -> Unit
                }
            }
        },
    )
}
