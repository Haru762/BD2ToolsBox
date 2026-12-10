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
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime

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
            error != null -> tr("卸载失败", "Uninstall Failed")
            canUninstall -> tr("一键卸载全部 mod", "Uninstall All Mods")
            else -> tr("没有需要卸载的 mod", "No Active Mods to Uninstall")
        },
        subtitle = tr("游戏资源", "Game Assets"),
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
                GlassDetailAction(tr("取消", "Cancel"), onDismiss, prominent = false)
                GlassDetailAction(tr("开始卸载", "Uninstall All"), onConfirm, tone = GlassDetailTone.Danger)
            } else {
                GlassDetailAction(tr("好", "OK"), onDismiss)
            }
        },
        body = {
            when {
                error != null -> {
                    GlassDetailPanel(tone = GlassDetailTone.Danger) {
                        Text(trRuntime(error), style = MaterialTheme.typography.bodyMedium)
                        Text(tr("没有对游戏目录做任何改动。", "No changes were made to the game directory."), style = MaterialTheme.typography.bodySmall)
                    }
                    if (detail != null) {
                        var expanded by remember(detail) { mutableStateOf(false) }
                        GlassDetailAction(
                            if (expanded) tr("收起详细原因", "Hide Details") else tr("详细原因", "Details"),
                            onClick = { expanded = !expanded },
                            prominent = false,
                            icon = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        )
                        if (expanded) {
                            GlassDetailPanel {
                                SelectionContainer {
                                    Text(trRuntime(detail), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                !canUninstall -> GlassDetailPanel {
                    Text(
                        tr(
                            "游戏目录里所有资源都是官方原版，没有检测到被修改的 bundle。",
                            "All game bundles match official pristine files. No modified assets detected."
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                else -> {
                    GlassDetailPanel(tone = GlassDetailTone.Accent) {
                        GlassDetailPill(
                            tr("${plan.bundles.size} 个已修改资源", "${plan.bundles.size} Modified Bundle(s)"),
                            tone = GlassDetailTone.Accent
                        )
                        Text(tr("将全部还原成官方原版。", "All modified bundles will be restored to pristine official files."), style = MaterialTheme.typography.bodyMedium)
                        if (plan.fromBackup > 0) {
                            Text(
                                tr(
                                    "${plan.fromBackup} 个可用本地备份直接还原（无需下载）",
                                    "${plan.fromBackup} restorable directly from local backup (no download needed)"
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (plan.needDownload > 0) {
                            Text(
                                tr(
                                    "${plan.needDownload} 个没有备份，需从官方 CDN 下载" +
                                        if (plan.downloadBytes > 0) "（约 ${formatBytes(plan.downloadBytes)}）" else "",
                                    "${plan.needDownload} without local backup, will download from official CDN" +
                                        if (plan.downloadBytes > 0) " (~${formatBytes(plan.downloadBytes)})" else ""
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Text(
                        tr(
                            "还原完成后需要再点一次「装入游戏」，并重启游戏才生效。",
                            "Tap \"Install to Game\" after preparation completes, then restart the game."
                        ),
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
        title = tr("重命名", "Rename"),
        subtitle = tr("编辑 mod", "Edit Mod"),
        icon = Icons.Default.Edit,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("取消", "Cancel"), onDismiss, prominent = false)
            GlassDetailAction(tr("保存", "Save"), onClick = { onConfirm(mod, text) })
        },
        body = {
            GlassDetailPanel {
                Text(tr("自动识别的名字", "Auto-detected Name"), style = MaterialTheme.typography.labelMedium)
                Text("${mod.character} - ${mod.costume}", style = MaterialTheme.typography.titleSmall)
                Text(
                    tr("目标：${mod.targetHash}", "Target: ${mod.targetHash}"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text(tr("自定义名称", "Custom Name")) },
                supportingText = { Text(tr("留空则用自动识别的名字", "Leave empty to use auto-detected name")) },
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
        title = tr("从手机删除？", "Delete from Device?"),
        subtitle = tr("删除文件", "Delete Files"),
        icon = Icons.Default.DeleteForever,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("取消", "Cancel"), onDismiss, prominent = false)
            GlassDetailAction(tr("永久删除", "Delete Permanently"), onClick = { onConfirm(mod) }, tone = GlassDetailTone.Danger)
        },
        body = {
            GlassDetailPanel(tone = GlassDetailTone.Danger) {
                Text(tr("将永久删除「${mod.name}」在手机上的文件，无法恢复。", "Permanently delete \"${mod.name}\" from your device? This cannot be undone."))
            }
            Text(
                tr(
                    "如果只是不想在列表里看到它，请改用「从列表隐藏」，那不会删任何文件。",
                    "To remove it from the list without deleting files, use \"Hide from List\" instead."
                ),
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
        title = tr("移除这个 mod？", "Uninstall This Mod?"),
        subtitle = tr("游戏资源", "Game Assets"),
        icon = Icons.Default.RemoveCircleOutline,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("取消", "Cancel"), onDismiss, prominent = false)
            GlassDetailAction(tr("移除", "Uninstall"), onClick = { onConfirm(mod) }, tone = GlassDetailTone.Danger)
        },
        body = {
            GlassDetailPanel {
                Text(tr("将把「${mod.name}」从游戏里移除。", "Remove \"${mod.name}\" from the game."), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr(
                        "如果同一个目标还装着其他 mod，会重新打包一次只保留它们；否则会取回官方原版盖回去。",
                        "If other mods share this bundle, it will be repacked keeping only the remaining mods; otherwise the pristine official bundle will be restored."
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                tr(
                    "完成后需再点一次「装入游戏」，并重启游戏才生效。",
                    "Tap \"Install to Game\" once ready, then restart the game."
                ),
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
        title = tr("确认还原", "Restore Pristine Bundle"),
        subtitle = tr("原版文件", "Pristine Assets"),
        icon = Icons.Default.Warning,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("取消", "Cancel"), onDismiss, prominent = false)
            GlassDetailAction(tr("确认", "Confirm"), onClick = { onConfirm(targetHash) }, tone = GlassDetailTone.Danger)
        },
        body = {
            Text(tr("确定要还原这一组文件的原版内容吗？", "Restore this bundle to its official pristine state?"), style = MaterialTheme.typography.bodyMedium)
            GlassDetailPanel {
                Text(tr("目标", "Target"), style = MaterialTheme.typography.labelMedium)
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
        is UninstallState.Downloading -> Triple(tr("正在还原原版文件", "Restoring Pristine Files"), Icons.Default.Download, GlassDetailTone.Accent)
        is UninstallState.Finished -> Triple(
            if (state.command == null) tr("还原成功", "Restored Successfully") else tr("原版文件已就绪", "Pristine Files Ready"),
            Icons.Default.CheckCircle,
            GlassDetailTone.Success,
        )
        is UninstallState.Failed -> Triple(tr("还原失败", "Restore Failed"), Icons.Default.Error, GlassDetailTone.Danger)
        else -> return
    }
    val busy = state is UninstallState.Downloading
    GlassDetailDialog(
        title = title,
        subtitle = tr("游戏资源", "Game Assets"),
        icon = icon,
        tone = tone,
        onDismissRequest = onDismiss,
        dismissible = !busy,
        actions = if (busy) null else {
            { GlassDetailAction(tr("确定", "OK"), onDismiss) }
        },
        body = {
            when (state) {
                is UninstallState.Downloading -> GlassDetailPanel(tone = GlassDetailTone.Accent) {
                    Text(tr("正在下载原版文件", "Downloading Pristine Bundle"), style = MaterialTheme.typography.labelMedium)
                    Text(state.hashedName, style = MaterialTheme.typography.bodyMedium)
                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (state.progressMessage.isNotBlank()) {
                        Text(trRuntime(state.progressMessage), style = MaterialTheme.typography.bodySmall)
                    }
                }
                is UninstallState.Finished -> {
                    GlassDetailPanel(tone = GlassDetailTone.Success) {
                        Text(
                            if (state.command == null) tr("原版资源已装回游戏目录。", "Pristine bundle restored to game directory.")
                            else tr("原版文件已保存到下载（Download）目录。", "Pristine bundle saved to Download directory."),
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
                    Text(trRuntime(state.error), style = MaterialTheme.typography.bodyMedium)
                }
                else -> Unit
            }
        },
    )
}

@Composable
fun MergeSpineDialog(state: MergeState, onDismiss: () -> Unit) {
    val (title, icon, tone) = when (state) {
        is MergeState.Merging -> Triple(tr("正在合并 Spine 资源", "Merging Spine Assets"), Icons.Default.Merge, GlassDetailTone.Accent)
        is MergeState.Finished -> Triple(tr("合并成功", "Merge Completed"), Icons.Default.CheckCircle, GlassDetailTone.Success)
        is MergeState.Failed -> Triple(tr("合并失败", "Merge Failed"), Icons.Default.Error, GlassDetailTone.Danger)
        else -> return
    }
    val busy = state is MergeState.Merging
    GlassDetailDialog(
        title = title,
        subtitle = tr("Spine 资源", "Spine Assets"),
        icon = icon,
        tone = tone,
        onDismissRequest = onDismiss,
        dismissible = !busy,
        actions = if (busy) null else {
            { GlassDetailAction(tr("确定", "OK"), onDismiss) }
        },
        body = {
            GlassDetailPanel(tone = tone) {
                when (state) {
                    is MergeState.Merging -> {
                        GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            trRuntime(state.progressMessage.ifBlank { "正在读取并合并资源。" }),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    is MergeState.Finished -> Text(trRuntime(state.message), style = MaterialTheme.typography.bodyMedium)
                    is MergeState.Failed -> Text(trRuntime(state.error), style = MaterialTheme.typography.bodyMedium)
                    else -> Unit
                }
            }
        },
    )
}
