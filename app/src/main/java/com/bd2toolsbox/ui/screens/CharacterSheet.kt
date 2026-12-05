package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.ModCategory
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.SkinThumbnail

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
 * 未装入的条目左侧有勾选框，选中后顶部出现一条操作栏，可以一次装好几套皮肤 ——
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
    onRemoveEntry: ((SkinEntry) -> Unit)? = null
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        val meta = rememberUiRepositories().characterMetaRepository()
        val nameCn = remember(meta, characterName) {
            meta.forCharacter(characterName)?.nameCn.orEmpty()
        }

        // 扫描会重建条目；用 URI 而不是下标跟踪选择。
        var selected by remember(characterName) { mutableStateOf(emptySet<String>()) }
        val selectable = remember(entries) { entries.filterNot { it.installed } }
        val chosen = remember(selectable, selected) {
            selectable.filter { it.primary.uri.toString() in selected }
        }
        val groups = remember(entries) { entries.groupBy { it.category } }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = maxOf(1f, LocalDensity.current.fontScale)
            val inlineActions = maxWidth >= 380.dp * fontScale
            val inlineSummary = maxWidth >= 300.dp * fontScale

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp)
            ) {
                CharacterSheetHeader(
                    characterName = characterName,
                    nameCn = nameCn,
                    total = entries.size,
                    installed = entries.size - selectable.size,
                    inlineSummary = inlineSummary
                )

                if (chosen.isNotEmpty()) {
                    CharacterSelectionBar(
                        count = chosen.size,
                        onClear = { selected = emptySet() },
                        onInstall = { onInstallBatch(chosen) }
                    )
                } else if (selectable.size > 1) {
                    FilledTonalButton(
                        onClick = { selected = selectable.map { it.primary.uri.toString() }.toSet() },
                        modifier = Modifier.padding(horizontal = 16.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text("全选 ${selectable.size} 项未装入")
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
                                onCheckedChange = { selected = if (it) selected + key else selected - key },
                                onPreview = { onPreview(e.primary) },
                                onInstall = { onInstall(e) },
                                onRemove = { onRemoveEntry?.invoke(e) ?: onRemove(e.primary) }
                            )
                        }
                    }
                }
            }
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
    inlineSummary: Boolean
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CharacterAvatar(characterName = characterName, size = 56.dp, cornerRadius = 14.dp)
                Column(
                    Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { heading() }
                ) {
                    Text(
                        characterName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (nameCn.isNotBlank()) {
                        Text(
                            nameCn,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (inlineSummary) {
                    CharacterCountPills(total, installed)
                }
            }
            if (!inlineSummary) {
                CharacterCountPills(total, installed, Modifier.align(Alignment.End))
            }
        }
    }
}

@Composable
private fun CharacterCountPills(total: Int, installed: Int, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SheetPill("共 $total 套", colors.surfaceVariant, colors.onSurfaceVariant)
        SheetPill("已生效 $installed", colors.primaryContainer, colors.onPrimaryContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterSelectionBar(count: Int, onClear: () -> Unit, onInstall: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                Text("已选 $count 项", style = MaterialTheme.typography.labelLarge)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onClear,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onPrimaryContainer)
                ) {
                    Text("取消")
                }
                Button(onClick = onInstall) { Text("装入 $count 项") }
            }
        }
    }
}

@Composable
private fun SkinCategoryTitle(category: ModCategory, count: Int) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
        shape = CircleShape,
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(category.label, style = MaterialTheme.typography.labelLarge)
            Badge(containerColor = colors.surface, contentColor = colors.onSurface) {
                Text(count.toString())
            }
        }
    }
}

@Composable
private fun SkinEntryCard(
    entry: SkinEntry,
    checked: Boolean,
    inlineActions: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onPreview: () -> Unit,
    onInstall: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val selection = if (!entry.installed) {
        Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
    } else {
        Modifier
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(
            1.dp,
            if (entry.installed || checked) colors.primary.copy(alpha = 0.65f) else colors.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(selection)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SkinEntryDetails(entry, checked, Modifier.weight(1f))
                if (inlineActions) {
                    SkinEntryActions(entry.installed, onPreview, onInstall, onRemove)
                }
            }
            if (!inlineActions) {
                SkinEntryActions(
                    entry.installed,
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
private fun SkinEntryDetails(entry: SkinEntry, checked: Boolean, modifier: Modifier = Modifier) {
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
        if (entry.installed) {
            Spacer(Modifier.width(24.dp))
        } else {
            Checkbox(checked = checked, onCheckedChange = null)
        }
        SkinThumbnail(fileId = fileId, size = 50.dp, cornerRadius = 10.dp)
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
            StatusTag(entry)
        }
    }
}

@Composable
private fun SkinEntryActions(
    installed: Boolean,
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
        OutlinedButton(
            onClick = onPreview,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.outlineVariant),
            contentPadding = PaddingValues(horizontal = 8.dp)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(2.dp))
            Text("预览", style = MaterialTheme.typography.labelMedium)
        }
        Button(
            onClick = if (installed) onRemove else onInstall,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 12.dp),
            colors = if (installed) {
                ButtonDefaults.buttonColors(
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer
                )
            } else {
                ButtonDefaults.buttonColors()
            }
        ) {
            Text(if (installed) "卸载" else "装入", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun StatusTag(entry: SkinEntry) {
    val colors = MaterialTheme.colorScheme
    val (label, background, foreground) = when {
        entry.installed -> Triple("生效中", colors.primaryContainer, colors.onPrimaryContainer)
        entry.onlyConverted -> Triple("仅产物", colors.tertiaryContainer, colors.onTertiaryContainer)
        entry.hasConverted -> Triple("已转换", colors.secondaryContainer, colors.onSecondaryContainer)
        else -> Triple("未转换", colors.surfaceVariant, colors.onSurfaceVariant)
    }
    SheetPill(label, background, foreground)
}

@Composable
private fun SheetPill(label: String, background: Color, foreground: Color) {
    Surface(shape = CircleShape, color = background, contentColor = foreground) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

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
