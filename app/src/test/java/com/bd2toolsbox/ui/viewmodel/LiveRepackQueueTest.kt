package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.storage.JvmTestStagingIdentity
import com.bd2toolsbox.core.storage.StagingDirectoryLease
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.BundleBackupRepository
import com.bd2toolsbox.data.repository.CharacterRepository
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.feature.install.DirectMoveCommitHost
import com.bd2toolsbox.feature.install.InstallExecutor
import com.bd2toolsbox.feature.install.UninstallExecutor
import com.bd2toolsbox.feature.mods.DirectScanRunHost
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.service.ShizukuManager
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.seconds

/** Real queue, extraction, staging, commit and ledger; Android/Python/Binder edges are replaced. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveRepackQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var scope: CoroutineScope
    private lateinit var vm: MainViewModel
    private lateinit var context: Context
    private lateinit var engine: ModEngine
    private lateinit var access: GameFileAccess
    private lateinit var repo: InstalledModRepository
    private lateinit var shared: File
    private lateinit var game: File
    private val products = ConcurrentHashMap<String, File>()
    private val repackInputs = ConcurrentLinkedQueue<Pair<String, List<String>>>()
    private val commits = ConcurrentLinkedQueue<String>()
    private val gates = mutableListOf<WorkerGate>()
    private var beforeRepack: (String) -> Unit = {}
    private var beforeCopy: suspend (String) -> Unit = {}

    private class WorkerGate {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)

        fun awaitRelease() {
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS)) { "Test did not release the IO worker within 5 seconds" }
        }
    }

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(android.util.Log::class, Environment::class, PythonRuntime::class)
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        every { android.util.Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        val downloads = temp.newFolder("Download")
        shared = File(downloads, "Shared").apply { mkdir() }
        game = temp.newFolder("game")
        context = mockk(relaxed = true)
        every { context.filesDir } returns temp.newFolder("files")
        every { context.cacheDir } returns temp.newFolder("cache")
        every { context.externalCacheDir } returns temp.newFolder("external-cache")
        every { context.getExternalFilesDir(null) } returns temp.newFolder("external-files")
        every { context.applicationContext } returns context
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } returns downloads
        every { PythonRuntime.ensureStarted(context) } just Runs

        repo = InstalledModRepository(context)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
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
            val assets = File(secondArg<String>())
            val contents = assets.walkTopDown().filter { it.isFile }
                .sortedBy { it.relativeTo(assets).invariantSeparatorsPath }.map { it.readText() }.toList()
            repackInputs.add(bundle to contents)
            beforeRepack(bundle)
            lastArg<(String) -> Unit>().invoke("repacked $bundle")
            File(thirdArg<String>()).apply { parentFile!!.mkdirs(); writeText(contents.joinToString("|")) }
            true to "repacked"
        }
        every { engine.validateBundle(any()) } returns (true to "valid")
        access = mockk()
        every { access.acquire() } returns Any()
        every { access.release(any()) } just Runs
        coEvery { access.installConvertedBundle(any(), any()) } coAnswers {
            val bundle = secondArg<String>()
            beforeCopy(bundle)
            File(firstArg<String>()).copyRecursively(File(game, bundle), overwrite = true)
            commits.add(bundle)
            true to "copied"
        }
        val character = CharacterRepository(context)
        vm = spyk(MainViewModel(
            SavedStateHandle(), context, character, ModRepository(context, character), repo,
            BundleBackupRepository(context), PreviewCacheRepository(context), engine,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            DirectMoveCommitHost(InstallExecutor(repo, access)), UninstallExecutor(repo),
            DirectScanRunHost(mockk(relaxed = true)), mockk(relaxed = true), mockk(relaxed = true),
        ), recordPrivateCalls = true)
        setField("installScope", scope)
        field<MutableStateFlow<Boolean>>("_backupOriginals").value = false
        val output = mockk<Uri>()
        every { vm["saveFileToDownloads"](context, any<File>(), any<String>(), "Shared") } answers {
            val destination = File(shared, thirdArg<String>())
            destination.parentFile!!.mkdirs()
            secondArg<File>().copyTo(destination, overwrite = true)
            output
        }
        every { vm["resolveRealPath"](any<Uri>()) } answers {
            products[firstArg<Uri>().toString()]?.absolutePath
        }
        mockkObject(StagingDirectoryLease.Companion, ShizukuManager, InstallService.Companion)
        every { StagingDirectoryLease.NIO_FILE_KEY } returns JvmTestStagingIdentity
        every { ShizukuManager.acquireConnection() } returns Any()
        every { ShizukuManager.releaseConnection(any()) } just Runs
        every { ShizukuManager.isAvailable() } returns true
        every { ShizukuManager.isRunning() } returns true
        coEvery { ShizukuManager.listGameBundles() } returns null
        every { InstallService.start(context, any()) } returns true
        every { InstallService.update(context, any(), any(), any()) } just Runs
        every { InstallService.stop(context) } just Runs
        coEvery { ShizukuManager.installConvertedBundle(any(), any()) } coAnswers {
            File(firstArg<String>()).copyRecursively(File(game, secondArg<String>()), overwrite = true)
            true to "copied"
        }
        // Toast and Looper deliberately remain unmocked, as in MoveInstallWiringTest.
    }

    @After fun cleanup() {
        gates.forEach { it.release.countDown() }
        scope.cancel()
        try {
            runTest(dispatcher, timeout = 20.seconds) {
                scope.coroutineContext[Job]!!.join()
                vm.viewModelScope.coroutineContext[Job]!!.cancelAndJoin()
            }
        } finally {
            unmockkAll()
            Dispatchers.resetMain()
        }
    }

    private fun setField(name: String, value: Any) {
        MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = MainViewModel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(vm) as T

    private fun gate() = WorkerGate().also { gates.add(it) }
    private fun installTask(): Job = scope.coroutineContext[Job]!!.children.single()
    private fun jobs() = field<MutableStateFlow<List<InstallJob>>>("_installJobs")
    private fun selected() = field<MutableStateFlow<Set<Uri>>>("_selectedMods")
    private fun active(): Boolean = MainViewModel::class.java.getDeclaredMethod("hasActiveInstallTask")
        .apply { isAccessible = true }.invoke(vm) as Boolean

    private suspend fun awaitEntry(entered: Deferred<Unit>, task: Job) {
        val reached = select<Boolean> {
            entered.onAwait { true }
            task.onJoin { false }
        }
        assertTrue("Worker ended before reaching the barrier: ${vm.installJobs.value}", reached)
    }

    private fun uri(id: String): Uri = mockk<Uri>().also {
        every { it.toString() } returns "content://mods/$id"
    }

    private fun source(id: String, bundle: String): ModInfo {
        val mod = ModInfo(id, "Character", "Costume", "type", true, uri(id), bundle, false,
            ResolutionState.KNOWN, resolvedFamilyKey = "family-$id")
        val zip = temp.newFile("$id.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("sprite.png"))
            it.write(id.toByteArray())
            it.closeEntry()
        }
        every { context.contentResolver.openInputStream(mod.uri) } answers { zip.inputStream() }
        field<MutableStateFlow<List<ModInfo>>>("_modsList").value += mod
        return mod
    }

    private fun converted(id: String, bundle: String): ModInfo {
        val mod = ModInfo(id, "Character", "Costume", "type", true, uri(id), bundle, true,
            ResolutionState.KNOWN, resolvedFamilyKey = "family-$id", kind = ModKind.CONVERTED_BUNDLE,
            convertedHashDir = "hash")
        val root = temp.newFolder("converted-$id")
        File(root, "hash/__data").apply { parentFile!!.mkdirs(); writeText("converted $id") }
        products[mod.uri.toString()] = root
        field<MutableStateFlow<List<ModInfo>>>("_modsList").value += mod
        return mod
    }

    private fun assertCommitted(vararg mods: ModInfo) {
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertTrue(vm.installJobs.value.toString(), vm.installJobs.value.all { it.status is JobStatus.Finished })
        assertEquals(mods.map { it.uri.toString() }.toSet(), repo.load().keys)
        assertFalse(vm.isConversionQueueOpen.value)
        assertFalse(active())
        assertFalse(repo.journalFile().exists())
    }

    @Test fun appendingNewBundleWhileFirstJobIsConvertingProcessesAndCommitsBothInSingleSession() =
        runTest(dispatcher, timeout = 20.seconds) {
            val modA = source("modA", "bundleA")
            val modB = source("modB", "bundleB")
            val running = gate()
            beforeRepack = { if (it == "bundleA") running.awaitRelease() }
            selected().value = setOf(modA.uri, modB.uri)
            vm.startRepackFor(context, listOf(modA))
            val task = installTask()
            assertTrue(vm.isConversionQueueOpen.value)
            assertFalse(vm.showInstallDialog.value)
            assertEquals(setOf(modB.uri), vm.selectedMods.value)
            try {
                awaitEntry(running.entered, task)
                assertEquals(1, vm.installJobs.value.size)
                vm.startRepackFor(context, listOf(modB))
                assertEquals(2, vm.installJobs.value.size)
                assertSame(task, installTask())
                assertTrue(vm.isConversionQueueOpen.value)
                assertTrue(vm.selectedMods.value.isEmpty())
                verify { InstallService.update(context, 0, 2, "队列已更新 (0/2)") }
                verify(exactly = 0) { InstallService.stop(context) }
            } finally {
                running.release.countDown()
                task.join()
            }
            assertCommitted(modA, modB)
            assertEquals("modA", File(game, "bundleA/hash/__data").readText())
            assertEquals("modB", File(game, "bundleB/hash/__data").readText())
            assertEquals(setOf("bundleA", "bundleB"), commits.toSet())
            assertEquals(2, vm.finalInstallResult.value!!.successfulJobs)
            verify(exactly = 1) { InstallService.start(context, 1) }
            verify(exactly = 1) { InstallService.stop(context) }
        }

    @Test fun appendingSecondModForPendingSharedBundleMergesIntoSingleJob() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod1 = source("mod1", "bundleShared")
            val mod2 = source("mod2", "bundleShared")
            val initializing = gate()
            every { PythonRuntime.ensureStarted(context) } answers { initializing.awaitRelease() }
            vm.startRepackFor(context, listOf(mod1))
            val task = installTask()
            try {
                awaitEntry(initializing.entered, task)
                val old = vm.installJobs.value.single()
                assertEquals(JobStatus.Pending, old.status)
                vm.startRepackFor(context, listOf(mod2))
                val merged = vm.installJobs.value.single()
                assertEquals("bundleShared", merged.job.hashedName)
                assertEquals(listOf(mod1, mod2), merged.job.modsToInstall)
                assertNotEquals(old.jobId, merged.jobId)
                assertEquals(JobStatus.Pending, merged.status)
                assertFalse(vm.removePendingInstallJob(old.jobId))
            } finally {
                initializing.release.countDown()
                task.join()
            }
            assertCommitted(mod1, mod2)
            assertEquals(listOf("bundleShared" to listOf("mod1", "mod2")), repackInputs.toList())
            assertEquals("mod1|mod2", File(game, "bundleShared/hash/__data").readText())
            assertEquals(listOf("bundleShared"), commits.toList())
            verify(exactly = 1) { engine.downloadBundle("bundleShared", any(), any(), any(), any()) }
        }

    @Test fun removePendingInstallJobRemovesQueuedItemWithoutAffectingInFlightJob() =
        runTest(dispatcher, timeout = 20.seconds) {
            val modA = source("modA", "bundleA")
            val modB = source("modB", "bundleB")
            val initializing = gate()
            val running = gate()
            every { PythonRuntime.ensureStarted(context) } answers { initializing.awaitRelease() }
            beforeRepack = { if (it == "bundleA") running.awaitRelease() }
            vm.startRepackFor(context, listOf(modA, modB))
            val task = installTask()
            val idA = vm.installJobs.value.first { it.job.hashedName == "bundleA" }.jobId
            val idB = vm.installJobs.value.first { it.job.hashedName == "bundleB" }.jobId
            try {
                awaitEntry(initializing.entered, task)
                assertTrue(vm.removePendingInstallJob(idB))
                assertFalse(vm.removePendingInstallJob(idB))
                assertEquals(listOf(idA), vm.installJobs.value.map { it.jobId })
                verify { InstallService.update(context, 0, 1, "队列已更新 (0/1)") }
                initializing.release.countDown()
                awaitEntry(running.entered, task)
                assertFalse(vm.removePendingInstallJob(idA))
                assertTrue(vm.isConversionQueueOpen.value)
            } finally {
                initializing.release.countDown()
                running.release.countDown()
                task.join()
            }
            assertCommitted(modA)
            assertFalse(vm.removePendingInstallJob(idA))
            assertFalse(File(game, "bundleB").exists())
            verify(exactly = 0) { engine.downloadBundle("bundleB", any(), any(), any(), any()) }
        }

    @Test fun hideInstallDialogPreservesJobsAndClearCompletedHistoryResetsWhenIdle() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            val running = gate()
            beforeRepack = { running.awaitRelease() }
            vm.startRepackFor(context, listOf(mod))
            val task = installTask()
            try {
                awaitEntry(running.entered, task)
                field<MutableStateFlow<Boolean>>("_showInstallDialog").value = true
                selected().value = setOf(mod.uri)
                val jobs = vm.installJobs.value
                vm.hideInstallDialog()
                assertFalse(vm.showInstallDialog.value)
                assertEquals(jobs, vm.installJobs.value)
                assertTrue(active())
                vm.clearCompletedInstallHistory()
                assertEquals(jobs, vm.installJobs.value)
                assertEquals(setOf(mod.uri), vm.selectedMods.value)
                assertEquals(MoveState.Idle, vm.moveState.value)
                vm.openTaskCenter()
                assertTrue(vm.showTaskCenter.value)
                vm.closeTaskCenter()
                assertFalse(vm.showTaskCenter.value)
            } finally {
                running.release.countDown()
                task.join()
            }
            assertCommitted(mod)
            val result = vm.finalInstallResult.value
            val move = vm.moveState.value
            val completed = vm.installJobs.value
            field<MutableStateFlow<Boolean>>("_showInstallDialog").value = true
            vm.hideInstallDialog()
            assertFalse(vm.showInstallDialog.value)
            assertEquals(completed, vm.installJobs.value)
            assertEquals(result, vm.finalInstallResult.value)
            assertEquals(move, vm.moveState.value)
            vm.clearCompletedInstallHistory()
            assertTrue(vm.installJobs.value.isEmpty())
            assertNull(vm.finalInstallResult.value)
            assertEquals(MoveState.Idle, vm.moveState.value)
            assertTrue(vm.selectedMods.value.isEmpty())
        }

    @Test fun appendingConvertedBundleMidSessionFastStagesAndCommitsTogether() =
        runTest(dispatcher, timeout = 20.seconds) {
            val modA = source("modA", "bundleA")
            val convertedB = converted("modB", "bundleB")
            val running = gate()
            beforeRepack = { if (it == "bundleA") running.awaitRelease() }
            vm.startRepackFor(context, listOf(modA))
            val task = installTask()
            try {
                awaitEntry(running.entered, task)
                vm.installSingle(context, convertedB, null)
                assertEquals(2, vm.installJobs.value.size)
                val staged = vm.installJobs.first { jobs -> jobs.any {
                    it.job.hashedName == "bundleB" && (it.status is JobStatus.Finished || it.status is JobStatus.Failed)
                } }
                assertTrue(staged.toString(), staged.single { it.job.hashedName == "bundleB" }.status is JobStatus.Finished)
                assertTrue(vm.isConversionQueueOpen.value)
                val privateData = File(context.getExternalFilesDir(null), "staged_shared/bundleB/hash/__data")
                assertEquals("converted modB", privateData.readText())
                assertFalse(File(shared, "bundleB/hash/__data").exists())
                assertFalse(File(game, "bundleB").exists())
                verify(exactly = 0) { engine.downloadBundle("bundleB", any(), any(), any(), any()) }
            } finally {
                running.release.countDown()
                task.join()
            }
            assertCommitted(modA, convertedB)
            assertEquals("modA", File(game, "bundleA/hash/__data").readText())
            assertEquals("converted modB", File(game, "bundleB/hash/__data").readText())
            assertEquals(listOf("bundleA"), repackInputs.map { it.first })
            verify(exactly = 1) { InstallService.start(context, 1) }
            coVerify(exactly = 0) { ShizukuManager.installConvertedBundle(any(), any()) }
        }

    @Test fun appendingToInFlightSharedBundleSerializesReplacementAndIgnoresSupersededStatus() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod1 = source("mod1", "bundleShared")
            val mod2 = source("mod2", "bundleShared")
            val first = gate()
            val second = gate()
            val repacks = AtomicInteger()
            beforeRepack = { if (repacks.incrementAndGet() == 1) first.awaitRelease() else second.awaitRelease() }
            vm.startRepackFor(context, listOf(mod1))
            val task = installTask()
            try {
                awaitEntry(first.entered, task)
                val oldId = vm.installJobs.value.single().jobId
                vm.startRepackFor(context, listOf(mod2))
                val replacement = vm.installJobs.value.single()
                assertNotEquals(oldId, replacement.jobId)
                assertEquals(JobStatus.Pending, replacement.status)
                assertEquals(listOf(mod1, mod2), replacement.job.modsToInstall)
                assertFalse(vm.removePendingInstallJob(oldId))
                assertFalse("Same bundle must not repack concurrently", second.entered.isCompleted)
                first.release.countDown()
                awaitEntry(second.entered, task)
                assertTrue(vm.installJobs.value.single().status is JobStatus.Installing)
                assertTrue(vm.isConversionQueueOpen.value)
                assertTrue(repo.load().isEmpty())
                verify(exactly = 0) { InstallService.update(context, 1, 1, any()) }
            } finally {
                first.release.countDown()
                second.release.countDown()
                task.join()
            }
            assertCommitted(mod1, mod2)
            assertEquals(listOf(listOf("mod1"), listOf("mod1", "mod2")), repackInputs.map { it.second })
            assertEquals("mod1|mod2", File(game, "bundleShared/hash/__data").readText())
            assertEquals(listOf("bundleShared"), commits.toList())
        }

    @Test fun appendingToFinishedBundleReplacesItsResultWhileAnotherBundleKeepsSessionOpen() =
        runTest(dispatcher, timeout = 20.seconds) {
            val modA = source("modA", "bundleA")
            val mod1 = source("mod1", "bundleShared")
            val mod2 = source("mod2", "bundleShared")
            val running = gate()
            beforeRepack = { if (it == "bundleA") running.awaitRelease() }
            vm.startRepackFor(context, listOf(modA, mod1))
            val task = installTask()
            try {
                awaitEntry(running.entered, task)
                val finished = vm.installJobs.first { jobs -> jobs.any {
                    it.job.hashedName == "bundleShared" && (it.status is JobStatus.Finished || it.status is JobStatus.Failed)
                } }.single { it.job.hashedName == "bundleShared" }
                assertTrue(finished.status.toString(), finished.status is JobStatus.Finished)
                vm.startRepackFor(context, listOf(mod2))
                val replacement = vm.installJobs.value.single { it.job.hashedName == "bundleShared" }
                assertNotEquals(finished.jobId, replacement.jobId)
                assertEquals(listOf(mod1, mod2), replacement.job.modsToInstall)
                assertEquals(2, vm.installJobs.value.size)
                assertFalse(vm.removePendingInstallJob(finished.jobId))
            } finally {
                running.release.countDown()
                task.join()
            }
            assertCommitted(modA, mod1, mod2)
            assertEquals("mod1|mod2", File(game, "bundleShared/hash/__data").readText())
            assertEquals(1, commits.count { it == "bundleShared" })
        }

    @Test fun removingLastPendingJobBeforeWorkersStartFinishesEmptyAndReleasesSession() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            vm.startRepackFor(context, listOf(mod))
            val task = installTask()
            assertTrue(vm.isConversionQueueOpen.value)
            assertTrue(vm.removePendingInstallJob(vm.installJobs.value.single().jobId))
            assertTrue(vm.installJobs.value.isEmpty())
            assertTrue("A pre-start session can still accept new work", vm.isConversionQueueOpen.value)
            task.join()
            assertFalse(vm.isConversionQueueOpen.value)
            assertFalse(active())
            assertEquals(0, vm.finalInstallResult.value!!.successfulJobs)
            assertEquals(0, vm.finalInstallResult.value!!.failedJobs)
            verify(exactly = 0) { engine.downloadBundle(any(), any(), any(), any(), any()) }
            assertTrue(repo.load().isEmpty())
            vm.startRepackFor(context, listOf(mod))
            installTask().join()
            assertCommitted(mod)
        }

    @Test fun synchronousAppendAfterRemovingAllPreStartJobsUsesOnlyTheReplacementSelection() =
        runTest(dispatcher, timeout = 20.seconds) {
            val removed = source("removed", "bundleRemoved")
            val added = source("added", "bundleAdded")
            field<MutableStateFlow<List<ModInfo>>>("_modsList").value = emptyList()
            vm.startRepackFor(context, listOf(removed))
            val task = installTask()
            assertTrue(vm.removePendingInstallJob(vm.installJobs.value.single().jobId))
            vm.startRepackFor(context, listOf(added))
            assertSame(task, installTask())
            assertEquals(listOf(added), vm.installJobs.value.single().job.modsToInstall)
            task.join()
            assertCommitted(added)
            verify(exactly = 0) { engine.downloadBundle("bundleRemoved", any(), any(), any(), any()) }
            verify(exactly = 1) { InstallService.start(context, 1) }
        }

    @Test fun removingSameBundleFollowUpWhileOldJobIsInFlightDoesNotCommitSupersededOutput() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod1 = source("mod1", "bundleShared")
            val mod2 = source("mod2", "bundleShared")
            val running = gate()
            beforeRepack = { running.awaitRelease() }
            vm.startRepackFor(context, listOf(mod1))
            val task = installTask()
            try {
                awaitEntry(running.entered, task)
                val oldId = vm.installJobs.value.single().jobId
                vm.startRepackFor(context, listOf(mod2))
                val pendingId = vm.installJobs.value.single().jobId
                assertTrue(vm.removePendingInstallJob(pendingId))
                assertFalse(vm.removePendingInstallJob(oldId))
                assertTrue(vm.installJobs.value.isEmpty())
                assertTrue(vm.isConversionQueueOpen.value)
            } finally {
                running.release.countDown()
                task.join()
            }
            assertFalse(vm.isConversionQueueOpen.value)
            assertFalse(active())
            assertTrue(repo.load().isEmpty())
            assertTrue(commits.isEmpty())
            assertEquals(0, vm.finalInstallResult.value!!.successfulJobs)
            assertEquals(listOf("bundleShared" to listOf("mod1")), repackInputs.toList())
        }

    @Test fun queueClosesBeforeCommitAndCannotAppendOrClearHistoryUntilCommitFinishes() =
        runTest(dispatcher, timeout = 20.seconds) {
            val modA = source("modA", "bundleA")
            val modB = source("modB", "bundleB")
            val committing = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            beforeCopy = { bundle ->
                if (bundle == "bundleA") {
                    committing.complete(Unit)
                    resume.await()
                }
            }
            vm.startRepackFor(context, listOf(modA))
            val task = installTask()
            try {
                awaitEntry(committing, task)
                assertFalse(vm.isConversionQueueOpen.value)
                assertEquals(MoveState.Moving, vm.moveState.value)
                assertFalse(vm.showInstallDialog.value)
                val displayed = vm.installJobs.value
                vm.startRepackFor(context, listOf(modB))
                vm.clearCompletedInstallHistory()
                assertEquals(displayed, vm.installJobs.value)
                assertSame(task, installTask())
                verify(exactly = 0) { engine.downloadBundle("bundleB", any(), any(), any(), any()) }
                verify(exactly = 0) { InstallService.stop(context) }
            } finally {
                resume.complete(Unit)
                task.join()
            }
            assertCommitted(modA)
            vm.startRepackFor(context, listOf(modB))
            installTask().join()
            assertCommitted(modA, modB)
            verify(exactly = 2) { InstallService.start(context, 1) }
        }

    @Test fun convertedSelectionWithQueuedCoTenantPrefersSourceAndPreservesBothMods() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod1 = source("mod1", "bundleShared")
            val mod2 = source("mod2", "bundleShared")
            val product = converted("product", "bundleShared")
            vm.startRepackFor(context, listOf(mod1))
            val task = installTask()
            vm.installSingle(context, product, mod2)
            assertNull(vm.convertedOverwritePlan.value)
            assertEquals(listOf(mod1, mod2), vm.installJobs.value.single().job.modsToInstall)
            task.join()
            assertCommitted(mod1, mod2)
            assertEquals("mod1|mod2", File(game, "bundleShared/hash/__data").readText())
        }

    @Test fun confirmingConvertedOverwriteReplacesQueuedPcSourceInsideTheLiveSession() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("mod1", "bundleShared")
            val product = converted("product", "bundleShared")
            vm.startRepackFor(context, listOf(mod))
            val task = installTask()
            val oldJob = vm.installJobs.value.single()
            vm.installSingle(context, product, null)
            assertEquals(listOf("mod1"), vm.convertedOverwritePlan.value!!.casualties["bundleShared"])
            assertEquals(listOf(oldJob), vm.installJobs.value)
            vm.confirmConvertedOverwrite(context)
            assertNull(vm.convertedOverwritePlan.value)
            assertSame(task, installTask())
            assertEquals(listOf(product), vm.installJobs.value.single().job.modsToInstall)
            assertNotEquals(oldJob.jobId, vm.installJobs.value.single().jobId)
            task.join()
            assertCommitted(product)
            assertEquals("converted product", File(game, "bundleShared/hash/__data").readText())
            verify(exactly = 0) { engine.downloadBundle(any(), any(), any(), any(), any()) }
            assertTrue(repackInputs.isEmpty())
        }

    @Test fun duplicateConvertedTargetsAndInvalidSourcesDoNotMutateAnOpenQueue() =
        runTest(dispatcher, timeout = 20.seconds) {
            val source = source("modA", "bundleA")
            val first = converted("first", "bundleB")
            val second = converted("second", "bundleB")
            vm.startRepackFor(context, listOf(first, second))
            assertTrue(vm.installJobs.value.isEmpty())
            assertFalse(vm.isConversionQueueOpen.value)
            vm.startRepackFor(context, listOf(source))
            val task = installTask()
            val original = vm.installJobs.value
            vm.startRepackFor(context, listOf(first, second))
            vm.installConvertedBundles(context, listOf(first, second))
            vm.startRepackFor(context, listOf(
                source.copy(targetHash = ""), source.copy(resolutionState = ResolutionState.UNKNOWN),
                source.copy(defect = ModDefect.TRUNCATED), source.copy(outdatedCurrentHash = "new-hash"),
            ))
            assertEquals(original, vm.installJobs.value)
            task.join()
            assertCommitted(source)
            assertFalse(File(game, "bundleB").exists())
        }

    @Test fun initialMixedSelectionStagesConvertedOutputAndRepacksOnlyPcSources() =
        runTest(dispatcher, timeout = 20.seconds) {
            val source = source("modA", "bundleA")
            val product = converted("product", "bundleB")
            vm.startRepackFor(context, listOf(source, product))
            assertEquals(2, vm.installJobs.value.size)
            installTask().join()
            assertCommitted(source, product)
            assertEquals("converted product", File(game, "bundleB/hash/__data").readText())
            assertEquals(listOf("bundleA"), repackInputs.map { it.first })
            verify(exactly = 0) { engine.downloadBundle("bundleB", any(), any(), any(), any()) }
        }

    @Test fun repackFailureShowsConciseReasonAndKeepsTracebackAndReadableTitleInDetails() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            val traceback = "Traceback (most recent call last):\n  File \"repack.py\", line 42\nValueError: atlas page count mismatch"
            every { engine.repackBundle(any(), any(), any(), any(), any()) } returns (false to traceback)

            vm.startRepackFor(context, listOf(mod))
            installTask().join()

            val status = vm.installJobs.value.single().status
            assertTrue(status.toString(), status is JobStatus.Failed)
            val failure = status as JobStatus.Failed
            assertEquals("重打包失败：ValueError: atlas page count mismatch", failure.displayMessage)
            assertEquals(1, failure.displayMessage.lines().size)
            assertTrue(failure.displayMessage.length <= 120)
            assertEquals("重打包失败：$traceback", failure.detailedLog)
            val result = vm.finalInstallResult.value!!
            assertEquals(1, result.failedJobs)
            val detail = result.failedJobDetails.single()
            assertEquals(failure.detailedLog, detail.error)
            assertTrue(detail.displayLabel.orEmpty().contains("${mod.character} · ${mod.costume}"))
            verify(exactly = 1) { engine.repackBundle(any(), any(), any(), any(), any()) }
        }

    @Test fun foregroundServiceRefusalClosesQueueAndAllowsANewSession() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            every { InstallService.start(context, any()) } returns false
            vm.startRepackFor(context, listOf(mod))
            installTask().join()
            assertFalse(vm.isConversionQueueOpen.value)
            assertFalse(active())
            assertEquals(1, vm.finalInstallResult.value!!.failedJobs)
            assertTrue(vm.installJobs.value.single().status is JobStatus.Failed)
            verify(exactly = 0) { PythonRuntime.ensureStarted(any()) }
            every { InstallService.start(context, any()) } returns true
            vm.startRepackFor(context, listOf(mod))
            installTask().join()
            assertCommitted(mod)
        }

    @Test fun reflectionEntryPointsKeepOneTopLevelCoroutineAndDefaultToBackground() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            for (withJobs in listOf(false, true)) {
                val batch = listOf(InstallJob(RepackJob("bundleA", listOf(mod))))
                if (withJobs) {
                    MainViewModel::class.java.getDeclaredMethod("processInstallJobs", Context::class.java, List::class.java)
                        .apply { isAccessible = true }.invoke(vm, context, batch)
                } else {
                    jobs().value = batch
                    MainViewModel::class.java.getDeclaredMethod("processInstallJobs", Context::class.java)
                        .apply { isAccessible = true }.invoke(vm, context)
                }
                assertFalse(vm.showInstallDialog.value)
                assertFalse(vm.isConversionQueueOpen.value)
                installTask().join()
                assertCommitted(mod)
            }
        }

    @Test fun completedBackgroundConversionWithoutShizukuKeepsOutputAndPromptsForInstall() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            every { ShizukuManager.isAvailable() } returns false
            every { ShizukuManager.isRunning() } returns false
            mockkStatic(Toast::class)
            every { Toast.makeText(context, any<CharSequence>(), Toast.LENGTH_LONG) } returns mockk(relaxed = true)
            vm.startRepackFor(context, listOf(mod))
            installTask().join()
            assertFalse(vm.showInstallDialog.value)
            assertFalse(vm.isConversionQueueOpen.value)
            assertFalse(active())
            assertEquals(1, vm.finalInstallResult.value!!.successfulJobs)
            assertNotNull(vm.finalInstallResult.value!!.command)
            assertEquals("modA", File(shared, "bundleA/hash/__data").readText())
            assertTrue(repo.load().isEmpty())
            assertTrue(commits.isEmpty())
            verify(exactly = 1) {
                Toast.makeText(context, "转换已完成，请点顶栏后台任务完成装入", Toast.LENGTH_LONG)
            }
        }

    @Test fun openingTaskCenterSuppressesCompletionToastWithoutInterruptingInstall() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            mockkStatic(Toast::class)
            every { Toast.makeText(context, any<CharSequence>(), Toast.LENGTH_LONG) } returns mockk(relaxed = true)
            vm.startRepackFor(context, listOf(mod))
            vm.openTaskCenter()
            installTask().join()
            assertCommitted(mod)
            assertTrue(vm.showTaskCenter.value)
            // Only the enqueue acknowledgement is shown; the center already shows the outcome.
            verify(exactly = 1) { Toast.makeText(context, any<CharSequence>(), Toast.LENGTH_LONG) }
        }

    @Test fun directConvertedInstallRunsInBackgroundAndClearsOnlyItsSelectedUris() =
        runTest(dispatcher, timeout = 20.seconds) {
            val product = converted("product", "bundleB")
            val other = source("other", "bundleA")
            selected().value = setOf(product.uri, other.uri)
            vm.installConvertedBundles(context, listOf(product))
            assertFalse(vm.showInstallDialog.value)
            assertFalse(vm.isConversionQueueOpen.value)
            assertEquals(setOf(other.uri), vm.selectedMods.value)
            installTask().join()
            assertCommitted(product)
            assertTrue(vm.finalInstallResult.value!!.alreadyInGame)
            assertFalse(vm.installJobs.value.single().producesDownload)
            assertEquals("converted product", File(game, "bundleB/hash/__data").readText())
            verify(exactly = 0) { engine.downloadBundle(any(), any(), any(), any(), any()) }
            assertTrue(repackInputs.isEmpty())
        }

    @Test fun returningWhileBackgroundConversionRunsDoesNotRescanModSources() =
        runTest(dispatcher, timeout = 20.seconds) {
            val mod = source("modA", "bundleA")
            setField("initialized", true)
            field<MutableStateFlow<List<Uri>>>("_modSourceDirs").value = listOf(uri("directory"))
            every { vm.rescanAllModSources(any()) } just Runs
            vm.startRepackFor(context, listOf(mod))
            val task = installTask()
            assertFalse(vm.showInstallDialog.value)
            vm.refreshModSourcesOnReturn()
            verify(exactly = 0) { vm.rescanAllModSources(any()) }
            task.join()
            vm.refreshModSourcesOnReturn()
            verify(exactly = 1) { vm.rescanAllModSources(true) }
            assertCommitted(mod)
        }
}
