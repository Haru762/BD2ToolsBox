package com.bd2toolsbox.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import com.bd2toolsbox.data.model.ModCategory
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.model.ResolutionState
import com.bd2toolsbox.data.model.isUnknownCharacter
import com.bd2toolsbox.feature.mods.BundleGroup
import com.bd2toolsbox.feature.mods.CharacterGroup
import com.bd2toolsbox.feature.mods.ModListProjection
import com.bd2toolsbox.ui.components.CharacterAvatar
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassDropdownMenu
import com.bd2toolsbox.ui.components.LiquidGlassIconButton
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import com.bd2toolsbox.ui.components.ModActionButtons
import com.bd2toolsbox.ui.components.SkinThumbnail
import com.bd2toolsbox.ui.components.StatusBadge
import com.bd2toolsbox.ui.components.StatusTone
import com.bd2toolsbox.ui.components.liquidGlass
import com.valentinilk.shimmer.shimmer
import kotlinx.coroutines.launch

private val ModListCardShape = RoundedCornerShape(20.dp)
private val ModThumbnailShape = RoundedCornerShape(13.dp)
private val ModDialogShape = RoundedCornerShape(24.dp)
private const val ModCharacterHeaderContentType = "character-header"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ModScreen(
    state: ModScreenState,
    events: ModScreenEvents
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
            snackbarHostState.showSnackbar("新增 ${abnormalTotal - lastAbnormalCount} 个异常 mod，已折叠在顶部")
        }
        lastAbnormalCount = abnormalTotal
    }
    // 「待更新」区同样默认收起，且它往往是游戏更新后**突然**多出一大批 ——
    // 不指一下的话，用户只会看到正常列表里少了东西，不知道顶部有个一键修复。
    var lastOutdatedCount by remember { mutableIntStateOf(-1) }
    val outdatedTotal = remember(allMods) { allMods.count { it.outdatedCurrentHash != null } }
    LaunchedEffect(outdatedTotal) {
        if (lastOutdatedCount >= 0 && outdatedTotal > lastOutdatedCount) {
            snackbarHostState.showSnackbar(
                "检测到 ${outdatedTotal - lastOutdatedCount} 个 mod 待更新，可在顶部一键修复"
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

    LaunchedEffect(isLoading) {
        if (!isLoading) {
            pullRefreshing = false
        }
    }

    val chromePadding = LocalGlassChromePadding.current
    val chromeTop = chromePadding.calculateTopPadding()
    val chromeBottom = chromePadding.calculateBottomPadding()
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val contentTop = chromeTop + with(LocalDensity.current) { headerHeightPx.toDp() }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        // snackbar 供两处用：异常数新增提醒（LaunchedEffect）、删除源文件失败提示
        snackbarHost = {
            // Scaffold already stacks this above the padded FAB when it is present.
            SnackbarHost(
                snackbarHostState,
                Modifier.padding(bottom = if (selectedMods.isEmpty()) chromeBottom else 0.dp)
            )
        },
        floatingActionButton = {
            AnimatedVisibility(visible = selectedMods.isNotEmpty()) {
                // 已转换产物可直接装入；只要混入 PC 源文件，就必须走转换流程。
                val chosen = modsList.filter { it.uri in selectedMods }
                val allConverted = chosen.isNotEmpty() &&
                        chosen.all { it.kind == ModKind.CONVERTED_BUNDLE }
                ExtendedFloatingActionButton(
                    onClick = {
                        events.onRequestNotification()
                        if (allConverted) events.onInstallConverted(chosen)
                        else events.onInitiateBatchRepack()
                    },
                    icon = {
                        Icon(
                            if (allConverted) Icons.AutoMirrored.Filled.DriveFileMove else Icons.Default.Done,
                            contentDescription = null
                        )
                    },
                    text = { Text(if (allConverted) "直接装入" else "转换所选") },
                    modifier = Modifier.padding(bottom = chromeBottom)
                        .liquidGlass(CircleShape, GlassElevation.Floating, active = true),
                    shape = CircleShape,
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp)
                )
            }
        }
    ) {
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
                    Box(Modifier.fillMaxSize().padding(top = contentTop, bottom = chromeBottom)) {
                        when {
                            modSourceDirectoryUri == null -> WelcomeScreen(events.onSelectModSource)
                            searchQuery.isNotEmpty() -> NoSearchResultsScreen(searchQuery)
                            stateFilter != null -> NoFilterResultsScreen()
                            else -> EmptyModsScreen(null)
                        }
                    }
                } else if (showShimmer) {
                    ShimmerLoadingScreen(
                        contentPadding = PaddingValues(top = contentTop + 8.dp, bottom = chromeBottom + 8.dp)
                    )
                } else {
                    val listState = rememberLazyListState()
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(
                            top = contentTop + 8.dp,
                            bottom = chromeBottom + (if (selectedMods.isNotEmpty()) 80.dp else 12.dp)
                        )
                    ) {
                        // —— 折叠区：异常 → 待更新 → 未识别 ——
                        // 各区头带计数，整条可点；N == 0 的区整段不渲染。
                        if (abnormalMods.isNotEmpty()) {
                            item(key = "top-abnormal") {
                                CollapsibleSectionHeader(
                                    label = "异常mod",
                                    count = abnormalMods.size,
                                    icon = Icons.Default.ErrorOutline,
                                    iconContainer = MaterialTheme.colorScheme.errorContainer,
                                    iconContent = MaterialTheme.colorScheme.onErrorContainer,
                                    expanded = abnormalExpanded,
                                    onClick = { abnormalExpanded = !abnormalExpanded },
                                    trailing = {
                                        // 异常条目本就没法装进游戏（下架/损坏/画质错配），
                                        // 攒着只是占地方 —— 留一个整批删源文件的入口，
                                        // 省得几十条一个个点。删除范围=当前区里看得见的
                                        // 这些（区头计数就是这个数）。
                                        LiquidGlassPill(
                                            onClick = { showDeleteAllAbnormal = true },
                                            enabled = !isDeletingAbnormal,
                                            tint = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                if (isDeletingAbnormal) "删除中…" else "全部删除",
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
                        // 待更新紧跟异常区后面：两者都是「现在装不进去」的条目，
                        // 但这一区是能自愈的 —— 每行一个「更新」，区头一键全修。
                        if (outdatedMods.isNotEmpty()) {
                            item(key = "top-outdated") {
                                CollapsibleSectionHeader(
                                    label = "待更新",
                                    count = outdatedMods.size,
                                    // 用 tertiary 而非 error：这不是坏，是游戏更新后
                                    // 要顺手点一下的事，不该和真异常一样刺眼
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
                                                "一键更新",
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
                                    label = "未识别",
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
                                    UnknownModRow(mod)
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
                            // 同一角色内按类别聚拢，用轻量标签区分，不增加列表层级。
                            var lastCategory: ModCategory? = null
                            cg.groups.forEach { bg ->
                                if (bg.category != lastCategory) {
                                    item(key = "cat:${cg.character}:${bg.category.name}") {
                                        CategoryLabel(category = bg.category)
                                    }
                                    lastCategory = bg.category
                                }
                                item(key = "grp:${cg.character}:${bg.hash}") {
                                    BundleGroupHeader(
                                        group = bg,
                                        selectedMods = selectedMods,
                                        onUninstall = { events.onUninstallRequest(bg.hash) },
                                        onToggleAll = {
                                            events.onToggleSelectAllForUris(
                                                bg.mods.map { it.uri }.toSet()
                                            )
                                        }
                                    )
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
                                        onDeleteFolder = { events.onDeleteFolderRequest(modInfo) }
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
                    // 全选三态。必须用 modsList（搜索过滤后的）而不是 allModsList：
                    // toggleSelectAll() 操作的就是过滤后的列表，若这里拿全量计数，
                    // 搜索状态下全选会显示成半选态，用户再点一次反而全部取消。
                    // 异常条目不参与勾选（在顶部异常区），要挡在分母外 ——
                    // STALE 这类异常解析结果仍是 KNOWN，不挡就永远到不了全选态。
                    // 未识别的产物（角色表查不到、character="未识别"）也是
                    // KNOWN，但渲染在只读的未识别区，同样不算分母。
                    // 待更新的产物也是 KNOWN、也渲染在只读区（更新即治愈），
                    // 同样挡在分母外，否则全选态永远到不了。
                    val selectableMods = remember(modsList) {
                        modsList.filter {
                            it.resolutionState == ResolutionState.KNOWN &&
                                it.defect == null &&
                                it.outdatedCurrentHash == null &&
                                !isUnknownCharacter(it.character)
                        }
                    }
                    val selectedModsCount = selectableMods.count { it.uri in selectedMods }
                    val selectAllState = when {
                        selectedModsCount == 0 -> ToggleableState.Off
                        selectedModsCount == selectableMods.size -> ToggleableState.On
                        selectedModsCount > 0 -> ToggleableState.Indeterminate
                        else -> ToggleableState.Off
                    }

                    StateFilterRow(
                        allMods = normalAllMods,
                        current = stateFilter,
                        onSelect = { events.onSetStateFilter(it) },
                        selectAllState = selectAllState,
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
                                "正在扫描：${progress.stage}",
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
            }
        )
    }

    // —— 删除源文件确认 ——
    // 异常条目行尾的删除键只负责「提出请求」：必须在这里二次确认后才动文件。
    // 删除不可恢复，文案写清后果与边界（只删这一条），不留任何免确认的路径。
    pendingDeleteMod?.let { mod ->
        // 条目恰好是某个源文件夹根本身的场景（把「根级就是一堆 skel/png」的目录选成
        // 了源文件夹）：删它删的是整棵树，确认框里「只删这一个」就成了谎言。
        // 这种情况不提供删除，指到文件管理器去处理。
        val isSourceRoot = state.isSourceRoot(mod.uri)
        if (isSourceRoot) {
            AlertDialog(
                onDismissRequest = { pendingDeleteMod = null },
                modifier = Modifier.liquidGlass(ModDialogShape, GlassElevation.Sheet),
                shape = ModDialogShape,
                containerColor = Color.Transparent,
                tonalElevation = 0.dp,
                icon = {
                    Icon(
                        Icons.Default.FolderOff,
                        contentDescription = "源文件夹",
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = { Text("这个不能在这里删") },
                text = {
                    Text(
                        "「${mod.name}」就是 mod 源文件夹本身，删它会连同整个文件夹" +
                            "（可能还有别的 mod）一起删掉。要处理它请到文件管理器里操作。",
                        textAlign = TextAlign.Center
                    )
                },
                confirmButton = {
                    LiquidGlassPill(onClick = { pendingDeleteMod = null }) {
                        Text("知道了")
                    }
                }
            )
            return@let
        }
        AlertDialog(
            onDismissRequest = { pendingDeleteMod = null },
            modifier = Modifier.liquidGlass(ModDialogShape, GlassElevation.Sheet),
            shape = ModDialogShape,
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            icon = {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("删除源文件？") },
            text = {
                Text(
                    "将永久删除「${mod.name}」的源文件，此操作不可恢复。" +
                        "只删这一个 mod，同一目录里的其他 mod 不受影响。",
                    textAlign = TextAlign.Center
                )
            },
            confirmButton = {
                LiquidGlassPill(
                    onClick = {
                        val target = mod
                        pendingDeleteMod = null
                        // 删除交给 ViewModel：它先把条目摘掉、账本同步销账（乐观更新，
                        // SAF 删目录要几秒，不能让界面看着像没反应），真删在后台跑，
                        // 失败会把条目放回来并回报 —— 成功/失败都说一声。
                        events.onDeleteModFolder(target) { _, msg ->
                            scope.launch { snackbarHostState.showSnackbar(msg) }
                        }
                    },
                    tint = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                LiquidGlassPill(onClick = { pendingDeleteMod = null }) {
                    Text("取消")
                }
            }
        )
    }

    // —— 一键删除异常 mod 确认 ——
    // 与单条删除同一条底线：动用户文件、不可恢复，必须先确认。这里删的是一批，
    // 文案要把「删几个、删的是什么、边界在哪」写清楚。
    if (showDeleteAllAbnormal) {
        val targets = abnormalMods
        // 搜索/状态筛选会把上面的区头计数收窄，此时「全部删除」删的就是这些看得见的
        // —— 与计数一致；但要明说，免得用户以为删的是「所有异常」。
        val narrowed = searchQuery.isNotEmpty() || stateFilter != null
        AlertDialog(
            onDismissRequest = { showDeleteAllAbnormal = false },
            modifier = Modifier.liquidGlass(ModDialogShape, GlassElevation.Sheet),
            shape = ModDialogShape,
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            icon = {
                Icon(
                    Icons.Default.DeleteSweep,
                    contentDescription = "全部删除",
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("删除 ${targets.size} 个异常 mod？") },
            text = {
                Text(
                    buildString {
                        append("将永久删除这 ${targets.size} 个条目的源文件，此操作不可恢复。")
                        if (narrowed) append("当前列表有搜索或筛选条件，只删看得见的这些。")
                        append("它们都装不进游戏（资源已下架、文件损坏等），删掉可让列表清爽；")
                        append("同一目录里的其他 mod 不受影响。")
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
                    Text("全部删除")
                }
            },
            dismissButton = {
                LiquidGlassPill(onClick = { showDeleteAllAbnormal = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/**
 * 状态筛选。上百个 mod 时，「当前生效的是哪些」比「一共有哪些」更常被问到。
 *
 * 装入状态的计数取自未过滤的全量列表，选择一项时其余计数保持可见。
 *
 * 三态全选框也并进这一行（第一个元素，在 chip 之前）：它原先独占列表顶上一整行，
 * 只为放一颗勾选框太占地方，而它和筛选 chip 管的是同一件事 —— 这份列表选哪些。
 * 三态值由调用方算好传入（分母要跟 toggleSelectAll() 的操作集一致，见调用处注释）。
 */
@Composable
private fun StateFilterRow(
    allMods: List<ModInfo>,
    current: ModInstallState?,
    onSelect: (ModInstallState?) -> Unit,
    selectAllState: ToggleableState,
    selectAllEnabled: Boolean,
    onSelectAll: () -> Unit
) {
    if (allMods.isEmpty()) return

    val counts = remember(allMods) {
        allMods.groupingBy { it.installState }.eachCount()
    }
    val primaryFilters = listOf(
        ModInstallState.INSTALLED to "已装入",
        ModInstallState.NOT_INSTALLED to "未装入",
        ModInstallState.STALE to "旧版本"
    )
    val extraFilters = listOf(
        ModInstallState.MODIFIED_BY_OTHER to "被其他工具修改",
        ModInstallState.UNVERIFIED to "未校验",
    ).filter { (state, _) -> (counts[state] ?: 0) > 0 || current == state }

    val spacing = Arrangement.spacedBy(4.dp)
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(22.dp),
        elevation = GlassElevation.Floating
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = spacing,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LiquidGlassPill(
                modifier = Modifier.height(44.dp).widthIn(min = 44.dp)
                    .clip(CircleShape)
                    .triStateToggleable(
                        state = selectAllState, enabled = selectAllEnabled,
                        role = Role.Checkbox, onClick = onSelectAll
                    )
                    .semantics { contentDescription = "全选" }
                    .padding(vertical = 5.dp),
                active = selectAllState != ToggleableState.Off,
                enabled = selectAllEnabled,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                TriStateCheckbox(state = selectAllState, onClick = null, enabled = selectAllEnabled)
                Text("全选", style = MaterialTheme.typography.labelMedium, maxLines = 1)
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
                val filters = primaryFilters + (null to "全部") + extraFilters
                filters.forEach { (state, label) ->
                    StateFilterChip(
                        label = "$label ${if (state == null) allMods.size else counts[state] ?: 0}",
                        selected = current == state,
                        onClick = { onSelect(state.takeUnless { current == state }) }
                    )
                }
            }
        }
    }
}

@Composable
private fun StateFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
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
fun NoFilterResultsScreen() {
    ModEmptyPane(Icons.Default.FilterAltOff, "该状态下没有 mod", "试试其他状态，或切回「全部」。")
}

@Composable
fun NoSearchResultsScreen(query: String) {
    ModEmptyPane(Icons.Default.SearchOff, "无结果", "没有名称、角色或皮肤包含「$query」的 mod。")
}

@Composable
fun WelcomeScreen(onSelectFolder: () -> Unit) {
    ModEmptyPane(Icons.Default.Folder, "欢迎使用！", "选择存放 Brown Dust 2 Mod 的文件夹，子文件夹也会自动扫描。") {
        LiquidGlassPill(active = true, onClick = onSelectFolder) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("选择 mod 文件夹")
        }
    }
}

@Composable
fun EmptyModsScreen(kind: ModKind?) {
    when (kind) {
        ModKind.CONVERTED_BUNDLE -> ModEmptyPane(
            Icons.Default.PhoneAndroid, "还没有已转换的 mod",
            "把含 Shared/<bundle>/<hash>/__data 的目录放进 Mod 文件夹。已转换的 Mod 可以直接装入游戏。"
        )
        ModKind.PC_SOURCE -> ModEmptyPane(
            Icons.Default.Computer, "还没有 PC 版 mod",
            "添加含 .skel（或 .json）、.atlas、.png 的文件夹或 .zip 包。文件名需全小写，装入前需转换。"
        )
        null -> ModEmptyPane(
            Icons.Default.FolderOpen, "还没有任何 mod",
            "PC 源文件（目录或 .zip 包）和 Shared 格式的安卓 Mod 可以放在同一目录，应用会扫描并按角色整理。"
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
        Row(
            modifier = Modifier
                .clickable(
                    onClickLabel = if (expanded) "收起" else "展开",
                    role = Role.Button,
                    onClick = onClick
                )
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mod.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                // defect.label 是给玩家看的判断依据（如「该资源已从当前游戏移除…」）；
                // errorReason 是更底层的技术细节（截断名的 GBK 解释等），只在有时叠第三行
                Text(
                    text = defect.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2
                )
                if (!errorReason.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = errorReason,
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
                    contentDescription = "删除源文件",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * 待更新区条目。与异常行同款（不可勾选、不用 ModCard）：这里只需要「名字 + 为什么
 * 要更新」和行尾的「更新」按钮。
 *
 * 文案必须点明代价为零 —— 用户看到「更新」的第一反应是「又要下一遍？」，而这里其实
 * 只是把产物内层的 hash 目录改个名（见 MainViewModel.updateOutdatedMod）。
 */
@Composable
private fun OutdatedModRow(mod: ModInfo, updating: Boolean, onUpdate: () -> Unit) {
    AlertDetailCard {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                    text = "游戏更新换了资源版本号，更新只需改名：不下载、不改内容",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            Spacer(Modifier.width(8.dp))
            LiquidGlassPill(onClick = onUpdate, enabled = !updating) {
                Text("更新", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * 未识别区条目：ModCard 的只读版本 —— 同款名字 + 副标题排版，但没有勾选框、徽章
 * 与长按菜单。副标题固定：角色表查不到它的角色，写「角色-皮肤」没有意义，一句
 * 「新角色更新后会归位」比假装知道它属于谁诚实。
 */
@Composable
private fun UnknownModRow(mod: ModInfo) {
    AlertDetailCard {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = mod.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "角色表未收录，多为新角色，更新后会自动归位",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
    onDeleteFolder: (() -> Unit)? = null
) {
    // 异常/待更新条目不经过 ModCard（顶部各有专用行），这里再挡一层纯属兜底 ——
    // STALE 这类异常解析结果仍是 KNOWN，不挡就会冒出可勾选的 checkbox。
    val isSelectable = modInfo.resolutionState == ResolutionState.KNOWN &&
            modInfo.defect == null && modInfo.outdatedCurrentHash == null
    val toggleSelection by rememberUpdatedState(if (isSelectable) onToggleSelection else null)
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val errorReason = modInfo.errorReason

    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = ModListCardShape,
        active = isSelected,
        tint = if (!isSelected && modInfo.installState == ModInstallState.INSTALLED) {
            colors.tertiaryContainer.copy(alpha = 0.27f)
        } else Color.Unspecified
    ) {
        Column(
            modifier = Modifier
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { toggleSelection?.invoke() },
                        onLongPress = { menuOpen = true }
                    )
                }
                .padding(start = 4.dp, end = 8.dp, top = 10.dp, bottom = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { toggleSelection?.invoke() },
                    enabled = isSelectable
                )
                if (modInfo.resolvedFamilyKey != null) {
                    SkinThumbnail(
                        fileId = modInfo.resolvedFamilyKey,
                        size = 40.dp,
                        cornerRadius = 12.dp
                    )
                } else {
                    ModIconTile(
                        icon = typeIconOf(modInfo.type),
                        containerColor = colors.surfaceVariant,
                        contentColor = colors.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modInfo.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = modSubtitle(modInfo),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (modInfo.resolutionState == ResolutionState.INVALID && !errorReason.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = errorReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error
                        )
                    }
                }
            }

            // 保持标题整行可读；窄屏或大字体仅徽章换行，操作按钮仍保有触控空间。
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    ModKindChip(modInfo, onPreview)
                    InstallStateBadge(modInfo.installState)
                }
                if (onRemove != null) {
                    LiquidGlassIconButton(
                        onClick = onRemove,
                        tint = colors.errorContainer.copy(alpha = 0.66f),
                        contentColor = colors.onErrorContainer
                    ) {
                        Icon(
                            Icons.Default.RemoveCircleOutline,
                            contentDescription = "移除此 mod",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                ModActionButtons(onPreview = onPreview, onMore = { menuOpen = true })
            }
            ModCardMenu(
                expanded = menuOpen,
                onDismiss = { menuOpen = false },
                onPreview = onPreview,
                onRename = onRename,
                onRemove = onRemove,
                onHide = onHide,
                onDeleteFolder = onDeleteFolder
            )
        }
    }
}

@Composable
private fun ModKindChip(modInfo: ModInfo, onPreview: () -> Unit) {
    val converted = modInfo.kind == ModKind.CONVERTED_BUNDLE
    val colors = MaterialTheme.colorScheme
    // 已转换产物的类别徽章保留预览入口；PC 源徽章仍不触发选中。
    LiquidGlassPill(
        onClick = onPreview.takeIf { converted },
        tint = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = typeIconOf(modInfo.type),
            contentDescription = if (converted) modInfo.type else null,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = if (converted) "已转换" else modInfo.type.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 副标题：角色 - 皮肤；产物带体积。 */
private fun modSubtitle(modInfo: ModInfo): String {
    val base = "${modInfo.character} - ${modInfo.costume}"
    return if (modInfo.kind == ModKind.CONVERTED_BUNDLE && modInfo.convertedDataSize > 0) {
        "$base · ${formatSize(modInfo.convertedDataSize)}"
    } else {
        base
    }
}

/** mod 类型的小图标（中文旧值与新英文值都认）。 */
private fun typeIconOf(type: String) = when (type.lowercase()) {
    "idle", "立绘" -> Icons.Default.Person
    "cutscene", "过场动画" -> Icons.Default.Movie
    else -> Icons.Default.Category
}

/**
 * 长按菜单。各项按需出现（回调为 null 就不显示），点击后先收菜单再执行动作。
 */
@Composable
private fun ModCardMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPreview: () -> Unit,
    onRename: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    onHide: (() -> Unit)?,
    onDeleteFolder: (() -> Unit)?
) {
    LiquidGlassDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        DropdownMenuItem(
            text = { Text("预览") },
            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
            onClick = { onDismiss(); onPreview() }
        )
        if (onRename != null) {
            DropdownMenuItem(
                text = { Text("重命名") },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { onDismiss(); onRename() }
            )
        }
        // 卸载单个 mod：只有确实生效中的才给这一项，否则没有可还原的东西。
        // 右侧那个小图标容易点不准，长按菜单是更好落的入口。
        if (onRemove != null) {
            DropdownMenuItem(
                text = { Text("卸载这个 mod（还原原版）") },
                leadingIcon = {
                    Icon(Icons.Default.RestartAlt, null, tint = MaterialTheme.colorScheme.error)
                },
                onClick = { onDismiss(); onRemove() }
            )
        }
        if (onHide != null) {
            DropdownMenuItem(
                text = { Text("从列表隐藏（不删文件）") },
                leadingIcon = { Icon(Icons.Default.VisibilityOff, null) },
                onClick = { onDismiss(); onHide() }
            )
        }
        if (onDeleteFolder != null) {
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("从手机删除文件夹", color = MaterialTheme.colorScheme.error) },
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

/**
 * mod 在游戏里的当前状态（T41）。未装入时不显示，避免上百个条目上全是徽章。
 *
 * 配色与语义都走 [StatusBadge] + [StatusTone]：以前这里是自算的
 * `color.copy(alpha = 0.14f)` 底色 + 硬编码文案，与其它页面的状态标签是两套事实。
 */
@Composable
private fun InstallStateBadge(state: ModInstallState) {
    val label = when (state) {
        ModInstallState.INSTALLED -> "生效中"
        ModInstallState.STALE -> "需重新应用"
        ModInstallState.MODIFIED_BY_OTHER -> "被其他工具修改"
        ModInstallState.UNVERIFIED -> "未校验"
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
            .padding(horizontal = 16.dp)
            .shimmer(),
        shape = ModListCardShape,
        elevation = GlassElevation.Subtle
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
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
                Box(
                    modifier = Modifier
                        .width(72.dp)
                        .height(24.dp)
                        .background(placeholder, CircleShape)
                )
            }
        }
    }
}

// ==================================================================== 两级分组

/**
 * 二级：某个角色在某个目标 bundle 下的 mod。
 *
 * 分组键是「角色 + bundle」而不是只有 bundle。只按 bundle 分会出事：实测心契之约的立绘
 * 全部打包进同一个 bundle，19 个不同角色共用一个 hash —— 那样整组只能挂在头一个角色下，
 * 用户在自己关心的角色段里根本找不到它的心契之约，按角色分组也就白做了。
 *
 * 仍保留 bundle 这一层（而不是让「类别」取代它）是因为它有功能含义：同一个 bundle 只能装
 * 一个 mod，组内互斥，卸载与全选都挂在这里。而且同一角色同一类别下往往就有多个 bundle
 * （Justia 的过场动画有 6 个，对应 6 套皮肤）。
 *
 * T28：类型与分组逻辑已迁到 [com.bd2toolsbox.feature.mods.BundleGroup] /
 * [com.bd2toolsbox.feature.mods.ModListProjection]。
 */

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

/** 一级标题：角色名 + 条目数。吸顶时用更厚的玻璃，避免下方文字透过。 */
@Composable
private fun CharacterHeader(group: CharacterGroup, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        tint = colors.primaryContainer.copy(alpha = 0.32f),
        shape = ModListCardShape,
        elevation = GlassElevation.Sheet,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CharacterAvatar(characterName = group.character, size = 40.dp, cornerRadius = 12.dp)
            Text(
                text = group.character,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (group.isUnknown) colors.onSurfaceVariant else colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            LiquidGlassPill(
                tint = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("${group.total} 项", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 类别标签：同一角色内换类别时插一条。刻意做得比角色标题轻。 */
@Composable
private fun CategoryLabel(category: ModCategory) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassPill(
        modifier = Modifier.padding(start = 16.dp, top = 4.dp),
        tint = colors.surfaceContainer,
        contentColor = colors.onSurfaceVariant,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
    ) { Text(category.label) }
}

/** 二级标题：皮肤名与 bundle hash，附卸载和三态全选。 */
@Composable
private fun BundleGroupHeader(
    group: BundleGroup,
    selectedMods: Set<Uri>,
    onUninstall: () -> Unit,
    onToggleAll: () -> Unit
) {
    val special = group.hash == "未知" || group.hash == "无效"
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = ModListCardShape,
        tint = colors.surfaceContainerLowest,
        elevation = GlassElevation.Subtle
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (special) group.hash else group.costume,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!special) {
                    Text(
                        text = group.hash,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // 共用 bundle 时必须说清：卸载还原的是整个资源包，不只是眼前这个角色的。
                    // 心契之约就是这种情况 —— 十几个角色的立绘打包在一起。
                    if (group.totalInBundle > group.mods.size) {
                        Text(
                            text = "与其他角色共用此资源包（共 ${group.totalInBundle} 个候选）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 2
                        )
                    }
                }
            }

            if (!special) {
                LiquidGlassIconButton(onClick = onUninstall) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "卸载",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            val uris = group.mods.map { it.uri }.toSet()
            val selectedInGroup = selectedMods.intersect(uris)
            TriStateCheckbox(
                state = when {
                    selectedInGroup.isEmpty() -> ToggleableState.Off
                    selectedInGroup.size == uris.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                },
                onClick = onToggleAll
            )
        }
    }
}
