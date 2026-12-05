package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget

@Composable
fun PcExclusiveDialog(
    state: PcExclusivePlanState,
    onToggleCensorCloud: (Boolean) -> Unit,
    onToggleSkipModded: (Boolean) -> Unit,
    onInstall: () -> Unit,
    onRestore: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        PcExclusivePlanState.Hidden -> return

        is PcExclusivePlanState.Loading -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = dialogContainerColor(),
                icon = {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                    )
                },
                title = { Text("官方 PC 独占资源") },
                text = {
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text("取消") }
                },
            )
        }

        is PcExclusivePlanState.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = dialogContainerColor(),
                icon = {
                    Icon(
                        Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
                title = { Text("获取 PC 独占目录失败") },
                text = {
                    Text(
                        state.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    Button(onClick = onRetry) { Text("重试") }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("关闭") }
                },
            )
        }

        is PcExclusivePlanState.Ready -> {
            val effective = state.effectiveTargets
            val conflicts = state.conflictingTargets
            val grouped = remember(state.targets, state.includeCensorCloud) {
                val visible = if (state.includeCensorCloud) {
                    state.targets
                } else {
                    state.targets.filter { it.category != PcExclusiveCategory.CENSOR_CLOUD }
                }
                PcExclusiveCategory.entries.mapNotNull { cat ->
                    val items = visible.filter { it.category == cat }
                    if (items.isEmpty()) null else cat to items
                }
            }

            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = dialogContainerColor(),
                icon = {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                title = { Text("官方 PC 独占与反和谐") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "直接启用游戏包内官方 PC 端（_v3）无遮挡骨骼动画、大招过场、心契之约特别插画与抽卡横幅，零重编码无损画质，并自动复用原版备份。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    RoundedCornerShape(10.dp),
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                "目录版本：${state.version}" + if (state.degraded) "（离线缓存）" else "",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "待处理 ${effective.size} 项 · 本地可直复 ${state.locallyCachedCount} 项 · 预计下载 ${formatBytes(state.estimatedDownloadBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            if (state.activeInstalledBundles.isNotEmpty()) {
                                Text(
                                    "当前已生效 ${state.activeInstalledBundles.size} 个资源包",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "移除全局圣光与白雾",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "清空 CensorCloud 全角色与互动遮挡迷雾",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = state.includeCensorCloud,
                                onCheckedChange = onToggleCensorCloud,
                            )
                        }

                        if (conflicts.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "保留已装第三方 Mod（${conflicts.size} 项冲突）",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        if (state.skipModdedBundles) {
                                            "开启：跳过已装自定义 Mod 的资源包"
                                        } else {
                                            "关闭：将以官方 PC 独占资源覆盖这些包"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (state.skipModdedBundles) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = state.skipModdedBundles,
                                    onCheckedChange = onToggleSkipModded,
                                )
                            }
                        }

                        HorizontalDivider()

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 230.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            grouped.forEach { (category, items) ->
                                item(key = "header_${category.wireName}") {
                                    Text(
                                        "${category.label}（${items.size}）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                                items(items, key = { it.bundleName }) { item ->
                                    PcExclusiveTargetRow(
                                        item = item,
                                        skippedByConflict = state.skipModdedBundles && item.conflictingModNames.isNotEmpty(),
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.activeInstalledBundles.isNotEmpty()) {
                            OutlinedButton(onClick = onRestore) {
                                Text("还原原版")
                            }
                        }
                        Button(
                            onClick = onInstall,
                            enabled = effective.isNotEmpty(),
                        ) {
                            Text("一键装入 (${effective.size})")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("取消") }
                },
            )
        }
    }
}

@Composable
private fun PcExclusiveTargetRow(
    item: PcExclusiveTarget,
    skippedByConflict: Boolean,
) {
    val statusLabel: String
    val statusContainer: androidx.compose.ui.graphics.Color
    val statusContent: androidx.compose.ui.graphics.Color

    when {
        skippedByConflict -> {
            statusLabel = "保留自定义Mod"
            statusContainer = MaterialTheme.colorScheme.secondaryContainer
            statusContent = MaterialTheme.colorScheme.onSecondaryContainer
        }
        item.isInstalled -> {
            statusLabel = "已生效"
            statusContainer = MaterialTheme.colorScheme.primaryContainer
            statusContent = MaterialTheme.colorScheme.onPrimaryContainer
        }
        item.isLocallyCached -> {
            statusLabel = "本地复用"
            statusContainer = MaterialTheme.colorScheme.surfaceVariant
            statusContent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        else -> {
            statusLabel = formatBytes(item.sizeBytes)
            statusContainer = MaterialTheme.colorScheme.surfaceVariant
            statusContent = MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                item.displayTitle,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.conflictingModNames.isNotEmpty()) {
                Text(
                    "已装：${item.conflictingModNames.joinToString("、")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = statusContainer,
            contentColor = statusContent,
        ) {
            Text(
                statusLabel,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}
