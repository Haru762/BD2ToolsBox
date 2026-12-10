package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.ModCategory
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.ModVariantUri
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.SkinThumbnail
import com.bd2toolsbox.ui.components.glassCardContainerColor
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.components.glassSheetRim
import com.bd2toolsbox.ui.components.workbenchGlassSurface
import com.bd2toolsbox.ui.dialogs.GlassBadge
import com.bd2toolsbox.ui.dialogs.GlassPrimaryButton
import com.bd2toolsbox.ui.dialogs.GlassSecondaryButton
import com.bd2toolsbox.ui.dialogs.GlassSheetDragHandle

/**
 * 同一皮肤槽位下的一个候选形态（单 ZIP 子目录形态、Base+差分形态，或同服装不同版本变体）。
 */
data class SkinVariant(
    val id: String,
    val label: String,
    val source: ModInfo?,
    val converted: ModInfo?
) {
    val primary: ModInfo get() = converted ?: source!!
    val installed: Boolean
        get() = source?.installState == ModInstallState.INSTALLED ||
            converted?.installState == ModInstallState.INSTALLED
    val hasConverted: Boolean get() = converted != null
    val onlyConverted: Boolean get() = converted != null && source == null

    fun memberUris(): Set<String> = setOfNotNull(
        source?.uri?.toString(),
        converted?.uri?.toString()
    )
}

/**
 * 一个可操作的条目 —— 同一套皮肤的「PC 源文件」与「已转换产物」及全部同槽位候选形态聚合后的卡片模型。
 *
 * - 当 `variants.size <= 1` 时，表现为经典单形态卡片（零额外控件）；
 * - 当 `variants.size >= 2` 时，卡片内嵌 Liquid Glass 形态切换胶囊栏，支持秒切与实时预览对比。
 */
data class SkinEntry(
    val costume: String,
    val category: ModCategory,
    val targetHash: String?,
    val source: ModInfo?,
    val converted: ModInfo?,
    /** 同一个 bundle 被多少个 mod 指向（含其他角色的），用于说明共用关系 */
    val sharedTotal: Int,
    /** 该皮肤槽位下的全部候选形态；为空时视作仅包含 `(source, converted)` 这一条默认形态。 */
    val variants: List<SkinVariant> = emptyList(),
    /** 聚合后的来源标题（如多形态压缩包名）。 */
    val groupSourceTitle: String? = null
) {
    /** 拿来做预览、装入等操作的代表条目。产物优先 —— 它不需要重打包。 */
    val primary: ModInfo get() = converted ?: source!!
    val installed: Boolean
        get() = if (variants.isNotEmpty()) {
            variants.any { it.installed }
        } else {
            source?.installState == ModInstallState.INSTALLED ||
                converted?.installState == ModInstallState.INSTALLED
        }
    val hasConverted: Boolean get() = converted != null
    val onlyConverted: Boolean get() = converted != null && source == null
    val hasMultipleVariants: Boolean get() = variants.size >= 2

    /** 卡片在列表与勾选集合中的稳定槽位键。 */
    val slotKey: String
        get() = variants.firstOrNull()?.id ?: primary.uri.toString()

    fun allMemberUris(): Set<String> = if (variants.isNotEmpty()) {
        variants.flatMapTo(LinkedHashSet()) { it.memberUris() }
    } else {
        setOfNotNull(source?.uri?.toString(), converted?.uri?.toString())
    }

    fun allVariantPrimaryMods(): List<ModInfo> =
        if (variants.isNotEmpty()) variants.map { it.primary } else listOf(primary)

    /** 生成将指定 [variant] 置为当前激活目标的装入快照。 */
    fun withSelectedVariant(variant: SkinVariant): SkinEntry = copy(
        source = variant.source,
        converted = variant.converted
    )
}

/**
 * 角色卡片 —— 点开某个角色后看到的东西。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CharacterSheet(
    characterName: String,
    entries: List<SkinEntry>,
    onPreview: (ModInfo) -> Unit,
    onInstall: (SkinEntry) -> Unit,
    onInstallBatch: (List<SkinEntry>) -> Unit,
    onRemove: (ModInfo) -> Unit,
    onDismiss: () -> Unit,
    onRemoveEntry: ((SkinEntry) -> Unit)? = null,
    onPreviewWithVariants: ((ModInfo, List<ModInfo>) -> Unit)? = null,
    fastCachedUris: Set<String> = emptySet(),
    queuedModUris: Set<String> = emptySet(),
    queuedTargetHashes: Set<String> = emptySet(),
    activeTaskLabel: String? = null,
    onOpenTaskCenter: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = Dp.Unspecified,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        containerColor = glassPopupContainerColor(),
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.16f),
        dragHandle = {
            Box(Modifier.fillMaxWidth().glassSheetRim(), contentAlignment = Alignment.Center) {
                GlassSheetDragHandle()
            }
        }
    ) {
        ConfigureGlassPopupWindow(dimAmount = 0f)
        val meta = rememberUiRepositories().characterMetaRepository()
        val nameCn = remember(meta, characterName) {
            meta.forCharacter(characterName)?.nameCn.orEmpty()
        }

        // 每张多形态卡片当前选中的形态 ID（默认定位在已生效形态，无生效形态则取第一个）
        val chosenVariantBySlot = remember(characterName) { mutableStateMapOf<String, String>() }
        fun activeVariantOf(entry: SkinEntry): SkinVariant? {
            if (entry.variants.isEmpty()) return null
            val savedId = chosenVariantBySlot[entry.slotKey]
            return entry.variants.firstOrNull { it.id == savedId }
                ?: entry.variants.firstOrNull { it.installed }
                ?: entry.variants.first()
        }

        // 扫描会重建条目；用稳定 slotKey 而不是下标跟踪选择。
        var selected by remember(characterName) { mutableStateOf(emptySet<String>()) }
        val selectable = remember(entries, queuedModUris, queuedTargetHashes) {
            entries.filterNot { it.installed || it.isQueued(queuedModUris, queuedTargetHashes) }
        }
        val chosen = remember(selectable, selected, chosenVariantBySlot.toMap()) {
            selectable.filter { it.slotKey in selected }.map { entry ->
                val v = activeVariantOf(entry)
                if (v != null) entry.withSelectedVariant(v) else entry
            }
        }
        var selectionBarHeightPx by remember { mutableIntStateOf(0) }
        val selectionBarHeightDp = if (chosen.isNotEmpty()) {
            with(LocalDensity.current) { selectionBarHeightPx.toDp() }
        } else {
            0.dp
        }
        val groups = remember(entries) { entries.groupBy { it.category } }
        val totalVariants = remember(entries) { entries.sumOf { maxOf(1, it.variants.size) } }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            val contentMaxWidth = 720.dp
            val contentWidth = minOf(maxWidth, contentMaxWidth)
            val fontScale = maxOf(1f, LocalDensity.current.fontScale)
            val inlineActions = contentWidth >= 380.dp * fontScale
            val inlineSummary = contentWidth >= 336.dp * fontScale

            GlassSubSceneHost(
                modifier = Modifier.widthIn(max = contentMaxWidth).fillMaxWidth(),
                fillHeight = false,
                content = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 20.dp + selectionBarHeightDp)
                    ) {
                        CharacterSheetHeader(
                            characterName = characterName,
                            nameCn = nameCn,
                            total = entries.size,
                            totalVariants = totalVariants,
                            installed = entries.count { it.installed },
                            inlineSummary = inlineSummary,
                            activeTaskLabel = activeTaskLabel,
                            onOpenTaskCenter = onOpenTaskCenter
                        )

                        if (chosen.isEmpty() && selectable.size > 1) {
                            GlassSecondaryButton(
                                onClick = { selected = selectable.map { it.slotKey }.toSet() },
                                modifier = Modifier.padding(horizontal = 16.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text("全选 ${selectable.size} 项未装入", style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        if (entries.isEmpty()) {
                            Text(
                                "这个角色还没有 mod。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 32.dp)
                            )
                        } else {
                            ModCategory.entries.forEach { category ->
                                val group = groups[category] ?: return@forEach
                                SkinCategoryTitle(category, group.size)

                                val shared = group.firstOrNull { it.sharedTotal > 1 }
                                if (shared != null) {
                                    Text(
                                        "这一类的资源与其他角色打包在一起（共 ${shared.sharedTotal} 个候选），" +
                                            "可以各装各的、互不影响。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp)
                                    )
                                }

                                group.forEach { e ->
                                    val key = e.slotKey
                                    val activeVariant = activeVariantOf(e)
                                    val effectiveEntry = if (activeVariant != null) {
                                        e.withSelectedVariant(activeVariant)
                                    } else e
                                    SkinEntryCard(
                                        entry = e,
                                        activeVariant = activeVariant,
                                        onSelectVariant = { v -> chosenVariantBySlot[key] = v.id },
                                        fastCachedUris = fastCachedUris,
                                        checked = key in selected,
                                        inlineActions = inlineActions,
                                        queuedModUris = queuedModUris,
                                        queuedTargetHashes = queuedTargetHashes,
                                        onCheckedChange = { selected = if (it) selected + key else selected - key },
                                        onPreview = {
                                            val targetMod = effectiveEntry.primary
                                            val siblings = e.allVariantPrimaryMods()
                                            if (onPreviewWithVariants != null) {
                                                onPreviewWithVariants(targetMod, siblings)
                                            } else {
                                                onPreview(targetMod)
                                            }
                                        },
                                        onInstall = { onInstall(effectiveEntry) },
                                        onRemove = {
                                            val installedVariant = e.variants.firstOrNull { it.installed }
                                            val targetForDialog = installedVariant?.primary ?: effectiveEntry.primary
                                            onRemoveEntry?.invoke(
                                                e.copy(
                                                    source = installedVariant?.source ?: effectiveEntry.source,
                                                    converted = installedVariant?.converted ?: effectiveEntry.converted
                                                )
                                            ) ?: onRemove(targetForDialog)
                                        }
                                    )
                                }
                            }
                        }
                    }
                },
                floatingHeader = {
                    if (chosen.isNotEmpty()) {
                        CharacterSelectionBar(
                            count = chosen.size,
                            onClear = { selected = emptySet() },
                            onInstall = {
                                selected = emptySet()
                                onInstallBatch(chosen)
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .onSizeChanged { selectionBarHeightPx = it.height }
                        )
                    }
                }
            )
        }
    }
}

// 保留旧调用中尾随 onDismiss 的写法。
@Composable
fun CharacterSheet(
    characterName: String,
    entries: List<SkinEntry>,
    onPreview: (ModInfo) -> Unit,
    onInstall: (SkinEntry) -> Unit,
    onInstallBatch: (List<SkinEntry>) -> Unit,
    onRemove: (ModInfo) -> Unit,
    onDismiss: () -> Unit
) = CharacterSheet(
    characterName = characterName,
    entries = entries,
    onPreview = onPreview,
    onInstall = onInstall,
    onInstallBatch = onInstallBatch,
    onRemove = onRemove,
    onDismiss = onDismiss,
    onRemoveEntry = null
)

@Composable
private fun CharacterSheetHeader(
    characterName: String,
    nameCn: String,
    total: Int,
    totalVariants: Int,
    installed: Int,
    inlineSummary: Boolean,
    activeTaskLabel: String?,
    onOpenTaskCenter: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
            .workbenchGlassSurface(RoundedCornerShape(24.dp), tint = colors.primaryContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .sheetGlow(RoundedCornerShape(18.dp), colors.primary)
                        .padding(2.dp)
                ) {
                    CharacterAvatar(characterName = characterName, size = 60.dp, cornerRadius = 16.dp)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { heading() },
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        nameCn.ifBlank { characterName },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (nameCn.isNotBlank() && nameCn != characterName) {
                        Text(
                            characterName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (inlineSummary) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        CharacterCountPills(total, totalVariants, installed)
                    }
                }
            }
            if (!inlineSummary) {
                CharacterCountPillRow(total, totalVariants, installed)
            }
            if (activeTaskLabel != null && onOpenTaskCenter != null) {
                LiquidGlassPill(active = true, onClick = onOpenTaskCenter, contentColor = colors.primary) {
                    Text(
                        "⏳ $activeTaskLabel · 任务中心",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterCountPillRow(total: Int, totalVariants: Int, installed: Int) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        CharacterCountPills(total, totalVariants, installed)
    }
}

@Composable
private fun CharacterCountPills(total: Int, totalVariants: Int, installed: Int) {
    val colors = MaterialTheme.colorScheme
    SheetPill("已生效 $installed", colors.primary, luminous = installed > 0)
    val totalLabel = if (totalVariants > total) "共 $total 套 ($totalVariants 形态)" else "共 $total 套"
    SheetPill(totalLabel, colors.secondary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterSelectionBar(
    count: Int,
    onClear: () -> Unit,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(22.dp),
        elevation = GlassElevation.Floating,
        tint = colors.primaryContainer.copy(alpha = 0.28f)
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text("已选 $count 项", style = MaterialTheme.typography.labelLarge)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onClear) { Text("取消") }
                GlassPrimaryButton(onClick = onInstall) { Text("装入 $count 项") }
            }
        }
    }
}

@Composable
private fun SkinCategoryTitle(category: ModCategory, count: Int) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp)
            .semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(width = 3.dp, height = 14.dp)
                .background(colors.primary, CircleShape)
        )
        Text(
            category.label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(Brush.horizontalGradient(listOf(colors.outlineVariant, Color.Transparent)))
        )
        SheetPill(count.toString(), colors.secondary)
    }
}

private enum class PrimaryActionMode {
    INSTALL,
    FAST_INSTALL,
    SWITCH_VARIANT,
    FAST_SWITCH_VARIANT,
    UNINSTALL
}

@Composable
private fun SkinEntryCard(
    entry: SkinEntry,
    activeVariant: SkinVariant?,
    onSelectVariant: (SkinVariant) -> Unit,
    fastCachedUris: Set<String>,
    checked: Boolean,
    inlineActions: Boolean,
    queuedModUris: Set<String>,
    queuedTargetHashes: Set<String>,
    onCheckedChange: (Boolean) -> Unit,
    onPreview: () -> Unit,
    onInstall: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val isQueued = entry.isQueued(queuedModUris, queuedTargetHashes)
    val active = entry.installed || checked || isQueued

    val targetMod = activeVariant?.primary ?: entry.primary
    val targetIsFastCached = (activeVariant?.hasConverted == true) ||
        (entry.hasConverted && activeVariant == null) ||
        (targetMod.uri.toString() in fastCachedUris)

    val actionMode = when {
        entry.hasMultipleVariants && activeVariant != null -> when {
            activeVariant.installed -> PrimaryActionMode.UNINSTALL
            entry.installed && targetIsFastCached -> PrimaryActionMode.FAST_SWITCH_VARIANT
            entry.installed -> PrimaryActionMode.SWITCH_VARIANT
            targetIsFastCached -> PrimaryActionMode.FAST_INSTALL
            else -> PrimaryActionMode.INSTALL
        }
        entry.installed -> PrimaryActionMode.UNINSTALL
        targetIsFastCached -> PrimaryActionMode.FAST_INSTALL
        else -> PrimaryActionMode.INSTALL
    }

    val selection = if (!entry.installed && !isQueued && !entry.hasMultipleVariants) {
        Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .workbenchGlassSurface(
                shape = shape,
                tint = if (active) colors.primary else Color.Unspecified,
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(selection)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SkinEntryDetails(
                    entry = entry,
                    activeVariant = activeVariant,
                    fastCachedUris = fastCachedUris,
                    checked = checked,
                    isQueued = isQueued,
                    onCheckboxClick = if (!entry.installed && !isQueued && entry.hasMultipleVariants) {
                        { onCheckedChange(!checked) }
                    } else null,
                    modifier = Modifier.weight(1f)
                )
                if (inlineActions) {
                    SkinEntryActions(actionMode, isQueued, onPreview, onInstall, onRemove)
                }
            }
            if (!inlineActions) {
                SkinEntryActions(
                    actionMode = actionMode,
                    isQueued = isQueued,
                    onPreview = onPreview,
                    onInstall = onInstall,
                    onRemove = onRemove,
                    modifier = Modifier.align(Alignment.End)
                )
            }
            if (entry.hasMultipleVariants && activeVariant != null) {
                VariantSelectorPanel(
                    variants = entry.variants,
                    selectedVariant = activeVariant,
                    fastCachedUris = fastCachedUris,
                    isSwitchingFromInstalled = entry.installed && !activeVariant.installed,
                    targetIsFastCached = targetIsFastCached,
                    enabled = !isQueued,
                    onSelect = onSelectVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkinEntryDetails(
    entry: SkinEntry,
    activeVariant: SkinVariant?,
    fastCachedUris: Set<String>,
    checked: Boolean,
    isQueued: Boolean,
    onCheckboxClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val meta = rememberUiRepositories().characterMetaRepository()
    val fileId = (activeVariant?.primary ?: entry.primary).resolvedFamilyKey
    val costumeCn = remember(meta, fileId) {
        (meta.forFileId(fileId) ?: meta.forDatingId(fileId))?.costumeCn.orEmpty()
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (entry.installed || isQueued) {
            Spacer(Modifier.width(24.dp))
        } else if (onCheckboxClick != null) {
            Checkbox(checked = checked, onCheckedChange = { onCheckboxClick() })
        } else {
            Checkbox(checked = checked, onCheckedChange = null)
        }
        SkinThumbnail(fileId = fileId, size = 52.dp, cornerRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (costumeCn.isNotBlank()) "$costumeCn · ${entry.costume}" else entry.costume,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = if (entry.hasMultipleVariants) {
                val baseTitle = entry.groupSourceTitle ?: (activeVariant?.primary ?: entry.primary).name
                "$baseTitle · ${entry.variants.size} 个形态"
            } else {
                entry.primary.name
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isQueued) {
                SheetPill("队列中", MaterialTheme.colorScheme.primary, luminous = true)
            } else if (entry.hasMultipleVariants) {
                val installedVar = entry.variants.firstOrNull { it.installed }
                val cachedCount = entry.variants.count { v ->
                    v.hasConverted || v.primary.uri.toString() in fastCachedUris
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (installedVar != null) {
                        SheetPill("● ${installedVar.label} 生效中", MaterialTheme.colorScheme.primary, luminous = true)
                    } else {
                        SheetPill("未装入", MaterialTheme.colorScheme.outline)
                    }
                    if (cachedCount > 0) {
                        SheetPill("${cachedCount}/${entry.variants.size} 已缓存⚡", MaterialTheme.colorScheme.tertiary)
                    }
                }
            } else {
                StatusTag(entry, isFastCached = entry.primary.uri.toString() in fastCachedUris)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantSelectorPanel(
    variants: List<SkinVariant>,
    selectedVariant: SkinVariant,
    fastCachedUris: Set<String>,
    isSwitchingFromInstalled: Boolean,
    targetIsFastCached: Boolean,
    enabled: Boolean,
    onSelect: (SkinVariant) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val emerald = Color(0xFF34D399)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(colors.surfaceContainerLowest.copy(alpha = 0.46f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "形态切换",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically).padding(end = 2.dp)
            )
            variants.forEach { variant ->
                val isSelected = variant.id == selectedVariant.id
                val isLive = variant.installed
                val isFast = variant.hasConverted || variant.primary.uri.toString() in fastCachedUris
                VariantCapsule(
                    label = variant.label,
                    isSelected = isSelected,
                    isInstalled = isLive,
                    isFastCached = isFast,
                    emerald = emerald,
                    enabled = enabled,
                    onClick = { if (enabled) onSelect(variant) }
                )
            }
        }
        if (isSwitchingFromInstalled) {
            val hintText = if (targetIsFastCached) {
                "⚡ 已选「${selectedVariant.label}」· 命中本地缓存，免 ASTC 重打包秒切"
            } else {
                "已选「${selectedVariant.label}」· 首次切换将重打包并自动缓存，后续可秒切"
            }
            val hintTint = if (targetIsFastCached) emerald else colors.primary
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(hintTint.copy(alpha = 0.12f))
                    .border(1.dp, hintTint.copy(alpha = 0.28f), RoundedCornerShape(9.dp))
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    hintText,
                    style = MaterialTheme.typography.labelSmall,
                    color = lerp(colors.onSurface, hintTint, 0.35f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun VariantCapsule(
    label: String,
    isSelected: Boolean,
    isInstalled: Boolean,
    isFastCached: Boolean,
    emerald: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val pillShape = CircleShape
    val bgColor = when {
        isSelected -> colors.primary
        isInstalled -> emerald.copy(alpha = 0.15f)
        else -> colors.surfaceContainerHigh.copy(alpha = 0.65f)
    }
    val borderColor = when {
        isSelected -> colors.primary
        isInstalled -> emerald.copy(alpha = 0.55f)
        else -> colors.outlineVariant.copy(alpha = 0.5f)
    }
    val textColor = when {
        isSelected -> colors.onPrimary
        isInstalled -> lerp(colors.onSurface, emerald, 0.45f)
        else -> colors.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 32.dp)
            .clip(pillShape)
            .background(bgColor, pillShape)
            .border(1.dp, borderColor, pillShape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isInstalled) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(if (isSelected) colors.onPrimary else emerald, CircleShape)
            )
        }
        val text = buildString {
            append(label)
            if (isInstalled) append(" (当前)")
            else if (isFastCached) append(" ⚡")
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (isSelected || isInstalled) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SkinEntryActions(
    actionMode: PrimaryActionMode,
    isQueued: Boolean,
    onPreview: () -> Unit,
    onInstall: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassSecondaryButton(
            onClick = onPreview,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(2.dp))
            Text("预览", style = MaterialTheme.typography.labelMedium)
        }
        val actionPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        if (isQueued) {
            GlassPrimaryButton(onClick = onInstall, enabled = false, contentPadding = actionPadding) {
                Text("处理中…", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            when (actionMode) {
                PrimaryActionMode.UNINSTALL -> {
                    GlassSecondaryButton(onClick = onRemove, contentPadding = actionPadding) {
                        Text(
                            "卸载",
                            style = MaterialTheme.typography.labelMedium,
                            color = lerp(colors.onSurface, colors.error, 0.72f)
                        )
                    }
                }
                PrimaryActionMode.FAST_SWITCH_VARIANT -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text("⚡ 秒切形态", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
                PrimaryActionMode.SWITCH_VARIANT -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text("切换形态", style = MaterialTheme.typography.labelMedium)
                    }
                }
                PrimaryActionMode.FAST_INSTALL -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text("⚡ 秒装", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
                PrimaryActionMode.INSTALL -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text("装入", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private fun SkinEntry.isQueued(queuedModUris: Set<String>, queuedTargetHashes: Set<String>): Boolean =
    allMemberUris().any { it in queuedModUris } ||
        (targetHash != null && targetHash in queuedTargetHashes && !installed)

@Composable
private fun StatusTag(entry: SkinEntry, isFastCached: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val (label, accent) = when {
        entry.installed -> "生效中" to colors.primary
        entry.onlyConverted -> "仅产物" to colors.tertiary
        entry.hasConverted -> "已转换" to colors.secondary
        isFastCached -> "已缓存 ⚡" to colors.tertiary
        else -> "未转换" to colors.outline
    }
    SheetPill(label, accent, luminous = entry.installed)
}

@Composable
private fun SheetPill(label: String, accent: Color, luminous: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    GlassBadge(
        modifier = if (luminous) Modifier.sheetGlow(CircleShape, accent) else Modifier,
        color = glassCardContainerColor(colors, tint = lerp(colors.surfaceContainerHigh, accent, 0.16f)),
        contentColor = lerp(colors.onSurface, accent, 0.35f)
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall
        )
    }
}

private fun Modifier.sheetGlow(shape: Shape, accent: Color) = border(
    width = 1.5.dp,
    brush = Brush.linearGradient(
        0f to accent.copy(alpha = 0.93f),
        0.48f to accent.copy(alpha = 0.32f),
        1f to accent.copy(alpha = 0.72f)
    ),
    shape = shape
)

internal fun primarySlotIdentityOf(mod: ModInfo): String {
    val skelOrAtlas = mod.resolvedTargets.firstNotNullOfOrNull { t ->
        t.resolvedAssetKey?.trim()?.lowercase()?.takeIf { key ->
            key.endsWith(".skel") || key.endsWith(".skel.bytes") || key.endsWith(".atlas") || key.endsWith(".atlas.txt")
        }?.substringBeforeLast('.')
    }
    if (!skelOrAtlas.isNullOrBlank()) return "spine:$skelOrAtlas"

    val firstAsset = mod.resolvedTargets.firstNotNullOfOrNull { t ->
        t.resolvedAssetKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    }
    if (!firstAsset.isNullOrBlank()) return "asset:$firstAsset"

    val family = mod.resolvedFamilyKey?.trim()?.lowercase()
    if (!family.isNullOrBlank()) return "family:$family"

    val group = mod.variantGroupKey?.trim()
    if (!group.isNullOrBlank()) return "group:$group"

    return "uri:${mod.uri}"
}

private fun deriveVariantLabels(items: List<ModInfo>): List<String> {
    if (items.size <= 1) {
        val single = items.firstOrNull()
        return listOf(single?.variantLabel?.takeIf { it.isNotBlank() } ?: single?.name.orEmpty())
    }
    val rawLabels = items.map { mod ->
        val explicit = mod.variantLabel?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return@map explicit
        val uriFrag = ModVariantUri.extractVariantId(mod.uri)?.substringAfterLast('/')?.replace('_', ' ')?.trim()
        if (!uriFrag.isNullOrEmpty() && uriFrag != "__base__" && uriFrag != "__root__") return@map uriFrag
        if (" · " in mod.name) return@map mod.name.substringAfterLast(" · ").trim()
        mod.name.substringAfterLast('/').trim()
    }
    val allExplicit = items.all { !it.variantLabel.isNullOrBlank() }
    val cleaned = if (allExplicit) rawLabels else stripCommonWordPrefix(rawLabels)
    val seen = HashMap<String, Int>()
    return cleaned.map { label ->
        val base = label.ifBlank { "默认形态" }
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        if (n == 1) base else "$base ($n)"
    }
}

private fun stripCommonWordPrefix(labels: List<String>): List<String> {
    if (labels.size < 2) return labels
    val tokenized = labels.map { it.replace('_', ' ').replace('-', ' ').trim().split(Regex("\\s+")) }
    val first = tokenized.first()
    var prefixWords = 0
    while (prefixWords < first.size - 1 &&
        tokenized.all { prefixWords < it.size - 1 && it[prefixWords].equals(first[prefixWords], ignoreCase = true) }
    ) {
        prefixWords++
    }
    if (prefixWords == 0) return labels
    return tokenized.mapIndexed { idx, words ->
        words.drop(prefixWords).joinToString(" ").trim().ifEmpty { labels[idx] }
    }
}

private fun deriveGroupSourceTitle(items: List<ModInfo>): String {
    val first = items.first()
    if (" · " in first.name) return first.name.substringBeforeLast(" · ").trim()
    val names = items.map { it.name }
    val slashPrefixes = names.map { it.substringBeforeLast('/', "") }
    if (slashPrefixes.first().isNotEmpty() && slashPrefixes.all { it == slashPrefixes.first() }) {
        return slashPrefixes.first()
    }
    return first.name
}

/**
 * 把某个角色的 mod 汇总成卡片条目：
 * 1. 同一 bundle + 同一资源身份的 PC 源与已转换产物配对；
 * 2. 指向同一套皮肤槽位（同 `targetHash` + 同主骨骼/资产键，不误合并 Part A / Part B 两段动画）的
 *    多个候选形态（单包多子目录、Base+差分、同目录多作者变体）自动归并进同一张 [SkinEntry] 卡片的 [SkinEntry.variants]！
 */
fun buildSkinEntries(characterName: String, allMods: List<ModInfo>): List<SkinEntry> {
    val mine = allMods.filter {
        it.character.trim() == characterName && it.defect == null && it.outdatedCurrentHash == null
    }
    if (mine.isEmpty()) return emptyList()

    val sharedTotals = allMods.groupingBy { it.targetHash ?: "" }.eachCount()

    val sources = mine.filter { it.kind == ModKind.PC_SOURCE }
    val converted = mine.filter { it.kind == ModKind.CONVERTED_BUNDLE }
    val usedConverted = HashSet<String>()

    data class RawCandidate(
        val costume: String,
        val category: ModCategory,
        val targetHash: String?,
        val slotIdentity: String,
        val source: ModInfo?,
        val convertedMod: ModInfo?
    ) {
        val primary: ModInfo get() = this.convertedMod ?: this.source!!
    }

    val rawCandidates = ArrayList<RawCandidate>()
    for (s in sources) {
        val sameSlotSourceCount = sources.count {
            it.targetHash == s.targetHash && it.resolvedFamilyKey == s.resolvedFamilyKey
        }
        val c = if (sameSlotSourceCount <= 1 || s.installState == ModInstallState.INSTALLED) {
            converted.firstOrNull {
                it.uri.toString() !in usedConverted &&
                    it.targetHash == s.targetHash && it.resolvedFamilyKey == s.resolvedFamilyKey
            }
        } else null
        if (c != null) usedConverted.add(c.uri.toString())
        rawCandidates.add(
            RawCandidate(
                costume = s.costume.trim().ifBlank { s.name },
                category = categoryOf(s.type, s.costume),
                targetHash = s.targetHash,
                slotIdentity = primarySlotIdentityOf(s),
                source = s,
                convertedMod = c
            )
        )
    }

    for (c in converted) {
        if (c.uri.toString() in usedConverted) continue
        rawCandidates.add(
            RawCandidate(
                costume = c.costume.trim().ifBlank { c.name },
                category = categoryOf(c.type, c.costume),
                targetHash = c.targetHash,
                slotIdentity = primarySlotIdentityOf(c),
                source = null,
                convertedMod = c
            )
        )
    }

    val grouped = LinkedHashMap<String, MutableList<RawCandidate>>()
    for (cand in rawCandidates) {
        val groupKey = if (!cand.targetHash.isNullOrBlank()) {
            "${cand.targetHash}|${cand.category.name}|${cand.slotIdentity}"
        } else {
            "unhashed|${cand.primary.uri}"
        }
        grouped.getOrPut(groupKey) { mutableListOf() }.add(cand)
    }

    val out = ArrayList<SkinEntry>(grouped.size)
    for ((_, group) in grouped) {
        if (group.size == 1) {
            val single = group.first()
            out.add(
                SkinEntry(
                    costume = single.costume,
                    category = single.category,
                    targetHash = single.targetHash,
                    source = single.source,
                    converted = single.convertedMod,
                    sharedTotal = sharedTotals[single.targetHash ?: ""] ?: 1
                )
            )
        } else {
            val labels = deriveVariantLabels(group.map { it.primary })
            val variants = group.mapIndexed { idx, item ->
                SkinVariant(
                    id = item.primary.uri.toString(),
                    label = labels[idx],
                    source = item.source,
                    converted = item.convertedMod
                )
            }
            val defaultActive = variants.firstOrNull { it.installed } ?: variants.first()
            val rep = group.first()
            out.add(
                SkinEntry(
                    costume = rep.costume,
                    category = rep.category,
                    targetHash = rep.targetHash,
                    source = defaultActive.source,
                    converted = defaultActive.converted,
                    sharedTotal = sharedTotals[rep.targetHash ?: ""] ?: 1,
                    variants = variants,
                    groupSourceTitle = deriveGroupSourceTitle(group.map { it.primary })
                )
            )
        }
    }

    return out.sortedWith(compareBy({ it.category.ordinal }, { it.costume.lowercase() }))
}
