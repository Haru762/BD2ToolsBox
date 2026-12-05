package com.bd2toolsbox.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.model.GuideCategory
import com.bd2toolsbox.data.model.GuideDetail
import com.bd2toolsbox.data.repository.GamekeeRepository
import com.bd2toolsbox.feature.guides.RequestGeneration
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「攻略」板块的状态。刻意独立于 [MainViewModel]：那一个已经两千多行、全与 mod
 * 处理相关，攻略只是个在线阅读器，两边唯一的交集是没有 —— 分开互不拖累。
 *
 * 导航模型跟 gamekee 网站一致：wiki 是「一棵由页面组成的树」，叶子条目绑定
 * 一篇文章（contentId），点开即读；目录条目展开后，右栏列出它下面所有可读的
 * 子页面。右栏的另外两种内容是「最近更新」（随树一次带回）和搜索结果
 * （走 gamekee 的搜索接口，带分页）。
 */
@HiltViewModel
class GuideViewModel @Inject constructor(
    // T17：仓储改构造注入（Hilt 单例），不再用 initialize(context)+lateinit 装配。
    private val repo: GamekeeRepository,
) : ViewModel() {

    companion object {
        private const val TAG = "GuideViewModel"

        /** 侧栏第一项「最近更新」的虚拟节点 id。真实分类 id 都是正数，不会撞上。 */
        const val NODE_RECENT = -1L
        private const val CATEGORY_DEBOUNCE_MS = 160L
        private const val MAX_EMPTY_PAGES = 5
        private const val HISTORY_LIMIT = 24
    }

    // ---------------------------------------------------------------- 分类树

    data class TreeState(
        val categories: List<GuideCategory> = emptyList(),
        val recent: List<GuideArticle> = emptyList()
    )

    private val _tree = MutableStateFlow(TreeState())
    val tree: StateFlow<TreeState> = _tree.asStateFlow()

    private val _treeLoading = MutableStateFlow(false)
    val treeLoading: StateFlow<Boolean> = _treeLoading.asStateFlow()

    private val _treeError = MutableStateFlow<String?>(null)
    val treeError: StateFlow<String?> = _treeError.asStateFlow()

    private var nodesById: Map<Long, GuideCategory> = emptyMap()
    private var siblingsById: Map<Long, List<GuideArticle>> = emptyMap()

    // ---------------------------------------------------------------- 右栏列表

    /** 当前选中的侧栏节点 id；[NODE_RECENT] 表示「最近更新」。仅用于侧栏高亮。 */
    private val _selectedNode = MutableStateFlow(NODE_RECENT)
    val selectedNode: StateFlow<Long> = _selectedNode.asStateFlow()

    private val _selectedName = MutableStateFlow("最近更新")
    val selectedName: StateFlow<String> = _selectedName.asStateFlow()

    private val _articles = MutableStateFlow<List<GuideArticle>>(emptyList())
    val articles: StateFlow<List<GuideArticle>> = _articles.asStateFlow()

    private val _listLoading = MutableStateFlow(false)
    val listLoading: StateFlow<Boolean> = _listLoading.asStateFlow()

    private val _loadingMore = MutableStateFlow(false)
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    private val _endReached = MutableStateFlow(true)
    val endReached: StateFlow<Boolean> = _endReached.asStateFlow()

    private val _listError = MutableStateFlow<String?>(null)
    val listError: StateFlow<String?> = _listError.asStateFlow()

    private var searchPage = 1
    private var searchKeyword = ""
    private var searching = false
    private var searchJob: Job? = null
    private var searchFailedPage: Int? = null

    // ---------------------------------------------------------------- 搜索

    private val _searchActive = MutableStateFlow(false)
    val searchActive: StateFlow<Boolean> = _searchActive.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    // ---------------------------------------------------------------- 正文阅读

    sealed interface DetailState {
        data object Closed : DetailState
        data class Loading(val article: GuideArticle) : DetailState
        data class Ready(val detail: GuideDetail, val fromCache: Boolean) : DetailState
        data class Failed(val article: GuideArticle, val message: String) : DetailState
    }

    private val _detail = MutableStateFlow<DetailState>(DetailState.Closed)
    val detail: StateFlow<DetailState> = _detail.asStateFlow()

    /** 阅读层里点站内链接跳走的文章，返回键先逐层退回这里。 */
    private val detailHistory = ArrayDeque<GuideDetail>()

    /** T30：正文请求代次 —— 只有仍对应当前阅读意图的结果可提交。 */
    private val detailGeneration = RequestGeneration()
    private var detailJob: Job? = null

    /** T30：搜索/列表请求代次 —— 退出搜索或重新搜索后，旧页结果不得覆盖新状态。 */
    private val searchGeneration = RequestGeneration()

    // ---------------------------------------------------------------- 缓存

    private val _cacheUsage = MutableStateFlow(0L to 0)
    val cacheUsage: StateFlow<Pair<Long, Int>> = _cacheUsage.asStateFlow()

    /**
     * T17：仓储改构造注入后，initialize 不再需要 context/lateinit 装配，只保留
     * 「进入攻略 tab 就刷新」的入口语义（用户要求实时）。首次顺手刷一下缓存用量。
     */
    fun initialize() {
        if (!cacheUsagePrimed) {
            cacheUsagePrimed = true
            refreshCacheUsage()
        }
        // 每次进入攻略 tab 都拉新树（用户要求实时）—— ViewModel 挂在 Activity 上，
        // tab 切回来时 GuideScreen 重新组合、LaunchedEffect 再调一次这里
        refreshTree()
    }

    /** 缓存用量首次已刷（替代旧的 `::repo.isInitialized` 判断）。 */
    private var cacheUsagePrimed = false

    // ---------------------------------------------------------------- 树

    fun refreshTree() {
        if (_treeLoading.value) return
        _treeLoading.value = true
        _treeError.value = null
        viewModelScope.launch {
            try {
                val t = repo.loadTree()
                val nodes = HashMap<Long, GuideCategory>()
                val siblings = HashMap<Long, List<GuideArticle>>()
                fun walk(group: List<GuideCategory>) {
                    val readable = group.asReadableArticles()
                    for (node in group) {
                        nodes[node.id] = node
                        siblings[node.id] = readable
                        walk(node.children)
                    }
                }
                walk(t.categories)
                nodesById = nodes
                siblingsById = siblings
                _tree.value = TreeState(t.categories, t.recent)
                if (!searching) showCategory(nodesById[_selectedNode.value])
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "分类树加载失败", e)
                _treeError.value = e.message ?: "加载失败"
            } finally {
                _treeLoading.value = false
            }
        }
    }

    // ---------------------------------------------------------------- 右栏动作

    /** 把一组树节点转成右栏条目：绑定了文章的叶子才可读，图标用条目自带的那张。 */
    private fun List<GuideCategory>.asReadableArticles(): List<GuideArticle> =
        filter { it.contentId > 0 }.map { it.toArticle() }.distinctBy { it.id }

    private fun GuideCategory.toArticle(): GuideArticle = GuideArticle(contentId, name, "", icon, 0, 0)

    fun selectRecent() {
        stopSearch()
        dismissArticle()
        showCategory(null)
    }

    /**
     * 点侧栏节点。
     * 叶子（绑定文章）→ 右栏列出同级可读页面，并直接打开文章 —— 与网页版一致；
     * 目录 → 展开交给界面处理，右栏列出它的子页面；两者都没有则给空态提示。
     */
    fun selectNode(node: GuideCategory) {
        stopSearch()
        val current = nodesById[node.id] ?: node
        showCategory(current)
        if (current.contentId > 0) requestArticle(current.toArticle(), keepCurrentInHistory = false, debounce = true)
        else dismissArticle()
    }

    private fun showCategory(node: GuideCategory?) {
        _selectedNode.value = node?.id ?: NODE_RECENT
        _selectedName.value = node?.name ?: "最近更新"
        _listError.value = null
        _articles.value = when {
            node == null -> _tree.value.recent.distinctBy { it.id }
            node.contentId <= 0 -> node.children.asReadableArticles()
            else -> siblingsById[node.id].orEmpty().ifEmpty { listOf(node.toArticle()) }
        }
        _endReached.value = true
    }

    fun retryList() {
        if (searching) {
            if (searchJob?.isActive != true) loadSearchPage(reset = false)
        } else refreshTree()
    }

    fun loadMore() {
        if (!searching || searchJob?.isActive == true || _endReached.value) return
        loadSearchPage(reset = false)
    }

    private fun loadSearchPage(reset: Boolean) {
        var pageToLoad = if (reset) 1 else searchFailedPage ?: searchPage
        val keyword = searchKeyword
        val token = searchGeneration.next()
        searchJob?.cancel()
        searchFailedPage = null
        _listError.value = null
        if (reset) {
            _articles.value = emptyList()
            _endReached.value = false
            _loadingMore.value = false
            _listLoading.value = true
        } else if (_articles.value.isEmpty()) {
            _listLoading.value = true
        } else {
            _loadingMore.value = true
        }
        searchJob = viewModelScope.launch {
            try {
                val seen = _articles.value.mapTo(HashSet()) { it.id }
                repeat(MAX_EMPTY_PAGES) {
                    val page = repo.searchArticles(keyword, pageToLoad)
                    if (!searchGeneration.isCurrent(token)) return@launch
                    val usable = page.articles.filter { seen.add(it.id) }
                    searchPage = ++pageToLoad
                    _endReached.value = !page.hasMore
                    if (usable.isNotEmpty() || !page.hasMore) {
                        _articles.value = _articles.value + usable
                        return@launch
                    }
                    // Full raw pages can contain no usable or new rows. There is no load-more
                    // footer in the empty UI, so advance the cursor here.
                }
                if (_articles.value.isEmpty()) _listError.value = "当前几页没有可显示的结果，重试可继续搜索"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!searchGeneration.isCurrent(token)) return@launch
                Log.w(TAG, "搜索失败", e)
                searchFailedPage = pageToLoad
                _listError.value = e.message ?: "加载失败"
            } finally {
                if (searchGeneration.isCurrent(token)) {
                    _listLoading.value = false
                    _loadingMore.value = false
                }
            }
        }
    }

    // ---------------------------------------------------------------- 搜索

    fun setSearchActive(active: Boolean) {
        if (active) _searchActive.value = true else {
            stopSearch()
            showCategory(nodesById[_selectedNode.value])
        }
    }

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
    }

    /** 提交搜索。空关键字不动作。 */
    fun submitSearch() {
        val q = _searchQuery.value.trim()
        if (q.isEmpty()) return
        if (searching && searchKeyword == q && searchJob?.isActive == true) return
        _searchActive.value = true
        searching = true
        searchKeyword = q
        _selectedName.value = "搜索：$q"
        loadSearchPage(reset = true)
    }

    private fun stopSearch() {
        _searchActive.value = false
        _searchQuery.value = ""
        searching = false
        searchGeneration.invalidate()
        searchJob?.cancel()
        searchJob = null
        searchFailedPage = null
        _listLoading.value = false
        _loadingMore.value = false
    }

    // ---------------------------------------------------------------- 正文阅读

    fun openArticle(article: GuideArticle, keepCurrentInHistory: Boolean = true) {
        requestArticle(article, keepCurrentInHistory, debounce = false)
    }

    private fun requestArticle(article: GuideArticle, keepCurrentInHistory: Boolean, debounce: Boolean) {
        val current = _detail.value
        if (!keepCurrentInHistory) detailHistory.clear()
        if (current is DetailState.Loading && current.article.id == article.id &&
            current.article.preferredStyleTab == article.preferredStyleTab) return
        if (keepCurrentInHistory && current is DetailState.Ready &&
            current.detail.article.id != article.id) {
            if (detailHistory.size >= HISTORY_LIMIT) detailHistory.removeFirst()
            detailHistory.addLast(current.detail)
        }
        // T30：每次打开开启新一代；旧请求迟到时不提交（也不会重开已关闭的文章）。
        val token = detailGeneration.next()
        detailJob?.cancel()
        _detail.value = DetailState.Loading(article)
        detailJob = viewModelScope.launch {
            try {
                if (debounce) delay(CATEGORY_DEBOUNCE_MS)
                val detail = repo.loadArticleDetail(article)
                if (!detailGeneration.isCurrent(token)) return@launch
                _detail.value = DetailState.Ready(detail, fromCache = detail.fromCache)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!detailGeneration.isCurrent(token)) return@launch
                Log.w(TAG, "正文加载失败: ${article.id}", e)
                _detail.value = DetailState.Failed(article, e.message ?: "加载失败")
            }
        }
    }

    /**
     * 阅读层返回。先退站内跳转的历史，退无可退才收起整个阅读层。
     * 返回 true 表示消费了这次返回（还有东西可退）。
     */
    fun backFromArticle(): Boolean {
        cancelDetailRequest()
        val prev = detailHistory.removeLastOrNull()
        if (prev != null) {
            _detail.value = DetailState.Ready(prev, fromCache = true)
            return true
        }
        val closed = _detail.value != DetailState.Closed
        _detail.value = DetailState.Closed
        return closed
    }

    fun dismissArticle() {
        cancelDetailRequest()
        detailHistory.clear()
        _detail.value = DetailState.Closed
    }

    private fun cancelDetailRequest() {
        detailGeneration.invalidate()
        detailJob?.cancel()
        detailJob = null
    }

    // ---------------------------------------------------------------- 缓存

    fun refreshCacheUsage() {
        cacheUsageJob?.cancel()
        cacheUsageJob = viewModelScope.launch {
            _cacheUsage.value = withContext(Dispatchers.IO) { repo.usage() }
        }
    }

    private var cacheUsageJob: Job? = null

    fun clearGuideCache() {
        cacheUsageJob?.cancel()
        cacheUsageJob = viewModelScope.launch {
            _cacheUsage.value = withContext(Dispatchers.IO) {
                repo.clearCache()
                repo.usage()
            }
        }
    }
}
