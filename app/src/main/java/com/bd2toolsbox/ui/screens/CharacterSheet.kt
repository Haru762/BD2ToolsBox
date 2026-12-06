package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
 * 一个可操作的条目 —— 同一套皮肤的「PC 源文件」与「已转换产物」合并后的结果。
 *
 * 合并的理由：两者是同一个东西的两个阶段，分开列会让同一套皮肤出现两行，
 * 正是原先按加工阶段分两页的毛病换个地方重现。这里把「转换了没有」降为一个 tag。
 *
 * [source] 是 PC 源文件，[converted] 是已转换产物，至少有一个非空。
 * 装入时优先用产物（不必重打包），没有产物就走转换流程。
 */
data class SkinEntry(
    val costume: String,
    val category: ModCategory,
    val targetHash: String?,
    val source: ModInfo?,
    val converted: ModInfo?,
    /** 同一个 bundle 被多少个 mod 指向（含其他角色的），用于说明共用关系 */
    val sharedTotal: Int
) {
    /** 拿来做预览、装入等操作的代表条目。产物优先 —— 它不需要重打包。 */
    val primary: ModInfo get() = converted ?: source!!
    val installed: Boolean
        get() = source?.installState == ModInstallState.INSTALLED ||
                converted?.installState == ModInstallState.INSTALLED
    val hasConverted: Boolean get() = converted != null
    val onlyConverted: Boolean get() = converted != null && source == null
}

/**
 * 角色卡片 —— 点开某个角色后看到的东西。
 *
 * 按资源类别分组，段内平铺，不折叠。
 * 每条给出皮肤名、来源、状态 tag，以及「预览」和「装入 / 卸载」两个动作。
 *
 * 「装入」内部自动判断要不要先转换 —— 用户不该为了装一个 mod 先自己跨过「转换」这道门。
 *
 * 未装入的条目左侧有勾选框，选中后底部出现一条操作栏，可以一次装好几套皮肤 ——
 * 一个角色常有五六个皮肤想一起装，逐个点「装入」要等五六轮转换。
 * 已装入的条目不给勾选框：它们能做的是「卸载」，和批量装入混在一起语义会打架。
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

        // 扫描会重建条目；用 URI 而不是下标跟踪选择。
        var selected by remember(characterName) { mutableStateOf(emptySet<String>()) }
        val selectable = remember(entries, queuedModUris, queuedTargetHashes) {
            entries.filterNot { it.installed || it.isQueued(queuedModUris, queuedTargetHashes) }
        }
        val chosen = remember(selectable, selected) {
            selectable.filter { it.primary.uri.toString() in selected }
        }
        var selectionBarHeightPx by remember { mutableIntStateOf(0) }
        val selectionBarHeightDp = if (chosen.isNotEmpty()) {
            with(LocalDensity.current) { selectionBarHeightPx.toDp() }
        } else {
            0.dp
        }
        val groups = remember(entries) { entries.groupBy { it.category } }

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
                            installed = entries.count { it.installed },
                            inlineSummary = inlineSummary,
                            activeTaskLabel = activeTaskLabel,
                            onOpenTaskCenter = onOpenTaskCenter
                        )

                        if (chosen.isEmpty() && selectable.size > 1) {
                            GlassSecondaryButton(
                                onClick = { selected = selectable.map { it.primary.uri.toString() }.toSet() },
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
                                    val key = e.primary.uri.toString()
                                    SkinEntryCard(
                                        entry = e,
                                        checked = key in selected,
                                        inlineActions = inlineActions,
                                        queuedModUris = queuedModUris,
                                        queuedTargetHashes = queuedTargetHashes,
                                        onCheckedChange = { selected = if (it) selected + key else selected - key },
                                        onPreview = { onPreview(e.primary) },
                                        onInstall = { onInstall(e) },
                                        onRemove = { onRemoveEntry?.invoke(e) ?: onRemove(e.primary) }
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
                        CharacterCountPills(total, installed)
                    }
                }
            }
            if (!inlineSummary) {
                CharacterCountPillRow(total, installed)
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
private fun CharacterCountPillRow(total: Int, installed: Int) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        CharacterCountPills(total, installed)
    }
}

@Composable
private fun CharacterCountPills(total: Int, installed: Int) {
    val colors = MaterialTheme.colorScheme
    SheetPill("已生效 $installed", colors.primary, luminous = installed > 0)
    SheetPill("共 $total 套", colors.secondary)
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

@Composable
private fun SkinEntryCard(
    entry: SkinEntry,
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
    val selection = if (!entry.installed && !isQueued) {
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
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SkinEntryDetails(entry, checked, isQueued, Modifier.weight(1f))
                if (inlineActions) {
                    SkinEntryActions(entry.installed, isQueued, onPreview, onInstall, onRemove)
                }
            }
            if (!inlineActions) {
                SkinEntryActions(
                    entry.installed,
                    isQueued,
                    onPreview,
                    onInstall,
                    onRemove,
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

@Composable
private fun SkinEntryDetails(entry: SkinEntry, checked: Boolean, isQueued: Boolean, modifier: Modifier = Modifier) {
    val meta = rememberUiRepositories().characterMetaRepository()
    val fileId = entry.primary.resolvedFamilyKey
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
            Text(
                entry.primary.name,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isQueued) {
                SheetPill("队列中", MaterialTheme.colorScheme.primary, luminous = true)
            } else {
                StatusTag(entry)
            }
        }
    }
}

@Composable
private fun SkinEntryActions(
    installed: Boolean,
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
        } else if (installed) {
            GlassSecondaryButton(onClick = onRemove, contentPadding = actionPadding) {
                Text(
                    "卸载",
                    style = MaterialTheme.typography.labelMedium,
                    color = lerp(colors.onSurface, colors.error, 0.72f)
                )
            }
        } else {
            GlassPrimaryButton(onClick = onInstall, contentPadding = actionPadding) {
                Text("装入", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun SkinEntry.isQueued(queuedModUris: Set<String>, queuedTargetHashes: Set<String>): Boolean =
    source?.uri?.toString() in queuedModUris || converted?.uri?.toString() in queuedModUris ||
        (targetHash != null && targetHash in queuedTargetHashes && !installed)

@Composable
private fun StatusTag(entry: SkinEntry) {
    val colors = MaterialTheme.colorScheme
    val (label, accent) = when {
        entry.installed -> "生效中" to colors.primary
        entry.onlyConverted -> "仅产物" to colors.tertiary
        entry.hasConverted -> "已转换" to colors.secondary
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

/**
 * 把某个角色的 mod 汇总成卡片条目：同一 bundle + 同一资源身份的源与产物合并成一条。
 *
 * 合并键用 (targetHash, resolvedFamilyKey) 而不是只用 targetHash —— 一个 bundle 里
 * 常有多个角色/多个资源（实测某立绘包被 45 个角色共用），只按 bundle 合并会把不相干的
 * 东西并成一条。
 *
 * 同一键下若有多个 PC 源（不同作者的同款），各自单独成条 —— 它们是竞争关系，
 * 用户要在其中挑一个，并成一条就没法选了。
 */
fun buildSkinEntries(characterName: String, allMods: List<ModInfo>): List<SkinEntry> {
    // 异常条目不进皮肤页：装入入口（installSingle 等）都会拦它，出现在这里只会
    // 让用户点了「装入」然后毫无反应。角色表更新/用户删源文件后会自然归位。
    // 「待更新」同理（游戏更新后 hash 目录名落后）：它的更新入口在「全部」视图的
    // 待更新区，在这里出现同样只会点了没反应。
    val mine = allMods.filter {
        it.character.trim() == characterName && it.defect == null && it.outdatedCurrentHash == null
    }
    if (mine.isEmpty()) return emptyList()

    // 每个 bundle 总共被多少 mod 指向（跨角色），用于说明共用关系
    val sharedTotals = allMods.groupingBy { it.targetHash ?: "" }.eachCount()

    val sources = mine.filter { it.kind == ModKind.PC_SOURCE }
    val converted = mine.filter { it.kind == ModKind.CONVERTED_BUNDLE }
    val usedConverted = HashSet<String>()

    val out = ArrayList<SkinEntry>()
    for (s in sources) {
        val key = s.targetHash to s.resolvedFamilyKey
        // 找一个还没被认领的同键产物配给它
        val c = converted.firstOrNull {
            it.uri.toString() !in usedConverted &&
                it.targetHash == key.first && it.resolvedFamilyKey == key.second
        }
        if (c != null) usedConverted.add(c.uri.toString())
        out.add(
            SkinEntry(
                costume = s.costume.trim().ifBlank { s.name },
                category = categoryOf(s.type, s.costume),
                targetHash = s.targetHash,
                source = s,
                converted = c,
                sharedTotal = sharedTotals[s.targetHash ?: ""] ?: 1
            )
        )
    }
    // 配不上任何源文件的产物单独列出来 —— 源可能已被删除或换了目录
    for (c in converted) {
        if (c.uri.toString() in usedConverted) continue
        out.add(
            SkinEntry(
                costume = c.costume.trim().ifBlank { c.name },
                category = categoryOf(c.type, c.costume),
                targetHash = c.targetHash,
                source = null,
                converted = c,
                sharedTotal = sharedTotals[c.targetHash ?: ""] ?: 1
            )
        )
    }
    return out.sortedWith(compareBy({ it.category.ordinal }, { it.costume.lowercase() }))
}
