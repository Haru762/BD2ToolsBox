package com.bd2toolsbox.feature.cdk

import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.RedeemOutcome
import com.bd2toolsbox.data.repository.Bd2RedeemRepository
import com.bd2toolsbox.data.repository.GamekeeRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T31：兑换结局/汇总与 ViewModel 提交控制的 JVM 验证。 */
@OptIn(ExperimentalCoroutinesApi::class)
class CdkViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setup() = Dispatchers.setMain(dispatcher)

    @After fun teardown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun outcome(
        success: Boolean = false,
        retryable: Boolean = true,
        errorCode: String? = null
    ) = RedeemOutcome("CODE", success, "msg", retryable = retryable, errorCode = errorCode)

    // ---------------------------------------------------------------- 结局映射

    @Test fun dispositionMapsEveryCase() {
        assertEquals(RedeemDisposition.SUCCESS, dispositionOf(outcome(success = true)))
        assertEquals(
            RedeemDisposition.ALREADY_REDEEMED,
            dispositionOf(outcome(retryable = false, errorCode = "AlreadyUsed"))
        )
        assertEquals(
            RedeemDisposition.TERMINAL_FAILURE,
            dispositionOf(outcome(retryable = false, errorCode = "InvalidCode"))
        )
        assertEquals(
            RedeemDisposition.RETRYABLE_FAILURE,
            dispositionOf(outcome(retryable = true, errorCode = "BadRequest"))
        )
        assertEquals(
            RedeemDisposition.UNKNOWN,
            dispositionOf(outcome(retryable = true, errorCode = "UnknownResult"))
        )
    }

    // ---------------------------------------------------------------- 汇总

    @Test fun emptyCollectionIsNeitherSettledNorAllRedeemed() {
        val s = summarizeRedemption(emptyList())
        assertEquals(0, s.total)
        assertFalse("空集合不能显示全部兑换成功", s.allRedeemed)
        assertFalse(s.settled)
    }

    @Test fun allTerminalFailuresAreSettledButZeroSuccess() {
        val s = summarizeRedemption(
            listOf(RedeemDisposition.TERMINAL_FAILURE, RedeemDisposition.TERMINAL_FAILURE)
        )
        assertTrue("全是终局失败可以标为已处理", s.settled)
        assertEquals(0, s.successCount)
        assertFalse(s.allRedeemed)
    }

    @Test fun mixedResultsSummarizeCorrectly() {
        val s = summarizeRedemption(
            listOf(
                RedeemDisposition.SUCCESS,
                RedeemDisposition.ALREADY_REDEEMED,
                RedeemDisposition.TERMINAL_FAILURE,
                RedeemDisposition.RETRYABLE_FAILURE,
                RedeemDisposition.NOT_ATTEMPTED,
                RedeemDisposition.UNKNOWN
            )
        )
        assertEquals(1, s.successCount)
        assertEquals(1, s.alreadyRedeemedCount)
        assertEquals(1, s.terminalFailureCount)
        assertEquals(2, s.pendingCount)
        assertEquals(1, s.unknownCount)
        assertEquals(6, s.total)
        assertFalse(s.settled)
        assertFalse(s.allRedeemed)
    }

    @Test fun successPlusAlreadyRedeemedIsAllRedeemed() {
        val s = summarizeRedemption(
            listOf(RedeemDisposition.SUCCESS, RedeemDisposition.ALREADY_REDEEMED)
        )
        assertTrue(s.allRedeemed)
        assertTrue(s.settled)
    }

    @Test fun unknownOrPendingBlocksSettled() {
        assertFalse(summarizeRedemption(listOf(RedeemDisposition.SUCCESS, RedeemDisposition.UNKNOWN)).settled)
        assertFalse(summarizeRedemption(listOf(RedeemDisposition.SUCCESS, RedeemDisposition.RETRYABLE_FAILURE)).settled)
    }

    // ---------------------------------------------------------------- ViewModel

    private fun item(code: String) = CdkItem(code, "reward", 0L, expired = false)

    private fun gamekee(): GamekeeRepository = mockk(relaxed = true)

    private fun repo(): Bd2RedeemRepository {
        val repo = mockk<Bd2RedeemRepository>(relaxed = true)
        every { repo.savedUserIds() } returns listOf("user")
        every { repo.loadHistory() } returns emptyList()
        every { repo.tryStartStartupRedemption() } returns false
        every { repo.codeSettlements(any()) } returns emptyMap()
        return repo
    }

    @Test fun redeemAllPublishesSummaryFromOutcomes() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.redeemAutoBatch(any()) } returns BatchRedeemSummary.fromOutcomes(listOf(
            "user" to outcome(success = true),
            "user" to outcome(retryable = false, errorCode = "InvalidCode")
        ))
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        val summary = vm.redeemAll(listOf(item("A"), item("B")))
        assertEquals(1, summary.successCount)
        assertEquals(1, summary.terminalFailureCount)
        assertEquals(summary, vm.ui.value.lastSummary)
        assertFalse(vm.ui.value.batchRedeeming)
    }

    @Test fun concurrentSubmitsDoNotInterleave() = runTest(dispatcher) {
        val repo = repo()
        val gate = CompletableDeferred<Unit>()
        var active = 0
        var maxActive = 0
        coEvery { repo.redeemAutoBatch(any()) } coAnswers {
            active++
            if (active > maxActive) maxActive = active
            gate.await()
            active--
            BatchRedeemSummary(emptyList())
        }
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        val first = async { vm.redeemAll(listOf(item("A"))) }
        val second = async { vm.redeemAll(listOf(item("B"))) }
        // 让两个协程都到达互斥锁
        kotlinx.coroutines.yield()
        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals("同一时刻只能有一次提交在跑", 1, maxActive)
        coVerify(exactly = 2) { repo.redeemAutoBatch(any()) }
    }

    @Test fun repositoryFailureIsSurfacedNotSwallowed() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.redeemAutoBatch(any()) } throws RuntimeException("network down")
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        try {
            vm.redeemAll(listOf(item("A")))
            org.junit.Assert.fail("异常必须上抛")
        } catch (_: RuntimeException) {
            assertFalse(vm.ui.value.batchRedeeming)
            assertTrue(vm.ui.value.error?.contains("network down") == true)
        }
    }
    // ------------------------------------------------- T45：账号维度结果

    @Test fun perAccountBreakdownIsPublishedFromOutcomes() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.redeemAutoBatch(any()) } returns BatchRedeemSummary.fromOutcomes(listOf(
            "alice" to outcome(retryable = false, errorCode = "InvalidCode"),
            "bob" to outcome(retryable = false, errorCode = "InvalidCode")
        ))
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        vm.redeemAll(listOf(item("A")))
        val batch = vm.ui.value.lastBatch
        assertNotNull("必须留下账号维度结果", batch)
        assertEquals(2, batch!!.perAccount.size)
        // 两个账号都终局失败：没有任何成功行级标签
        batch.perAccount.forEach { row ->
            assertEquals("兑换失败", row.label())
            assertFalse(row.describe().contains("成功"))
        }
        assertEquals("兑换失败", batch.aggregate.resultLabel())
        assertEquals(0, batch.aggregate.successCount)
        assertFalse("全终局失败没有可重试内容", batch.canRetry)
        assertFalse(vm.ui.value.canRetry)
    }

    @Test fun perAccountBreakdownKeepsAccurateCountsForMixedResult() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.redeemAutoBatch(any()) } returns BatchRedeemSummary.fromOutcomes(listOf(
            "alice" to outcome(success = true),
            "bob" to outcome(retryable = true, errorCode = "Timeout")
        ))
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        vm.redeemAll(listOf(item("A")))
        val batch = requireNotNull(vm.ui.value.lastBatch)
        val byId = batch.perAccount.associateBy { it.accountId }
        assertEquals("成功 1", byId.getValue("alice").describe().substringAfter("："))
        assertEquals("待重试 1", byId.getValue("bob").describe().substringAfter("："))
        assertEquals(1, batch.aggregate.successCount)
        assertEquals(1, batch.aggregate.pendingCount)
        assertTrue("还有可重试项，入口允许重试", batch.canRetry)
        assertEquals("部分成功", batch.aggregate.resultLabel())
    }

    @Test fun unknownResultsKeepTheEntryRetryable() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.redeemAutoBatch(any()) } returns BatchRedeemSummary.fromOutcomes(listOf(
            "alice" to outcome(retryable = true, errorCode = "UnknownResult")
        ))
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        vm.redeemAll(listOf(item("A")))
        val batch = requireNotNull(vm.ui.value.lastBatch)
        assertEquals("结果未知", batch.perAccount.single().label())
        assertTrue(batch.canRetry)
        assertFalse("未知不得被当成已兑换", batch.aggregate.allRedeemed)
    }
    @Test fun startupRedemptionRunsSilentlyAndPublishesOnlyNewSuccesses() = runTest(dispatcher) {
        val repo = repo()
        val games = gamekee()
        val items = listOf(item("CODE"))
        val reply = CompletableDeferred<List<Pair<String, RedeemOutcome>>>()
        every { repo.tryStartStartupRedemption() } returnsMany listOf(true, false)
        coEvery { games.loadCdk() } returns items
        coEvery { repo.autoRedeem(items) } coAnswers { reply.await() }
        val vm = CdkViewModel(repo, games, dispatcher)
        vm.silentAutoRedeemOnStartup()
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.ui.value.busy)
        assertNull(vm.startupRedeemNotice.value)
        reply.complete(listOf("alice" to outcome(success = true), "bob" to outcome(success = true)))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("已自动兑换 1 个新兑换码", vm.startupRedeemNotice.value)
        assertEquals(0, vm.ui.value.lastSummary.total)
        vm.consumeStartupRedeemNotice()
        assertNull(vm.startupRedeemNotice.value)
        coVerify(exactly = 1) { repo.autoRedeem(items) }
    }

    @Test fun manualCodesPublishPerAccountResults() = runTest(dispatcher) {
        val repo = repo()
        val raw = "Alpha, bravo\nAlpha"
        val results = BatchRedeemSummary(listOf(AccountRedeemResult("alice", "alice", RedeemSummary(successCount = 2))))
        coEvery { repo.redeemManualCodes(raw) } returns results
        val vm = CdkViewModel(repo, gamekee(), dispatcher)
        assertEquals(results, vm.redeemManualCodes(raw))
        assertEquals(results, vm.ui.value.lastBatch)
    }

    @Test fun staleTtlTriggersAutoRefreshAndSilentBackgroundRedemption() = runTest(dispatcher) {
        val repo = repo()
        var now = 1_000_000L
        var fetchCalls = 0
        val firstBatch = listOf(item("CODE_1"))
        val secondBatch = listOf(item("CODE_1"), item("CODE_NEW"))
        every { repo.savedUserIds() } returns listOf("alice")
        coEvery { repo.autoRedeem(any()) } answers {
            val codes = firstArg<List<CdkItem>>()
            if (codes.any { it.code == "CODE_NEW" }) {
                listOf("alice" to RedeemOutcome("CODE_NEW", true, "ok"))
            } else {
                emptyList()
            }
        }

        val vm = CdkViewModel(
            repo = repo,
            couponLoader = com.bd2toolsbox.data.repository.CouponLoader {
                fetchCalls++
                if (fetchCalls == 1) firstBatch else secondBatch
            },
            io = dispatcher,
        ).also { it.clockMillis = { now } }

        assertTrue(vm.shouldAutoRefresh(now))
        assertTrue(vm.loadItems().isSuccess)
        assertEquals(1, fetchCalls)
        assertFalse(vm.shouldAutoRefresh(now + 5 * 60_000L))
        assertTrue(vm.shouldAutoRefresh(now + CdkViewModel.AUTO_REFRESH_TTL_MS))

        // 驻留后台满 30 分钟后回到前台，自动静默拉取新码并兑换
        now += CdkViewModel.BACKGROUND_REDEEM_TTL_MS
        vm.refreshAndAutoRedeemIfStale()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, fetchCalls)
        assertEquals(listOf("CODE_1", "CODE_NEW"), vm.ui.value.items?.map { it.code })
        assertEquals("已自动兑换 1 个新兑换码", vm.startupRedeemNotice.value)
    }
}
