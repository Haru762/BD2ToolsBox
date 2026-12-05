package com.bd2toolsbox.ui.viewmodel

import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.model.GuideCategory
import com.bd2toolsbox.data.model.GuideDetail
import com.bd2toolsbox.data.repository.GamekeeRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuideViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(android.util.Log::class)
        every { android.util.Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
    }

    @After fun teardown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test fun exitingSearchRestoresANestedCategoryWithoutOpeningItsArticle() = runTest(dispatcher) {
        val leaf = GuideCategory(13, "叶子", 703)
        val directory = GuideCategory(12, "内层目录", children = listOf(leaf))
        val top = GuideCategory(11, "外层目录", children = listOf(directory))
        val repo = mockk<GamekeeRepository>()
        coEvery { repo.loadTree() } returns GamekeeRepository.TreeData(listOf(top), emptyList())
        coEvery { repo.searchArticles("魔兽", 1) } returns GamekeeRepository.ArticlePage(listOf(article(10)), false)
        val vm = GuideViewModel(repo)
        vm.refreshTree()
        dispatcher.scheduler.advanceUntilIdle()
        vm.selectNode(directory)
        vm.setSearchActive(true)
        vm.setSearchQuery("魔兽")
        vm.submitSearch()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(10L), vm.articles.value.map { it.id })
        vm.setSearchActive(false)
        assertEquals(12L, vm.selectedNode.value)
        assertEquals("内层目录", vm.selectedName.value)
        assertEquals(listOf(703L), vm.articles.value.map { it.id })
        assertEquals(GuideViewModel.DetailState.Closed, vm.detail.value)
        coVerify(exactly = 0) { repo.loadArticleDetail(any()) }
    }

    @Test fun selectingAnotherCategoryCancelsDebounceAndDoesNotReopenOldArticle() = runTest(dispatcher) {
        val repo = mockk<GamekeeRepository>()
        val blocked = CompletableDeferred<Unit>()
        coEvery { repo.loadArticleDetail(match { it.id == 2L }) } coAnswers {
            withContext(NonCancellable) { blocked.await(); detail(article(2)) }
        }
        val vm = GuideViewModel(repo)
        vm.selectNode(GuideCategory(11, "最初", 1))
        dispatcher.scheduler.runCurrent()
        vm.selectNode(GuideCategory(12, "切换", 2))
        dispatcher.scheduler.advanceTimeBy(200)
        dispatcher.scheduler.runCurrent()
        vm.selectRecent()
        blocked.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { repo.loadArticleDetail(match { it.id == 1L }) }
        coVerify(exactly = 1) { repo.loadArticleDetail(match { it.id == 2L }) }
        assertEquals(GuideViewModel.NODE_RECENT, vm.selectedNode.value)
        assertEquals(GuideViewModel.DetailState.Closed, vm.detail.value)
    }

    @Test fun searchSkipsFilteredPagesAndDoesNotDuplicateListKeys() = runTest(dispatcher) {
        val repo = mockk<GamekeeRepository>()
        coEvery { repo.searchArticles("轴", 1) } returns GamekeeRepository.ArticlePage(emptyList(), true)
        coEvery { repo.searchArticles("轴", 2) } returns GamekeeRepository.ArticlePage(listOf(article(8)), true)
        coEvery { repo.searchArticles("轴", 3) } returns GamekeeRepository.ArticlePage(listOf(article(8)), true)
        coEvery { repo.searchArticles("轴", 4) } returns GamekeeRepository.ArticlePage(listOf(article(9), article(9)), false)
        val vm = GuideViewModel(repo)
        vm.setSearchQuery("轴")
        vm.submitSearch()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(8L), vm.articles.value.map { it.id })
        assertFalse(vm.endReached.value)
        vm.loadMore()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(8L, 9L), vm.articles.value.map { it.id })
        assertTrue(vm.endReached.value)
        assertNull(vm.listError.value)
    }

    @Test fun lateSearchCannotOverrideTheNewQueryOrItsLoadingState() = runTest(dispatcher) {
        val repo = mockk<GamekeeRepository>()
        val blocked = CompletableDeferred<Unit>()
        coEvery { repo.searchArticles("旧", 1) } coAnswers {
            withContext(NonCancellable) { blocked.await(); GamekeeRepository.ArticlePage(listOf(article(7)), true) }
        }
        coEvery { repo.searchArticles("新", 1) } returns GamekeeRepository.ArticlePage(listOf(article(9)), false)
        val vm = GuideViewModel(repo)
        vm.setSearchQuery("旧")
        vm.submitSearch()
        dispatcher.scheduler.runCurrent()
        vm.setSearchQuery("新")
        vm.submitSearch()
        dispatcher.scheduler.runCurrent()
        blocked.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(9L), vm.articles.value.map { it.id })
        assertEquals("搜索：新", vm.selectedName.value)
        assertFalse(vm.listLoading.value)
        assertTrue(vm.endReached.value)
    }

    @Test fun articleBackStackRestoresContentAndNewRootDropsOldHistory() = runTest(dispatcher) {
        val repo = mockk<GamekeeRepository>()
        coEvery { repo.loadArticleDetail(any()) } coAnswers { detail(firstArg()) }
        val vm = GuideViewModel(repo)
        val base = article(1)
        val costume = article(2).copy(preferredStyleTab = 2)
        vm.openArticle(base, keepCurrentInHistory = false)
        dispatcher.scheduler.advanceUntilIdle()
        vm.openArticle(costume)
        dispatcher.scheduler.advanceUntilIdle()
        vm.openArticle(article(3))
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.backFromArticle())
        assertEquals(costume, (vm.detail.value as GuideViewModel.DetailState.Ready).detail.article)
        assertTrue(vm.backFromArticle())
        assertEquals(base, (vm.detail.value as GuideViewModel.DetailState.Ready).detail.article)
        vm.openArticle(costume)
        dispatcher.scheduler.advanceUntilIdle()
        vm.openArticle(article(4), keepCurrentInHistory = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.backFromArticle())
        assertEquals(GuideViewModel.DetailState.Closed, vm.detail.value)
        assertFalse(vm.backFromArticle())
        coVerify(exactly = 1) { repo.loadArticleDetail(base) }
    }

    private fun article(id: Long) = GuideArticle(id, "文章 $id", "", null, 0, 0)
    private fun detail(article: GuideArticle) = GuideDetail(article, "<p>${article.title}</p>", 1L)
}
