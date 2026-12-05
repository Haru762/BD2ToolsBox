package com.bd2toolsbox.feature.update

import android.app.DownloadManager
import android.content.Context
import android.content.SharedPreferences
import com.bd2toolsbox.data.repository.UpdateRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * T32：更新检查与下载调度的语义（JVM）。
 *
 * 守的是「什么时候打扰用户」这条线：
 * - 自动检查静默：连不上、已最新都不弹；**忽略过的版本**也不弹；
 * - 手动检查把「连不上 / 已最新」都说出来，且**不受忽略记录限制**；
 * - 已下过同一个包时不再重复下载，直接弹安装。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor
    private var stored: String? = null
    private val messages = mutableListOf<String>()

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(android.util.Log::class)
        // Toast 在 JVM 单测里是未实现的桩：本类只在失败/提示路径上用它，
        // 断言的是状态而不是弹了几次 toast，所以整体 stub 掉。
        mockkStatic(android.widget.Toast::class)
        messages.clear()
        every { android.widget.Toast.makeText(any(), any<String>(), any<Int>()) } answers {
            messages += secondArg<String>()
            mockk(relaxed = true)
        }
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        every { android.util.Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0

        stored = null
        editor = mockk(relaxed = true)
        every { editor.putString(any(), any()) } answers {
            stored = secondArg()
            editor
        }
        prefs = mockk(relaxed = true)
        every { prefs.getString(any(), any()) } answers { stored ?: secondArg() }
        every { prefs.edit() } returns editor
        context = mockk(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns prefs
    }

    @After
    fun teardown() {
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun release(version: String) = UpdateRepository.Release(
        version = version, notes = "", htmlUrl = "https://example.invalid/$version"
    )

    private fun repo(installed: String = "0.2.16"): UpdateRepository {
        val repo = mockk<UpdateRepository>(relaxed = true)
        every { repo.installedVersion() } returns installed
        every { repo.isBetaChannelEnabled() } returns false
        every { repo.isNewerThanInstalled(any()) } answers { firstArg<String>() != installed }
        every { repo.downloadedApkFile() } returns null
        return repo
    }

    @Test
    fun autoCheckStaysSilentWhenUpToDate() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.fetchLatest(false) } returns release("0.2.16")
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.checkForUpdates(auto = true)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull("已最新时自动检查不得弹更新框", vm.latestRelease.value)
    }

    @Test
    fun autoCheckStaysSilentWhenOffline() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.fetchLatest(false) } returns null
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.checkForUpdates(auto = true)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.latestRelease.value)
    }

    @Test
    fun manualCheckSurfacesANewerRelease() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.fetchLatest(false) } returns release("0.2.17")
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.checkForUpdates(auto = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull("手动检查必须把新版拿出来", vm.latestRelease.value)
        assertEquals("0.2.17", vm.latestRelease.value!!.version)
    }

    @Test
    fun ignoredVersionDoesNotPopupOnAutoButManualStillShowsIt() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.fetchLatest(false) } returns release("0.2.17")
        val vm = UpdateViewModel(context, repo, dispatcher)

        vm.ignoreUpdateVersion("0.2.17")
        assertEquals("忽略记录必须落盘", "0.2.17", stored)

        vm.checkForUpdates(auto = true)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull("忽略过的版本自动检查不得再弹", vm.latestRelease.value)

        vm.checkForUpdates(auto = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull("手动检查不受忽略记录限制", vm.latestRelease.value)
    }

    @Test
    fun dismissingClearsThePendingRelease() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.fetchLatest(false) } returns release("0.2.17")
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.checkForUpdates(auto = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertNotNull(vm.latestRelease.value)
        vm.dismissUpdate()
        assertNull(vm.latestRelease.value)
    }

    @Test
    fun alreadyDownloadedApkSkipsTheDownloadAndOffersInstall() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.isApkDownloaded(any()) } returns true
        coEvery { repo.downloadedApkFile() } returns java.io.File("/tmp/app-arm64-v8a-release.apk")
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.downloadUpdate(release("0.2.17"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            "已下过的包必须直接弹安装，不再重复下载几十 MB",
            "app-arm64-v8a-release.apk",
            vm.updateApkReady.value
        )
        io.mockk.verify(exactly = 0) { repo.startApkDownload(any(), any()) }
    }

    @Test
    fun downloadManagerFailureIsReportedWithoutCrashingOrOfferingAnApk() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.isApkDownloaded(any()) } returns false
        every { repo.startApkDownload(any(), false) } throws SecurityException("DownloadManager unavailable")
        val vm = UpdateViewModel(context, repo, dispatcher)

        vm.downloadUpdate(release("0.2.17"))
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.updateApkReady.value)
        assertTrue("平台拒绝下载时必须提示失败而不是让 ViewModel 协程崩溃",
            messages.any { it.contains("下载更新失败") })
    }

    @Test
    fun cancelledDownloadDoesNotReportAPlatformFailure() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.isApkDownloaded(any()) } returns false
        every { repo.startApkDownload(any(), false) } throws CancellationException("ViewModel cleared")
        val vm = UpdateViewModel(context, repo, dispatcher)

        vm.downloadUpdate(release("0.2.17"))
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.updateApkReady.value)
        assertTrue("协程取消不是下载失败，不应打扰用户", messages.isEmpty())
    }

    @Test
    fun truncatedOrInProgressApkIsNotTreatedAsAlreadyDownloaded() {
        val tempDir = java.nio.file.Files.createTempDirectory("bd2-update-test").toFile()
        try {
            val realCtx = mockk<Context>(relaxed = true)
            val dlPrefs = mockk<SharedPreferences>(relaxed = true)
            every { realCtx.getExternalFilesDir(null) } returns tempDir
            every { realCtx.getSharedPreferences("update_download", Context.MODE_PRIVATE) } returns dlPrefs
            every { dlPrefs.getLong("download_id", -1L) } returns 42L
            every { dlPrefs.getLong("download_expected_bytes", -1L) } returns 1000L
            every { dlPrefs.getString("download_file_name", null) } returns "app-arm64-v8a-release.apk"
            every { dlPrefs.getString("download_version", null) } returns null

            val updates = java.io.File(tempDir, "updates").apply { mkdirs() }
            val partial = java.io.File(updates, "app-arm64-v8a-release.apk")
            partial.writeBytes(ByteArray(300)) // 1000 字节只下了 300 字节

            var status = DownloadManager.STATUS_RUNNING
            val realRepo = UpdateRepository(realCtx).apply {
                supportedAbisProvider = { listOf("arm64-v8a") }
                downloadStatus = { status }
            }
            val rel = UpdateRepository.Release(
                version = "0.2.17",
                notes = "",
                htmlUrl = "https://example.invalid",
                apkAssets = listOf(
                    UpdateRepository.ApkAsset("app-arm64-v8a-release.apk", "https://example.invalid/a.apk", 1000L),
                    UpdateRepository.ApkAsset("app-x86_64-release.apk", "https://example.invalid/x.apk", 1000L)
                )
            )
            assertFalse("半截 APK 不得被判为已下载完成", realRepo.isApkDownloaded(rel))
            assertNull("半截 APK 不得由 downloadedApkFile 返回给安装器", realRepo.downloadedApkFile())

            partial.writeBytes(ByteArray(1000))
            assertFalse("预分配到最终大小不代表下载完成", realRepo.isApkDownloaded(rel))
            assertTrue(realRepo.hasActiveDownload())
            status = DownloadManager.STATUS_SUCCESSFUL
            assertTrue("完整字节数的 APK 应被判为已下载完成", realRepo.isApkDownloaded(rel))
            assertNotNull("完整字节数的 APK 才可返回给安装器", realRepo.downloadedApkFile())
            assertFalse(realRepo.hasActiveDownload())
            partial.writeBytes(ByteArray(300))
            assertNull("成功记录不能覆盖文件长度校验", realRepo.downloadedApkFile())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadCompleteReportsSuccessOnlyForTheCurrentDownload() = runTest(dispatcher) {
        val repo = repo()
        coEvery { repo.currentDownloadId() } returns 42L
        coEvery { repo.isDownloadSuccessful(42L) } returns true
        every { repo.downloadedApkFile() } returns null
        val vm = UpdateViewModel(context, repo, dispatcher)

        // 不是当前下载的 id：忽略，不谎报完成
        vm.onUpdateDownloadComplete(7L)
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(vm.updateApkReady.value)

        every { repo.downloadedApkFile() } returns java.io.File("/tmp/update.apk")
        vm.onUpdateDownloadComplete(42L)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("update.apk", vm.updateApkReady.value)
    }

    @Test
    fun completedDownloadIsRecoveredOnStartupWithoutWaitingForABroadcast() = runTest(dispatcher) {
        val repo = repo()
        every { repo.downloadedApkFile() } returns java.io.File("/tmp/update.apk")
        val vm = UpdateViewModel(context, repo, dispatcher)

        dispatcher.scheduler.advanceUntilIdle()

        assertEquals("update.apk", vm.updateApkReady.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun betaAndGaVersionComparisonAndListParsing() {
        assertTrue("beta.2 应比 beta.1 新", UpdateRepository.compare("0.3.5-beta.2", "0.3.5-beta.1") > 0)
        assertTrue("同主版本的正式版 GA 应比 beta 新", UpdateRepository.compare("0.3.5", "0.3.5-beta.9") > 0)
        assertTrue("高主版本的 beta 应比低主版本的正式版新", UpdateRepository.compare("0.3.5-beta.1", "0.3.4") > 0)

        val realRepo = UpdateRepository(context)
        val parsed = realRepo.parseReleaseList(
            """
            [
              {"tag_name":"v0.3.5-beta.2","prerelease":true,"draft":false,"body":"beta2","html_url":"https://example.invalid/b2","assets":[]},
              {"tag_name":"v0.3.5-beta.3","prerelease":true,"draft":true,"body":"draft","html_url":"https://example.invalid/d","assets":[]},
              {"tag_name":"v0.3.4","prerelease":false,"draft":false,"body":"ga","html_url":"https://example.invalid/ga","assets":[]}
            ]
            """.trimIndent()
        )
        assertNotNull(parsed)
        assertEquals("应跳过 draft 并选中最新的 0.3.5-beta.2", "0.3.5-beta.2", parsed!!.version)
        assertTrue(parsed.isPrerelease)
    }

    @Test fun invalidatedChannelDoesNotHideAnApkThatDownloadManagerIsStillWriting() {
        every { prefs.getLong("download_id", -1L) } returns 123L
        every { prefs.getBoolean("download_invalidated", false) } returns true
        var status: Int? = DownloadManager.STATUS_PAUSED
        val repo = UpdateRepository(context).apply { downloadStatus = { status } }
        assertTrue(repo.hasActiveDownload())
        assertNull(repo.downloadedApkFile())
        status = DownloadManager.STATUS_FAILED
        assertFalse(repo.hasActiveDownload())
        status = null
        assertFalse(repo.hasActiveDownload())
        repo.downloadStatus = { throw SecurityException("cannot query") }
        assertTrue("状态读取失败时不能删除正在落盘的 APK", repo.hasActiveDownload())
    }

    @Test fun releaseJsonNullUsesFallbacksAndInvalidVersionsAndAssetsAreSkipped() {
        val parsed = UpdateRepository(context).parseReleaseList("""
            [
              null, {"tag_name":null}, {"tag_name":"null"},
              {"tag_name":"v1.2.3","prerelease":null,"body":null,"html_url":null,"assets":[
                {"name":"app-arm64-v8a.apk","browser_download_url":null},
                {"name":null,"browser_download_url":"https://example.invalid/wrong.apk"},
                {"name":"app-x86_64.apk","browser_download_url":"https://example.invalid/app.apk","size":null}
              ]}
            ]
        """.trimIndent())
        requireNotNull(parsed)
        assertEquals("1.2.3", parsed.version)
        assertEquals("", parsed.notes)
        assertTrue(parsed.htmlUrl.startsWith("https://github.com/"))
        assertEquals(listOf("app-x86_64.apk"), parsed.apkAssets.map { it.name })
    }
}
