package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        PcExclusivePlanState.Hidden -> Unit
        is PcExclusivePlanState.Loading -> PcExclusiveStatusDialog(
            title = "官方 PC 独占资源",
            message = state.message,
            onDismiss = onDismiss,
        )
        is PcExclusivePlanState.Failed -> PcExclusiveStatusDialog(
            title = "获取 PC 独占目录失败",
            message = state.error,
            onDismiss = onDismiss,
            onRetry = onRetry,
        )
        is PcExclusivePlanState.Ready -> PcExclusiveSheet(
            state = state,
            onToggleCensorCloud = onToggleCensorCloud,
            onToggleSkipModded = onToggleSkipModded,
            onInstall = onInstall,
            onRestore = onRestore,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun PcExclusiveStatusDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = dialogContainerColor(),
        icon = {
            if (onRetry == null) {
                PcExclusiveIconBadge(colors.primaryContainer, colors.onPrimaryContainer) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = colors.onPrimaryContainer,
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                PcExclusiveIconBadge(colors.errorContainer, colors.onErrorContainer) {
                    Icon(Icons.Default.Error, contentDescription = null, modifier = Modifier.size(22.dp))
                }
            }
        },
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = {
            Text(
                text = message,
                modifier = Modifier
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        },
        confirmButton = {
            if (onRetry == null) {
                TextButton(onClick = onDismiss) { Text("取消") }
            } else {
                Button(onClick = onRetry) { Text("重试") }
            }
        },
        dismissButton = {
            if (onRetry != null) TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

private enum class PcExclusiveFilter(val label: String) {
    ALL("全部"),
    STANDING("待机立绘"),
    SKILL("大招演出"),
    DATING("心契插画"),
    GACHA("抽卡横幅"),
    FOG("去迷雾");

    companion object {
        fun forCategory(category: PcExclusiveCategory): PcExclusiveFilter = when (category) {
            PcExclusiveCategory.STANDING -> STANDING
            PcExclusiveCategory.CUTSCENE, PcExclusiveCategory.BATTLE -> SKILL
            PcExclusiveCategory.DATING -> DATING
            PcExclusiveCategory.GACHA -> GACHA
            PcExclusiveCategory.CENSOR_CLOUD -> FOG
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PcExclusiveSheet(
    state: PcExclusivePlanState.Ready,
    onToggleCensorCloud: (Boolean) -> Unit,
    onToggleSkipModded: (Boolean) -> Unit,
    onInstall: () -> Unit,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val effective = remember(state) { state.effectiveTargets }
    val conflicts = remember(state) { state.conflictingTargets }
    val avatarNames = rememberPcExclusiveAvatarNames(state.targets)
    var filter by rememberSaveable { mutableStateOf(PcExclusiveFilter.ALL) }
    // 分类仅筛选预览；应用、下载体积和本地复用仍按完整的有效计划计算。
    val visible = remember(state.targets, state.includeCensorCloud) {
        state.targets
            .filter { state.includeCensorCloud || it.category != PcExclusiveCategory.CENSOR_CLOUD }
            .sortedBy { it.category.ordinal }
    }
    val counts = remember(visible) {
        visible.groupingBy { PcExclusiveFilter.forCategory(it.category) }.eachCount()
    }
    val filtered = remember(visible, filter) {
        if (filter == PcExclusiveFilter.ALL) visible
        else visible.filter { PcExclusiveFilter.forCategory(it.category) == filter }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxHeight(0.88f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 32.dp, height = 4.dp)
                    .background(colors.onSurfaceVariant.copy(alpha = 0.32f), CircleShape)
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "overview") {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PcExclusiveHeader(state, onDismiss)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PcExclusiveMetric("待处理", effective.size.toString(), colors.primary, Modifier.weight(1f))
                        PcExclusiveMetric(
                            "本地直复",
                            state.locallyCachedCount.toString(),
                            colors.tertiary,
                            Modifier.weight(1f),
                        )
                        PcExclusiveMetric(
                            "预计补下",
                            formatBytes(state.estimatedDownloadBytes),
                            colors.onSurface,
                            Modifier.weight(1f),
                        )
                    }
                    PcExclusiveOptions(
                        includeCensorCloud = state.includeCensorCloud,
                        skipModdedBundles = state.skipModdedBundles,
                        conflictCount = conflicts.size,
                        onToggleCensorCloud = onToggleCensorCloud,
                        onToggleSkipModded = onToggleSkipModded,
                    )
                }
            }
            item(key = "filters") {
                PcExclusiveFilters(
                    selected = filter,
                    visibleCount = visible.size,
                    counts = counts,
                    onSelect = { filter = it },
                )
            }
            if (filtered.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (filter == PcExclusiveFilter.FOG && !state.includeCensorCloud) {
                            "已关闭全局去迷雾"
                        } else {
                            "此分类暂无资源"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 24.dp),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            items(filtered, key = { "target_${it.bundleName}" }) { item ->
                PcExclusiveTargetRow(
                    item = item,
                    characterName = avatarNames[item.bundleName],
                    skippedByConflict = state.skipModdedBundles && item.conflictingModNames.isNotEmpty(),
                )
            }
        }
        PcExclusiveActions(
            effectiveCount = effective.size,
            canRestore = state.activeInstalledBundles.isNotEmpty(),
            onInstall = onInstall,
            onRestore = onRestore,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun PcExclusiveHeader(state: PcExclusivePlanState.Ready, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PcExclusiveIconBadge(colors.primary, colors.onPrimary) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "官方 PC 独占与反和谐",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PcExclusivePill("目录 ${state.version}", Modifier.weight(1f, fill = false))
                if (state.degraded) PcExclusivePill("离线缓存")
            }
        }
        val hasActiveBundles = state.activeInstalledBundles.isNotEmpty()
        Column(horizontalAlignment = Alignment.End) {
            if (hasActiveBundles) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "取消", tint = colors.onSurfaceVariant)
                }
            }
            PcExclusivePill(
                label = "已生效 ${state.activeInstalledBundles.size}",
                containerColor = if (hasActiveBundles) colors.tertiaryContainer else colors.surfaceContainerHigh,
                contentColor = if (hasActiveBundles) colors.onTertiaryContainer else colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PcExclusiveMetric(label: String, value: String, valueColor: Color, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PcExclusiveOptions(
    includeCensorCloud: Boolean,
    skipModdedBundles: Boolean,
    conflictCount: Int,
    onToggleCensorCloud: (Boolean) -> Unit,
    onToggleSkipModded: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLowest,
    ) {
        Column {
            PcExclusiveSwitchRow(
                title = "移除全局圣光与白雾",
                subtitle = "清空 CensorCloud 全角色与互动遮挡迷雾",
                checked = includeCensorCloud,
                onCheckedChange = onToggleCensorCloud,
            )
            if (conflictCount > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    color = colors.outlineVariant.copy(alpha = 0.55f),
                )
                PcExclusiveSwitchRow(
                    title = "保留已装第三方 Mod",
                    subtitle = if (skipModdedBundles) {
                        "$conflictCount 项冲突 · 跳过已装自定义 Mod 的资源包"
                    } else {
                        "$conflictCount 项冲突 · 将以官方 PC 独占资源覆盖"
                    },
                    subtitleColor = if (skipModdedBundles) colors.onSurfaceVariant else colors.error,
                    checked = skipModdedBundles,
                    onCheckedChange = onToggleSkipModded,
                )
            }
        }
    }
}

@Composable
private fun PcExclusiveSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PcExclusiveFilters(
    selected: PcExclusiveFilter,
    visibleCount: Int,
    counts: Map<PcExclusiveFilter, Int>,
    onSelect: (PcExclusiveFilter) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = colors.surfaceContainerHigh,
        labelColor = colors.onSurfaceVariant,
        selectedContainerColor = colors.primary,
        selectedLabelColor = colors.onPrimary,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PcExclusiveFilter.entries.forEach { filter ->
            val count = if (filter == PcExclusiveFilter.ALL) visibleCount else counts[filter] ?: 0
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(filter.label)
                        Text(count.toString())
                    }
                },
                shape = CircleShape,
                colors = chipColors,
                border = null,
            )
        }
    }
}

@Composable
private fun PcExclusiveTargetRow(item: PcExclusiveTarget, characterName: String?, skippedByConflict: Boolean) {
    val colors = MaterialTheme.colorScheme
    val category = PcExclusiveFilter.forCategory(item.category)
    val (statusLabel, statusContainer, statusContent) = when {
        skippedByConflict -> Triple("保留Mod", colors.secondaryContainer, colors.onSecondaryContainer)
        item.isInstalled -> Triple("已生效", colors.tertiaryContainer, colors.onTertiaryContainer)
        item.isLocallyCached -> Triple("本地复用", colors.primaryContainer, colors.onPrimaryContainer)
        else -> Triple(formatBytes(item.sizeBytes), colors.surfaceContainerHigh, colors.onSurfaceVariant)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLowest,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PcExclusiveTargetAvatar(item.category, characterName)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (item.conflictingModNames.isEmpty()) category.label
                    else "已装：${item.conflictingModNames.joinToString("、")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PcExclusivePill(
                label = statusLabel,
                containerColor = statusContainer,
                contentColor = statusContent,
            )
        }
    }
}

@Composable
private fun rememberPcExclusiveAvatarNames(targets: List<PcExclusiveTarget>): Map<String, String> {
    if (targets.all { it.category == PcExclusiveCategory.CENSOR_CLOUD }) return emptyMap()

    val meta = rememberUiRepositories().characterMetaRepository()
    val names by produceState(emptyMap<String, String>(), targets, meta) {
        value = withContext(Dispatchers.IO) {
            targets.asSequence()
                .filter { it.category != PcExclusiveCategory.CENSOR_CLOUD }
                .mapNotNull { item ->
                    // 展示标题可能已经本地化，先用资源编号反查头像所需的英文角色名。
                    val costume = meta.forFileId(item.fileId)
                        ?: meta.forDatingId(item.fileId)
                        ?: meta.forFileId(item.assetHint)
                    val name = costume?.character?.takeIf { it.isNotBlank() }
                        ?: item.displayTitle.substringBefore(" · ").substringBefore('（').trim()
                            .takeIf { it.isNotEmpty() && it != item.fileId && item.category != PcExclusiveCategory.GACHA }
                    name?.let { item.bundleName to it }
                }
                .toMap()
        }
    }
    return names
}

@Composable
private fun PcExclusiveTargetAvatar(category: PcExclusiveCategory, characterName: String?) {
    val colors = MaterialTheme.colorScheme
    if (characterName != null) {
        CharacterAvatar(characterName = characterName, size = 38.dp, cornerRadius = 10.dp)
    } else {
        val (icon, container, content) = when (category) {
            PcExclusiveCategory.CENSOR_CLOUD -> Triple(Icons.Default.CloudOff, colors.tertiaryContainer, colors.onTertiaryContainer)
            PcExclusiveCategory.GACHA -> Triple(Icons.Default.PhotoLibrary, colors.secondaryContainer, colors.onSecondaryContainer)
            else -> Triple(Icons.Default.Person, colors.surfaceContainerHigh, colors.onSurfaceVariant)
        }
        PcExclusiveIconBadge(container, content) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun PcExclusiveActions(
    effectiveCount: Int,
    canRestore: Boolean,
    onInstall: () -> Unit,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Surface(color = colors.surfaceContainerLowest) {
        Column {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = if (canRestore) onRestore else onDismiss, shape = shape) {
                    Text(if (canRestore) "还原原版" else "取消")
                }
                Button(
                    onClick = onInstall,
                    enabled = effectiveCount > 0,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = CircleShape,
                ) {
                    Text("一键应用 ($effectiveCount)", textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun PcExclusivePill(
    label: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(modifier = modifier, shape = CircleShape, color = containerColor, contentColor = contentColor) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PcExclusiveIconBadge(
    containerColor: Color,
    contentColor: Color,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.size(38.dp),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}
