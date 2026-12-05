package com.bd2toolsbox.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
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
    val meta = rememberUiRepositories().characterMetaRepository()

    val shown = remember(entries, filter, meta) {
        when (filter) {
            CharacterFilter.HAS_MODS -> entries.filter { it.hasMods }
            CharacterFilter.INSTALLED -> entries.filter { it.installedCount > 0 }
            // 附加数据里查不到的角色（那 12 个 NPC）在这三项下不出现 ——
            // 与其猜一个，不如让「男性」就只有确定是男性的那些。
            CharacterFilter.MALE -> entries.filter { meta.forCharacter(it.name)?.isMale == true }
            CharacterFilter.FEMALE -> entries.filter { meta.forCharacter(it.name)?.isFemale == true }
            CharacterFilter.COLLAB -> entries.filter { meta.forCharacter(it.name)?.isCollab == true }
            else -> entries
        }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val playable = remember(shown) { shown.filterNot { it.isNpc } }
    val npc = remember(shown) { shown.filter { it.isNpc } }
    val letters = remember(shown) { shown.map { initialOf(it.name) }.distinct() }
    val showIndex = letters.size > 1
    val bannerCount = if (onOpenPcExclusive != null) 1 else 0

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(end = if (showIndex) 24.dp else 0.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onOpenPcExclusive != null) {
                item(key = "pc-exclusive-banner") {
                    PcExclusiveBanner(activeCount = pcExclusiveActiveCount, onClick = onOpenPcExclusive)
                }
            }
            if (shown.isEmpty()) {
                item(key = "empty-characters") {
                    Box(
                        modifier = if (onOpenPcExclusive == null) Modifier.fillParentMaxSize()
                        else Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            when (filter) {
                                CharacterFilter.HAS_MODS -> "还没有任何 mod\n选好 mod 文件夹后会自动归到各角色下"
                                CharacterFilter.INSTALLED -> "还没有生效中的 mod"
                                CharacterFilter.MALE -> "没有匹配的男性角色"
                                CharacterFilter.FEMALE -> "没有匹配的女性角色"
                                CharacterFilter.COLLAB -> "没有匹配的联动角色"
                                else -> "角色表读取失败，请重启应用重试"
                            },
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            items(playable, key = { "playable:${it.name}" }) { entry ->
                CharacterRow(entry = entry, onClick = { onPickCharacter(entry.name) })
            }
            if (npc.isNotEmpty()) {
                item(key = "npc-header") {
                    Text(
                        "NPC（非可玩角色）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp)
                    )
                }
                items(npc, key = { "npc:${it.name}" }) { entry ->
                    CharacterRow(entry = entry, onClick = { onPickCharacter(entry.name) })
                }
            }
        }

        if (showIndex) {
            val activeLetter by remember(listState, playable, npc, bannerCount) {
                derivedStateOf {
                    val index = (listState.firstVisibleItemIndex - bannerCount).coerceAtLeast(0)
                    val entry = if (index < playable.size) {
                        playable[index]
                    } else {
                        npc.getOrNull((index - playable.size - 1).coerceAtLeast(0))
                    }
                    entry?.let { initialOf(it.name) }
                }
            }
            AlphabetIndex(
                letters = letters,
                activeLetter = activeLetter,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp, top = 12.dp, bottom = 12.dp),
                onPick = { letter ->
                    var target = playable.indexOfFirst { initialOf(it.name) == letter }
                    // NPC 前还有独立的分区标题；PC 横幅则在两个分区之前。
                    if (target < 0) {
                        val i = npc.indexOfFirst { initialOf(it.name) == letter }
                        if (i >= 0) target = playable.size + 1 + i
                    }
                    if (target >= 0) scope.launch { listState.animateScrollToItem(target + bannerCount) }
                }
            )
        }
        if (shown.isNotEmpty() && avatarSyncFailed) {
            AvatarSyncHint(onRetry = onRetryAvatarSync)
        }
    }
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

@Composable
private fun PcExclusiveBanner(activeCount: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = activeCount > 0
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.22f))
    ) {
        Row(
            modifier = Modifier
                .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.secondaryContainer)))
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "✨ 官方 PC 独占与反和谐",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (active) "已生效 $activeCount 项 · 点击管理或还原"
                    else "一键启用 v2.40 官方 _v3 无遮挡动画与去迷雾",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = colors.primary,
                contentColor = colors.onPrimary
            ) {
                Text(
                    if (active) "管理 ▸" else "开启 ▸",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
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
    Column(
        modifier = Modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onRetry)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "请检查网络",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "头像图源在 GitHub，取不到时显示占位图标",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "点按重试",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

private fun initialOf(name: String): Char {
    val c = name.trim().firstOrNull() ?: '#'
    return if (c.isLetter()) c.uppercaseChar() else '#'
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterRow(entry: CharacterEntry, onClick: () -> Unit) {
    val meta = rememberUiRepositories().characterMetaRepository()
    val nameCn = remember(entry.name, meta) { meta.forCharacter(entry.name)?.nameCn.orEmpty() }
    val colors = MaterialTheme.colorScheme

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CharacterAvatar(characterName = entry.name, size = 48.dp, cornerRadius = 12.dp)

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        entry.name,
                        modifier = Modifier.weight(2f, fill = false),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // 英文名与 mod 文件夹对应，中文名方便辨认角色。
                    if (nameCn.isNotBlank()) {
                        Text(
                            nameCn,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (entry.hasMods) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ModCategory.entries.forEach { cat ->
                            val count = entry.counts[cat] ?: 0
                            if (count > 0) CategoryBadge(cat, count)
                        }
                    }
                }
            }

            val installed = entry.installedCount > 0
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (installed || entry.hasMods) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (installed) colors.primary else colors.surfaceContainerHigh,
                        contentColor = if (installed) colors.onPrimary else colors.onSurfaceVariant
                    ) {
                        Text(
                            if (installed) "生效 ${entry.installedCount}" else "${entry.total} 项",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                }
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant
                )
            }
        }
    }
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
    Surface(
        color = background.copy(alpha = 0.65f),
        contentColor = foreground,
        shape = RoundedCornerShape(50)
    ) {
        Text(
            "$label $count",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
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
    Surface(
        modifier = modifier.width(22.dp).height(20.dp * letters.size + 8.dp),
        shape = RoundedCornerShape(50),
        color = colors.surfaceContainerHigh.copy(alpha = 0.75f)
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
                        .clickable { onPick(letter) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        letter.toString(),
                        modifier = if (active) {
                            Modifier.background(colors.primary, RoundedCornerShape(50))
                                .padding(horizontal = 3.dp)
                        } else Modifier,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) colors.onPrimary else colors.primary,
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
