package com.bd2toolsbox.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.model.GuideCategory
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.feature.guides.render.GuideHtmlRenderer
import com.bd2toolsbox.ui.viewmodel.GuideViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val GuideCardShape = RoundedCornerShape(16.dp)
private val GuideThumbnailShape = RoundedCornerShape(12.dp)

/**
 * GameKee 站内阅读器。窄屏将分类树作为单独页面，宽屏保留分类与文章双栏。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GuideScreen(viewModel: GuideViewModel) {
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
    val cacheUsage by viewModel.cacheUsage.collectAsStateWithLifecycle()
    val detail by viewModel.detail.collectAsStateWithLifecycle()

    val narrow = LocalConfiguration.current.screenWidthDp < 600
    val focusManager = LocalFocusManager.current
    var treePane by rememberSaveable { mutableStateOf(false) }
    val expanded = remember { mutableStateListOf<Long>() }
    val forwardHistory = remember { mutableStateListOf<GuideArticle>() }
    val readerOpen = detail != GuideViewModel.DetailState.Closed

    LaunchedEffect(readerOpen) {
        if (!readerOpen) forwardHistory.clear()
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
    var boxTopInWindow by remember { mutableFloatStateOf(10_000f) }
    LaunchedEffect(treeLoading, pullRefreshing) {
        if (!treeLoading) pullRefreshing = false
    }

    // 返回键按层级回退：正文 → 分类树 → 搜索。
    BackHandler(
        enabled = readerOpen || (narrow && treePane) || searchActive
    ) {
        when {
            readerOpen -> backFromArticle()
            narrow && treePane -> treePane = false
            else -> viewModel.setSearchActive(false)
        }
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

    fun onTreeNode(node: FlatNode) {
        if (node.hasChildren) {
            if (node.expanded) expanded.remove(node.category.id)
            else expanded.add(node.category.id)
        }
        // 树中纯目录继续展开，不把用户从树里带到没有直连文章的列表。
        if (node.category.contentId > 0L || node.category.children.any { it.contentId > 0L }) {
            selectCategory(node.category)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .pullToRefresh(
                enabled = detail == GuideViewModel.DetailState.Closed,
                isRefreshing = pullRefreshing,
                state = pullToRefreshState,
                onRefresh = {
                    pullRefreshing = true
                    viewModel.refreshTree()
                }
            )
            .onGloballyPositioned { boxTopInWindow = it.positionInWindow().y }
    ) {
        if (narrow && treePane) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = GuideCardShape, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { treePane = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回列表")
                        }
                        Text(
                            "全部分类",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                CategoryTree(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    flat = flat,
                    selectedNode = selectedNode,
                    searchActive = searchActive,
                    cacheUsage = cacheUsage,
                    onRecent = ::selectRecent,
                    onNode = ::onTreeNode,
                    onClearCache = viewModel::clearGuideCache
                )
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                if (!narrow) {
                    CategoryTree(
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp)
                            .width(176.dp).fillMaxHeight(),
                        flat = flat,
                        selectedNode = selectedNode,
                        searchActive = searchActive,
                        cacheUsage = cacheUsage,
                        onRecent = ::selectRecent,
                        onNode = ::onTreeNode,
                        onClearCache = viewModel::clearGuideCache
                    )
                }

                Column(Modifier.weight(1f)) {
                    GuideFilterBar(
                        title = selectedName,
                        searchActive = searchActive,
                        onOpenCategories = if (narrow) {
                            {
                                focusManager.clearFocus()
                                treePane = true
                            }
                        } else null,
                        onToggleSearch = {
                            if (searchActive) focusManager.clearFocus()
                            viewModel.setSearchActive(!searchActive)
                        }
                    )
                    AnimatedVisibility(searchActive) {
                        GuideSearchField(
                            query = searchQuery,
                            onQueryChange = viewModel::setSearchQuery,
                            onSearch = {
                                focusManager.clearFocus()
                                viewModel.submitSearch()
                            }
                        )
                    }
                    if (!searchActive) {
                        key(chipParent?.id) {
                            CategoryChips(
                                nodes = chipParent?.children ?: tree.categories,
                                selectedNode = selectedNode,
                                parentLabel = if (category != null) {
                                    parentCategory?.name ?: "最近更新"
                                } else null,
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
                    }
                    ArticleList(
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
        }

        // 与 ModScreen 一样，把指示器锚点补偿到窗口顶端。
        PullToRefreshDefaults.Indicator(
            state = pullToRefreshState,
            isRefreshing = pullRefreshing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .graphicsLayer { translationY = -boxTopInWindow },
        )

        val articleState = detail
        if (articleState != GuideViewModel.DetailState.Closed) {
            GuideArticleViewer(
                state = articleState,
                onBack = ::backFromArticle,
                onForward = if (forwardHistory.isNotEmpty()) ::forwardToArticle else null,
                // Reopening the same ID refreshes it without pushing or clearing history.
                onRefresh = { viewModel.openArticle(it) },
                onOpenLink = {
                    forwardHistory.clear()
                    viewModel.openArticle(it)
                }
            )
        }
    }
}

@Composable
private fun GuideFilterBar(
    title: String,
    searchActive: Boolean,
    onOpenCategories: (() -> Unit)?,
    onToggleSearch: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.weight(1f),
            shape = GuideCardShape,
            color = colors.surfaceContainer
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onOpenCategories == null) Modifier
                        else Modifier.clickable(role = Role.Button, onClick = onOpenCategories)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(36.dp)
                        .background(colors.secondaryContainer, GuideThumbnailShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Category,
                        contentDescription = null,
                        tint = colors.onSecondaryContainer,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "攻略分类",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onOpenCategories != null) {
                    Icon(
                        Icons.Default.ExpandMore,
                        contentDescription = "选择分类",
                        tint = colors.onSurfaceVariant
                    )
                }
            }
        }
        FilledTonalIconButton(
            onClick = onToggleSearch,
            shape = GuideCardShape,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                if (searchActive) Icons.Default.Close else Icons.Default.Search,
                contentDescription = if (searchActive) "退出搜索" else "搜索攻略"
            )
        }
    }
}

@Composable
private fun GuideSearchField(query: String, onQueryChange: (String) -> Unit, onSearch: () -> Unit) {
    val focusRequester = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .focusRequester(focusRequester),
        placeholder = { Text("按标题搜索攻略", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            TextButton(onClick = onSearch, enabled = query.isNotBlank()) { Text("搜索") }
        },
        singleLine = true,
        shape = GuideCardShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank()) onSearch() })
    )
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
}

@Composable
private fun CategoryChips(
    nodes: List<GuideCategory>,
    selectedNode: Long,
    parentLabel: String?,
    onParent: () -> Unit,
    onSelect: (GuideCategory) -> Unit
) {
    if (nodes.isEmpty() && parentLabel == null) return

    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (parentLabel != null) {
            item(key = "parent") {
                AssistChip(
                    onClick = onParent,
                    shape = GuideCardShape,
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    leadingIcon = {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { CategoryChipLabel(parentLabel) }
                )
            }
        }
        items(nodes, key = { it.id }) { node ->
            FilterChip(
                selected = selectedNode == node.id,
                onClick = { onSelect(node) },
                shape = GuideCardShape,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                label = { CategoryChipLabel(node.name) }
            )
        }
    }
}

@Composable
private fun CategoryChipLabel(label: String) {
    Text(
        label,
        modifier = Modifier.widthIn(max = 180.dp),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun CategoryTree(
    modifier: Modifier = Modifier,
    flat: List<FlatNode>,
    selectedNode: Long,
    searchActive: Boolean,
    cacheUsage: Pair<Long, Int>,
    onRecent: () -> Unit,
    onNode: (FlatNode) -> Unit,
    onClearCache: () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = GuideCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                CategoryRow(
                    label = "最近更新",
                    depth = 0,
                    selected = selectedNode == GuideViewModel.NODE_RECENT && !searchActive,
                    hasChildren = false,
                    expanded = false,
                    onClick = onRecent
                )
            }
            items(flat, key = { it.category.id }) { node ->
                CategoryRow(
                    label = node.category.name,
                    depth = node.depth,
                    selected = selectedNode == node.category.id && !searchActive,
                    hasChildren = node.hasChildren,
                    expanded = node.expanded,
                    onClick = { onNode(node) }
                )
            }
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "数据来自 GameKee\n棕色尘埃2分区",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    if (cacheUsage.second > 0) {
                        TextButton(onClick = onClearCache) {
                            Text(
                                "清空缓存 ${formatCacheSize(cacheUsage.first)}",
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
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
    hasChildren: Boolean,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.selected = selected },
        shape = GuideCardShape,
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp)
                .padding(start = (12 + depth.coerceAtMost(4) * 10).dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (hasChildren) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 文章列表

@Composable
private fun ArticleList(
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
    when {
        // 分类树还没就绪（首次进入）——它决定侧栏，也决定列表有没有得看
        treeLoading && articles.isEmpty() -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        treeError != null && articles.isEmpty() -> {
            EmptyHint(
                text = "分类加载失败：$treeError",
                action = "重试",
                onAction = onRetryTree
            )
        }
        searchActive && searchQuery.isBlank() -> {
            EmptyHint(text = "输入关键字，按回车搜索攻略标题")
        }
        loading && articles.isEmpty() -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        error != null && articles.isEmpty() -> {
            EmptyHint(text = "加载失败：$error", action = "重试", onAction = onRetryList)
        }
        articles.isEmpty() -> {
            EmptyHint(
                text = when {
                    searchActive -> "没有搜到「$searchQuery」相关的攻略"
                    hasSubcategories -> "这个分类下没有可直接阅读的页面\n可从上方选择子分类"
                    else -> "暂无可阅读的攻略"
                }
            )
        }
        else -> {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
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
            // 切换列表内容后回到顶部，否则新分类会停在上一屏滚到的位置
            LaunchedEffect(articles.firstOrNull()?.id) {
                listState.scrollToItem(0)
            }
        }
    }
}

@Composable
private fun ArticleCard(article: GuideArticle, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = GuideCardShape,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GuideThumb(article)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    article.title,
                    style = MaterialTheme.typography.titleSmall,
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            remember(article.updatedAt) { formatDate(article.updatedAt) },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 6.dp)
                        )
                        Icon(
                            Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "评论",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            article.comments.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

/** 列表缩略图。拿不到图（无缩略 / 离线）就用一个书页图标占位，不阻塞列表。 */
@Composable
private fun GuideThumb(article: GuideArticle) {
    val repo = rememberUiRepositories().gamekeeRepository()
    val bitmap by produceState<ImageBitmap?>(initialValue = null, article) {
        value = repo.loadThumb(article)
    }

    Box(
        modifier = Modifier
            .size(width = 86.dp, height = 64.dp)
            .clip(GuideThumbnailShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        val thumbnail = bitmap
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
private fun EmptyHint(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Surface(shape = GuideCardShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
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
        Column(Modifier.fillMaxSize()) {
            Surface(color = colors.surfaceContainer) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    if (onForward != null) {
                        IconButton(onClick = onForward, enabled = state is GuideViewModel.DetailState.Ready) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "前进")
                        }
                    }
                    Text(
                        article.title.ifBlank { "攻略正文" },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = refresh, enabled = state !is GuideViewModel.DetailState.Loading) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新正文")
                    }
                    IconButton(onClick = { context.openGuideBrowser(browserUrl) }) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "在浏览器打开")
                    }
                }
            }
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
    val navigate by rememberUpdatedState(onNavigate)
    // 仅文章或正文配色变化时重建页面，普通重组不重载正文。
    key(articleId, themedHtml) {
        var progress by remember { mutableFloatStateOf(0f) }
        Column(Modifier.fillMaxSize()) {
            if (progress < 1f) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(bgColor.toArgb())
                        settings.javaScriptEnabled = false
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
                update = { web ->
                    web.setBackgroundColor(bgColor.toArgb())
                }
            )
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

private fun formatCacheSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
