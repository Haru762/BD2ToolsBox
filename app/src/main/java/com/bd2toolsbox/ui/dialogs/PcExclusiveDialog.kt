package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.bouncyPress
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.components.glassSheetRim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val pcExclusiveContentMaxWidth = 720.dp
private val pcExclusiveSheetCornerRadius = 30.dp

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
            onRefresh = onRetry,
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
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            if (onRetry == null) {
                GlassBadge(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = colors.onPrimaryContainer,
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                GlassBadge(color = colors.errorContainer, contentColor = colors.onErrorContainer) {
                    Icon(Icons.Default.Error, contentDescription = null, modifier = Modifier.size(22.dp))
                }
            }
        },
        title = { Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold) },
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
                GlassSecondaryButton(onClick = onDismiss) { Text("取消") }
            } else {
                GlassPrimaryButton(onClick = onRetry) { Text("重试") }
            }
        },
        dismissButton = if (onRetry != null) {
            { GlassSecondaryButton(onClick = onDismiss) { Text("关闭") } }
        } else null,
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
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val effective = remember(state) { state.effectiveTargets }
    val conflicts = remember(state) { state.conflictingTargets }
    val avatarNames = rememberPcExclusiveAvatarNames(state.targets)
    var filter by rememberSaveable { mutableStateOf(PcExclusiveFilter.ALL) }
    var actionsHeightPx by remember { mutableIntStateOf(0) }
    val actionsHeightDp = with(LocalDensity.current) { actionsHeightPx.toDp() }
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
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = Dp.Unspecified,
        shape = RoundedCornerShape(
            topStart = pcExclusiveSheetCornerRadius,
            topEnd = pcExclusiveSheetCornerRadius,
        ),
        containerColor = glassPopupContainerColor(),
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.16f),
        dragHandle = {
            // Keep the rim inside the sheet so it moves with the drag handle.
            Box(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = pcExclusiveSheetCornerRadius)
                    .glassSheetRim(),
                contentAlignment = Alignment.Center,
            ) {
                GlassSheetDragHandle()
            }
        },
    ) {
        ConfigureGlassPopupWindow(dimAmount = 0f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.90f).dp)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GlassSubSceneHost(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                fillHeight = false,
                content = {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        LazyColumn(
                            modifier = Modifier.widthIn(max = pcExclusiveContentMaxWidth).fillMaxWidth(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 4.dp,
                                bottom = actionsHeightDp + 12.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item(key = "overview") {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    PcExclusiveHeader(state, onRefresh = onRefresh, onDismiss = onDismiss)
                                    PcExclusiveOverview(
                                        availableCount = effective.size,
                                        installedCount = state.activeInstalledBundles.size,
                                        protectedCount = if (state.skipModdedBundles) conflicts.size else 0,
                                        degraded = state.degraded,
                                    )
                                    Text(
                                        "本地可复用 ${state.locallyCachedCount} 项 · 预计下载 ${formatBytes(state.estimatedDownloadBytes)}",
                                        color = colors.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (state.missingInGameTargets.isNotEmpty()) {
                                        Text(
                                            "无线/ADB 模式下已自动跳过 ${state.missingInGameTargets.size} 项游戏尚未下载的资源（可在游戏设置内下载完整资源包后再应用）",
                                            color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall,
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
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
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
                    }
                },
                floatingHeader = {
                    PcExclusiveActions(
                        effectiveCount = effective.size,
                        canRestore = state.activeInstalledBundles.isNotEmpty(),
                        onInstall = onInstall,
                        onRestore = onRestore,
                        onDismiss = onDismiss,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .onSizeChanged { actionsHeightPx = it.height },
                    )
                },
            )
        }
    }
}

@Composable
private fun PcExclusiveHeader(
    state: PcExclusivePlanState.Ready,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val refreshInteractionSource = remember { MutableInteractionSource() }
    val closeInteractionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        GlassBadge(
            modifier = Modifier.size(46.dp),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(23.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "官方 PC 独占与反和谐",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PcExclusivePill("目录 ${state.version}")
                if (state.degraded) {
                    PcExclusivePill(
                        label = "离线缓存",
                        tint = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                    )
                }
            }
        }
        IconButton(
            onClick = onRefresh,
            modifier = Modifier.bouncyPress(refreshInteractionSource, pressedScale = 0.95f),
            interactionSource = refreshInteractionSource,
        ) {
            Icon(
                Icons.Default.Refresh,
                contentDescription = "重新拉取目录",
                tint = colors.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.bouncyPress(closeInteractionSource, pressedScale = 0.95f),
            interactionSource = closeInteractionSource,
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = "关闭 PC 独占资源",
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PcExclusiveOverview(
    availableCount: Int,
    installedCount: Int,
    protectedCount: Int,
    degraded: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= (324 * LocalDensity.current.fontScale).dp) 4 else 2
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val tile = Modifier.weight(1f).fillMaxRowHeight()
            PcExclusiveMetric("可装入", "$availableCount", Icons.Default.Download, colors.primary, tile)
            PcExclusiveMetric("已生效", "$installedCount", Icons.Default.CheckCircle, colors.tertiary, tile)
            PcExclusiveMetric("受保护", "$protectedCount", Icons.Default.Shield, colors.secondary, tile)
            PcExclusiveMetric(
                label = "异常",
                value = if (degraded) "离线" else "无",
                icon = Icons.Default.Error,
                accent = if (degraded) colors.error else colors.onSurfaceVariant,
                modifier = tile,
            )
        }
    }
}

@Composable
private fun PcExclusiveMetric(label: String, value: String, icon: ImageVector, accent: Color, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    GlassSurface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(18.dp),
        color = dialogPanelContainerColor(),
    ) {
        Box(
            Modifier.matchParentSize().background(
                Brush.linearGradient(listOf(accent.copy(alpha = 0.16f), Color.Transparent)),
            )
        )
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = accent)
                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = accent,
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PcExclusiveSwitchRow(
            icon = Icons.Default.CloudOff,
            title = "移除全局圣光与白雾",
            subtitle = "开启后，应用时移除角色与互动场景中的遮挡。",
            checked = includeCensorCloud,
            onCheckedChange = onToggleCensorCloud,
        )
        if (conflictCount > 0) {
            PcExclusiveSwitchRow(
                icon = Icons.Default.Shield,
                title = "保留已装第三方 Mod",
                subtitle = if (skipModdedBundles) {
                    "跳过 $conflictCount 项冲突资源，保留现有 Mod。"
                } else {
                    "应用时，官方资源将覆盖 $conflictCount 项冲突的 Mod 资源包。"
                },
                subtitleColor = if (skipModdedBundles) colors.onSurfaceVariant else colors.error,
                checked = skipModdedBundles,
                onCheckedChange = onToggleSkipModded,
            )
        }
    }
}

@Composable
private fun PcExclusiveSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val colors = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    GlassSurface(
        modifier = Modifier.bouncyPress(interactionSource, pressedScale = 0.98f),
        shape = RoundedCornerShape(20.dp),
        color = dialogPanelContainerColor(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassBadge(
                modifier = Modifier.size(34.dp),
                color = if (checked) colors.primaryContainer else colors.surfaceContainerHigh,
                contentColor = if (checked) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor)
            }
            Switch(checked = checked, onCheckedChange = null)
        }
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
        containerColor = dialogPanelContainerColor(),
        labelColor = colors.onSurfaceVariant,
        selectedContainerColor = dialogPanelContainerColor(colors.primaryContainer).copy(alpha = 0.52f),
        selectedLabelColor = colors.onPrimaryContainer,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "资源预览",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "分类仅筛选预览，不改变应用范围。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PcExclusiveFilter.entries.forEach { filter ->
                val count = if (filter == PcExclusiveFilter.ALL) visibleCount else counts[filter] ?: 0
                val interactionSource = remember { MutableInteractionSource() }
                FilterChip(
                    selected = filter == selected,
                    onClick = { onSelect(filter) },
                    label = { Text("${filter.label} $count") },
                    modifier = Modifier.bouncyPress(interactionSource, pressedScale = 0.95f),
                    shape = CircleShape,
                    colors = chipColors,
                    border = null,
                    interactionSource = interactionSource,
                )
            }
        }
    }
}

@Composable
private fun PcExclusiveTargetRow(item: PcExclusiveTarget, characterName: String?, skippedByConflict: Boolean) {
    val colors = MaterialTheme.colorScheme
    val category = PcExclusiveFilter.forCategory(item.category)
    val (statusLabel, statusContainer, statusContent) = when {
        item.requiresGameDownload -> Triple("游戏未下载", colors.surfaceContainerHighest, colors.onSurfaceVariant)
        skippedByConflict -> Triple("保留 Mod", colors.secondaryContainer, colors.onSecondaryContainer)
        item.isInstalled -> Triple("已生效", colors.tertiaryContainer, colors.onTertiaryContainer)
        item.isLocallyCached -> Triple("本地复用", colors.primaryContainer, colors.onPrimaryContainer)
        else -> Triple(formatBytes(item.sizeBytes), Color.Unspecified, colors.onSurfaceVariant)
    }

    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(18.dp),
        color = dialogPanelContainerColor(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PcExclusiveTargetAvatar(item.category, characterName)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(category.label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    PcExclusivePill(
                        label = statusLabel,
                        tint = statusContainer,
                        contentColor = statusContent,
                    )
                }
                if (item.conflictingModNames.isNotEmpty()) {
                    Text(
                        "已装：${item.conflictingModNames.joinToString("、")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
        GlassBadge(modifier = Modifier.size(38.dp), color = container, contentColor = content) {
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
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    LiquidGlassCard(
        modifier = modifier
            .widthIn(max = pcExclusiveContentMaxWidth)
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        shape = RoundedCornerShape(22.dp),
        elevation = GlassElevation.Floating,
        tint = colors.surfaceContainerHigh.copy(alpha = 0.24f),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp)) {
            val stackActions = maxWidth < (232 * LocalDensity.current.fontScale).dp && maxHeight >= 160.dp
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                maxItemsInEachRow = if (stackActions) 1 else 2,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                GlassSecondaryButton(
                    onClick = if (canRestore) onRestore else onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    contentPadding = buttonPadding,
                ) {
                    Text(if (canRestore) "还原原版" else "取消", textAlign = TextAlign.Center)
                }
                GlassPrimaryButton(
                    onClick = onInstall,
                    enabled = effectiveCount > 0,
                    modifier = Modifier.weight(1.65f).heightIn(min = 48.dp),
                    contentPadding = buttonPadding,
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
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    GlassSurface(shape = CircleShape, color = dialogPanelContainerColor(tint), contentColor = contentColor) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}
