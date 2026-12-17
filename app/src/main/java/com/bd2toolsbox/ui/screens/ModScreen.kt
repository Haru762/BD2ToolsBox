package com.bd2toolsbox.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.ResolutionState
import com.bd2toolsbox.data.model.categoryOf
import com.bd2toolsbox.data.model.isUnknownCharacter
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.feature.mods.CharacterGroup
import com.bd2toolsbox.feature.mods.ModListProjection
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassDropdownMenu
import com.bd2toolsbox.ui.components.LiquidGlassIconButton
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LiquidSegmentedSwitch
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import com.bd2toolsbox.ui.components.SkinThumbnail
import com.bd2toolsbox.ui.components.StatusBadge
import com.bd2toolsbox.ui.components.StatusTone
import com.bd2toolsbox.ui.components.bouncyPress
import com.bd2toolsbox.ui.components.liquidGlass
import com.bd2toolsbox.ui.dialogs.GlassAlertDialog
import com.bd2toolsbox.ui.dialogs.PcPluginInfoDialog
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trModName
import com.bd2toolsbox.ui.i18n.trRuntime
import com.valentinilk.shimmer.shimmer
import kotlinx.coroutines.launch

private val ModListCardShape = RoundedCornerShape(20.dp)
private val ModThumbnailShape = RoundedCornerShape(12.dp)
private val ModSelectionFabHeight = 56.dp
private val ModSelectionFabMargin = 16.dp
private const val ModCharacterHeaderContentType = "character-header"
private val PrimaryModFilters = listOf(null, ModInstallState.INSTALLED, ModInstallState.NOT_INSTALLED)

internal data class ModAlphabetIndexModel(
    val letters: List<Char>,
    val letterTargets: Map<Char, Int>,
    val initialsByRow: Map<Int, Char>
)

internal fun buildModAlphabetIndex(
    abnormalCount: Int,
    abnormalExpanded: Boolean,
    outdatedCount: Int,
    outdatedExpanded: Boolean,
    unknownCount: Int,
    unknownExpanded: Boolean,
    characterGroups: List<CharacterGroup>
): ModAlphabetIndexModel {
    var cursor = 0
    if (abnormalCount > 0) cursor += 1 + if (abnormalExpanded) abnormalCount else 0
    if (outdatedCount > 0) cursor += 1 + if (outdatedExpanded) outdatedCount else 0
    if (unknownCount > 0) cursor += 1 + if (unknownExpanded) unknownCount else 0

    val targets = linkedMapOf<Char, Int>()
    val initialsByRow = linkedMapOf<Int, Char>()
    characterGroups.forEach { cg ->
        val letter = initialOfCharacterName(cg.character, isUnknown = cg.isUnknown)
        val headerIndex = cursor
        targets.putIfAbsent(letter, headerIndex)
        val span = 1 + cg.groups.sumOf { it.mods.size }
        for (row in headerIndex until headerIndex + span) {
            initialsByRow[row] = letter
        }
        cursor += span
    }
    val letters = targets.keys.sortedBy { if (it == '#') Int.MAX_VALUE else it.code }
    return ModAlphabetIndexModel(letters, targets, initialsByRow)
}

@Composable
fun ModScreen(state: ModScreenState, events: ModScreenEvents) = ModScreen(
    state = state,
    events = events,
    queuedModUris = emptySet(),
    isConversionQueueOpen = false
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ModScreen(
    state: ModScreenState,
    events: ModScreenEvents,
    queuedModUris: Set<String> = emptySet(),
    isConversionQueueOpen: Boolean = false
) {
    // T28：页面不再接收 MainViewModel —— 只读 state、只发 events。
    // 采集与装配在 ModRoute（它才知道 kindFilter 与各导航回调）。
    val modSourceDirectoryUri = state.modSourceDirectoryUri
    // 收窄（kindFilter）已在 Route 侧做完：后续所有计数（全选三态、筛选 chip）都基于
    // 这份收窄后的列表，否则会出现「本页看不到的条目也被算进全选」这类错位。
    val modsList = state.modsList
    val allMods = state.allMods
    val stateFilter = state.stateFilter
    // —— 四区划分：正常 / 异常 / 待更新 / 未识别 ——
    // T28：划分与角色分组已抽成纯投影（feature/mods/ModUiState.kt），可在 JVM 单测里验证；
    // 这里只消费结果，不再在 Composable 里写筛选逻辑。
    val sections = remember(modsList, allMods) { ModListProjection.sections(modsList, allMods) }
    val abnormalMods = sections.abnormal
    val outdatedMods = sections.outdated
    val unknownMods = sections.unknown
    val normalAllMods = sections.normalAll
    val characterGroups = sections.characterGroups

    // —— 顶部折叠区：交互状态与新增提醒 ——
    // 展开状态放 LazyColumn 外 remember：列表滚动/重组时不会跟着重建，
    // 收起/展开才稳定（GuideScreen 分类树同款）。默认收起 —— 这几区是「需要时再看」，
    // 摊开只会挡在正常列表前面。
    var abnormalExpanded by remember { mutableStateOf(false) }
    var outdatedExpanded by remember { mutableStateOf(false) }
    var unknownExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    // 上一轮的异常数；列表是启动扫描后从空填起来的，冷启动时存量异常也会走一次 0→N
    // —— 这一声就当「顶部多了个折叠区」的指引（否则存量用户根本不知道往哪看）。
    // 之后只有比上一轮多才算新情况（游戏更新后重扫常会一次多出一批）。
    // 基准用未筛选的 allMods 计数：搜索词/状态筛选一变，筛选后的 abnormalMods 计数
    // 会跟着跳，拿它当基准会把「改了下筛选」误报成「新增异常」。
    var lastAbnormalCount by remember { mutableIntStateOf(-1) }
    val abnormalTotal = remember(allMods) { allMods.count { it.defect != null } }
    LaunchedEffect(abnormalTotal) {
        if (lastAbnormalCount >= 0 && abnormalTotal > lastAbnormalCount) {
            val delta = abnormalTotal - lastAbnormalCount
            snackbarHostState.showSnackbar(
                I18n.tr("新增 $delta 个异常 mod，已折叠在顶部", "$delta invalid mod(s) found (collapsed at top)")
            )
        }
        lastAbnormalCount = abnormalTotal
    }
    // 「待更新」区同样默认收起，且它往往是游戏更新后**突然**多出一大批 ——
    // 不指一下的话，用户只会看到正常列表里少了东西，不知道顶部有个一键修复。
    var lastOutdatedCount by remember { mutableIntStateOf(-1) }
    val outdatedTotal = remember(allMods) { allMods.count { it.outdatedCurrentHash != null } }
    LaunchedEffect(outdatedTotal) {
        if (lastOutdatedCount >= 0 && outdatedTotal > lastOutdatedCount) {
            val delta = outdatedTotal - lastOutdatedCount
            snackbarHostState.showSnackbar(
                I18n.tr("检测到 $delta 个 mod 待更新，可在顶部一键修复", "$delta mod(s) need hash update (fix at top)")
            )
        }
        lastOutdatedCount = outdatedTotal
    }
    // 待删源文件的异常条目；非空即弹确认框。删除动的是用户文件、不可恢复，
    // 任何路径都不允许点了就删（确认框见 ModScreen 末尾）。
    var pendingDeleteMod by remember { mutableStateOf<ModInfo?>(null) }
    // 「全部删除」的确认框开关（异常区头按钮）。同样必须先确认再动文件。
    var showDeleteAllAbnormal by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val selectedMods = state.selectedMods
    val isLoading = state.isLoading
    // 待更新区正在改名：按钮置灰，防重复点（改名本身很快，不需要进度条）
    val isUpdatingOutdated = state.isUpdatingOutdated
    // 异常区正在整批删除：区头「全部删除」置灰，防重入
    val isDeletingAbnormal = state.isDeletingAbnormal
    val showShimmer = state.showShimmer
    // 搜索框已上移到 MainActivity 的顶栏（展开与否也归那里管），这里只留查询词：
    // 空态要说「没有名称包含 xxx 的 mod」，删除异常区的文案也要看当前有没有搜索条件。
    val searchQuery = state.searchQuery

    val filterKey = searchQuery to stateFilter
    var lastFilterKey by remember { mutableStateOf(filterKey) }
    LaunchedEffect(filterKey) {
        if (lastFilterKey != filterKey) {
            lastFilterKey = filterKey
            listState.scrollToItem(0)
        }
    }

    val alphabetIndex = remember(
        abnormalMods.size, abnormalExpanded,
        outdatedMods.size, outdatedExpanded,
        unknownMods.size, unknownExpanded,
        characterGroups
    ) {
        buildModAlphabetIndex(
            abnormalMods.size, abnormalExpanded,
            outdatedMods.size, outdatedExpanded,
            unknownMods.size, unknownExpanded,
            characterGroups
        )
    }
    val showIndex = modSourceDirectoryUri != null &&
        !showShimmer &&
        modsList.isNotEmpty() &&
        alphabetIndex.letters.size > 1 &&
        (characterGroups.size >= 4 || sections.normal.size >= 8) &&
        density.fontScale <= 1.3f

    // M3 1.3 起「是否在刷新」由调用方持有（旧 state.isRefreshing/endRefresh 已移除）。
    val pullToRefreshState = rememberPullToRefreshState()
    var pullRefreshing by remember { mutableStateOf(false) }
    // M3 指示器 rest 态的圆停在锚点上方一个身位处，锚点要贴窗口顶端才出得了屏。
    // 量出本屏内容 Box 距窗口顶端的距离存进来，指示器用它做负偏移补偿（见下方
    // PullToRefreshDefaults.Indicator）；初值取一个必在屏外的量，首帧量测完成前先藏住。
    var boxTopInWindow by remember { mutableFloatStateOf(10_000f) }
    val onPullRefresh: () -> Unit = {
        pullRefreshing = true
        // 下拉刷新重扫的是「记住的所有目录」，不是当前第一个 ——
        // 多目录合并之后，只扫一个会让另外几个目录的 mod 凭空消失。
        events.onRescan()
        // 死角：一个目录都没记住时 rescanAllModSources 直接 break、isLoading 根本
        // 不翻，下面的收起等不到触发，转圈会卡死 —— 这里手动收掉。
        if (state.modSourceDirs.isEmpty()) pullRefreshing = false
    }

    var sawLoadingSincePull by remember { mutableStateOf(false) }
    LaunchedEffect(pullRefreshing, isLoading) {
        if (!pullRefreshing) {
            sawLoadingSincePull = false
        } else if (isLoading) {
            sawLoadingSincePull = true
        } else if (sawLoadingSincePull) {
            pullRefreshing = false
            sawLoadingSincePull = false
        } else {
            kotlinx.coroutines.delay(150)
            pullRefreshing = false
        }
    }

    val chromePadding = LocalGlassChromePadding.current
    val chromeTop = chromePadding.calculateTopPadding()
    val chromeBottom = chromePadding.calculateBottomPadding()
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val contentTop = chromeTop + with(density) { headerHeightPx.toDp() }

    val hasSelection = selectedMods.isNotEmpty()
    val contentBottom = chromeBottom +
        (if (hasSelection) ModSelectionFabHeight + ModSelectionFabMargin else 0.dp)
    Box(Modifier.fillMaxSize()) {
        GlassSubSceneHost(
            modifier = Modifier
                .fillMaxSize()
                .pullToRefresh(
                    isRefreshing = pullRefreshing,
                    state = pullToRefreshState,
                    onRefresh = onPullRefresh
                )
                .onGloballyPositioned { boxTopInWindow = it.positionInWindow().y },
            content = {
                if (modSourceDirectoryUri == null || (!showShimmer && modsList.isEmpty())) {
                    Box(Modifier.fillMaxSize().padding(top = contentTop, bottom = contentBottom)) {
                        when {
                            modSourceDirectoryUri == null -> WelcomeScreen(events.onSelectModSource)
                            searchQuery.isNotEmpty() -> NoSearchResultsScreen(searchQuery)
                            stateFilter != null -> NoFilterResultsScreen()
                            else -> EmptyModsScreen(null)
                        }
                    }
                } else if (showShimmer) {
                    ShimmerLoadingScreen(
                        contentPadding = PaddingValues(top = contentTop + 8.dp, bottom = contentBottom + 8.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(
                            end = if (showIndex) 26.dp else 0.dp,
                            top = contentTop + 8.dp,
                            bottom = contentBottom + (if (hasSelection) 8.dp else 12.dp)
                        )
                    ) {
                        // —— 折叠区：异常 → 待更新 → 未识别 ——
                        // 各区头带计数，整条可点；N == 0 的区整段不渲染。
                        if (abnormalMods.isNotEmpty()) {
                            item(key = "top-abnormal") {
                                CollapsibleSectionHeader(
                                    label = tr("异常mod", "Invalid Mods"),
                                    count = abnormalMods.size,
                                    icon = Icons.Default.ErrorOutline,
                                    iconContainer = MaterialTheme.colorScheme.errorContainer,
                                    iconContent = MaterialTheme.colorScheme.onErrorContainer,
                                    expanded = abnormalExpanded,
                                    onClick = { abnormalExpanded = !abnormalExpanded },
                                    trailing = {
                                        LiquidGlassPill(
                                            onClick = { showDeleteAllAbnormal = true },
                                            enabled = !isDeletingAbnormal,
                                            tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                if (isDeletingAbnormal) tr("删除中…", "Deleting…") else tr("全部删除", "Delete All"),
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                )
                            }
                            if (abnormalExpanded) {
                                items(
                                    items = abnormalMods,
                                    key = { mod -> "abn:${mod.uri}" }
                                ) { mod ->
                                    AbnormalModRow(
                                        mod = mod,
                                        onDelete = { pendingDeleteMod = mod }
                                    )
                                }
                            }
                        }
                        if (outdatedMods.isNotEmpty()) {
                            item(key = "top-outdated") {
                                CollapsibleSectionHeader(
                                    label = tr("待更新", "Needs Update"),
                                    count = outdatedMods.size,
                                    icon = Icons.Default.Update,
                                    iconContainer = MaterialTheme.colorScheme.tertiaryContainer,
                                    iconContent = MaterialTheme.colorScheme.onTertiaryContainer,
                                    expanded = outdatedExpanded,
                                    onClick = { outdatedExpanded = !outdatedExpanded },
                                    trailing = {
                                        LiquidGlassPill(
                                            onClick = { events.onUpdateAllOutdated() },
                                            enabled = !isUpdatingOutdated,
                                            tint = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.68f),
                                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                tr("一键更新", "Update All"),
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                )
                            }
                            if (outdatedExpanded) {
                                items(
                                    items = outdatedMods,
                                    key = { mod -> "out:${mod.uri}" }
                                ) { mod ->
                                    OutdatedModRow(
                                        mod = mod,
                                        updating = isUpdatingOutdated,
                                        onUpdate = { events.onUpdateOutdated(mod) }
                                    )
                                }
                            }
                        }
                        if (unknownMods.isNotEmpty()) {
                            item(key = "top-unknown") {
                                CollapsibleSectionHeader(
                                    label = tr("未识别", "Unrecognized"),
                                    count = unknownMods.size,
                                    icon = Icons.AutoMirrored.Filled.HelpOutline,
                                    iconContainer = MaterialTheme.colorScheme.secondaryContainer,
                                    iconContent = MaterialTheme.colorScheme.onSecondaryContainer,
                                    expanded = unknownExpanded,
                                    onClick = { unknownExpanded = !unknownExpanded }
                                )
                            }
                            if (unknownExpanded) {
                                items(
                                    items = unknownMods,
                                    key = { mod -> "unk:${mod.uri}" }
                                ) { mod ->
                                    UnknownModRow(
                                        mod = mod,
                                        onInstallConverted = if (mod.kind == ModKind.CONVERTED_BUNDLE &&
                                            mod.resolutionState == ResolutionState.KNOWN &&
                                            mod.defect == null && mod.outdatedCurrentHash == null
                                        ) {
                                            { events.onInstallConverted(listOf(mod)) }
                                        } else null,
                                        onDelete = { pendingDeleteMod = mod }
                                    )
                                }
                            }
                        }

                        characterGroups.forEach { cg ->
                            // 只有角色这一级 sticky。两级都 sticky 的话，Compose 会让
                            // 后出现的 header 把前一个顶走 —— 角色名一滚就没了，
                            // 而「当前看的是谁」恰恰是这个列表最需要一直可见的信息。
                            val headerKey = "char:${cg.character}"
                            stickyHeader(key = headerKey, contentType = ModCharacterHeaderContentType) {
                                CharacterHeader(
                                    group = cg,
                                    selectedMods = selectedMods,
                                    onToggleAll = events.onToggleSelectAllForUris,
                                    modifier = Modifier
                                        .zIndex(1f)
                                        .offset {
                                            IntOffset(
                                                x = 0,
                                                y = listState.layoutInfo.characterHeaderOffset(
                                                    headerKey, contentTop.roundToPx()
                                                )
                                            )
                                        }
                                )
                            }
                            // 去掉二级标题，但保留投影后的类别、皮肤顺序。
                            cg.groups.forEach { bg ->
                                val sharedBundle = bg.totalInBundle > bg.mods.size
                                val bundleUninstallHash = bg.hash.takeUnless { it == "未知" || it == "无效" }
                                val onUninstallBundle = bundleUninstallHash?.let { hash ->
                                    { events.onUninstallRequest(hash) }
                                }
                                items(
                                    items = bg.mods,
                                    key = { mod -> mod.uri.toString() }
                                ) { modInfo ->
                                    ModCard(
                                        modInfo = modInfo,
                                        isSelected = modInfo.uri in selectedMods,
                                        onToggleSelection = { events.onToggleSelection(modInfo.uri) },
                                        onPreview = { events.onPreview(modInfo) },
                                        // 只有确实生效中的才给移除入口 —— 未装的没什么可移除，
                                        // 状态未知时贸然还原反而可能盖掉别的东西
                                        onRemove = if (modInfo.installState == ModInstallState.INSTALLED) {
                                            { events.onRemoveModRequest(modInfo) }
                                        } else null,
                                        // 重命名只对已转换产物有意义：PC mod 的名字就是文件夹名，
                                        // 产物的名字才是从 hash 反查出来的、可能需要人工订正
                                        onRename = if (modInfo.kind == ModKind.CONVERTED_BUNDLE) {
                                            { events.onRenameRequest(modInfo) }
                                        } else null,
                                        onHide = { events.onHideMod(modInfo) },
                                        onDeleteFolder = { events.onDeleteFolderRequest(modInfo) },
                                        sharedBundle = sharedBundle,
                                        onUninstallBundle = onUninstallBundle,
                                        isQueued = modInfo.uri.toString() in queuedModUris
                                    )
                                }
                            }
                        }
                    }
                }
            },
            floatingHeader = {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = chromeTop)
                        .onSizeChanged { headerHeightPx = it.height }
                ) {
                    // 全选只操作筛选后可勾选的条目，三态计数也用相同口径。
                    val selectableMods = remember(modsList) { modsList.filter { it.isSelectable() } }
                    val selectedModsCount = selectableMods.count { it.uri in selectedMods }

                    StateFilterRow(
                        allMods = allMods,
                        normalAllMods = normalAllMods,
                        current = stateFilter,
                        onSelect = { events.onSetStateFilter(it) },
                        selectedCount = selectedModsCount,
                        selectAllState = selectAllState(selectedModsCount, selectableMods.size),
                        selectAllEnabled = selectableMods.isNotEmpty(),
                        onSelectAll = { events.onToggleSelectAll() }
                    )

                    // 目录重扫进度条：用户反馈「点了重新扫描不知道有没有开始」。
                    // 位置按用户要求 —— 分类筛选行下方、异常区上方的那条空间。
                    // 不占独立高度：不扫时整条不渲染，列表布局不跳动。
                    state.modScanProgress?.let { progress ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 6.dp)
                                .liquidGlass(elevation = GlassElevation.Subtle)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                progress = {
                                    if (progress.totalDirs > 0)
                                        progress.doneDirs.toFloat() / progress.totalDirs
                                    else 0f
                                },
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                tr("正在扫描：${trRuntime(progress.stage)}", "Scanning: ${trRuntime(progress.stage)}"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                // Keep the indicator's resting position out of the window.
                PullToRefreshDefaults.Indicator(
                    state = pullToRefreshState,
                    isRefreshing = pullRefreshing,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .graphicsLayer { translationY = -boxTopInWindow }
                )

                Column(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .padding(bottom = chromeBottom),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Keeping the snackbar in this stack prevents it covering the action.
                    SnackbarHost(snackbarHostState)
                    AnimatedVisibility(
                        visible = hasSelection,
                        enter = scaleIn(animationSpec = spring(dampingRatio = 0.7f, stiffness = 500f)) + fadeIn(),
                        exit = scaleOut() + fadeOut(),
                        modifier = Modifier.align(Alignment.End).padding(
                            start = ModSelectionFabMargin,
                            end = ModSelectionFabMargin,
                            bottom = ModSelectionFabMargin
                        )
                    ) {
                        ModSelectionFab(modsList, selectedMods, events, isConversionQueueOpen)
                    }
                }
            }
        )
        if (showIndex) {
            val activeLetter by remember(listState, alphabetIndex.initialsByRow) {
                derivedStateOf {
                    listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
                        alphabetIndex.initialsByRow[item.index]?.takeIf { item.offset + item.size > 0 }
                    }
                }
            }
            AlphabetIndex(
                letters = alphabetIndex.letters,
                activeLetter = activeLetter,
                modifier = Modifier.align(Alignment.CenterEnd)
                    .padding(top = contentTop + 12.dp, end = 5.dp, bottom = contentBottom + 12.dp),
                onPick = { letter ->
                    alphabetIndex.letterTargets[letter]?.let { target ->
                        scope.launch { listState.scrollToItem(target) }
                    }
                }
            )
        }
    }

    pendingDeleteMod?.let { mod ->
        val isSourceRoot = state.isSourceRoot(mod.uri)
        if (isSourceRoot) {
            GlassAlertDialog(
                onDismissRequest = { pendingDeleteMod = null },
                icon = {
                    Icon(
                        Icons.Default.FolderOff,
                        contentDescription = tr("源文件夹", "Source folder"),
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = { Text(tr("这个不能在这里删", "Cannot Delete Root Folder Here")) },
                text = {
                    Text(
                        tr(
                            "「${mod.name}」就是 mod 源文件夹本身，删它会连同整个文件夹（可能还有别的 mod）一起删掉。要处理它请到文件管理器里操作。",
                            "\"${mod.name}\" is an authorized root Mod folder itself. Deleting it would wipe the entire folder and other mods inside. Please manage it in your file manager."
                        ),
                        textAlign = TextAlign.Center
                    )
                },
                confirmButton = {
                    LiquidGlassPill(onClick = { pendingDeleteMod = null }) {
                        Text(tr("知道了", "Got It"))
                    }
                }
            )
            return@let
        }
        GlassAlertDialog(
            onDismissRequest = { pendingDeleteMod = null },
            icon = {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = tr("删除", "Delete"),
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text(tr("删除源文件？", "Delete Source Files?")) },
            text = {
                Text(
                    tr(
                        "将永久删除「${mod.name}」的源文件，此操作不可恢复。只删这一个 mod，同一目录里的其他 mod 不受影响。",
                        "Permanently delete source files of \"${mod.name}\"? This cannot be undone. Other mods in the same folder will not be affected."
                    ),
                    textAlign = TextAlign.Center
                )
            },
            confirmButton = {
                LiquidGlassPill(
                    onClick = {
                        val target = mod
                        pendingDeleteMod = null
                        events.onDeleteModFolder(target) { _, msg ->
                            scope.launch { snackbarHostState.showSnackbar(I18n.localizeRuntimeNonNull(msg)) }
                        }
                    },
                    tint = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Text(tr("删除", "Delete"))
                }
            },
            dismissButton = {
                LiquidGlassPill(onClick = { pendingDeleteMod = null }) {
                    Text(tr("取消", "Cancel"))
                }
            }
        )
    }

    if (showDeleteAllAbnormal) {
        val targets = abnormalMods
        val narrowed = searchQuery.isNotEmpty() || stateFilter != null
        GlassAlertDialog(
            onDismissRequest = { showDeleteAllAbnormal = false },
            icon = {
                Icon(
                    Icons.Default.DeleteSweep,
                    contentDescription = tr("全部删除", "Delete All"),
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text(tr("删除 ${targets.size} 个异常 mod？", "Delete ${targets.size} Invalid Mod(s)?")) },
            text = {
                Text(
                    if (isEnUi()) {
                        buildString {
                            append("Permanently delete source files for these ${targets.size} invalid item(s)? This cannot be undone. ")
                            if (narrowed) append("Only the items matching your current search/filter will be deleted. ")
                            append("Other mods in the same folder will not be affected.")
                        }
                    } else {
                        buildString {
                            append("将永久删除这 ${targets.size} 个条目的源文件，此操作不可恢复。")
                            if (narrowed) append("当前列表有搜索或筛选条件，只删看得见的这些。")
                            append("它们都装不进游戏（资源已下架、文件损坏等），删掉可让列表清爽；")
                            append("同一目录里的其他 mod 不受影响。")
                        }
                    },
                    textAlign = TextAlign.Center
                )
            },
            confirmButton = {
                LiquidGlassPill(
                    onClick = {
                        showDeleteAllAbnormal = false
                        events.onDeleteAbnormalMods(targets)
                    },
                    tint = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Text(tr("全部删除", "Delete All"))
                }
            },
            dismissButton = {
                LiquidGlassPill(onClick = { showDeleteAllAbnormal = false }) {
                    Text(tr("取消", "Cancel"))
                }
            }
        )
    }
}

@Composable
private fun ModSelectionFab(
    modsList: List<ModInfo>,
    selectedMods: Set<Uri>,
    events: ModScreenEvents,
    isConversionQueueOpen: Boolean
) {
    // 已转换产物可直接装入；只要混入 PC 源文件，就必须走转换流程。
    val chosen = remember(modsList, selectedMods) { modsList.filter { it.uri in selectedMods } }
    val allConverted = chosen.isNotEmpty() && chosen.all { it.kind == ModKind.CONVERTED_BUNDLE }
    // Keep the glass rim without drawing its exterior shadow.
    LiquidGlassCard(
        modifier = Modifier.height(ModSelectionFabHeight).widthIn(min = 80.dp).clip(CircleShape),
        shape = CircleShape,
        elevation = GlassElevation.Floating,
        active = true,
        onClick = {
            events.onRequestNotification()
            if (allConverted) events.onInstallConverted(chosen)
            else events.onInitiateBatchRepack()
        }
    ) {
        Row(
            modifier = Modifier.fillMaxHeight().padding(start = 16.dp, end = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                when {
                    isConversionQueueOpen -> Icons.AutoMirrored.Filled.PlaylistAdd
                    allConverted -> Icons.AutoMirrored.Filled.DriveFileMove
                    else -> Icons.Default.Done
                },
                contentDescription = null
            )
            Text(
                when {
                    isConversionQueueOpen -> tr("加入队列 (${chosen.size})", "Queue (${chosen.size})")
                    allConverted -> tr("直接装入", "Install Directly")
                    else -> tr("转换所选", "Convert & Install")
                },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 主筛选计入折叠区；辅助筛选只反映正常列表里的装入状态。 */
@Composable
private fun StateFilterRow(
    allMods: List<ModInfo>,
    normalAllMods: List<ModInfo>,
    current: ModInstallState?,
    onSelect: (ModInstallState?) -> Unit,
    selectedCount: Int,
    selectAllState: ToggleableState,
    selectAllEnabled: Boolean,
    onSelectAll: () -> Unit
) {
    if (allMods.isEmpty()) return

    val counts = remember(allMods) {
        allMods.groupingBy { it.installState }.eachCount()
    }
    val warningCounts = remember(normalAllMods) {
        normalAllMods.groupingBy { it.installState }.eachCount()
    }
    val extraFilters = listOf(
        ModInstallState.STALE to tr("需重新应用", "Needs Reapply"),
        ModInstallState.MODIFIED_BY_OTHER to tr("被其他工具修改", "Modified Externally")
    ).filter { (state, _) -> (warningCounts[state] ?: 0) > 0 }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(42.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidSegmentedSwitch(
                items = PrimaryModFilters,
                selected = current,
                onSelect = { onSelect(it.takeUnless { current == it }) },
                modifier = Modifier.weight(1f),
                height = 42.dp
            ) { state, selected ->
                val (label, count) = when (state) {
                    ModInstallState.INSTALLED -> tr("已装", "Active") to (counts[state] ?: 0)
                    ModInstallState.NOT_INSTALLED -> tr("未装", "Inactive") to (counts[state] ?: 0)
                    else -> tr("全部", "All") to allMods.size
                }
                Text(
                    text = "$label $count",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            SelectAllPill(
                count = selectedCount,
                state = selectAllState,
                enabled = selectAllEnabled,
                onClick = onSelectAll
            )
        }
        if (extraFilters.isNotEmpty()) {
            Row(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                extraFilters.forEach { (state, label) ->
                    LiquidGlassPill(
                        modifier = Modifier.weight(1f, fill = false).height(36.dp),
                        selected = current == state,
                        onClick = { onSelect(state.takeUnless { current == state }) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "$label ${warningCounts.getValue(state)}",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectAllPill(count: Int, state: ToggleableState, enabled: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val selectAllDesc = tr("全选", "Select All")
    LiquidGlassPill(
        modifier = Modifier.height(36.dp)
            .bouncyPress(interactionSource, enabled = enabled)
            .clip(CircleShape)
            .triStateToggleable(
                state = state,
                enabled = enabled,
                role = Role.Checkbox,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .semantics { contentDescription = selectAllDesc },
        active = state != ToggleableState.Off,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Icon(
            imageVector = when (state) {
                ToggleableState.On -> Icons.Default.CheckBox
                ToggleableState.Off -> Icons.Default.CheckBoxOutlineBlank
                ToggleableState.Indeterminate -> Icons.Default.IndeterminateCheckBox
            },
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = if (count > 0) tr("已选 $count", "$count Selected") else selectAllDesc,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1
        )
    }
}

private fun ModInfo.isSelectable(): Boolean =
    resolutionState == ResolutionState.KNOWN &&
        defect == null &&
        outdatedCurrentHash == null &&
        !isUnknownCharacter(character)

private fun selectAllState(selectedCount: Int, total: Int): ToggleableState = when {
    selectedCount == 0 -> ToggleableState.Off
    selectedCount == total -> ToggleableState.On
    else -> ToggleableState.Indeterminate
}

@Composable
fun NoFilterResultsScreen() {
    ModEmptyPane(
        Icons.Default.FilterAltOff,
        tr("该状态下没有 mod", "No Mods Match Filter"),
        tr("试试其他状态，或切回「全部」。", "Try another status filter or switch back to \"All\".")
    )
}

@Composable
fun NoSearchResultsScreen(query: String) {
    ModEmptyPane(
        Icons.Default.SearchOff,
        tr("无结果", "No Results"),
        tr("没有名称、角色或皮肤包含「$query」的 mod。", "No mods found matching \"$query\".")
    )
}

@Composable
fun WelcomeScreen(onSelectFolder: () -> Unit) {
    ModEmptyPane(
        Icons.Default.Folder,
        tr("欢迎使用！", "Welcome!"),
        tr("选择存放 Brown Dust 2 Mod 的文件夹，子文件夹也会自动扫描。", "Select the folder where your Brown Dust 2 mods are stored. Subfolders and ZIP archives are scanned automatically.")
    ) {
        LiquidGlassPill(active = true, onClick = onSelectFolder) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(tr("选择 mod 文件夹", "Select Mod Folder"))
        }
    }
}

@Composable
fun EmptyModsScreen(kind: ModKind?) {
    when (kind) {
        ModKind.CONVERTED_BUNDLE -> ModEmptyPane(
            Icons.Default.PhoneAndroid,
            tr("还没有已转换的 mod", "No Pre-converted Bundles Yet"),
            tr(
                "把含 Shared/<bundle>/<hash>/__data 的目录放进 Mod 文件夹。已转换的 Mod 可以直接装入游戏。",
                "Place folders containing Shared/<bundle>/<hash>/__data into your Mod folder for direct installation."
            )
        )
        ModKind.PC_SOURCE -> ModEmptyPane(
            Icons.Default.Computer,
            tr("还没有 PC 版 mod", "No PC Source Mods Yet"),
            tr(
                "添加含 .skel（或 .json）、.atlas、.png 的文件夹或 .zip 包。文件名需全小写，装入前需转换。",
                "Add folders or .zip archives containing .skel/.json, .atlas, and .png files. They convert automatically on install."
            )
        )
        null -> ModEmptyPane(
            Icons.Default.FolderOpen,
            tr("还没有任何 mod", "No Mods Found"),
            tr(
                "PC 源文件（目录或 .zip 包）和 Shared 格式的安卓 Mod 可以放在同一目录，应用会扫描并按角色整理。",
                "PC source mods (folders or .zip) and pre-converted Android bundles can live in the same folder and will be organized by character."
            )
        )
    }
}

@Composable
private fun ModEmptyPane(
    icon: ImageVector,
    title: String,
    description: String,
    action: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                tint = colors.secondaryContainer.copy(alpha = 0.3f)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ModIconTile(icon, colors.primaryContainer, colors.onPrimaryContainer, size = 64.dp)
                    Text(title, style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Text(
                        description, color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center
                    )
                    action?.invoke()
                }
            }
        }
    }
}

// ==================================================================== 顶部折叠区（异常 / 待更新 / 未识别）

/**
 * 折叠区标题行：计数 + 展开箭头，整行可点。N == 0 的区由调用方整段跳过渲染。
 *
 * [trailing] 给区头放一个动作按钮（如「待更新」的「一键更新」）：按钮自己吃掉点击，
 * 不会连带触发展开/收起。
 */
@Composable
private fun CollapsibleSectionHeader(
    label: String,
    count: Int,
    icon: ImageVector,
    iconContainer: Color,
    iconContent: Color,
    expanded: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = ModListCardShape,
        tint = iconContainer.copy(alpha = if (expanded) 0.42f else 0.23f),
        elevation = GlassElevation.Subtle
    ) {
        val stateLabel = if (expanded) tr("已展开", "Expanded") else tr("已收起", "Collapsed")
        Row(
            modifier = Modifier
                .clickable(
                    onClickLabel = if (expanded) tr("收起", "Collapse") else tr("展开", "Expand"),
                    role = Role.Button,
                    onClick = onClick
                )
                .semantics { stateDescription = stateLabel }
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModIconTile(icon = icon, containerColor = iconContainer, contentColor = iconContent)
            Text(
                text = "$label ($count)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            trailing?.invoke()
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ModIconTile(
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    size: Dp = 40.dp
) {
    LiquidGlassCard(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(size * 0.31f),
        tint = containerColor,
        contentColor = contentColor,
        elevation = GlassElevation.Subtle
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.align(Alignment.Center).size(size * 0.5f))
    }
}

@Composable
private fun AlertDetailCard(content: @Composable () -> Unit) {
    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 16.dp),
        shape = ModListCardShape,
        elevation = GlassElevation.Subtle
    ) { content() }
}

/**
 * 异常区条目。刻意不用 ModCard：异常条目不可勾选，放个永远灰着的勾选框只会让人
 * 困惑；这里只需要「名字 + 给玩家的原因 + 技术细节」和行尾的删除入口。
 */
@Composable
private fun AbnormalModRow(mod: ModInfo, onDelete: () -> Unit) {
    // 本区成员必然带缺陷，兜底防御一下，避免空 label 渲染一行白条
    val defect = mod.defect ?: return
    val errorReason = mod.errorReason
    AlertDetailCard {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isUnknownCharacter(mod.character)) {
                CharacterAvatar(characterName = mod.character, size = 36.dp, cornerRadius = 10.dp)
                Spacer(Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mod.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = defect.localizedLabel(isEnUi()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2
                )
                if (!errorReason.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = trRuntime(errorReason),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            LiquidGlassIconButton(
                onClick = onDelete,
                tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = tr("删除源文件", "Delete source files"),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun OutdatedModRow(mod: ModInfo, updating: Boolean, onUpdate: () -> Unit) {
    AlertDetailCard {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isUnknownCharacter(mod.character)) {
                CharacterAvatar(characterName = mod.character, size = 36.dp, cornerRadius = 10.dp)
                Spacer(Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mod.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = tr(
                        "游戏更新换了资源版本号，更新只需改名：不下载、不改内容",
                        "Game update rotated bundle hash. Instant rename fix — no download or repack needed."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            Spacer(Modifier.width(8.dp))
            LiquidGlassPill(onClick = onUpdate, enabled = !updating) {
                Text(tr("更新", "Update"), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 未识别名称不等于文件损坏；区分可直装产物与结构完整但尚未匹配目标的源文件。 */
@Composable
private fun UnknownModRow(
    mod: ModInfo,
    onInstallConverted: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val canDirectInstall = mod.kind == ModKind.CONVERTED_BUNDLE &&
        mod.resolutionState == ResolutionState.KNOWN && mod.defect == null &&
        mod.outdatedCurrentHash == null
    val detail = if (canDirectInstall) {
        mod.costume.takeIf { it.isNotBlank() && it != mod.name && !isUnknownCharacter(it) }
            ?.let {
                tr(
                    "角色代号 $it · 可直接装入游戏，待角色表更新后自动归位",
                    "Character ID $it · Ready for direct install; will auto-group once character table updates"
                )
            }
            ?: tr(
                "已通过 UnityFS 与官方清单校验，可直接装入游戏",
                "Verified against UnityFS header and official catalog; ready for direct install"
            )
    } else {
        mod.errorReason?.takeIf { it.isNotBlank() }?.let { trRuntime(it) }
            ?: tr(
                "文件结构正常，若游戏刚更新请在设置中点「重建资源索引」，或等待新角色收录",
                "Valid file structure. Rebuild Bundle Index in Settings if the game just updated."
            )
    }
    AlertDetailCard {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mod.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (canDirectInstall) {
                        tr("已校验为有效安卓产物 · 角色表暂未收录名称", "Valid Android Bundle · Unlisted Character Name")
                    } else {
                        tr("结构符合 Mod 规范 · 未匹配到目标资源包", "Valid Mod Structure · Unmatched Target Bundle")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (canDirectInstall) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (canDirectInstall && onInstallConverted != null) {
                Spacer(Modifier.width(8.dp))
                LiquidGlassPill(onClick = onInstallConverted) {
                    Text(tr("装入", "Install"), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (onDelete != null) {
                Spacer(Modifier.width(8.dp))
                LiquidGlassIconButton(
                    onClick = onDelete,
                    tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = tr("删除源文件", "Delete source files"),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModCard(
    modInfo: ModInfo,
    isSelected: Boolean,
    onToggleSelection: () -> Unit,
    onPreview: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    onDeleteFolder: (() -> Unit)? = null,
    sharedBundle: Boolean = false,
    isQueued: Boolean = false,
    onUninstallBundle: (() -> Unit)? = null
) {
    val isSelectable = modInfo.isSelectable()
    val toggleSelection by rememberUpdatedState(if (isSelectable) onToggleSelection else null)
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val errorReason = modInfo.errorReason
    val knownCharacter = modInfo.character.takeUnless(::isUnknownCharacter)

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = ModListCardShape,
        active = isSelected,
        tint = if (!isSelected && modInfo.installState == ModInstallState.INSTALLED) {
            colors.tertiaryContainer.copy(alpha = 0.27f)
        } else Color.Unspecified
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 66.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { toggleSelection?.invoke() },
                        onLongPress = { menuOpen = true }
                    )
                }
                .padding(start = 6.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val displayModName = trModName(modInfo.name)
            if (isSelectable) {
                val selectDesc = tr("选择 $displayModName", "Select $displayModName")
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection() },
                    modifier = Modifier.size(36.dp)
                        .semantics { contentDescription = selectDesc }
                )
            }
            when {
                modInfo.resolvedFamilyKey != null -> SkinThumbnail(
                    fileId = modInfo.resolvedFamilyKey,
                    size = 44.dp,
                    cornerRadius = 12.dp,
                    fallbackCharacter = knownCharacter
                )
                knownCharacter != null -> CharacterAvatar(
                    characterName = knownCharacter,
                    size = 44.dp,
                    cornerRadius = 12.dp
                )
                else -> ModIconTile(
                    icon = typeIconOf(modInfo.type),
                    containerColor = colors.surfaceVariant,
                    contentColor = colors.onSurfaceVariant,
                    size = 44.dp
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displayModName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = if (displayModName.contains(" · ")) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!isQueued) InstallStateBadge(modInfo.installState)
                }
                if (isQueued) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        InstallStateBadge(modInfo.installState)
                        LiquidGlassPill(
                            active = true,
                            tint = colors.primary.copy(alpha = 0.14f),
                            contentColor = colors.primary
                        ) {
                            Text(tr("队列中", "Queued"), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
                val isEn = isEnUi()
                Text(
                    text = modSubtitle(modInfo, sharedBundle, isEn),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = if (sharedBundle) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis
                )
                if (modInfo.hasPcPluginDll) {
                    var showPcPluginInfo by remember { mutableStateOf(false) }
                    if (showPcPluginInfo) {
                        PcPluginInfoDialog(onDismiss = { showPcPluginInfo = false })
                    }
                    val isDarkSurface = colors.surface.luminance() < 0.5f
                    val amberFg = if (isDarkSurface) Color(0xFFFBBF24) else Color(0xFFB45309)
                    val badgeShape = RoundedCornerShape(5.dp)
                    Row(
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { showPcPluginInfo = true },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(badgeShape)
                                .background(Color(0xFFF59E0B).copy(alpha = if (isDarkSurface) 0.16f else 0.13f), badgeShape)
                                .border(0.8.dp, amberFg.copy(alpha = 0.35f), badgeShape)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = tr("PC 插件", "PC Plugin"),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = amberFg,
                                maxLines = 1
                            )
                            Icon(
                                Icons.Default.Info,
                                contentDescription = null,
                                tint = amberFg.copy(alpha = 0.88f),
                                modifier = Modifier.size(11.dp)
                            )
                        }
                        Text(
                            text = tr("仅骨骼与贴图生效", "Spine & textures only"),
                            style = MaterialTheme.typography.labelSmall,
                            color = amberFg.copy(alpha = 0.90f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (modInfo.resolutionState == ResolutionState.INVALID && !errorReason.isNullOrBlank()) {
                    Text(
                        text = trRuntime(errorReason),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onRemove != null) {
                    LiquidGlassIconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(36.dp),
                        tint = colors.errorContainer.copy(alpha = 0.6f),
                        contentColor = colors.onErrorContainer
                    ) {
                        Icon(
                            Icons.Default.RestartAlt,
                            contentDescription = tr("卸载此 mod", "Uninstall this mod"),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                LiquidGlassIconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = tr("预览", "Preview"),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Box {
                    LiquidGlassIconButton(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = tr("更多操作", "More actions"),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    ModCardMenu(
                        expanded = menuOpen,
                        onDismiss = { menuOpen = false },
                        onPreview = onPreview,
                        onRename = onRename,
                        onRemove = onRemove,
                        onUninstallBundle = onUninstallBundle,
                        onHide = onHide,
                        onDeleteFolder = onDeleteFolder
                    )
                }
            }
        }
    }
}

private fun modSubtitle(modInfo: ModInfo, sharedBundle: Boolean, isEn: Boolean = false): String = buildString {
    val costume = modInfo.costume.trim()
    if (costume.isNotEmpty()) append("$costume · ")
    val catLabel = when (val cat = categoryOf(modInfo.type, modInfo.costume)) {
        com.bd2toolsbox.data.model.ModCategory.ILLUST -> if (isEn) "Idle" else cat.label
        else -> cat.localizedLabel(isEn)
    }
    append(catLabel)
    append(" · ")
    append(
        if (modInfo.kind == ModKind.CONVERTED_BUNDLE) {
            if (isEn) "Bundle" else "安卓包"
        } else {
            if (isEn) "PC" else "PC源"
        }
    )
    if (modInfo.convertedDataSize > 0) append(" · ${formatSize(modInfo.convertedDataSize)}")
    if (sharedBundle) append(if (isEn) " · Shared" else " · 共用包")
}

/** mod 类型的小图标（中文旧值与新英文值都认）。 */
private fun typeIconOf(type: String) = when (type.lowercase()) {
    "idle", "立绘" -> Icons.Default.Person
    "cutscene", "过场动画" -> Icons.Default.Movie
    else -> Icons.Default.Category
}

/**
 * 更多操作。各项按需出现（回调为 null 就不显示），点击后先收菜单再执行动作。
 */
@Composable
private fun ModCardMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onRename: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    onUninstallBundle: (() -> Unit)?,
    onHide: (() -> Unit)?,
    onDeleteFolder: (() -> Unit)?
) {
    LiquidGlassDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = { Text(tr("预览", "Preview")) },
            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
            onClick = { onDismiss(); onPreview() }
        )
        if (onRename != null) {
            DropdownMenuItem(
                text = { Text(tr("重命名", "Rename")) },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { onDismiss(); onRename() }
            )
        }
        if (onRemove != null) {
            DropdownMenuItem(
                text = { Text(tr("卸载这个 mod（还原原版）", "Uninstall Mod (Restore Pristine)")) },
                leadingIcon = {
                    Icon(Icons.Default.RestartAlt, null, tint = MaterialTheme.colorScheme.error)
                },
                onClick = { onDismiss(); onRemove() }
            )
        } else if (onUninstallBundle != null) {
            DropdownMenuItem(
                text = { Text(tr("还原此槽位原版", "Restore Pristine Bundle")) },
                leadingIcon = {
                    Icon(Icons.Default.RestartAlt, null, tint = MaterialTheme.colorScheme.error)
                },
                onClick = { onDismiss(); onUninstallBundle() }
            )
        }
        if (onHide != null) {
            DropdownMenuItem(
                text = { Text(tr("从列表隐藏（不删文件）", "Hide from List (Keep Files)")) },
                leadingIcon = { Icon(Icons.Default.VisibilityOff, null) },
                onClick = { onDismiss(); onHide() }
            )
        }
        if (onDeleteFolder != null) {
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(tr("从手机删除文件夹", "Delete Files from Device"), color = MaterialTheme.colorScheme.error) },
                leadingIcon = {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                },
                onClick = { onDismiss(); onDeleteFolder() }
            )
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun InstallStateBadge(state: ModInstallState) {
    val label = when (state) {
        ModInstallState.INSTALLED -> tr("生效中", "Active")
        ModInstallState.STALE -> tr("需重新应用", "Needs Reapply")
        ModInstallState.MODIFIED_BY_OTHER -> tr("被其他工具修改", "Modified Externally")
        ModInstallState.UNVERIFIED -> tr("未校验", "Unverified")
        ModInstallState.NOT_INSTALLED -> return
    }
    StatusBadge(text = label, tone = StatusTone.forInstallState(state))
}

@Composable
fun ShimmerLoadingScreen() {
    ShimmerLoadingScreen(contentPadding = PaddingValues(vertical = 8.dp))
}

@Composable
private fun ShimmerLoadingScreen(contentPadding: PaddingValues) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = contentPadding
    ) {
        items(10) {
            ShimmerModCard()
        }
    }
}

@Composable
fun ShimmerModCard() {
    val placeholder = MaterialTheme.colorScheme.surfaceVariant
    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .shimmer(),
        shape = ModListCardShape,
        elevation = GlassElevation.Subtle
    ) {
        Row(
            modifier = Modifier.heightIn(min = 66.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(placeholder, ModThumbnailShape)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(16.dp)
                        .background(placeholder, CircleShape)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.9f)
                        .height(12.dp)
                        .background(placeholder, CircleShape)
                )
            }
        }
    }
}

// Sticky headers pin to the viewport edge by default; keep them just below the
// floating filter without clipping the scrolling cards to that same boundary.
private fun LazyListLayoutInfo.characterHeaderOffset(key: String, pinY: Int): Int {
    val header = visibleItemsInfo.firstOrNull { it.key == key } ?: return 0
    val pinnedOffset = pinY - beforeContentPadding
    if (header.offset >= pinnedOffset) return 0

    val next = visibleItemsInfo.firstOrNull {
        it.index > header.index && it.contentType == ModCharacterHeaderContentType
    }
    val targetOffset = minOf(pinnedOffset, next?.let { it.offset - header.size } ?: pinnedOffset)
    return (targetOffset - header.offset).coerceAtLeast(0)
}

@Composable
private fun CharacterHeader(
    group: CharacterGroup,
    selectedMods: Set<Uri>,
    onToggleAll: (Set<Uri>) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val metaRepository = rememberUiRepositories().characterMetaRepository()
    val nameCn = remember(metaRepository, group.character) {
        metaRepository.forCharacter(group.character)?.nameCn?.trim()
            ?.takeIf { it.isNotEmpty() && it != group.character }
    }
    val installedCount = remember(group) {
        group.groups.sumOf { bundle -> bundle.mods.count { it.installState == ModInstallState.INSTALLED } }
    }
    val selectableUris = remember(group) {
        group.groups.asSequence().flatMap { it.mods }
            .filter { it.isSelectable() }.map { it.uri }.toSet()
    }
    val selectedCount = selectableUris.count { it in selectedMods }
    LiquidGlassCard(
        tint = colors.primaryContainer.copy(alpha = 0.32f),
        shape = ModListCardShape,
        elevation = GlassElevation.Sheet,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp)
    ) {
        val isEn = isEnUi()
        val displayHeader = when {
            group.isUnknown -> tr("未识别", "Unrecognized")
            isEn || nameCn == null -> group.character
            else -> "$nameCn · ${group.character}"
        }
        val selectAllGroupDesc = tr("全选 ${group.character}", "Select all ${group.character}")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CharacterAvatar(characterName = group.character, size = 34.dp, cornerRadius = 10.dp)
            Text(
                text = displayHeader,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (group.isUnknown) colors.onSurfaceVariant else colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (installedCount > 0) {
                StatusBadge(text = tr("已装 $installedCount", "$installedCount Active"), tone = StatusTone.SUCCESS)
            }
            Text(
                text = tr("${group.total} 项", "${group.total} item(s)"),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1
            )
            TriStateCheckbox(
                state = selectAllState(selectedCount, selectableUris.size),
                enabled = selectableUris.isNotEmpty(),
                onClick = { onToggleAll(selectableUris) },
                modifier = Modifier.size(36.dp).semantics { contentDescription = selectAllGroupDesc }
            )
        }
    }
}
