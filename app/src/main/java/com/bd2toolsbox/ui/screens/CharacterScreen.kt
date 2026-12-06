package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bd2toolsbox.data.model.ModCategory
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.data.model.isUnknownCharacter
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import kotlinx.coroutines.launch

private val CharacterFilterHeight = 44.dp
private val CharacterDisplayCategories = listOf(ModCategory.CUTSCENE, ModCategory.ILLUST, ModCategory.DATING)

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
    ALL("全部"), FEMALE("♀ 女"), MALE("♂ 男"), COLLAB("✦ 联动"), NPC("NPC");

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
    // Each filter group counts matches for the search and the other group, not its own selection.
    val byCategory = remember(searched, category) { searched.filter(category::matches) }
    val byStatus = remember(searched, status) { searched.filter { status.matches(it.entry) } }
    val shown = remember(byStatus, category) { byStatus.filter(category::matches) }
    val (npc, playable) = remember(shown) { shown.partition { it.entry.isNpc } }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val chromePadding = LocalGlassChromePadding.current
    val filterTop = chromePadding.calculateTopPadding() + 8.dp
    val listTop = filterTop + CharacterFilterHeight + 8.dp
    val listBottom = chromePadding.calculateBottomPadding() + 8.dp
    val firstContentItem = if (onOpenPcExclusive != null) 1 else 0
    val showAvatarHint = avatarSyncFailed && shown.isNotEmpty()
    val firstRow = firstContentItem + if (showAvatarHint) 1 else 0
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
    val showIndex = shown.size >= 12 && letters.size > 1 && density.fontScale <= 1.3f
    val filterSelection = Triple(query, status, category)
    var lastSelection by remember { mutableStateOf(filterSelection) }
    LaunchedEffect(filterSelection) {
        if (lastSelection != filterSelection) {
            lastSelection = filterSelection
            if (listState.firstVisibleItemIndex >= firstContentItem) listState.scrollToItem(firstContentItem)
        }
    }

    Box(Modifier.fillMaxSize()) {
        GlassSubSceneHost(
            modifier = Modifier.fillMaxSize(),
            content = {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = listTop,
                        end = if (showIndex) 38.dp else 12.dp,
                        bottom = listBottom
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (onOpenPcExclusive != null) {
                        item(key = "pc-exclusive-strip") {
                            PcExclusiveStrip(activeCount = pcExclusiveActiveCount, onClick = onOpenPcExclusive)
                        }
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
            },
            floatingHeader = {
                CharacterFilters(
                    status = status,
                    category = category,
                    statusResults = byCategory,
                    categoryResults = byStatus,
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(start = 12.dp, top = filterTop, end = 12.dp),
                    onStatus = { status = if (it == status) CharacterModStatus.ALL else it },
                    onCategory = { category = it }
                )
            }
        )
        if (showIndex) {
            val activeLetter by remember(listState, initialsByRow) {
                derivedStateOf {
                    // Item offsets are relative to the end of the leading content padding.
                    listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
                        initialsByRow[item.index]?.takeIf { item.offset + item.size > 0 }
                    }
                }
            }
            AlphabetIndex(
                letters = letters,
                activeLetter = activeLetter,
                modifier = Modifier.align(Alignment.CenterEnd)
                    .padding(top = listTop + 4.dp, end = 5.dp, bottom = listBottom + 4.dp),
                onPick = { letter ->
                    letterTargets[letter]?.let { target ->
                        scope.launch { listState.scrollToItem(target) }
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
    modifier: Modifier,
    onStatus: (CharacterModStatus) -> Unit,
    onCategory: (CharacterCategory) -> Unit
) {
    val installedRoleCount = statusResults.count { it.entry.installedCount > 0 }
    val hasModsRoleCount = statusResults.count { it.entry.hasMods }
    val spacing = Arrangement.spacedBy(4.dp)
    LiquidGlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        elevation = GlassElevation.Floating
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(CharacterFilterHeight)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = spacing,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CharacterFilterPill("⚡ 已装 $installedRoleCount", status == CharacterModStatus.INSTALLED) {
                onStatus(CharacterModStatus.INSTALLED)
            }
            CharacterFilterPill("📦 有包 $hasModsRoleCount", status == CharacterModStatus.LOCAL) {
                onStatus(CharacterModStatus.LOCAL)
            }
            Spacer(
                Modifier.size(width = 1.dp, height = 16.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f))
            )
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = spacing,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CharacterCategory.entries.forEach { option ->
                    val count = categoryResults.count(option::matches)
                    CharacterFilterPill("${option.label} $count", category == option) { onCategory(option) }
                }
            }
        }
    }
}

@Composable
private fun CharacterFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    LiquidGlassPill(
        selected = selected,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun PcExclusiveStrip(activeCount: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = activeCount > 0
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        LiquidGlassCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(19.dp),
            elevation = GlassElevation.Subtle,
            active = active
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp), tint = colors.primary)
                Text(
                    "官方 PC 独占与反和谐",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (active) "生效 $activeCount 项" else "开启",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1
                )
                Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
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

@Composable
private fun CharacterRow(profile: CharacterProfile, onClick: () -> Unit) {
    val entry = profile.entry
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val installed = entry.installedCount > 0
    val name = profile.nameCn.ifBlank { entry.name }

    LiquidGlassCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        active = installed
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 62.dp)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CharacterAvatar(characterName = entry.name, size = 46.dp, cornerRadius = 14.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            name,
                            style = typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (profile.nameCn.isNotBlank() && profile.nameCn != entry.name) {
                            Text(
                                entry.name,
                                modifier = Modifier.weight(1f, fill = false),
                                style = typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (profile.isCollab) {
                        CharacterMicroBadge("✦ 联动", colors.tertiaryContainer, colors.onTertiaryContainer)
                    }
                }
                if (entry.hasMods) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        CharacterDisplayCategories.forEach { category ->
                            val count = entry.counts[category] ?: 0
                            if (count > 0) {
                                CategoryBadge(category, count, Modifier.weight(1f, fill = false))
                            }
                        }
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (installed || entry.hasMods) {
                    LiquidGlassPill(
                        active = installed,
                        contentColor = if (installed) colors.primary else colors.onSurfaceVariant
                    ) {
                        Text(
                            if (installed) "生效 ${entry.installedCount}" else "${entry.total} 套",
                            style = typography.labelSmall,
                            fontWeight = if (installed) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@Composable
private fun CategoryBadge(category: ModCategory, count: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val (label, background, foreground) = when (category) {
        ModCategory.CUTSCENE -> Triple("过场", colors.primaryContainer, colors.onPrimaryContainer)
        ModCategory.ILLUST -> Triple("立绘", colors.tertiaryContainer, colors.onTertiaryContainer)
        ModCategory.DATING -> Triple("心契", colors.secondaryContainer, colors.onSecondaryContainer)
        ModCategory.OTHER -> return
    }
    CharacterMicroBadge("$label $count", background, foreground, modifier)
}

@Composable
private fun CharacterMicroBadge(label: String, tint: Color, textColor: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.heightIn(min = 19.dp).background(tint, CircleShape).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = textColor,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 15.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
                            Modifier.background(colors.primaryContainer, CircleShape)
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
