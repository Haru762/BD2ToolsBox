package com.bd2toolsbox.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.model.GuideCategory
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.feature.guides.render.GuideHtmlRenderer
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import com.bd2toolsbox.ui.components.liquidGlass
import com.bd2toolsbox.ui.viewmodel.GuideViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GuideCardShape = RoundedCornerShape(20.dp)
private val GuideThumbnailShape = RoundedCornerShape(14.dp)
private val GuidePillShape = RoundedCornerShape(percent = 50)
private val GuideCategoryPaneWidth = 176.dp

@Composable
private fun Modifier.guideCanvas(): Modifier {
    val colors = MaterialTheme.colorScheme
    val wash = remember(colors) {
        Brush.verticalGradient(
            0f to colors.primary.copy(alpha = 0.09f).compositeOver(colors.background),
            0.58f to colors.background,
            1f to colors.secondary.copy(alpha = 0.06f).compositeOver(colors.background)
        )
    }
    return background(wash)
}

/**
 * GameKee 站内阅读器。窄屏将分类树作为单独页面，宽屏保留分类与文章双栏。
 */
@Composable
fun GuideScreen(viewModel: GuideViewModel, onOpenSettings: (() -> Unit)? = null) = GuideScreen(
    viewModel = viewModel,
    onOpenSettings = onOpenSettings,
    taskCenterAction = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(
    viewModel: GuideViewModel,
    onOpenSettings: (() -> Unit)?,
    taskCenterAction: (@Composable () -> Unit)? = null
) {
    LaunchedEffect(Unit) { viewModel.initialize() }

    val tree by viewModel.tree.collectAsStateWithLifecycle()
    val treeLoading by viewModel.treeLoading.collectAsStateWithLifecycle()
    val treeError by viewModel.treeError.collectAsStateWithLifecycle()
    val selectedNode by viewModel.selectedNode.collectAsStateWithLifecycle()
    val selectedName by viewModel.selectedName.collectAsStateWithLifecycle()
    val articles by viewModel.articles.collectAsStateWithLifecycle()
    val listLoading by viewModel.listLoading.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val endReached by viewModel.endReached.collectAsStateWithLifecycle()
    val listError by viewModel.listError.collectAsStateWithLifecycle()
    val searchActive by viewModel.searchActive.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val detail by viewModel.detail.collectAsStateWithLifecycle()

    val narrow = LocalConfiguration.current.screenWidthDp < 600
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val browseState = rememberSaveableStateHolder()
    val articleListState = rememberLazyListState()
    var filterHeightPx by remember { mutableIntStateOf(0) }
    var treeHeaderHeightPx by remember { mutableIntStateOf(0) }
    var treePane by rememberSaveable { mutableStateOf(false) }
    val expanded = remember { mutableStateListOf<Long>() }
    val forwardHistory = remember { mutableStateListOf<GuideArticle>() }
    val readerOpen = detail != GuideViewModel.DetailState.Closed
    val showTreePane = narrow && treePane

    LaunchedEffect(readerOpen) {
        if (!readerOpen) forwardHistory.clear()
    }
    LaunchedEffect(searchActive) {
        if (searchActive && !readerOpen && !showTreePane) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    // Reset for a new result set, not when returning from the reader.
    LaunchedEffect(articles.firstOrNull()?.id) {
        articleListState.scrollToItem(0)
    }

    fun backFromArticle() {
        val leaving = viewModel.detail.value.articleOrNull() ?: return
        viewModel.backFromArticle()
        if (viewModel.detail.value == GuideViewModel.DetailState.Closed) {
            forwardHistory.clear()
        } else {
            forwardHistory.add(leaving)
        }
    }

    fun forwardToArticle() {
        if (viewModel.detail.value !is GuideViewModel.DetailState.Ready) return
        forwardHistory.removeLastOrNull()?.let { viewModel.openArticle(it) }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    var pullRefreshing by remember { mutableStateOf(false) }
    val isPulling by remember(pullToRefreshState) {
        derivedStateOf { pullToRefreshState.distanceFraction > 0f }
    }
    LaunchedEffect(treeLoading, pullRefreshing) {
        if (!treeLoading) pullRefreshing = false
    }

    // 返回键按层级回退：正文 → 分类树 → 搜索。
    BackHandler(
        enabled = readerOpen || showTreePane || searchActive
    ) {
        when {
            readerOpen -> backFromArticle()
            showTreePane -> treePane = false
            else -> viewModel.setSearchActive(false)
        }
    }

    if (readerOpen) {
        GuideArticleViewer(
            state = detail,
            onBack = ::backFromArticle,
            onForward = if (forwardHistory.isNotEmpty()) ::forwardToArticle else null,
            // Reopening the same ID refreshes it without pushing or clearing history.
            onRefresh = { viewModel.openArticle(it) },
            onOpenLink = {
                forwardHistory.clear()
                viewModel.openArticle(it)
            }
        )
        return
    }

    val flat = remember(tree.categories, expanded.toList()) {
        flattenTree(tree.categories, expanded.toSet())
    }
    val categoryPath = remember(tree.categories, selectedNode) {
        findCategoryPath(tree.categories, selectedNode).orEmpty()
    }
    val category = categoryPath.lastOrNull()
    val parentCategory = categoryPath.getOrNull(categoryPath.lastIndex - 1)
    val chipParent = category?.takeIf { it.children.isNotEmpty() } ?: parentCategory

    fun selectRecent() {
        viewModel.selectRecent()
        treePane = false
    }

    fun selectCategory(node: GuideCategory) {
        viewModel.selectNode(node)
        treePane = false
    }

    fun toggleTreeNode(node: FlatNode) {
        if (!expanded.remove(node.category.id)) expanded.add(node.category.id)
    }

    fun onTreeNode(node: FlatNode) {
        // 树中纯目录继续展开，不把用户从树里带到没有直连文章的列表。
        if (node.category.contentId > 0L || node.category.children.any { it.contentId > 0L }) {
            if (node.hasChildren && node.category.id !in expanded) expanded.add(node.category.id)
            selectCategory(node.category)
        } else if (node.hasChildren) {
            toggleTreeNode(node)
        }
    }

    val chrome = LocalGlassChromePadding.current
    val chromeTop = chrome.calculateTopPadding()
    val chromeBottom = chrome.calculateBottomPadding()
    val sideGutter = 16.dp
    val filterStart = if (narrow) sideGutter else sideGutter + GuideCategoryPaneWidth + sideGutter
    val filterTop = chromeTop + 8.dp
    val density = LocalDensity.current
    val filterHeight = with(density) { filterHeightPx.toDp() }
    val treeHeaderHeight = with(density) { treeHeaderHeightPx.toDp() }
    val listPadding = PaddingValues(
        start = sideGutter,
        top = filterTop + filterHeight + 8.dp,
        end = sideGutter,
        bottom = chromeBottom + 12.dp
    )

    browseState.SaveableStateProvider("guide_browse") {
        GlassSubSceneHost(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .pullToRefresh(
                    isRefreshing = pullRefreshing,
                    state = pullToRefreshState,
                    onRefresh = {
                        pullRefreshing = true
                        viewModel.refreshTree()
                    }
                ),
            content = {
                if (showTreePane) {
                    CategoryTree(
                        modifier = Modifier.fillMaxSize().padding(
                            start = sideGutter, top = filterTop, end = sideGutter, bottom = chromeBottom + 8.dp
                        ),
                        flat = flat,
                        selectedNode = selectedNode,
                        searchActive = searchActive,
                        onRecent = ::selectRecent,
                        onNode = ::onTreeNode,
                        onToggle = ::toggleTreeNode,
                        headerInset = treeHeaderHeight + 8.dp,
                    )
                } else {
                    Row(Modifier.fillMaxSize()) {
                        if (!narrow) {
                            CategoryTree(
                                modifier = Modifier
                                    .padding(start = sideGutter, top = filterTop, bottom = chromeBottom + 12.dp)
                                    .width(GuideCategoryPaneWidth)
                                    .fillMaxHeight(),
                                flat = flat,
                                selectedNode = selectedNode,
                                searchActive = searchActive,
                                onRecent = ::selectRecent,
                                onNode = ::onTreeNode,
                                onToggle = ::toggleTreeNode
                            )
                        }
                        ArticleList(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            listState = articleListState,
                            contentPadding = listPadding,
                            articles = articles,
                            loading = listLoading,
                            loadingMore = loadingMore,
                            endReached = endReached,
                            error = listError,
                            treeLoading = treeLoading,
                            treeError = treeError,
                            searchActive = searchActive,
                            searchQuery = searchQuery,
                            hasSubcategories = category?.children?.isNotEmpty() == true,
                            onLoadMore = viewModel::loadMore,
                            onRetryList = viewModel::retryList,
                            onRetryTree = viewModel::refreshTree,
                            onOpen = {
                                focusManager.clearFocus()
                                viewModel.openArticle(it, keepCurrentInHistory = false)
                            }
                        )
                    }
                }
            },
            floatingHeader = {
                if (showTreePane) {
                    GuideTreeHeader(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .padding(start = sideGutter, top = filterTop, end = sideGutter)
                            .onSizeChanged { treeHeaderHeightPx = it.height },
                        onBack = { treePane = false },
                        onOpenSettings = onOpenSettings,
                        taskCenterAction = taskCenterAction,
                    )
                } else {
                    GuideFilterBar(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .padding(start = filterStart, top = filterTop, end = sideGutter)
                            .onSizeChanged { filterHeightPx = it.height },
                        searchActive = searchActive,
                        searchQuery = searchQuery,
                        focusRequester = focusRequester,
                        selectedName = selectedName,
                        selectedNode = selectedNode,
                        chipParentId = chipParent?.id,
                        categories = chipParent?.children ?: tree.categories,
                        parentLabel = if (category != null) parentCategory?.name ?: "最近更新" else null,
                        onOpenTree = if (narrow) ({ treePane = true }) else null,
                        onQueryChange = viewModel::setSearchQuery,
                        onSearch = {
                            focusManager.clearFocus()
                            viewModel.submitSearch()
                        },
                        onToggleSearch = {
                            if (searchActive) focusManager.clearFocus()
                            viewModel.setSearchActive(!searchActive)
                        },
                        onOpenSettings = onOpenSettings,
                        taskCenterAction = taskCenterAction,
                        onParent = {
                            if (parentCategory == null) selectRecent()
                            else selectCategory(parentCategory)
                        },
                        onSelect = {
                            if (it.children.isNotEmpty() && it.id !in expanded) expanded.add(it.id)
                            selectCategory(it)
                        }
                    )
                }
                if (pullRefreshing || isPulling) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .padding(
                                start = if (showTreePane) sideGutter else filterStart,
                                top = filterTop + if (showTreePane) treeHeaderHeight else filterHeight,
                                end = sideGutter
                            ),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        PullToRefreshDefaults.Indicator(
                            state = pullToRefreshState,
                            isRefreshing = pullRefreshing
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun GuideTreeHeader(
    modifier: Modifier,
    onBack: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    taskCenterAction: (@Composable () -> Unit)? = null,
) {
    LiquidGlassCard(
        modifier = modifier,
        shape = GuidePillShape,
        elevation = GlassElevation.Floating,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回列表")
            }
            Text(
                "全部分类",
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            taskCenterAction?.invoke()
            if (onOpenSettings != null) GuideSettingsButton(onOpenSettings)
        }
    }
}

@Composable
private fun GuideFilterBar(
    modifier: Modifier,
    searchActive: Boolean,
    searchQuery: String,
    focusRequester: FocusRequester,
    selectedName: String,
    selectedNode: Long,
    chipParentId: Long?,
    categories: List<GuideCategory>,
    parentLabel: String?,
    onOpenTree: (() -> Unit)?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onToggleSearch: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    onParent: () -> Unit,
    onSelect: (GuideCategory) -> Unit,
    taskCenterAction: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = modifier,
        shape = GuidePillShape,
        elevation = GlassElevation.Floating
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (searchActive) {
                GuideSearchField(
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    query = searchQuery,
                    onQueryChange = onQueryChange,
                    onSearch = onSearch
                )
            } else {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GuideCategoryPill(title = selectedName, onClick = onOpenTree)
                    key(chipParentId) {
                        CategoryChips(
                            modifier = Modifier.weight(1f),
                            nodes = categories,
                            selectedNode = selectedNode,
                            parentLabel = parentLabel,
                            onParent = onParent,
                            onSelect = onSelect
                        )
                    }
                }
            }
            IconButton(onClick = onToggleSearch, modifier = Modifier.size(42.dp)) {
                Icon(
                    if (searchActive) Icons.Default.Close else Icons.Default.Search,
                    contentDescription = if (searchActive) "退出搜索" else "搜索攻略",
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            taskCenterAction?.invoke()
            if (onOpenSettings != null) GuideSettingsButton(onOpenSettings)
        }
    }
}

@Composable
private fun GuideSettingsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(42.dp)) {
        Icon(
            Icons.Default.Settings,
            contentDescription = "设置",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun GuideCategoryPill(title: String, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .widthIn(max = if (onClick == null) 148.dp else 124.dp)
            .heightIn(min = 48.dp)
            .clip(GuidePillShape)
            .then(
                if (onClick == null) Modifier
                else Modifier.clickable(onClickLabel = "选择分类", role = Role.Button, onClick = onClick)
            )
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Category,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurface,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (onClick != null) {
            Icon(
                Icons.Default.ExpandMore,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun GuideSearchField(
    modifier: Modifier,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit
) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.clip(GuidePillShape),
        placeholder = { Text("按标题搜索攻略", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            TextButton(onClick = onSearch, enabled = query.isNotBlank()) { Text("搜索") }
        },
        singleLine = true,
        shape = GuidePillShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) onSearch() })
    )
}

@Composable
private fun CategoryChips(
    modifier: Modifier,
    nodes: List<GuideCategory>,
    selectedNode: Long,
    parentLabel: String?,
    onParent: () -> Unit,
    onSelect: (GuideCategory) -> Unit
) {
    LazyRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (parentLabel != null) {
            item(key = "parent") {
                CategoryChip(label = parentLabel, isParent = true, onClick = onParent)
            }
        }
        items(nodes, key = { it.id }) { node ->
            CategoryChip(
                label = node.name,
                selected = selectedNode == node.id,
                onClick = { onSelect(node) }
            )
        }
    }
}

@Composable
private fun CategoryChip(
    label: String,
    isParent: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(GuidePillShape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (isParent) Modifier else Modifier.semantics { this.selected = selected }),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.liquidGlass(GuidePillShape, GlassElevation.Subtle, active = selected)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isParent) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.primary
                )
            }
            Text(
                label,
                modifier = Modifier.widthIn(max = if (isParent) 86.dp else 106.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CategoryTree(
    modifier: Modifier = Modifier,
    flat: List<FlatNode>,
    selectedNode: Long,
    searchActive: Boolean,
    onRecent: () -> Unit,
    onNode: (FlatNode) -> Unit,
    onToggle: (FlatNode) -> Unit,
    headerInset: Dp = 0.dp,
) {
    LazyColumn(
        modifier = modifier.liquidGlass(GuideCardShape),
        contentPadding = PaddingValues(start = 6.dp, top = headerInset + 6.dp, end = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        item {
            CategoryRow(
                label = "最近更新",
                depth = 0,
                selected = selectedNode == GuideViewModel.NODE_RECENT && !searchActive,
                onClick = onRecent
            )
        }
        items(flat, key = { it.category.id }) { node ->
            CategoryRow(
                label = node.category.name,
                depth = node.depth,
                selected = selectedNode == node.category.id && !searchActive,
                expanded = node.expanded,
                onClick = { onNode(node) },
                onToggle = if (node.hasChildren) ({ onToggle(node) }) else null
            )
        }
        item {
            Text(
                "数据来自 GameKee",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp)
            )
        }
    }
}

private data class FlatNode(
    val category: GuideCategory,
    val depth: Int,
    val hasChildren: Boolean,
    val expanded: Boolean
)

private fun flattenTree(
    categories: List<GuideCategory>,
    expanded: Set<Long>,
    depth: Int = 0
): List<FlatNode> = categories.flatMap { c ->
    val isOpen = c.id in expanded
    buildList {
        add(FlatNode(c, depth, c.children.isNotEmpty(), isOpen))
        if (isOpen && c.children.isNotEmpty()) {
            addAll(flattenTree(c.children, expanded, depth + 1))
        }
    }
}

private fun findCategoryPath(categories: List<GuideCategory>, id: Long): List<GuideCategory>? {
    for (category in categories) {
        if (category.id == id) return listOf(category)
        val path = findCategoryPath(category.children, id)
        if (path != null) return listOf(category) + path
    }
    return null
}

@Composable
private fun CategoryRow(
    label: String,
    depth: Int,
    selected: Boolean,
    onClick: () -> Unit,
    expanded: Boolean = false,
    onToggle: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (depth.coerceAtMost(4) * 8).dp)
            .then(
                if (selected) Modifier.liquidGlass(GuideThumbnailShape, GlassElevation.Subtle, active = true)
                else Modifier.clip(GuideThumbnailShape)
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.selected = selected }
                .padding(start = 10.dp, end = if (onToggle == null) 10.dp else 2.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (depth > 0 || selected) {
                Box(
                    Modifier.size(width = 2.dp, height = 14.dp).background(
                        if (selected) colors.primary else colors.outlineVariant,
                        GuidePillShape
                    )
                )
            }
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (onToggle != null) {
            IconButton(onClick = onToggle, modifier = Modifier.size(48.dp)) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "收起$label" else "展开$label",
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 文章列表

@Composable
private fun ArticleList(
    modifier: Modifier,
    listState: LazyListState,
    contentPadding: PaddingValues,
    articles: List<GuideArticle>,
    loading: Boolean,
    loadingMore: Boolean,
    endReached: Boolean,
    error: String?,
    treeLoading: Boolean,
    treeError: String?,
    searchActive: Boolean,
    searchQuery: String,
    hasSubcategories: Boolean,
    onLoadMore: () -> Unit,
    onRetryList: () -> Unit,
    onRetryTree: () -> Unit,
    onOpen: (GuideArticle) -> Unit
) {
    val hintModifier = modifier.padding(contentPadding)
    when {
        // 分类树还没就绪（首次进入）——它决定侧栏，也决定列表有没有得看
        treeLoading && articles.isEmpty() -> {
            Box(hintModifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        treeError != null && articles.isEmpty() -> {
            EmptyHint(
                text = "分类加载失败：$treeError",
                action = "重试",
                onAction = onRetryTree,
                modifier = hintModifier
            )
        }
        searchActive && searchQuery.isBlank() -> {
            EmptyHint(text = "输入关键字，按回车搜索攻略标题", modifier = hintModifier)
        }
        loading && articles.isEmpty() -> {
            Box(hintModifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        error != null && articles.isEmpty() -> {
            EmptyHint(
                text = "加载失败：$error",
                action = "重试",
                onAction = onRetryList,
                modifier = hintModifier
            )
        }
        articles.isEmpty() -> {
            EmptyHint(
                text = when {
                    searchActive -> "没有搜到「$searchQuery」相关的攻略"
                    hasSubcategories -> "这个分类下没有可直接阅读的页面\n可从上方选择子分类"
                    else -> "暂无可阅读的攻略"
                },
                modifier = hintModifier
            )
        }
        else -> {
            LazyColumn(
                state = listState,
                modifier = modifier,
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(articles, key = { it.id }) { article ->
                    ArticleCard(article = article, onClick = { onOpen(article) })
                }
                item(key = "footer") {
                    when {
                        loadingMore -> Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                        !endReached -> TextButton(
                            onClick = onLoadMore,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("加载更多") }
                        else -> Text(
                            "— 到底了 —",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            // 快滚到底部时自动续一页，免得每屏都要伸手点一次「加载更多」。
            // footer 项本身也算内容，所以倒数第二项出现就该续了。
            LaunchedEffect(listState, endReached) {
                snapshotFlow {
                    val info = listState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                    last >= info.totalItemsCount - 2
                }.collect { nearEnd ->
                    if (nearEnd && !endReached && !loading && !loadingMore) onLoadMore()
                }
            }
        }
    }
}

@Composable
private fun ArticleCard(article: GuideArticle, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(GuideCardShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GuideThumb(article)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                article.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (article.summary.isNotBlank()) {
                Text(
                    article.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (article.updatedAt > 0 || article.comments > 0) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (article.updatedAt > 0) {
                        GuideMetaPill(
                            label = remember(article.updatedAt) { formatDate(article.updatedAt) },
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    GuideMetaPill(label = article.comments.toString()) {
                        Icon(
                            Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "评论",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideMetaPill(
    label: String,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = modifier.liquidGlass(GuidePillShape, GlassElevation.Subtle)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        leadingIcon?.invoke()
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 列表缩略图。拿不到图（无缩略 / 离线）就用一个书页图标占位，不阻塞列表。 */
@Composable
private fun GuideThumb(article: GuideArticle) {
    val repo = rememberUiRepositories().gamekeeRepository()
    val bitmap by produceState<ImageBitmap?>(initialValue = null, article) {
        value = repo.loadThumb(article)
    }

    val thumbnail = bitmap
    val frame = if (thumbnail == null) Modifier.liquidGlass(GuideThumbnailShape, GlassElevation.Subtle)
    else Modifier.clip(GuideThumbnailShape)
    Box(
        modifier = Modifier
            .size(width = 86.dp, height = 68.dp)
            .then(frame),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnail != null) {
            Image(
                bitmap = thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        } else {
            Icon(
                Icons.AutoMirrored.Filled.Article,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptyHint(
    text: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.liquidGlass(GuideCardShape)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (action != null && onAction != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

private fun GuideViewModel.DetailState.articleOrNull(): GuideArticle? = when (this) {
    is GuideViewModel.DetailState.Ready -> detail.article
    is GuideViewModel.DetailState.Loading -> article
    is GuideViewModel.DetailState.Failed -> article
    GuideViewModel.DetailState.Closed -> null
}

@Composable
private fun GuideArticleViewer(
    state: GuideViewModel.DetailState,
    onBack: () -> Unit,
    onForward: (() -> Unit)?,
    onRefresh: (GuideArticle) -> Unit,
    onOpenLink: (GuideArticle) -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val article = state.articleOrNull() ?: return
    val safePadding = LocalGlassChromePadding.current
    var toolbarHeightPx by remember { mutableIntStateOf(0) }
    val toolbarHeight = with(LocalDensity.current) { toolbarHeightPx.toDp() }
    val preferredStyleTabs = remember { mutableStateMapOf<Long, Int>() }
    // 返回历史时以该条目的页签为准，不能拿另一次访问同一 ID 的页签覆盖它。
    SideEffect { preferredStyleTabs[article.id] = article.preferredStyleTab }
    val browserUrl = remember(article.id, article.preferredStyleTab) {
        val tab = article.preferredStyleTab
        Uri.parse(
            if (tab > 0) "${GameKeeOrigin}zsca2/tj/${article.id}.html?style=$tab"
            else "${GameKeeOrigin}zsca2/${article.id}.html"
        )
    }
    val refresh = {
        onRefresh(article.copy(preferredStyleTab = preferredStyleTabs[article.id] ?: article.preferredStyleTab))
    }

    Surface(Modifier.fillMaxSize(), color = colors.background) {
        GlassSubSceneHost(
            modifier = Modifier.fillMaxSize(),
            content = {
                // Keep the native WebView viewport below the toolbar so links aren't obscured.
                Box(Modifier.fillMaxSize().guideCanvas().padding(safePadding).padding(top = toolbarHeight)) {
                    when (state) {
                        is GuideViewModel.DetailState.Ready -> GuideWebContent(
                            articleId = article.id,
                            html = state.detail.html,
                            bgColor = colors.background,
                            onNavigate = { uri ->
                                val link = parseGuideLink(uri)
                                if (link == null) {
                                    context.openGuideBrowser(uri)
                                } else {
                                    val styleTab = link.styleTab ?: preferredStyleTabs[link.articleId] ?: 0
                                    val sameArticle = article.id == link.articleId
                                    if (!sameArticle || styleTab != article.preferredStyleTab) {
                                        onOpenLink(
                                            if (sameArticle) article.copy(preferredStyleTab = styleTab)
                                            else GuideArticle(
                                                id = link.articleId,
                                                title = "",
                                                summary = "",
                                                thumb = null,
                                                updatedAt = 0,
                                                comments = 0,
                                                preferredStyleTab = styleTab
                                            )
                                        )
                                    }
                                }
                            }
                        )
                        is GuideViewModel.DetailState.Loading -> Box(
                            Modifier.fillMaxSize(), contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator() }
                        is GuideViewModel.DetailState.Failed -> EmptyHint(
                            text = "正文加载失败：${state.message}",
                            action = "重试",
                            onAction = refresh
                        )
                        GuideViewModel.DetailState.Closed -> Unit
                    }
                }
            },
            floatingHeader = {
                GuideReaderToolbar(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(safePadding)
                        .onSizeChanged { toolbarHeightPx = it.height },
                    title = article.title.ifBlank { "攻略正文" },
                    canRefresh = state !is GuideViewModel.DetailState.Loading,
                    onBack = onBack,
                    onForward = if (state is GuideViewModel.DetailState.Ready) onForward else null,
                    onRefresh = refresh,
                    onOpenBrowser = { context.openGuideBrowser(browserUrl) }
                )
            }
        )
    }
}

@Composable
private fun GuideReaderToolbar(
    modifier: Modifier,
    title: String,
    canRefresh: Boolean,
    onBack: () -> Unit,
    onForward: (() -> Unit)?,
    onRefresh: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        shape = GuidePillShape,
        elevation = GlassElevation.Floating
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    modifier = Modifier.size(20.dp)
                )
            }
            if (onForward != null) {
                IconButton(onClick = onForward, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "前进",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 6.dp)
            )
            IconButton(onClick = onRefresh, enabled = canRefresh, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "刷新正文",
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onOpenBrowser, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.OpenInBrowser,
                    contentDescription = "在浏览器打开",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun GuideWebContent(
    articleId: Long,
    html: String,
    bgColor: Color,
    onNavigate: (Uri) -> Unit
) {
    val dark = bgColor.luminance() < 0.5f
    val themedHtml = remember(html, dark) { GuideHtmlRenderer.render(html, dark) }
    val wikiAutoFit = remember(html) { GuideHtmlRenderer.isWikiAutoFitDocument(html) }
    val navigate by rememberUpdatedState(onNavigate)
    // 仅文章或正文配色变化时重建页面，普通重组不重载正文。
    key(articleId, themedHtml, wikiAutoFit) {
        var progress by remember { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.matchParentSize(),
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(bgColor.toArgb())
                        settings.javaScriptEnabled = wikiAutoFit
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.textZoom = 100
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = false
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = View.OVER_SCROLL_NEVER
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                if (!request.isForMainFrame) return false
                                navigate(request.url)
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress / 100f
                            }
                        }
                        loadDataWithBaseURL(GameKeeOrigin, themedHtml, "text/html", "utf-8", null)
                    }
                },
                onRelease = { web ->
                    web.stopLoading()
                    web.destroy()
                },
                update = { web -> web.setBackgroundColor(bgColor.toArgb()) }
            )
            if (progress < 1f) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

private const val GameKeeOrigin = "https://www.gamekee.com/"
private val GameKeeArticleUrl = Regex(
    """https?://(?:www|m)\.gamekee\.com/zsca2/(?:tj/)?(\d+)(?:\.html)?(?:\?([^#]*))?(?:#.*)?""",
    RegexOption.IGNORE_CASE
)
private val GameKeeStyleQuery = Regex("""(?:style)?(\d+)""", RegexOption.IGNORE_CASE)

private data class GuideLink(val articleId: Long, val styleTab: Int?)

private fun parseGuideLink(url: Uri): GuideLink? {
    val match = GameKeeArticleUrl.matchEntire(url.toString()) ?: return null
    val id = match.groupValues[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
    val style = url.getQueryParameter("style")
        ?.let(GameKeeStyleQuery::matchEntire)?.groupValues?.get(1)?.toIntOrNull()
    return GuideLink(articleId = id, styleTab = style)
}

private fun Context.openGuideBrowser(url: Uri) {
    if (!url.scheme.equals("https", ignoreCase = true) && !url.scheme.equals("http", ignoreCase = true)) return
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url))
    } catch (_: ActivityNotFoundException) {
        // 没有可用的浏览器时保留当前正文。
    } catch (_: SecurityException) {
        // 系统不允许唤起浏览器时不打断阅读。
    }
}

// ---------------------------------------------------------------- 工具

private fun formatDate(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    return dateFormat.format(Date(epochSeconds * 1000))
}
