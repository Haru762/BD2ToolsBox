package com.bd2toolsbox.feature.update

import android.app.DownloadManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import com.bd2toolsbox.data.repository.UpdateRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    @get:Rule
    val temp = TemporaryFolder()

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
        val download = storedDownload(
            installedVersion = "0.2.16",
            recordedVersion = "0.2.17",
            apkName = "app-arm64-v8a-release.apk"
        )
        val realRepo = download.repository
        val partial = download.apk
        partial.writeBytes(ByteArray(300)) // 1000 字节只下了 300 字节

        var status = DownloadManager.STATUS_RUNNING
        realRepo.downloadStatus = { status }
        val rel = UpdateRepository.Release(
            version = "0.2.17",
            notes = "",
            htmlUrl = "https://example.invalid",
            apkAssets = listOf(
                UpdateRepository.ApkAsset(partial.name, "https://example.invalid/a.apk", 1000L),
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
    }

    @Test
    fun legacyCompletedApkForInstalledVersionIsPurgedWithoutAnInstallPrompt() = runTest(dispatcher) {
        val download = storedDownload(installedVersion = UPDATE_VERSION, recordedVersion = null)
        val vm = UpdateViewModel(context, download.repository, dispatcher)
        val readyApks = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.updateApkReady.filterNotNull().collect { readyApks += it }
        }

        dispatcher.scheduler.advanceUntilIdle()

        assertDownloadPurged(download)
        assertNull(download.repository.downloadedApkFile())
        assertNull(vm.updateApkReady.value)
        assertTrue("A stale APK must never be offered for installation", readyApks.isEmpty())
    }

    @Test
    fun completedApkWithInstalledVersionInPrefsIsPurged() {
        val download = storedDownload(installedVersion = UPDATE_VERSION, recordedVersion = UPDATE_VERSION)
        val orphan = File(download.internalUpdates, download.apk.name).apply { writeText("stale APK") }

        assertNull(download.repository.downloadedApkFile())

        assertDownloadPurged(download)
        assertFalse(orphan.exists())
    }

    @Test
    fun completedApkWithAnAlreadyInstalledArchiveVersionCodeIsPurged() {
        val archive = mockk<PackageInfo>().apply {
            packageName = "com.bd2toolsbox"
            versionName = ""
        }
        val download = storedDownload(
            installedVersion = UPDATE_VERSION,
            recordedVersion = "0.3.6-beta.3",
            archive = archive
        )
        mockkStatic(PackageInfoCompat::class)
        every { PackageInfoCompat.getLongVersionCode(download.installedPackage) } returns 36_002L
        every { PackageInfoCompat.getLongVersionCode(archive) } returns 36_002L

        assertNull(download.repository.downloadedApkFile())
        assertDownloadPurged(download)
    }

    @Test
    fun refreshAfterResumeClearsTheInstallPromptWhenTheDownloadedVersionIsNowInstalled() = runTest(dispatcher) {
        val download = storedDownload(installedVersion = "0.3.6-beta.1", recordedVersion = UPDATE_VERSION)
        val vm = UpdateViewModel(context, download.repository, dispatcher)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(download.apk.name, vm.updateApkReady.value)

        download.installedPackage.versionName = UPDATE_VERSION
        vm.refreshAfterResume()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.updateApkReady.value)
        assertDownloadPurged(download)
    }

    @Test
    fun refreshAfterResumeClearsAnAlreadyInstalledRelease() = runTest(dispatcher) {
        val repo = repo("0.3.6-beta.1")
        coEvery { repo.fetchLatest(false) } returns release(UPDATE_VERSION)
        val vm = UpdateViewModel(context, repo, dispatcher)
        vm.checkForUpdates()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(UPDATE_VERSION, vm.latestRelease.value?.version)

        every { repo.isNewerThanInstalled(UPDATE_VERSION) } returns false
        vm.refreshAfterResume()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.latestRelease.value)
    }

    @Test
    fun releaseApkNameParsesVersionsAcrossAbis() {
        val repo = UpdateRepository(context)
        for (abi in listOf("arm64-v8a", "x86_64", "armeabi-v7a", "universal")) {
            assertEquals(UPDATE_VERSION, repo.extractVersionFromApkName("BD2-ToolsBox-V$UPDATE_VERSION-$abi.APK"))
        }
        assertNull(repo.extractVersionFromApkName("BD2-ToolsBox-$UPDATE_VERSION-arm64.apk"))
        assertNull(repo.extractVersionFromApkName("arbitrary-$UPDATE_VERSION-x86_64.apk"))
    }

    private fun storedDownload(
        installedVersion: String,
        recordedVersion: String?,
        apkName: String = "BD2-ToolsBox-$UPDATE_VERSION-arm64-v8a.apk",
        archive: PackageInfo? = null
    ): StoredDownload {
        val externalDir = temp.newFolder()
        val internalDir = temp.newFolder()
        val internalUpdates = File(internalDir, "updates").apply { mkdirs() }
        val updates = File(externalDir, "updates").apply { mkdirs() }
        val apk = File(updates, apkName).apply { writeBytes(ByteArray(1000)) }
        val entries = mutableMapOf<String, Any>(
            "download_id" to 42L,
            "download_expected_bytes" to 1000L,
            "download_file_name" to apkName,
            "download_internal" to false,
            "download_invalidated" to false,
            "beta_channel_enabled" to false
        )
        if (recordedVersion != null) entries["download_version"] = recordedVersion
        val editedEntries = entries.toMutableMap()
        val downloadPrefs = mockk<SharedPreferences>(relaxed = true)
        val downloadEditor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { downloadPrefs.getLong(any(), any()) } answers {
            (entries[firstArg<String>()] as? Long) ?: secondArg()
        }
        every { downloadPrefs.getBoolean(any(), any()) } answers {
            (entries[firstArg<String>()] as? Boolean) ?: secondArg()
        }
        every { downloadPrefs.getString(any(), null) } answers { entries[firstArg<String>()] as? String }
        every { downloadPrefs.edit() } returns downloadEditor
        every { downloadEditor.remove(any()) } answers {
            editedEntries.remove(firstArg<String>())
            downloadEditor
        }
        every { downloadEditor.clear() } answers {
            editedEntries.clear()
            downloadEditor
        }
        every { downloadEditor.apply() } answers {
            entries.clear()
            entries.putAll(editedEntries)
        }
        every { downloadEditor.commit() } answers {
            downloadEditor.apply()
            true
        }

        val packageManager = mockk<PackageManager>(relaxed = true)
        val installedPackage = mockk<PackageInfo>().apply { versionName = installedVersion }
        every { context.packageName } returns "com.bd2toolsbox"
        every { context.packageManager } returns packageManager
        every { packageManager.getPackageInfo("com.bd2toolsbox", 0) } returns installedPackage
        every { packageManager.getPackageArchiveInfo(apk.absolutePath, 0) } returns archive
        every { context.filesDir } returns internalDir
        every { context.getExternalFilesDir(null) } returns externalDir
        every { context.getSharedPreferences("update_download", Context.MODE_PRIVATE) } returns downloadPrefs
        val manager = mockk<DownloadManager>(relaxed = true)
        every { context.getSystemService(Context.DOWNLOAD_SERVICE) } returns manager
        val repository = UpdateRepository(context).apply {
            supportedAbisProvider = { listOf("arm64-v8a") }
            downloadStatus = { DownloadManager.STATUS_SUCCESSFUL }
        }
        return StoredDownload(repository, apk, installedPackage, entries, internalUpdates, manager)
    }

    private fun assertDownloadPurged(download: StoredDownload) {
        assertFalse("The stale APK must be removed from disk", download.apk.exists())
        assertEquals(-1L, download.repository.currentDownloadId())
        assertEquals("Purge must preserve the user's beta-channel setting", mapOf("beta_channel_enabled" to false), download.entries)
        verify(exactly = 1) { download.manager.remove(42L) }
    }

    private data class StoredDownload(
        val repository: UpdateRepository,
        val apk: File,
        val installedPackage: PackageInfo,
        val entries: Map<String, Any>,
        val internalUpdates: File,
        val manager: DownloadManager
    )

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

    @Test
    fun directStreamingDownloadEmitsProgressAndMarksApkReady() = runTest(dispatcher) {
        val repo = repo()
        val asset = UpdateRepository.ApkAsset(
            "BD2-ToolsBox-v0.4.2-arm64-v8a.apk",
            "https://example.invalid/BD2-ToolsBox-v0.4.2-arm64-v8a.apk",
            24_000_000L
        )
        val rel = UpdateRepository.Release(
            version = "0.4.2",
            notes = "fixes",
            htmlUrl = "https://example.invalid/0.4.2",
            apkAssets = listOf(asset)
        )
        coEvery { repo.isApkDownloaded(rel) } returns false
        every { repo.pickInstallableAsset(rel) } returns asset
        val seenProgress = mutableListOf<UpdateDownloadProgress>()
        coEvery { repo.downloadApkDirect(rel, false, any()) } coAnswers {
            val cb = thirdArg<(Long, Long) -> Unit>()
            cb(12_000_000L, 24_000_000L)
            File(temp.root, asset.name).apply { writeText("apk") }
        }

        val vm = UpdateViewModel(context, repo, dispatcher)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.downloadProgress.filterNotNull().collect { seenProgress += it }
        }

        vm.downloadUpdate(rel)
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue("流式下载应上报实时字节进度", seenProgress.any { it.downloadedBytes == 12_000_000L })
        assertNull("下载完成后进度状态应归零", vm.downloadProgress.value)
        assertEquals(asset.name, vm.updateApkReady.value)
        verify(exactly = 0) { repo.startApkDownload(any(), any()) }
    }

    private companion object {
        const val UPDATE_VERSION = "0.3.6-beta.2"
    }
}
