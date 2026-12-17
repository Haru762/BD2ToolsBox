package com.bd2toolsbox.ui.viewmodel

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.UriPermission
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.storage.CatalogSeedInstaller
import com.bd2toolsbox.core.storage.JvmTestStagingIdentity
import com.bd2toolsbox.core.storage.StagingDirectoryLease
import com.bd2toolsbox.data.model.BundleScanState
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.data.model.ResolutionState
import com.bd2toolsbox.data.repository.AvatarRepository
import com.bd2toolsbox.data.repository.BundleBackupRepository
import com.bd2toolsbox.data.repository.CharacterMetaRepository
import com.bd2toolsbox.data.repository.CharacterRepository
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.feature.install.DirectMoveCommitHost
import com.bd2toolsbox.feature.install.InstallExecutor
import com.bd2toolsbox.feature.install.UninstallExecutor
import com.bd2toolsbox.feature.mods.DirectScanRunHost
import com.bd2toolsbox.feature.mods.ScanRun
import com.bd2toolsbox.feature.mods.ScanRunProgress
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.service.LocalAdbManager
import com.bd2toolsbox.service.ScanService
import com.bd2toolsbox.service.ShizukuManager
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.seconds

/**
 * 覆盖长时间切后台后 Activity/ViewModel 被系统销毁重建时的任务连续性、防卡扫描与前台服务通知更新：
 * 1. 新 ViewModel 立即接管旧 ViewModel 正在执行的转换队列，支持实时镜像、追加、移出与终止；
 * 2. 活跃后台任务期间初始化不再抢占 Python 执行角色表更新与目录扫描（不卡在「扫描中」），任务完成后自动补扫；
 * 3. 后台离线转换结束后重建界面仍保留产物与结果，重检连接后可直接装入游戏；
 * 4. 文件索引（ScanService）在重建后恢复实时进度与完成态；
 * 5. InstallService 进度更新与停止走同进程内存态，不再在后台触发受限的 startService()。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundTaskRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var scope1: CoroutineScope
    private lateinit var scope2: CoroutineScope
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var resolver: ContentResolver
    private lateinit var character: CharacterRepository
    private lateinit var modRepo: ModRepository
    private lateinit var installedRepo: InstalledModRepository
    private lateinit var engine: ModEngine
    private lateinit var access: GameFileAccess
    private lateinit var shared: File
    private lateinit var game: File
    private val createdVms = mutableListOf<MainViewModel>()
    private val gates = mutableListOf<WorkerGate>()
    private var beforeRepack: (String) -> Unit = {}

    private class WorkerGate {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        fun awaitRelease() {
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "Test did not release IO worker within 5s" }
        }
    }

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        ProcessInstallRegistry.resetForTest()
        InstallService.resetStateForTest()
        ScanService.clearRunResult()
        MainViewModel.bundleWriteActive.set(false)

        mockkStatic(
            android.util.Log::class,
            Environment::class,
            PythonRuntime::class,
            Uri::class,
            Toast::class,
        )
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        every { android.util.Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Toast.makeText(any<Context>(), any<CharSequence>(), any<Int>()) } returns mockk(relaxed = true)

        val downloads = temp.newFolder("Download")
        shared = File(downloads, "Shared").apply { mkdir() }
        game = temp.newFolder("game")
        val filesDir = temp.newFolder("files")
        val cacheDir = temp.newFolder("cache")
        val externalCache = temp.newFolder("external-cache")
        val externalFiles = temp.newFolder("external-files")
        File(filesDir, "characters.json").writeText("""{"version":"20261217","schemaVersion":1,"characters":[]}""")

        val prefMap = mutableMapOf<String, Any?>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { prefMap[firstArg()] = secondArg<String?>(); editor }
        every { editor.putBoolean(any(), any()) } answers { prefMap[firstArg()] = secondArg<Boolean>(); editor }
        every { editor.putFloat(any(), any()) } answers { prefMap[firstArg()] = secondArg<Float>(); editor }
        every { editor.remove(any()) } answers { prefMap.remove(firstArg()); editor }
        every { editor.apply() } just Runs
        every { editor.commit() } returns true
        prefs = mockk(relaxed = true)
        every { prefs.edit() } returns editor
        every { prefs.all } answers { prefMap.toMap() }
        every { prefs.getString(any(), any()) } answers { prefMap[firstArg()] as? String ?: secondArg() }
        every { prefs.getBoolean(any(), any()) } answers { prefMap[firstArg()] as? Boolean ?: secondArg() }
        every { prefs.getFloat(any(), any()) } answers { prefMap[firstArg()] as? Float ?: secondArg() }
        every { prefs.contains(any()) } answers { prefMap.containsKey(firstArg()) }

        resolver = mockk(relaxed = true)
        every { resolver.persistedUriPermissions } returns emptyList()

        context = mockk(relaxed = true)
        every { context.filesDir } returns filesDir
        every { context.cacheDir } returns cacheDir
        every { context.externalCacheDir } returns externalCache
        every { context.getExternalFilesDir(null) } returns externalFiles
        every { context.applicationContext } returns context
        every { context.contentResolver } returns resolver
        every { context.getSharedPreferences(any(), any()) } returns prefs
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } returns downloads
        every { PythonRuntime.ensureStarted(context) } just Runs

        mockkObject(
            StagingDirectoryLease.Companion,
            ShizukuManager,
            LocalAdbManager,
            CatalogSeedInstaller,
            InstallService.Companion,
        )
        every { StagingDirectoryLease.NIO_FILE_KEY } returns JvmTestStagingIdentity
        every { CatalogSeedInstaller.ensureSeeded(any()) } just Runs
        every { LocalAdbManager.addAvailabilityListener(any()) } just Runs
        every { LocalAdbManager.removeAvailabilityListener(any()) } just Runs
        every { ShizukuManager.acquireConnection() } returns Any()
        every { ShizukuManager.releaseConnection(any()) } just Runs
        every { ShizukuManager.isAvailable() } returns true
        every { ShizukuManager.isRunning() } returns true
        every { ShizukuManager.scanRunning } returns false
        every { ShizukuManager.markScanRunning(any()) } just Runs
        coEvery { ShizukuManager.listGameBundles() } returns null
        coEvery { ShizukuManager.checkLocalBundles(any(), any()) } returns null
        every { InstallService.start(context, any()) } returns true
        every { InstallService.update(context, any(), any(), any()) } just Runs
        every { InstallService.stop(context) } just Runs

        installedRepo = InstalledModRepository(context)
        character = spyk(CharacterRepository(context))
        every { character.hasLocalCharactersJson() } returns true
        coEvery { character.updateCharacterData(any()) } returns "SKIPPED"
        modRepo = spyk(ModRepository(context, character))
        coEvery { modRepo.scanMods(any(), any(), any()) } returns emptyList()

        engine = mockk(relaxed = true)
        every { engine.getBundleMeta(any(), any(), any()) } returns null
        every { engine.downloadBundle(any(), any(), any(), any(), any()) } answers {
            val base = File(context.cacheDir, "cdn/${firstArg<String>()}/hash/__data")
            base.parentFile!!.mkdirs()
            base.writeText("pristine")
            true to base.absolutePath
        }
        every { engine.repackBundle(any(), any(), any(), any(), any()) } answers {
            val bundle = File(firstArg<String>()).parentFile!!.parentFile!!.name
            beforeRepack(bundle)
            File(thirdArg<String>()).apply { parentFile!!.mkdirs(); writeText("repacked-$bundle") }
            true to "repacked"
        }
        every { engine.validateBundle(any()) } returns (true to "valid")

        access = mockk()
        every { access.acquire() } returns Any()
        every { access.release(any()) } just Runs
        coEvery { access.installConvertedBundle(any(), any()) } coAnswers {
            val bundle = secondArg<String>()
            File(firstArg<String>()).copyRecursively(File(game, bundle), overwrite = true)
            true to "copied"
        }

        scope1 = CoroutineScope(SupervisorJob() + dispatcher)
        scope2 = CoroutineScope(SupervisorJob() + dispatcher)
    }

    @After
    fun cleanup() {
        gates.forEach { it.release.countDown() }
        if (::scope1.isInitialized) scope1.cancel()
        if (::scope2.isInitialized) scope2.cancel()
        try {
            runTest(dispatcher, timeout = 20.seconds) {
                if (::scope1.isInitialized) scope1.coroutineContext[Job]!!.join()
                if (::scope2.isInitialized) scope2.coroutineContext[Job]!!.join()
                createdVms.forEach { vm -> vm.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() }
            }
        } finally {
            ProcessInstallRegistry.resetForTest()
            InstallService.resetStateForTest()
            ScanService.clearRunResult()
            MainViewModel.bundleWriteActive.set(false)
            unmockkAll()
            Dispatchers.resetMain()
        }
    }

    private fun newVm(installScope: CoroutineScope): MainViewModel {
        val charMeta = mockk<CharacterMetaRepository>(relaxed = true).also {
            every { it.counts() } returns Triple(0, 0, 0)
            every { it.version() } returns "1"
        }
        val avatarRepo = mockk<AvatarRepository>(relaxed = true).also {
            every { it.syncState } returns MutableStateFlow(AvatarRepository.SyncState.IDLE)
        }
        val vm = spyk(
            MainViewModel(
                SavedStateHandle(),
                context,
                character,
                modRepo,
                installedRepo,
                BundleBackupRepository(context),
                PreviewCacheRepository(context),
                engine,
                charMeta,
                avatarRepo,
                mockk(relaxed = true),
                mockk(relaxed = true),
                DirectMoveCommitHost(InstallExecutor(installedRepo, access)),
                UninstallExecutor(installedRepo),
                DirectScanRunHost(mockk(relaxed = true)),
                mockk(relaxed = true),
                mockk(relaxed = true),
            ),
            recordPrivateCalls = true,
        )
        MainViewModel::class.java.getDeclaredField("installScope").apply { isAccessible = true }.set(vm, installScope)
        @Suppress("UNCHECKED_CAST")
        (MainViewModel::class.java.getDeclaredField("_backupOriginals").apply { isAccessible = true }
            .get(vm) as MutableStateFlow<Boolean>).value = false
        every { vm.registerShizukuListeners() } just Runs
        every { vm.unregisterShizukuListeners() } just Runs
        every { vm["saveFileToDownloads"](context, any<File>(), any<String>(), "Shared") } answers {
            val destination = File(shared, thirdArg<String>())
            destination.parentFile!!.mkdirs()
            secondArg<File>().copyTo(destination, overwrite = true)
            mockk<Uri>()
        }
        createdVms += vm
        return vm
    }

    private fun gate() = WorkerGate().also { gates.add(it) }

    private fun mockUri(text: String): Uri = mockk<Uri>().also {
        every { it.toString() } returns text
        every { Uri.parse(text) } returns it
    }

    private fun sourceMod(id: String, bundle: String, vararg vms: MainViewModel): ModInfo {
        val uri = mockUri("content://mods/$id")
        val mod = ModInfo(
            name = id,
            character = "Character",
            costume = "Costume",
            type = "idle",
            isEnabled = true,
            uri = uri,
            targetHashedName = bundle,
            isDirectory = false,
            resolutionState = ResolutionState.KNOWN,
            resolvedFamilyKey = "family-$id",
        )
        val zip = temp.newFile("$id.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("sprite.png"))
            it.write(id.toByteArray())
            it.closeEntry()
        }
        every { resolver.openInputStream(uri) } answers { zip.inputStream() }
        vms.forEach { vm ->
            @Suppress("UNCHECKED_CAST")
            val list = MainViewModel::class.java.getDeclaredField("_modsList").apply { isAccessible = true }
                .get(vm) as MutableStateFlow<List<ModInfo>>
            list.value += mod
        }
        return mod
    }

    private fun configurePersistedModFolder(uriText: String): Uri {
        val dirUri = mockUri(uriText)
        val perm = mockk<UriPermission>()
        every { perm.uri } returns dirUri
        every { perm.isReadPermission } returns true
        every { resolver.persistedUriPermissions } returns listOf(perm)
        prefs.edit().putString("mod_source_dirs", uriText).apply()
        return dirUri
    }

    private suspend fun awaitEntry(entered: CompletableDeferred<Unit>, task: Job) {
        val reached = select<Boolean> {
            entered.onAwait { true }
            task.onJoin { false }
        }
        assertTrue("Worker ended before reaching barrier", reached)
    }

    @Test
    fun recreatedViewModelMirrorsLiveConversionQueueDelegatesActionsAndSkipsBlockingScan() =
        runTest(dispatcher, timeout = 20.seconds) {
            configurePersistedModFolder("content://com.android.externalstorage.documents/tree/primary%3AMods")
            val deferredScanCalled = CompletableDeferred<Unit>()
            coEvery { modRepo.scanMods(any(), any(), any()) } coAnswers {
                deferredScanCalled.complete(Unit)
                emptyList()
            }
            val vm1 = newVm(scope1)
            val vm2 = newVm(scope2)
            val modA = sourceMod("modA", "bundleA", vm1, vm2)
            val modA2 = sourceMod("modA2", "bundleA", vm1, vm2)
            val modB = sourceMod("modB", "bundleB", vm1, vm2)
            val running = gate()
            beforeRepack = { if (it == "bundleA") running.awaitRelease() }

            vm1.startRepackFor(context, listOf(modA))
            val task = scope1.coroutineContext[Job]!!.children.single()
            try {
                awaitEntry(running.entered, task)

                // Simulate Activity destruction on vm1 and recreation on vm2 while vm1 is still converting.
                vm2.initialize()
                vm2.initializationCompleted.first { it }
                advanceUntilIdle()

                assertEquals(1, vm2.modSourceDirs.value.size)
                assertEquals(1, vm2.installJobs.value.size)
                assertEquals("bundleA", vm2.installJobs.value.single().job.hashedName)
                assertTrue(vm2.isConversionQueueOpen.value)
                assertTrue(vm2.canCancelInstallBatch.value)
                assertNull("Active install must not leave recreated Task Center stuck in mod scan", vm2.modScanProgress.value)
                assertFalse(vm2.isUpdatingCharacters.value)
                coVerify(exactly = 0) { character.updateCharacterData(any()) }
                coVerify(exactly = 0) { modRepo.scanMods(any(), any(), any()) }

                // Appending a second mod onto in-flight bundleA stays Pending until bundleA finishes;
                // removing it from vm2 delegates seamlessly to vm1's live session.
                vm2.startRepackFor(context, listOf(modA2))
                val pendingA2 = vm2.installJobs.first { jobs ->
                    jobs.any { it.job.hashedName == "bundleA" && it.status is JobStatus.Pending }
                }.single { it.job.hashedName == "bundleA" }
                assertTrue(vm2.removePendingInstallJob(pendingA2.jobId))
                vm2.installJobs.first { it.isEmpty() }

                // Appending bundleB from vm2 executes on vm1's live session and commits cleanly.
                vm2.startRepackFor(context, listOf(modB))
                vm2.installJobs.first { jobs ->
                    jobs.any { it.job.hashedName == "bundleB" && it.status is JobStatus.Finished }
                }
            } finally {
                running.release.countDown()
                task.join()
            }

            vm2.moveState.first { it is MoveState.Success }
            advanceUntilIdle()
            deferredScanCalled.await()
            vm2.scanJob?.join()
            advanceUntilIdle()
            assertTrue(vm2.moveState.value.toString(), vm2.moveState.value is MoveState.Success)
            assertEquals(1, vm2.finalInstallResult.value?.successfulJobs)
            assertEquals("repacked-bundleB", File(game, "bundleB/hash/__data").readText())
            assertFalse(vm2.isConversionQueueOpen.value)
            assertFalse(vm2.canCancelInstallBatch.value)
            assertNull(ProcessInstallRegistry.currentActiveOwner())
            // Deferred folder scan executes automatically once background conversion completes.
            coVerify(atLeast = 1) { modRepo.scanMods(any(), any(), any()) }

            vm2.clearCompletedInstallHistory()
            val vm3 = newVm(scope2)
            vm3.initialize()
            vm3.initializationCompleted.first { it }
            advanceUntilIdle()
            assertTrue(vm3.installJobs.value.isEmpty())
            assertNull(vm3.finalInstallResult.value)
        }

    @Test
    fun recreatedViewModelCanCancelRunningBatchOwnedByDestroyedViewModel() =
        runTest(dispatcher, timeout = 20.seconds) {
            val vm1 = newVm(scope1)
            val vm2 = newVm(scope2)
            val modA = sourceMod("modA", "bundleA", vm1, vm2)
            val running = gate()
            beforeRepack = { running.awaitRelease() }

            vm1.startRepackFor(context, listOf(modA))
            val task = scope1.coroutineContext[Job]!!.children.single()
            try {
                awaitEntry(running.entered, task)
                vm2.initialize()
                advanceUntilIdle()
                assertTrue(vm2.canCancelInstallBatch.value)

                vm2.cancelInstallBatch()
            } finally {
                running.release.countDown()
                task.join()
            }

            advanceUntilIdle()
            assertEquals(1, vm2.finalInstallResult.value?.cancelledJobs)
            assertFalse(vm2.canCancelInstallBatch.value)
            assertFalse(MainViewModel.bundleWriteActive.get())
            assertNull(ProcessInstallRegistry.currentActiveOwner())
        }

    @Test
    fun recreatedViewModelAfterOfflineBackgroundCompletionRetainsOutputAndCommitsToGame() =
        runTest(dispatcher, timeout = 20.seconds) {
            every { ShizukuManager.isAvailable() } returns false
            every { ShizukuManager.isRunning() } returns false

            val vm1 = newVm(scope1)
            val modA = sourceMod("modA", "bundleA", vm1)
            vm1.startRepackFor(context, listOf(modA))
            scope1.coroutineContext[Job]!!.children.single().join()
            assertEquals(1, vm1.finalInstallResult.value?.successfulJobs)
            assertNotNull(vm1.finalInstallResult.value?.command)

            // User returns later after Activity was destroyed and recreated.
            val vm2 = newVm(scope2)
            vm2.initialize()
            advanceUntilIdle()
            assertEquals(1, vm2.installJobs.value.size)
            assertEquals(1, vm2.finalInstallResult.value?.successfulJobs)
            assertNotNull(vm2.finalInstallResult.value?.command)
            assertFalse(vm2.finalInstallResult.value!!.shizukuAvailable)

            // User connects LocalADB / Shizuku and commits the already-converted output without re-converting.
            every { ShizukuManager.isAvailable() } returns true
            every { ShizukuManager.isRunning() } returns true
            assertTrue(vm2.recheckShizuku())
            assertTrue(vm2.finalInstallResult.value!!.shizukuAvailable)

            vm2.moveFilesToGame(silent = true)
            scope2.coroutineContext[Job]!!.children.single().join()
            advanceUntilIdle()
            assertTrue(vm2.moveState.value.toString(), vm2.moveState.value is MoveState.Success)
            assertEquals("repacked-bundleA", File(game, "bundleA/hash/__data").readText())
        }

    @Test
    fun recreatedViewModelRestoresLiveScanServiceProgressAndTransitionsOnCompletion() =
        runTest(dispatcher, timeout = 20.seconds) {
            val scanProgressField = ScanService::class.java
                .getDeclaredField("_scanProgress").apply { isAccessible = true }
            val scanResultField = ScanService::class.java
                .getDeclaredField("_runResult").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val progressFlow = scanProgressField.get(null) as MutableStateFlow<ScanRunProgress?>
            @Suppress("UNCHECKED_CAST")
            val resultFlow = scanResultField.get(null) as MutableStateFlow<ScanRun?>

            every { ShizukuManager.scanRunning } returns true
            progressFlow.value = ScanRunProgress(12, 40, "bundle12", "索引中")

            val vm = newVm(scope2)
            vm.initialize()
            vm.initializationCompleted.first { it }
            advanceUntilIdle()

            val initial = vm.bundleScanState.value as? BundleScanState.Scanning
            assertNotNull(initial)
            assertEquals(12, initial!!.currentIndex)
            assertEquals(40, initial.totalCount)
            assertEquals("bundle12", initial.currentBundle)

            progressFlow.value = ScanRunProgress(25, 40, "bundle25", "继续索引")
            val updated = vm.bundleScanState.first {
                (it as? BundleScanState.Scanning)?.currentIndex == 25
            } as BundleScanState.Scanning
            assertEquals(25, updated.currentIndex)
            assertEquals("bundle25", updated.currentBundle)

            every { ShizukuManager.scanRunning } returns false
            resultFlow.value = ScanRun.Finished(40, 0)
            val finished = vm.bundleScanState.first { it is BundleScanState.Finished } as BundleScanState.Finished
            assertEquals(40, finished.scannedCount)
            assertEquals(0, finished.failedCount)
        }

    @Test
    fun installServiceBuffersProgressAndNeverUsesBackgroundStartServiceForUpdateOrStop() {
        unmockkAll()
        InstallService.resetStateForTest()
        mockkStatic(android.util.Log::class)
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        mockkConstructor(Intent::class)
        every { anyConstructed<Intent>().setAction(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } answers { self as Intent }

        val svcCtx = mockk<Context>(relaxed = true)
        every { svcCtx.startForegroundService(any()) } returns null

        assertTrue(InstallService.start(svcCtx, 10))
        assertEquals(InstallService.ProgressSnapshot(0, 10, ""), InstallService.pendingProgressForTest())

        // Progress update before onStartCommand arrives is buffered in-process without calling startService().
        InstallService.update(svcCtx, 3, 10, "正在重打包")
        assertEquals(InstallService.ProgressSnapshot(3, 10, "正在重打包"), InstallService.pendingProgressForTest())

        // Duplicate start while already active must preserve in-progress totals.
        assertTrue(InstallService.start(svcCtx, 99))
        assertEquals(InstallService.ProgressSnapshot(3, 10, "正在重打包"), InstallService.pendingProgressForTest())

        // Stopping while startForegroundService is in flight clears pending state without calling startService() or racing stopService().
        InstallService.stop(svcCtx)
        assertNull(InstallService.pendingProgressForTest())
        verify(exactly = 0) { svcCtx.startService(any<Intent>()) }
        verify(exactly = 0) { svcCtx.stopService(any<Intent>()) }

        // Refused foreground start returns false and rolls back pending state cleanly.
        val refusing = mockk<Context>(relaxed = true)
        every { refusing.startForegroundService(any()) } throws IllegalStateException("FGS denied")
        assertFalse(InstallService.start(refusing, 5))
        assertNull(InstallService.pendingProgressForTest())
    }
}
