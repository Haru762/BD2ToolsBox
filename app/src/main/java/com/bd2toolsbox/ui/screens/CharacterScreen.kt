package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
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
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.data.model.isUnknownCharacter
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.liquidGlass
import kotlinx.coroutines.launch

/**
 * 一个角色在列表里的呈现数据。
 *
 * [counts] 按类别统计该角色有多少个 mod，[installedCount] 是其中生效中的个数。
 * 两者都从已扫描到的 mod 算出来；角色本身则来自角色表，所以没有 mod 的角色也会列出。
 */
data class CharacterEntry(
    val name: String,
    val counts: Map<ModCategory, Int>,
    val installedCount: Int,
    /** NPC（商店/路人模型）：列表里作为单独分区排在最下面，不与可玩角色混排。 */
    val isNpc: Boolean = false
) {
    val total: Int get() = counts.values.sum()
    val hasMods: Boolean get() = total > 0
}

/**
 * 角色列表的筛选维度。
 *
 * 性别与联动来自随包的 `character_meta.json`（见 `data/repository/CharacterMetaRepository.kt`）——
 * 它覆盖 83 个角色，那 12 个 NPC（Guild Girl、Female Researcher 等）没有性别，
 * 所以「男性 + 女性」不等于全部，这三项都是「筛出确定符合的」。
 */
enum class CharacterFilter(val label: String, val ready: Boolean) {
    ALL("全部", true),
    HAS_MODS("有 mod", true),
    INSTALLED("已生效", true),
    MALE("男性", true),
    FEMALE("女性", true),
    COLLAB("联动", true),
}

/**
 * 按角色浏览的主界面。
 *
 * 起因：原先按「已转换产物 / PC 源文件」分成两页，那是按 mod 所处的加工阶段分的，
 * 而用户想的是「这个角色这套皮肤我有没有 mod、装没装」——「转换了没有」只是中间状态。
 * 所以这里以角色为主轴，转换与否降级成条目上的一个 tag（见 [CharacterSheet]）。
 *
 * 角色全量来自角色表（95 个），不只列有 mod 的 —— 这样也能看出自己还缺谁。
 */
@Composable
fun CharacterScreen(
    entries: List<CharacterEntry>,
    filter: CharacterFilter,
    onPickCharacter: (String) -> Unit,
    avatarSyncFailed: Boolean = false,
    onRetryAvatarSync: () -> Unit = {},
    pcExclusiveActiveCount: Int = 0,
    onOpenPcExclusive: (() -> Unit)? = null
) {
    CharacterScreen(
        entries = entries,
        filter = filter,
        onPickCharacter = onPickCharacter,
        searchQuery = "",
        avatarSyncFailed = avatarSyncFailed,
        onRetryAvatarSync = onRetryAvatarSync,
        pcExclusiveActiveCount = pcExclusiveActiveCount,
        onOpenPcExclusive = onOpenPcExclusive
    )
}

// 保留旧调用的尾随 lambda 指向头像重试。
@Composable
fun CharacterScreen(
    entries: List<CharacterEntry>,
    filter: CharacterFilter,
    onPickCharacter: (String) -> Unit,
    avatarSyncFailed: Boolean = false,
    onRetryAvatarSync: () -> Unit = {}
) {
    CharacterScreen(
        entries = entries,
        filter = filter,
        onPickCharacter = onPickCharacter,
        avatarSyncFailed = avatarSyncFailed,
        onRetryAvatarSync = onRetryAvatarSync,
        pcExclusiveActiveCount = 0,
        onOpenPcExclusive = null
    )
}

private enum class CharacterModStatus {
    ALL, INSTALLED, LOCAL;

    fun matches(entry: CharacterEntry): Boolean = when (this) {
        ALL -> true
        INSTALLED -> entry.installedCount > 0
        LOCAL -> entry.hasMods
    }
}

private enum class CharacterCategory(val label: String) {
    ALL("全部"), FEMALE("♀ 女性"), MALE("♂ 男性"), COLLAB("✦ 联动"), NPC("NPC·特殊");

    fun matches(profile: CharacterProfile): Boolean = when (this) {
        ALL -> true
        FEMALE -> profile.isFemale
        MALE -> profile.isMale
        COLLAB -> profile.isCollab
        NPC -> profile.entry.isNpc
    }
}

private data class CharacterProfile(
    val entry: CharacterEntry,
    val nameCn: String,
    val isFemale: Boolean,
    val isMale: Boolean,
    val isCollab: Boolean
) {
    fun matchesQuery(query: String, costumeNamesByCharacter: Map<String, Set<String>>): Boolean =
        entry.name.contains(query, ignoreCase = true) ||
            nameCn.contains(query, ignoreCase = true) ||
            costumeNamesByCharacter[entry.name].orEmpty().any { it.contains(query, ignoreCase = true) }
}

private const val CharacterFilterKey = "character-filters"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CharacterScreen(
    entries: List<CharacterEntry>,
    filter: CharacterFilter,
    onPickCharacter: (String) -> Unit,
    searchQuery: String,
    costumeNamesByCharacter: Map<String, Set<String>> = emptyMap(),
    avatarSyncFailed: Boolean = false,
    onRetryAvatarSync: () -> Unit = {},
    pcExclusiveActiveCount: Int = 0,
    onOpenPcExclusive: (() -> Unit)? = null
) {
    val meta = rememberUiRepositories().characterMetaRepository()
    val profiles = remember(entries, meta) {
        entries.map { entry ->
            val details = meta.forCharacter(entry.name)
            CharacterProfile(
                entry, details?.nameCn.orEmpty(), details?.isFemale == true,
                details?.isMale == true, details?.isCollab == true
            )
        }
    }
    var status by rememberSaveable(filter) {
        mutableStateOf(when (filter) {
            CharacterFilter.HAS_MODS -> CharacterModStatus.LOCAL
            CharacterFilter.INSTALLED -> CharacterModStatus.INSTALLED
            else -> CharacterModStatus.ALL
        })
    }
    var category by rememberSaveable(filter) {
        mutableStateOf(when (filter) {
            CharacterFilter.FEMALE -> CharacterCategory.FEMALE
            CharacterFilter.MALE -> CharacterCategory.MALE
            CharacterFilter.COLLAB -> CharacterCategory.COLLAB
            else -> CharacterCategory.ALL
        })
    }
    val query = searchQuery.trim()
    val searched = remember(profiles, query, costumeNamesByCharacter) {
        if (query.isEmpty()) profiles else profiles.filter { profile ->
            profile.matchesQuery(query, costumeNamesByCharacter)
        }
    }
    // Each row counts matches after applying search and the other row, not its own selection.
    val byCategory = remember(searched, category) { searched.filter(category::matches) }
    val byStatus = remember(searched, status) { searched.filter { status.matches(it.entry) } }
    val shown = remember(byStatus, category) { byStatus.filter(category::matches) }
    val (npc, playable) = remember(shown) { shown.partition { it.entry.isNpc } }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val filterPosition = if (onOpenPcExclusive != null) 1 else 0
    val showAvatarHint = avatarSyncFailed && shown.isNotEmpty()
    val firstRow = filterPosition + 1 + if (showAvatarHint) 1 else 0
    val initialsByRow = remember(playable, npc, firstRow) {
        buildMap {
            playable.forEachIndexed { index, profile -> put(firstRow + index, initialOf(profile.entry.name)) }
            npc.forEachIndexed { index, profile ->
                put(firstRow + playable.size + 1 + index, initialOf(profile.entry.name))
            }
        }
    }
    val letterTargets = remember(initialsByRow) {
        initialsByRow.entries.distinctBy { it.value }.associate { it.value to it.key }
    }
    val letters = remember(letterTargets) { letterTargets.keys.sortedBy { if (it == '#') Int.MAX_VALUE else it.code } }
    val showIndex = shown.size >= 12 && letters.size > 1 && LocalDensity.current.fontScale <= 1.3f
    val filterSelection = Triple(query, status, category)
    var lastSelection by remember { mutableStateOf(filterSelection) }
    LaunchedEffect(filterSelection) {
        if (lastSelection != filterSelection) {
            lastSelection = filterSelection
            if (listState.firstVisibleItemIndex >= filterPosition) listState.scrollToItem(filterPosition)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(end = if (showIndex) 26.dp else 0.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onOpenPcExclusive != null) {
                item(key = "pc-exclusive-banner") {
                    PcExclusiveBanner(activeCount = pcExclusiveActiveCount, onClick = onOpenPcExclusive)
                }
            }
            stickyHeader(key = CharacterFilterKey) {
                CharacterFilters(
                    status = status,
                    category = category,
                    statusResults = byCategory,
                    categoryResults = byStatus,
                    resultCount = shown.size,
                    onStatus = { status = if (it == status) CharacterModStatus.ALL else it },
                    onCategory = { category = it }
                )
            }
            if (showAvatarHint) {
                item(key = "avatar-hint") { AvatarSyncHint(onRetryAvatarSync) }
            }
            if (shown.isEmpty()) {
                item(key = "empty-characters") {
                    LiquidGlassCard(modifier = Modifier.fillMaxWidth(), elevation = GlassElevation.Subtle) {
                        Text(
                            text = when {
                                entries.isEmpty() -> "角色表读取失败，请重启应用重试"
                                query.isNotEmpty() -> "没有与「$query」匹配且符合当前筛选的角色"
                                category != CharacterCategory.ALL -> "当前分类下没有符合条件的角色"
                                status == CharacterModStatus.INSTALLED -> "还没有已装入游戏的角色 Mod"
                                status == CharacterModStatus.LOCAL -> "还没有本地 Mod 包，添加文件夹后会自动按角色整理"
                                else -> "没有符合条件的角色"
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            items(playable, key = { "playable:${it.entry.name}" }) { profile ->
                CharacterRow(profile = profile, onClick = { onPickCharacter(profile.entry.name) })
            }
            if (npc.isNotEmpty()) {
                item(key = "npc-header") {
                    Text(
                        "NPC 与剧情插画",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp).semantics { heading() }
                    )
                }
                items(npc, key = { "npc:${it.entry.name}" }) { profile ->
                    CharacterRow(profile = profile, onClick = { onPickCharacter(profile.entry.name) })
                }
            }
        }
        if (showIndex) {
            val activeLetter by remember(listState, initialsByRow) {
                derivedStateOf {
                    val visible = listState.layoutInfo.visibleItemsInfo
                    val filterEnd = visible.firstOrNull { it.key == CharacterFilterKey }?.let {
                        it.offset + it.size
                    } ?: 0
                    visible.firstNotNullOfOrNull { item ->
                        initialsByRow[item.index]?.takeIf { item.offset + item.size > filterEnd }
                    }
                }
            }
            AlphabetIndex(
                letters = letters,
                activeLetter = activeLetter,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 5.dp, top = 12.dp, bottom = 12.dp),
                onPick = { letter ->
                    letterTargets[letter]?.let { target ->
                        scope.launch {
                            val filterHeight = listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == CharacterFilterKey }?.size ?: 0
                            listState.scrollToItem(target, scrollOffset = -filterHeight)
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun CharacterFilters(
    status: CharacterModStatus,
    category: CharacterCategory,
    statusResults: List<CharacterProfile>,
    categoryResults: List<CharacterProfile>,
    resultCount: Int,
    onStatus: (CharacterModStatus) -> Unit,
    onCategory: (CharacterCategory) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val installedRoleCount = statusResults.count { it.entry.installedCount > 0 }
    val hasModsRoleCount = statusResults.count { it.entry.hasMods }
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = GlassElevation.Sheet,
        tint = colors.surfaceContainerLow
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            FilterPills {
                CharacterFilterPill(
                    "⚡ 已打 Mod ($installedRoleCount)",
                    selected = status == CharacterModStatus.INSTALLED,
                    tint = colors.primaryContainer.copy(alpha = 0.5f)
                ) { onStatus(CharacterModStatus.INSTALLED) }
                CharacterFilterPill("📦 有本地包 ($hasModsRoleCount)", status == CharacterModStatus.LOCAL) {
                    onStatus(CharacterModStatus.LOCAL)
                }
                CharacterFilterPill("全部状态", status == CharacterModStatus.ALL) {
                    onStatus(CharacterModStatus.ALL)
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("按性别划分", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text("显示 $resultCount 个", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            FilterPills {
                CharacterCategory.entries.forEach { option ->
                    val count = categoryResults.count(option::matches)
                    CharacterFilterPill("${option.label} ($count)", category == option) { onCategory(option) }
                }
            }
        }
    }
}

@Composable
private fun FilterPills(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .selectableGroup().padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun CharacterFilterPill(
    label: String,
    selected: Boolean,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit
) {
    LiquidGlassPill(selected = selected, tint = if (selected) Color.Unspecified else tint, onClick = onClick) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun PcExclusiveBanner(activeCount: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = activeCount > 0
    LiquidGlassCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        active = true,
        tint = lerp(colors.primaryContainer, colors.tertiaryContainer, 0.28f).copy(alpha = 0.72f)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(38.dp).liquidGlass(RoundedCornerShape(13.dp), GlassElevation.Subtle, active = true),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "官方 PC 独占与反和谐",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (active) "已生效 $activeCount 项 · 可管理或还原"
                    else "启用官方独占动画与去迷雾",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            LiquidGlassPill(
                active = true,
                tint = colors.primaryContainer,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(if (active) "管理" else "开启", fontWeight = FontWeight.SemiBold, maxLines = 1)
                Icon(Icons.Default.ChevronRight, null, Modifier.size(14.dp))
            }
        }
    }
}

/**
 * 「请检查网络」提示。
 *
 * 头像图源在 GitHub（raw.githubusercontent），国内直连常常整趟都拿不到 ——
 * 那时列表里是一整屏灰人形，看起来跟功能坏了一模一样。这里说清原因，
 * 并留一条重试的路：用户把网络弄好之后不该只能靠重启应用。
 */
@Composable
private fun AvatarSyncHint(onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = GlassElevation.Subtle,
        tint = colors.secondaryContainer.copy(alpha = 0.4f)
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "头像加载失败，请检查网络",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall
            )
            LiquidGlassPill(onClick = onRetry) { Text("重试") }
        }
    }
}

private fun initialOf(name: String): Char {
    val c = name.trim().firstOrNull() ?: '#'
    return if (c.isLetter()) c.uppercaseChar() else '#'
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterRow(profile: CharacterProfile, onClick: () -> Unit) {
    val entry = profile.entry
    val colors = MaterialTheme.colorScheme
    val installed = entry.installedCount > 0
    val dark = colors.background.luminance() < 0.5f

    LiquidGlassCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        active = installed
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CharacterAvatar(characterName = entry.name, size = 52.dp, cornerRadius = 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    profile.nameCn.ifBlank { entry.name },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (profile.nameCn.isNotBlank() && profile.nameCn != entry.name) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (installed) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (installed) {
                        CharacterBadge(
                            "已装 ${entry.installedCount}", colors.primaryContainer,
                            colors.onPrimaryContainer, active = true
                        )
                    }
                    if (profile.isFemale) {
                        CharacterBadge("♀ 女性", characterTagTint(colors.errorContainer, 345f, dark), colors.onSurface)
                    }
                    if (profile.isMale) {
                        CharacterBadge("♂ 男性", characterTagTint(colors.secondaryContainer, 204f, dark), colors.onSurface)
                    }
                    if (profile.isCollab) {
                        CharacterBadge("✦ 联动", characterTagTint(colors.tertiaryContainer, 40f, dark), colors.onSurface)
                    }
                    if (entry.isNpc) {
                        CharacterBadge("NPC", colors.surfaceContainerHigh, colors.onSurfaceVariant)
                    }
                    if (entry.hasMods) {
                        ModCategory.entries.forEach { category ->
                            val count = entry.counts[category] ?: 0
                            if (count > 0) CategoryBadge(category, count)
                        }
                    }
                }
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (installed) colors.onPrimaryContainer else colors.onSurfaceVariant
            )
        }
    }
}

private fun characterTagTint(container: Color, hue: Float, dark: Boolean): Color {
    val accent = if (dark) Color.hsv(hue, 0.53f, 0.35f) else Color.hsv(hue, 0.25f, 1f)
    return lerp(container, accent, 0.62f)
}

@Composable
private fun CategoryBadge(category: ModCategory, count: Int) {
    val colors = MaterialTheme.colorScheme
    val (label, background, foreground) = when (category) {
        ModCategory.CUTSCENE -> Triple("过场", colors.primaryContainer, colors.onPrimaryContainer)
        ModCategory.ILLUST -> Triple("立绘", colors.tertiaryContainer, colors.onTertiaryContainer)
        ModCategory.DATING -> Triple("心契", colors.secondaryContainer, colors.onSecondaryContainer)
        ModCategory.OTHER -> Triple("其他", colors.surfaceContainerHigh, colors.onSurfaceVariant)
    }
    CharacterBadge("$label $count", background, foreground)
}

@Composable
private fun CharacterBadge(label: String, tint: Color, textColor: Color, active: Boolean = false) {
    LiquidGlassPill(
        tint = tint,
        contentColor = textColor,
        active = active,
        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * 右侧首字母索引条。
 *
 * Compose 没有内置滚动条，所以自己画。做成字母而不是纯滑块，是因为角色名是英文、
 * 用户找的是「Justia 在哪」，按字母比按百分比位置直观。支持点按与竖向拖动。
 */
@Composable
private fun AlphabetIndex(
    letters: List<Char>,
    activeLetter: Char?,
    modifier: Modifier = Modifier,
    onPick: (Char) -> Unit
) {
    val latestOnPick by rememberUpdatedState(onPick)
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = modifier.width(22.dp).height(20.dp * letters.size + 8.dp),
        shape = CircleShape,
        tint = colors.surfaceContainerHigh.copy(alpha = 0.75f),
        elevation = GlassElevation.Subtle
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 4.dp)
                .pointerInput(letters) {
                    var previousIndex = -1
                    fun pickAt(y: Float) {
                        val index = (y / size.height.coerceAtLeast(1) * letters.size)
                            .toInt().coerceIn(letters.indices)
                        if (index != previousIndex) {
                            previousIndex = index
                            latestOnPick(letters[index])
                        }
                    }
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            previousIndex = -1
                            pickAt(offset.y)
                        },
                        onVerticalDrag = { change, _ -> pickAt(change.position.y) }
                    )
                }
        ) {
            letters.forEach { letter ->
                val active = letter == activeLetter
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clickable(role = Role.Button) { onPick(letter) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        letter.toString(),
                        modifier = if (active) {
                            Modifier.liquidGlass(CircleShape, GlassElevation.Subtle, active = true)
                                .padding(horizontal = 3.dp)
                        } else Modifier,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) colors.onPrimaryContainer else colors.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * 把 mod 列表汇总成角色条目。
 *
 * 角色全量来自角色表，mod 数量从已扫描的 mod 里统计；认不出角色的 mod 不在这里出现
 * （它们归到「全部」视图，见 ModScreen 的未识别分组）。扫描判为异常的同样不进 ——
 * 它连装都没法装，处理入口在「全部」视图顶部的异常区，不是这里。
 */
fun buildCharacterEntries(
    allCharacters: List<String>,
    npcCharacters: List<String>,
    mods: List<ModInfo>
): List<CharacterEntry> {
    val counts = HashMap<String, HashMap<ModCategory, Int>>()
    val installed = HashMap<String, Int>()
    for (m in mods) {
        if (isUnknownCharacter(m.character)) continue
        // 异常条目同样跳过：它不在任何角色下正常生效，计入只会让「这个角色有几个 mod」
        // 虚高 —— 处理在「全部」视图顶部的异常区（删除源文件），按角色计数不带它。
        // 「待更新」（游戏更新后 hash 目录名落后）也一样：它的处理入口是「全部」视图
        // 的待更新区（一键改名），在这里既看不见更新按钮、装入又会被拦。
        if (m.defect != null || m.outdatedCurrentHash != null) continue
        val name = m.character.trim()
        val cat = categoryOf(m.type, m.costume)
        counts.getOrPut(name) { HashMap() }.merge(cat, 1, Int::plus)
        if (m.installState == ModInstallState.INSTALLED) {
            installed.merge(name, 1, Int::plus)
        }
    }
    // 角色表里没收录、但 mod 解析出了名字的，也补进来，否则它的 mod 无处可寻；
    // 已在 npcCharacters 中的名字与 "Other" 归入底部 NPC/其他分区，不在可玩角色里重复出现。
    val npcSet = npcCharacters.toSet()
    val names = LinkedHashSet(allCharacters).apply {
        addAll(counts.keys.filter { it !in npcSet && it != "Other" })
    }
    val playable = names.map { n ->
        CharacterEntry(name = n, counts = counts[n] ?: emptyMap(), installedCount = installed[n] ?: 0)
    }.sortedBy { it.name.lowercase() }
    // NPC 分区：排在可玩角色之后。npc 名单里没收录、但 mod 解析出 npc 名字的
    // （characters.json 之外的），同样补进来
    val npcNames = LinkedHashSet(npcCharacters).apply {
        addAll(counts.keys.filter { it !in names })
    }.filter { it !in allCharacters }
    val npc = npcNames.map { n ->
        CharacterEntry(
            name = n, counts = counts[n] ?: emptyMap(),
            installedCount = installed[n] ?: 0, isNpc = true
        )
    }.sortedBy { it.name.lowercase() }
    return playable + npc
}
