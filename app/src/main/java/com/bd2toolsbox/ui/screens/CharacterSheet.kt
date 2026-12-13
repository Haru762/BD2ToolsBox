package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.core.storage.VariantAliasStore
import com.bd2toolsbox.data.model.ModCategory
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.ModVariantNaming
import com.bd2toolsbox.data.model.ModVariantUri
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.feature.preview.rememberVariantThumbnail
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
import com.bd2toolsbox.ui.dialogs.PcPluginInfoDialog
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime
import com.bd2toolsbox.ui.i18n.trVariant

/**
 * 同一皮肤槽位下的一个候选形态（单 ZIP 子目录形态、Base+差分形态，或同服装不同版本变体）。
 */
data class SkinVariant(
    val id: String,
    val defaultLabel: String,
    val source: ModInfo?,
    val converted: ModInfo?,
    val customAlias: String? = null,
    val originHint: String? = null
) {
    val label: String
        get() = customAlias?.takeIf { it.isNotBlank() } ?: defaultLabel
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

    val slotKey: String
        get() = variants.firstOrNull()?.id ?: primary.uri.toString()

    fun allMemberUris(): Set<String> = if (variants.isNotEmpty()) {
        variants.flatMapTo(LinkedHashSet()) { it.memberUris() }
    } else {
        setOfNotNull(source?.uri?.toString(), converted?.uri?.toString())
    }

    fun allVariantPrimaryMods(): List<ModInfo> =
        if (variants.isNotEmpty()) variants.map { it.primary } else listOf(primary)

    fun withSelectedVariant(variant: SkinVariant): SkinEntry = copy(
        source = variant.source,
        converted = variant.converted
    )
}

/**
 * 角色详情工作表。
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
    onRenameVariant: ((ModInfo, String?) -> Unit)? = null,
    customVariantTags: List<String> = emptyList(),
    onAddCustomTag: ((String) -> Unit)? = null,
    onRemoveCustomTag: ((String) -> Unit)? = null,
    fastCachedUris: Set<String> = emptySet(),
    queuedModUris: Set<String> = emptySet(),
    queuedTargetHashes: Set<String> = emptySet(),
    activeTaskLabel: String? = null,
    onOpenTaskCenter: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    var renameDialogContext by remember { mutableStateOf<Pair<SkinEntry, SkinVariant>?>(null) }
    var zoomImageContext by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }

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

        val chosenVariantBySlot = remember(characterName) { mutableStateMapOf<String, String>() }
        fun activeVariantOf(entry: SkinEntry): SkinVariant? {
            if (entry.variants.isEmpty()) return null
            val savedId = chosenVariantBySlot[entry.slotKey]
            return entry.variants.firstOrNull { it.id == savedId }
                ?: entry.variants.firstOrNull { it.installed }
                ?: entry.variants.first()
        }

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
                                Text(
                                    tr("全选 ${selectable.size} 项未装入", "Select all ${selectable.size} uninstalled"),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }

                        if (entries.isEmpty()) {
                            Text(
                                tr("当前角色暂无可用 Mod。", "No mods available for this character."),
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
                                        onLongPressVariant = if (onRenameVariant != null) {
                                            { v ->
                                                chosenVariantBySlot[key] = v.id
                                                renameDialogContext = e to v
                                            }
                                        } else null,
                                        onZoomThumbnail = { title, bmp -> zoomImageContext = title to bmp },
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

    renameDialogContext?.let { (entry, targetVariant) ->
        val referenceVariant = remember(entry, targetVariant) {
            entry.variants.firstOrNull { it.installed && it.id != targetVariant.id }
                ?: entry.variants.firstOrNull { it.id != targetVariant.id }
        }
        VariantRenameDialog(
            entry = entry,
            targetVariant = targetVariant,
            referenceVariant = referenceVariant,
            customTags = customVariantTags,
            onAddCustomTag = onAddCustomTag,
            onRemoveCustomTag = onRemoveCustomTag,
            onDismiss = { renameDialogContext = null },
            onOpenSpinePreview = {
                renameDialogContext = null
                val siblings = entry.allVariantPrimaryMods()
                if (onPreviewWithVariants != null) {
                    onPreviewWithVariants(targetVariant.primary, siblings)
                } else {
                    onPreview(targetVariant.primary)
                }
            },
            onZoomImage = { title, bmp -> zoomImageContext = title to bmp },
            onSaveAlias = { alias ->
                onRenameVariant?.invoke(targetVariant.source ?: targetVariant.primary, alias)
                renameDialogContext = null
            }
        )
    }

    zoomImageContext?.let { (title, bmp) ->
        VariantImageZoomDialog(
            title = title,
            bitmap = bmp,
            onDismiss = { zoomImageContext = null }
        )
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
                val isEn = isEnUi()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { heading() },
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        if (isEn) characterName else nameCn.ifBlank { characterName },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!isEn && nameCn.isNotBlank() && nameCn != characterName) {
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
                val localizedTaskLabel = trRuntime(activeTaskLabel)
                LiquidGlassPill(active = true, onClick = onOpenTaskCenter, contentColor = colors.primary) {
                    Text(
                        tr("⏳ $localizedTaskLabel · 任务中心", "⏳ $localizedTaskLabel · Task Center"),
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
    SheetPill(tr("已生效 $installed", "$installed Active"), colors.primary, luminous = installed > 0)
    val totalLabel = if (totalVariants > total) {
        tr("共 $total 套 ($totalVariants 形态)", "$total Costumes ($totalVariants Variants)")
    } else {
        tr("共 $total 套", if (total == 1) "1 Costume" else "$total Costumes")
    }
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
                Text(tr("已选 $count 项", "$count Selected"), style = MaterialTheme.typography.labelLarge)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onClear) { Text(tr("取消", "Cancel")) }
                GlassPrimaryButton(onClick = onInstall) { Text(tr("装入 $count 项", "Install ($count)")) }
            }
        }
    }
}

@Composable
private fun SkinCategoryTitle(category: ModCategory, count: Int) {
    val colors = MaterialTheme.colorScheme
    val isEn = isEnUi()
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
            category.localizedLabel(isEn),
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
    onLongPressVariant: ((SkinVariant) -> Unit)?,
    onZoomThumbnail: (String, ImageBitmap) -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SkinEntryHeader(
                entry = entry,
                activeVariant = activeVariant,
                onZoomThumbnail = onZoomThumbnail,
                checked = checked,
                isQueued = isQueued,
                onCheckboxClick = if (!entry.installed && !isQueued && entry.hasMultipleVariants) {
                    { onCheckedChange(!checked) }
                } else null,
                modifier = Modifier.fillMaxWidth()
            )
            if (inlineActions) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SkinEntryBadges(
                        entry = entry,
                        currentPrimary = targetMod,
                        fastCachedUris = fastCachedUris,
                        isQueued = isQueued,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    SkinEntryActions(actionMode, isQueued, onPreview, onInstall, onRemove)
                }
            } else {
                SkinEntryBadges(
                    entry = entry,
                    currentPrimary = targetMod,
                    fastCachedUris = fastCachedUris,
                    isQueued = isQueued,
                    modifier = Modifier.fillMaxWidth()
                )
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
                    enabled = !isQueued,
                    onSelect = onSelectVariant,
                    onEdit = onLongPressVariant
                )
            }
        }
    }
}

@Composable
private fun SkinEntryHeader(
    entry: SkinEntry,
    activeVariant: SkinVariant?,
    onZoomThumbnail: (String, ImageBitmap) -> Unit,
    checked: Boolean,
    isQueued: Boolean,
    onCheckboxClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val meta = rememberUiRepositories().characterMetaRepository()
    val currentPrimary = activeVariant?.primary ?: entry.primary
    val fileId = currentPrimary.resolvedFamilyKey
    val costumeCn = remember(meta, fileId) {
        (meta.forFileId(fileId) ?: meta.forDatingId(fileId))?.costumeCn.orEmpty()
    }
    val isEn = isEnUi()
    val linkedBitmap = rememberVariantThumbnail(
        mod = activeVariant?.source ?: activeVariant?.primary,
        enabled = entry.hasMultipleVariants
    )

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

        if (entry.hasMultipleVariants && linkedBitmap != null) {
            val thumbShape = RoundedCornerShape(12.dp)
            val activeVarDisplay = activeVariant?.let { trVariant(it.label) }
            val zoomTitle = buildString {
                append(if (isEn) entry.costume else costumeCn.ifBlank { entry.costume })
                activeVarDisplay?.let { append(" · ").append(it) }
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(thumbShape)
                    .background(colors.surfaceContainerHigh, thumbShape)
                    .border(1.dp, colors.primary.copy(alpha = 0.45f), thumbShape)
                    .clickable(role = Role.Button) { onZoomThumbnail(zoomTitle, linkedBitmap) }
            ) {
                Image(
                    bitmap = linkedBitmap,
                    contentDescription = zoomTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                        .size(16.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.ZoomIn,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
        } else {
            SkinThumbnail(fileId = fileId, size = 50.dp, cornerRadius = 12.dp)
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val costumeDisplay = when {
                isEn -> entry.costume
                costumeCn.isNotBlank() -> "$costumeCn · ${entry.costume}"
                else -> entry.costume
            }
            Text(
                costumeDisplay,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = if (entry.hasMultipleVariants) {
                val baseTitle = entry.groupSourceTitle ?: currentPrimary.name
                tr("$baseTitle · 共 ${entry.variants.size} 个形态", "$baseTitle · ${entry.variants.size} Variants")
            } else {
                entry.primary.name
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkinEntryBadges(
    entry: SkinEntry,
    currentPrimary: ModInfo,
    fastCachedUris: Set<String>,
    isQueued: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val amberAccent = Color(0xFFF59E0B)
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isQueued) {
            SheetPill(tr("队列中", "Queued"), colors.primary, luminous = true)
        } else if (entry.hasMultipleVariants) {
            val installedVar = entry.variants.firstOrNull { it.installed }
            val cachedCount = entry.variants.count { v ->
                v.hasConverted || v.primary.uri.toString() in fastCachedUris
            }
            if (installedVar != null) {
                val installedLabel = trVariant(installedVar.label)
                SheetPill(
                    tr("● 生效：$installedLabel", "● Active: $installedLabel"),
                    colors.primary,
                    luminous = true
                )
            } else {
                SheetPill(tr("未装入", "Not Installed"), colors.outline)
            }
            if (cachedCount > 0) {
                SheetPill(
                    tr("已缓存 $cachedCount/${entry.variants.size}", "Cached $cachedCount/${entry.variants.size}"),
                    colors.tertiary
                )
            }
        } else {
            StatusTag(entry, isFastCached = entry.primary.uri.toString() in fastCachedUris)
        }
        if (currentPrimary.hasPcPluginDll || entry.variants.any { it.primary.hasPcPluginDll }) {
            var showPcPluginInfo by remember { mutableStateOf(false) }
            if (showPcPluginInfo) {
                PcPluginInfoDialog(onDismiss = { showPcPluginInfo = false })
            }
            SheetPill(
                label = tr("PC 插件 · 仅资源生效", "PC Plugin · Assets Only"),
                accent = amberAccent,
                trailingIcon = Icons.Default.Info,
                onClick = { showPcPluginInfo = true }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantSelectorPanel(
    variants: List<SkinVariant>,
    selectedVariant: SkinVariant,
    fastCachedUris: Set<String>,
    enabled: Boolean,
    onSelect: (SkinVariant) -> Unit,
    onEdit: ((SkinVariant) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val emerald = Color(0xFF34D399)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(colors.surfaceContainerLowest.copy(alpha = 0.48f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                tr("形态", "Variants"),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant
            )
            if (onEdit != null) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled, role = Role.Button) { onEdit(selectedVariant) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = tr("编辑形态名称", "Edit Variant Name"),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            variants.forEach { variant ->
                val isSelected = variant.id == selectedVariant.id
                val isLive = variant.installed
                val isFast = variant.hasConverted || variant.primary.uri.toString() in fastCachedUris
                VariantCapsule(
                    variant = variant,
                    isSelected = isSelected,
                    isInstalled = isLive,
                    isFastCached = isFast,
                    emerald = emerald,
                    enabled = enabled,
                    onClick = { if (enabled) onSelect(variant) },
                    onLongClick = if (enabled && onEdit != null) {
                        { onEdit(variant) }
                    } else null
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VariantCapsule(
    variant: SkinVariant,
    isSelected: Boolean,
    isInstalled: Boolean,
    isFastCached: Boolean,
    emerald: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val thumb = rememberVariantThumbnail(variant.source ?: variant.primary)
    val pillShape = RoundedCornerShape(11.dp)
    val bgColor = when {
        isSelected -> colors.primary.copy(alpha = 0.22f)
        isInstalled -> emerald.copy(alpha = 0.14f)
        else -> colors.surfaceContainerHigh.copy(alpha = 0.62f)
    }
    val borderColor = when {
        isSelected -> colors.primary
        isInstalled -> emerald.copy(alpha = 0.52f)
        else -> colors.outlineVariant.copy(alpha = 0.45f)
    }
    val titleColor = when {
        isSelected -> colors.onSurface
        isInstalled -> lerp(colors.onSurface, emerald, 0.42f)
        else -> colors.onSurface
    }
    val subColor = when {
        isInstalled -> lerp(colors.onSurfaceVariant, emerald, 0.50f)
        isSelected -> colors.primary
        else -> colors.onSurfaceVariant
    }

    val displayLabel = trVariant(variant.label)
    val originClean = variant.originHint?.trim()?.takeIf {
        it.isNotEmpty() && it != "/" &&
            !it.removeSuffix("/").equals(variant.label, ignoreCase = true) &&
            !it.removeSuffix("/").equals(displayLabel, ignoreCase = true)
    }
    val installedTag = tr("已生效", "Active")
    val cachedTag = tr("已缓存", "Cached")
    val subtitleText = buildString {
        if (isInstalled) append(installedTag)
        else if (isFastCached) append(cachedTag)
        if (originClean != null) {
            if (isNotEmpty()) append(" · ")
            append(originClean)
        }
    }

    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(pillShape)
            .background(bgColor, pillShape)
            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, pillShape)
            .combinedClickable(
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(
                start = if (thumb != null) 5.dp else 10.dp,
                end = 10.dp,
                top = 5.dp,
                bottom = 5.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = displayLabel,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(7.dp))
            )
        } else if (isInstalled) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(emerald, CircleShape)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (thumb != null && isInstalled) {
                    Box(Modifier.size(6.dp).background(emerald, CircleShape))
                }
                Text(
                    text = if (!isInstalled && isFastCached) "$displayLabel ⚡" else displayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected || isInstalled) FontWeight.Bold else FontWeight.SemiBold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (subtitleText.isNotEmpty()) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VariantRenameDialog(
    entry: SkinEntry,
    targetVariant: SkinVariant,
    referenceVariant: SkinVariant?,
    customTags: List<String>,
    onAddCustomTag: ((String) -> Unit)?,
    onRemoveCustomTag: ((String) -> Unit)?,
    onDismiss: () -> Unit,
    onOpenSpinePreview: () -> Unit,
    onZoomImage: (String, ImageBitmap) -> Unit,
    onSaveAlias: (String?) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var draftText by remember(targetVariant.id) {
        mutableStateOf(targetVariant.customAlias ?: "")
    }
    var addingNewCapsule by remember { mutableStateOf(false) }
    var newCapsuleText by remember { mutableStateOf("") }
    val targetThumb = rememberVariantThumbnail(targetVariant.source ?: targetVariant.primary)
    val refThumb = rememberVariantThumbnail(referenceVariant?.source ?: referenceVariant?.primary)

    val sourcePack = entry.groupSourceTitle ?: targetVariant.primary.name.substringBefore(" · ")
    val originSuffix = targetVariant.originHint?.takeIf { it.isNotBlank() }
        ?: ModVariantUri.extractVariantId(targetVariant.primary.uri)?.let { "$it/" }
        ?: targetVariant.defaultLabel

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(26.dp),
            color = colors.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(26.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = tr("编辑形态名称", "Edit Variant Name"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface
                        )
                        Text(
                            text = tr("源路径：$sourcePack / $originSuffix", "Source: $sourcePack / $originSuffix"),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    GlassSecondaryButton(
                        onClick = onOpenSpinePreview,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(tr("动态预览", "Live Preview"), style = MaterialTheme.typography.labelSmall)
                    }
                }

                if (targetThumb != null || refThumb != null) {
                    val refDisplay = referenceVariant?.let { trVariant(it.label) }
                    val targetDefaultDisplay = trVariant(targetVariant.defaultLabel)
                    val targetCurrentDisplay = trVariant(targetVariant.label)
                    val refPaneTag = if (refDisplay != null) tr("基准形态 · $refDisplay", "Reference · $refDisplay") else ""
                    val targetPaneTag = tr("当前形态 · $targetDefaultDisplay", "Current · $targetDefaultDisplay")
                    val targetZoomTitle = tr("当前形态 · $targetCurrentDisplay", "Current · $targetCurrentDisplay")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.surfaceContainerLowest.copy(alpha = 0.65f))
                            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (referenceVariant != null && refThumb != null) {
                            VariantCompareImagePane(
                                tag = refPaneTag,
                                bitmap = refThumb,
                                highlighted = false,
                                modifier = Modifier.weight(1f),
                                onClick = { onZoomImage(refPaneTag, refThumb) }
                            )
                        }
                        if (targetThumb != null) {
                            VariantCompareImagePane(
                                tag = targetPaneTag,
                                bitmap = targetThumb,
                                highlighted = true,
                                modifier = Modifier.weight(1.18f),
                                onClick = { onZoomImage(targetZoomTitle, targetThumb) }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tr("显示名称", "Display Name"),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            text = "${draftText.length}/${VariantAliasStore.MAX_ALIAS_LENGTH}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(colors.surfaceContainerLowest)
                            .border(1.5.dp, colors.primary.copy(alpha = 0.72f), RoundedCornerShape(13.dp))
                            .padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (draftText.isEmpty()) {
                                Text(
                                    text = trVariant(targetVariant.defaultLabel),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant.copy(alpha = 0.60f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = draftText,
                                onValueChange = { next ->
                                    draftText = next.replace("\n", "").take(VariantAliasStore.MAX_ALIAS_LENGTH)
                                },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = colors.onSurface,
                                    fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                cursorBrush = SolidColor(colors.primary),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (draftText.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceContainerHighest)
                                    .clickable(role = Role.Button) { draftText = "" },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = tr("清除名称", "Clear Name"),
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = tr("自定义标签", "Custom Tags"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        customTags.forEach { tag ->
                            val active = draftText.trim() == tag
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 32.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (active) colors.primary.copy(alpha = 0.22f)
                                        else colors.surfaceContainerHighest.copy(alpha = 0.65f),
                                        CircleShape
                                    )
                                    .border(
                                        1.dp,
                                        if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.45f),
                                        CircleShape
                                    )
                                    .clickable(role = Role.Button) {
                                        draftText = if (active) "" else tag
                                    }
                                    .padding(start = 11.dp, end = if (onRemoveCustomTag != null) 7.dp else 11.dp, top = 5.dp, bottom = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) colors.primary else colors.onSurface
                                )
                                if (onRemoveCustomTag != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) { onRemoveCustomTag(tag) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = tr("删除标签", "Delete Tag"),
                                            tint = colors.onSurfaceVariant.copy(alpha = 0.78f),
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (onAddCustomTag != null) {
                            if (addingNewCapsule) {
                                Row(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(CircleShape)
                                        .background(colors.surfaceContainerLowest, CircleShape)
                                        .border(1.dp, colors.primary, CircleShape)
                                        .padding(start = 11.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(modifier = Modifier.widthIn(min = 64.dp, max = 128.dp), contentAlignment = Alignment.CenterStart) {
                                        if (newCapsuleText.isEmpty()) {
                                            Text(
                                                text = tr("输入标签", "New tag"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onSurfaceVariant.copy(alpha = 0.6f)
                                            )
                                        }
                                        BasicTextField(
                                            value = newCapsuleText,
                                            onValueChange = {
                                                newCapsuleText = it.replace("\n", "").take(VariantAliasStore.MAX_ALIAS_LENGTH)
                                            },
                                            singleLine = true,
                                            textStyle = TextStyle(
                                                color = colors.onSurface,
                                                fontSize = MaterialTheme.typography.labelSmall.fontSize,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            cursorBrush = SolidColor(colors.primary)
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(colors.primary.copy(alpha = 0.22f))
                                            .clickable(role = Role.Button) {
                                                val cleaned = newCapsuleText.trim()
                                                if (cleaned.isNotEmpty()) {
                                                    onAddCustomTag(cleaned)
                                                    draftText = cleaned
                                                }
                                                newCapsuleText = ""
                                                addingNewCapsule = false
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = tr("确认添加", "Confirm Tag"),
                                            tint = colors.primary,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 32.dp)
                                        .clip(CircleShape)
                                        .background(colors.surfaceContainerLowest.copy(alpha = 0.55f), CircleShape)
                                        .border(1.dp, colors.primary.copy(alpha = 0.45f), CircleShape)
                                        .clickable(role = Role.Button) {
                                            val candidate = draftText.trim()
                                            if (candidate.isNotEmpty() && !customTags.contains(candidate)) {
                                                onAddCustomTag(candidate)
                                            } else {
                                                newCapsuleText = ""
                                                addingNewCapsule = true
                                            }
                                        }
                                        .padding(horizontal = 11.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = tr("自定义", "New Tag"),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!targetVariant.customAlias.isNullOrBlank()) {
                        GlassSecondaryButton(
                            onClick = { onSaveAlias(null) },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(tr("重置", "Reset"), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(tr("取消", "Cancel"), style = MaterialTheme.typography.labelMedium)
                    }
                    GlassPrimaryButton(
                        onClick = { onSaveAlias(draftText.trim().ifEmpty { null }) },
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Text(tr("保存", "Save"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun VariantCompareImagePane(
    tag: String,
    bitmap: ImageBitmap,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(152.dp)
            .clip(shape)
            .background(colors.surfaceContainerHighest, shape)
            .border(
                width = if (highlighted) 1.5.dp else 1.dp,
                color = if (highlighted) colors.primary else colors.outlineVariant.copy(alpha = 0.4f),
                shape = shape
            )
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = tag,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (highlighted) colors.primaryContainer.copy(alpha = 0.90f)
                    else Color.Black.copy(alpha = 0.72f)
                )
                .padding(horizontal = 7.dp, vertical = 3.dp)
        ) {
            Text(
                text = tag,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (highlighted) colors.onPrimaryContainer else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun VariantImageZoomDialog(
    title: String,
    bitmap: ImageBitmap,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.85f))
                .clickable(onClick = onDismiss)
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.surfaceContainerHigh)
                    .clickable(enabled = false, onClick = {})
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    GlassSecondaryButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(tr("关闭", "Close"), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Image(
                    bitmap = bitmap,
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.4f))
                )
            }
        }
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
            Text(tr("预览", "Preview"), style = MaterialTheme.typography.labelMedium)
        }
        val actionPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        if (isQueued) {
            GlassPrimaryButton(onClick = onInstall, enabled = false, contentPadding = actionPadding) {
                Text(tr("处理中…", "Working…"), style = MaterialTheme.typography.labelMedium)
            }
        } else {
            when (actionMode) {
                PrimaryActionMode.UNINSTALL -> {
                    GlassSecondaryButton(onClick = onRemove, contentPadding = actionPadding) {
                        Text(
                            tr("卸载", "Uninstall"),
                            style = MaterialTheme.typography.labelMedium,
                            color = lerp(colors.onSurface, colors.error, 0.72f)
                        )
                    }
                }
                PrimaryActionMode.FAST_SWITCH_VARIANT -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text(tr("⚡ 快速切换", "⚡ Instant Switch"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
                PrimaryActionMode.SWITCH_VARIANT -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text(tr("切换形态", "Switch Variant"), style = MaterialTheme.typography.labelMedium)
                    }
                }
                PrimaryActionMode.FAST_INSTALL -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text(tr("⚡ 快速装入", "⚡ Instant Install"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                }
                PrimaryActionMode.INSTALL -> {
                    GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                        Text(tr("装入", "Install"), style = MaterialTheme.typography.labelMedium)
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
        entry.installed -> tr("已生效", "Active") to colors.primary
        entry.onlyConverted -> tr("仅产物", "Bundle Only") to colors.tertiary
        entry.hasConverted -> tr("已转换", "Converted") to colors.secondary
        isFastCached -> tr("已缓存 ⚡", "Cached ⚡") to colors.tertiary
        else -> tr("未转换", "Unconverted") to colors.outline
    }
    SheetPill(label, accent, luminous = entry.installed)
}

@Composable
private fun SheetPill(
    label: String,
    accent: Color,
    luminous: Boolean = false,
    trailingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val contentTint = lerp(colors.onSurface, accent, 0.35f)
    GlassBadge(
        modifier = Modifier
            .then(if (luminous) Modifier.sheetGlow(CircleShape, accent) else Modifier)
            .then(
                if (onClick != null) Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
                else Modifier
            ),
        color = glassCardContainerColor(colors, tint = lerp(colors.surfaceContainerHigh, accent, 0.16f)),
        contentColor = contentTint
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall
            )
            if (trailingIcon != null) {
                Icon(
                    trailingIcon,
                    contentDescription = null,
                    tint = contentTint.copy(alpha = 0.88f),
                    modifier = Modifier.size(12.dp)
                )
            }
        }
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

private data class DerivedVariantMeta(
    val defaultLabel: String,
    val originHint: String?
)

private fun deriveVariantMetas(items: List<ModInfo>): List<DerivedVariantMeta> {
    if (items.size <= 1) {
        val single = items.firstOrNull()
        val lbl = single?.variantLabel?.takeIf { it.isNotBlank() } ?: single?.name.orEmpty()
        return listOf(DerivedVariantMeta(lbl, single?.variantOrigin))
    }
    val rawPairs = items.map { mod ->
        val explicit = mod.variantLabel?.trim()?.takeIf { it.isNotEmpty() }
        val originFromModel = mod.variantOrigin?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) {
            return@map explicit to (originFromModel ?: ModVariantUri.extractVariantId(mod.uri)?.let { "$it/" })
        }
        val uriFrag = ModVariantUri.extractVariantId(mod.uri)?.substringAfterLast('/')?.replace('_', ' ')?.trim()
        if (!uriFrag.isNullOrEmpty() && uriFrag != "__base__" && uriFrag != "__root__") {
            return@map uriFrag to "$uriFrag/"
        }
        if (" · " in mod.name) {
            val tail = mod.name.substringAfterLast(" · ").trim()
            return@map tail to originFromModel
        }
        val leafName = mod.name.substringAfterLast('/').trim()
        leafName to leafName
    }

    val allExplicit = items.all { !it.variantLabel.isNullOrBlank() }
    val strippedLabels = if (allExplicit) {
        rawPairs.map { it.first }
    } else {
        stripCommonWordPrefix(rawPairs.map { it.first })
    }

    val normalized = strippedLabels.mapIndexed { idx, label ->
        val trimmed = label.trim()
        if (trimmed.isEmpty() || ModVariantNaming.isMeaninglessRawLabel(trimmed)) {
            "形态 ${idx + 1}"
        } else {
            trimmed
        }
    }

    val seen = HashMap<String, Int>()
    return normalized.mapIndexed { idx, base ->
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        val uniqueLabel = if (n == 1) base else "$base ($n)"
        val rawOrigin = rawPairs[idx].second ?: strippedLabels[idx].takeIf { it != uniqueLabel }
        DerivedVariantMeta(defaultLabel = uniqueLabel, originHint = rawOrigin)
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
    return first.name.replace(Regex("\\s*\\(\\d+\\)$"), "").trim().ifEmpty { first.name }
}

/**
 * 把某个角色的 mod 汇总成卡片条目，支持无意义命名自动规整与本地自定义名称映射。
 */
fun buildSkinEntries(
    characterName: String,
    allMods: List<ModInfo>,
    variantAliases: Map<String, String> = emptyMap()
): List<SkinEntry> {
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

    fun lookupAlias(mod: ModInfo): String? {
        if (variantAliases.isEmpty()) return null
        val key = VariantAliasStore.bindingKey(
            sourceSignature = mod.sourceSignature,
            variantId = mod.variantId ?: ModVariantUri.extractVariantId(mod.uri),
            fallbackUri = mod.uri.toString()
        )
        return variantAliases[key] ?: variantAliases["uri:${mod.uri}"]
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
            val metas = deriveVariantMetas(group.map { it.primary })
            val variants = group.mapIndexed { idx, item ->
                val aliasMod = item.source ?: item.primary
                SkinVariant(
                    id = item.primary.uri.toString(),
                    defaultLabel = metas[idx].defaultLabel,
                    source = item.source,
                    converted = item.convertedMod,
                    customAlias = lookupAlias(aliasMod),
                    originHint = metas[idx].originHint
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
