package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.TargetWritePreflight
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.storage.JvmTestStagingIdentity
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.OperationJournalStore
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
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real VM, staging, journal and ledger; only Android/network/Binder boundaries are replaced. */
@OptIn(ExperimentalCoroutinesApi::class)
class MoveInstallWiringTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var scope: CoroutineScope
    private lateinit var vm: MainViewModel
    private lateinit var repo: InstalledModRepository
    private lateinit var access: GameFileAccess
    private lateinit var executor: InstallExecutor
    private lateinit var uninstallExecutor: UninstallExecutor
    private lateinit var engine: com.bd2toolsbox.core.engine.ModEngine
    private lateinit var shared: File
    private lateinit var privateShared: File
    private lateinit var game: File
    private lateinit var cache: File
    private lateinit var context: Context
    private lateinit var backups: BundleBackupRepository
    private var beforeCopy: suspend () -> Unit = {}
    private var copyCalls = 0

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(android.util.Log::class, Environment::class)
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        every { android.util.Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { android.util.Log.i(any<String>(), any<String>()) } returns 0
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>()) } returns 0
        every { android.util.Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0
        val downloads = temp.newFolder("Download")
        shared = File(downloads, "Shared").apply { mkdir() }
        game = temp.newFolder("game")
        cache = temp.newFolder("external-cache")
        val files = temp.newFolder("files")
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } returns downloads
        context = mockk(relaxed = true)
        every { context.filesDir } returns files
        every { context.externalCacheDir } returns cache
        every { context.cacheDir } returns temp.newFolder("internal-cache")
        val externalFiles = temp.newFolder("external-files")
        every { context.getExternalFilesDir(null) } returns externalFiles
        privateShared = File(externalFiles, "staged_shared")
        every { context.applicationContext } returns context
        repo = InstalledModRepository(context)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        val character = CharacterRepository(context)
        engine = mockk<com.bd2toolsbox.core.engine.ModEngine>(relaxed = true)
        every { engine.getBundleMeta(any(), any(), any()) } returns null
        // T22：真正的提交链在 InstallExecutor 里，它通过可注入的 GameFileAccess 写入，
        // 不再直接调 ShizukuManager 静态桥。这里只替换 Binder/文件边界。
        access = mockk()
        val token = Any()
        every { access.acquire() } returns token
        every { access.release(any()) } just Runs
        coEvery { access.installConvertedBundle(any(), any()) } coAnswers {
            copyCalls++
            beforeCopy()
            File(firstArg<String>()).copyRecursively(File(game, secondArg<String>()), overwrite = true)
            true to "copied"
        }
        executor = InstallExecutor(repo, access)
        uninstallExecutor = UninstallExecutor(repo)
        backups = BundleBackupRepository(context)
        vm = MainViewModel(
            SavedStateHandle(),
            context,
            character,
            ModRepository(context, character),
            repo,
            backups,
            PreviewCacheRepository(context),
            engine,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            DirectMoveCommitHost(executor),
            uninstallExecutor,
            com.bd2toolsbox.feature.mods.DirectScanRunHost(mockk(relaxed = true)),
            mockk(relaxed = true), // scan executor is not used by move-install tests
            mockk(relaxed = true), // prepack executor is not used by move-install tests
        )
        setField("installScope", scope)

        // Host fileKey is null on Windows. Substitute the actual platform File ID,
        // not the staging algorithm, its cleanup or the receipt verification.
        mockkObject(StagingDirectoryLease.Companion)
        every { StagingDirectoryLease.NIO_FILE_KEY } returns JvmTestStagingIdentity
        mockkObject(ShizukuManager)
        // T19: acquire/releaseConnection touch real Shizuku (Binder init) unless stubbed;
        // JVM tests never bind for real, so the token itself is an opaque marker here.
        every { ShizukuManager.acquireConnection() } returns Any()
        every { ShizukuManager.releaseConnection(any()) } just Runs
        every { ShizukuManager.isRunning() } returns true
        every { ShizukuManager.isAvailable() } returns false
        coEvery { ShizukuManager.listGameBundles() } returns null
        // T19: production `moveFilesToGame` no longer calls the whole-tree
        // `moveDownloadToGame` endpoint (removed from ShizukuManager) — every real
        // commit path goes through per-target `installConvertedBundle` in InstallExecutor.
        jobs().value = listOf(job("selected"))
        data(shared, "selected", "approved")
    }

    @After fun cleanup() {
        scope.cancel()
        vm.viewModelScope.cancel()
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun setField(name: String, value: Any) {
        MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)
    }
    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = MainViewModel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(vm) as T
    private fun jobs() = field<MutableStateFlow<List<InstallJob>>>("_installJobs")
    private fun data(root: File, bundle: String, content: String) = File(root, "$bundle/hash/__data")
        .apply { requireNotNull(parentFile).mkdirs(); writeText(content) }
    private fun job(bundle: String, restore: Boolean = false): InstallJob {
        val uri = mockk<Uri>()
        every { uri.toString() } returns "content://mods/$bundle"
        val mod = ModInfo("Original name", "Character", "Costume", "type", true, uri,
            bundle, true, ResolutionState.KNOWN, resolvedFamilyKey = "family")
        return InstallJob(RepackJob(bundle, if (restore) emptyList() else listOf(mod)),
            JobStatus.Finished("$bundle/hash/__data"))
    }
    private fun record(bundle: String) = InstalledModRecord("content://mods/$bundle", "Old name",
        "family", bundle, "HD", false, 1L)
    private suspend fun joinMove() { scope.coroutineContext[Job]!!.children.toList().joinAll() }
    private fun markBackupFailure() {
        field<MutableList<FailedJobInfo>>("unfinishedBackups").add(FailedJobInfo("selected", "disk full"))
    }

    private fun stubConversionBoundaries(shizukuAvailable: Boolean = true) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        mockkObject(InstallService.Companion)
        every { InstallService.start(context, any()) } returns true
        every { InstallService.update(context, any(), any(), any()) } just Runs
        every { InstallService.stop(context) } just Runs
        every { ShizukuManager.isAvailable() } returns shizukuAvailable
        if (!shizukuAvailable) {
            val output = mockk<Uri>()
            vm = spyk(vm, recordPrivateCalls = true)
            every { vm["saveFileToDownloads"](context, any<File>(), any<String>(), "Shared") } answers {
                val dest = File(shared, thirdArg<String>())
                secondArg<File>().copyTo(dest, overwrite = true)
                output
            }
        }
    }

    private fun plantPendingRecovery() {
        val target = JournalMoveFacts.target(shared, "selected", "selected/hash/__data",
            listOf("content://mods/selected"), listOf(com.bd2toolsbox.core.storage.LedgerRecord(
                "content://mods/selected", "Recovered name", "family", "selected", "HD", false, 123L)))
        assertNull(repo.beginSubmit("pending", listOf(target)))
        assertNull(repo.markTargetReplacing())
        repo.releaseSubmit("pending")
    }

    private fun runStartupRecoveryCheck() {
        MainViewModel::class.java.getDeclaredMethod("checkRecoveryOnStartup").apply { isAccessible = true }.invoke(vm)
    }

    private fun stubRecoveryObservation(content: String) {
        coEvery { ShizukuManager.copyGameDataForRecovery("selected", "hash", any()) } answers {
            File(thirdArg<String>()).writeText(content)
            true
        }
    }

    @Test fun connectedStartupRepairsMatchingContentWithoutShowingANotice() = runTest(dispatcher) {
        plantPendingRecovery()
        every { ShizukuManager.isAvailable() } returns true
        stubRecoveryObservation("approved")

        runStartupRecoveryCheck()
        assertNull(vm.ledgerResetNotice.value)
        joinMove()

        assertEquals("Recovered name", repo.load()["content://mods/selected"]?.modName)
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertFalse(repo.journalFile().exists())
        assertNull(vm.ledgerResetNotice.value)
        assertEquals(0, copyCalls)
    }

    @Test fun shizukuPermissionSilentlyClearsTheStartupNoticeForUntouchedContent() = runTest(dispatcher) {
        plantPendingRecovery()
        runStartupRecoveryCheck()
        assertNotNull("Disconnected startup must still surface the pending journal", vm.ledgerResetNotice.value)
        assertTrue(repo.journalFile().exists())

        every { ShizukuManager.isAvailable() } returns true
        stubRecoveryObservation("unchanged original")
        field<Shizuku.OnRequestPermissionResultListener>("shizukuPermissionResult").onRequestPermissionResult(0, 0)
        joinMove()

        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertTrue(repo.load().isEmpty())
        assertFalse(repo.journalFile().exists())
        assertNull(vm.ledgerResetNotice.value)
        assertEquals(0, copyCalls)
    }

    @Test fun moveWaitsForAnAutomaticRecoveryAlreadyStartedByTheShizukuBinder() = runTest(dispatcher) {
        plantPendingRecovery()
        runStartupRecoveryCheck()
        every { ShizukuManager.isAvailable() } returns true
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coEvery { ShizukuManager.copyGameDataForRecovery("selected", "hash", any()) } coAnswers {
            entered.complete(Unit)
            resume.await()
            File(thirdArg<String>()).writeText("approved")
            true
        }
        beforeCopy = {
            assertEquals("Recovered name", repo.load()["content://mods/selected"]?.modName)
        }
        field<Shizuku.OnBinderReceivedListener>("shizukuBinderReceived").onBinderReceived()
        entered.await()
        try {
            vm.moveFilesToGame()
            val move = scope.coroutineContext[Job]!!.children.toList().last()
            assertFalse("Move must wait for recovery", move.isCompleted)
        } finally {
            resume.complete(Unit)
            joinMove()
        }

        coVerify(exactly = 1) { ShizukuManager.copyGameDataForRecovery("selected", "hash", any()) }
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals(1, copyCalls)
        assertFalse(repo.journalFile().exists())
        assertNull(vm.ledgerResetNotice.value)
    }

    @Test fun twoRecoveryClicksCannotStartOverlappingObservationsOnTheSameRepository() = runTest(dispatcher) {
        plantPendingRecovery()
        val entered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } coAnswers {
            if (reads.incrementAndGet() == 1) entered.complete(Unit) else secondEntered.complete(Unit)
            resume.await()
            val destination = File(thirdArg<String>())
            requireNotNull(destination.parentFile).mkdirs()
            destination.writeText("approved")
            true
        }
        vm.reconcilePendingInstalls()
        entered.await()
        vm.reconcilePendingInstalls()
        val second = scope.coroutineContext[Job]!!.children.toList().last()
        val overlapped = try {
            kotlinx.coroutines.selects.select<Boolean> {
                second.onJoin { false }
                secondEntered.onAwait { true }
            }
        } finally {
            resume.complete(Unit)
            joinMove()
        }
        assertFalse("Duplicate recovery must not enter the observation callback", overlapped)
        assertEquals(1, reads.get())
        assertEquals("Recovered name", repo.load()["content://mods/selected"]?.modName)
        assertFalse(repo.journalFile().exists())
    }

    @Test fun cancellationDuringRecoveryIsPropagatedAndDoesNotStrandTheLease() = runTest(dispatcher) {
        plantPendingRecovery()
        val before = repo.journalFile().readBytes()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } throws CancellationException("cancel observation")
        vm.reconcilePendingInstalls()
        val task = scope.coroutineContext[Job]!!.children.toList().single()
        task.join()
        assertTrue("Cancellation must not become an ordinary ReadFailed result", task.isCancelled)
        assertArrayEquals(before, repo.journalFile().readBytes())
        assertTrue(repo.load().isEmpty())
        assertNull(repo.beginRecovery())
        repo.releaseRecovery()
    }

    @Test fun onlySelectedOutputReachesGameAndUnrelatedDownloadsSurvive() = runTest(dispatcher) {
        data(shared, "unrelated", "KEEP")
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertFalse(File(game, "unrelated").exists())
        assertEquals("KEEP", File(shared, "unrelated/hash/__data").readText())
        assertFalse(File(shared, "selected/hash/__data").exists())
        assertEquals(1, repo.load().size)
    }

    @Test fun closingTheDialogDuringCopyCannotChangeTheLedgerOrSelectedOptions() = runTest(dispatcher) {
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        beforeCopy = { entered.complete(Unit); resume.await() }
        vm.moveFilesToGame()
        entered.await()
        vm.closeInstallDialog()
        field<MutableStateFlow<String>>("_selectedQuality").value = "SD"
        field<MutableStateFlow<Boolean>>("_useAstc").value = true
        resume.complete(Unit)
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        val actual = repo.load()["content://mods/selected"]
        assertNotNull("Closing UI must not erase the in-flight install facts", actual)
        assertEquals("Original name", actual!!.modName)
        assertEquals("HD", actual.quality)
        assertFalse(actual.usedAstc)
        assertTrue(actual.installedAt > 0)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
    }

    @Test fun backupFailureStopsTheRealCommitWithoutDeletingConversionOutput() = runTest(dispatcher) {
        data(game, "selected", "ORIGINAL")
        markBackupFailure()
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals("ORIGINAL", File(game, "selected/hash/__data").readText())
        assertEquals("approved", File(shared, "selected/hash/__data").readText())
        assertTrue(repo.load().isEmpty())
        assertFalse(repo.journalFile().exists())
        assertEquals(0, copyCalls)
    }

    @Test fun disablingAutomaticBackupDoesNotReenableItOrBlockTheCommit() = runTest(dispatcher) {
        markBackupFailure()
        field<MutableStateFlow<Boolean>>("_backupOriginals").value = false
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertFalse(vm.backupOriginals.value)
    }

    private fun stubCdnRepack(): ModInfo {
        val mod = job("selected").job.modsToInstall.single().copy(isDirectory = false)
        field<MutableStateFlow<List<ModInfo>>>("_modsList").value = listOf(mod)
        val modZip = temp.newFile()
        ZipOutputStream(modZip.outputStream()).use {
            it.putNextEntry(ZipEntry("sprite.png"))
            it.write(byteArrayOf(1))
        }
        every { context.contentResolver.openInputStream(mod.uri) } answers { modZip.inputStream() }
        val cdn = data(context.cacheDir, "selected", "CDN payload")
        every { engine.getBundleMeta(any(), "HD", any()) } returns (mapOf("selected" to (cdn.length() to "hash")) to false)
        every { engine.downloadBundle("selected", "HD", any(), any(), any()) } returns (true to cdn.absolutePath)
        every { engine.restoreBundle(cdn.absolutePath, any(), any()) } answers {
            File(secondArg<String>()).apply { parentFile!!.mkdirs(); writeText("clean game format") }
            true to "restored"
        }
        every { engine.repackBundle(cdn.absolutePath, any(), any(), any(), any()) } answers {
            File(thirdArg<String>()).writeText("modded game format")
            true to "repacked"
        }
        return mod
    }

    @Test fun conversionSavesCleanCdnBackupAndKeepsForegroundUntilAutomaticCommitFinishes() = runTest(dispatcher) {
        stubConversionBoundaries()
        val mod = stubCdnRepack()
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        beforeCopy = {
            entered.complete(Unit)
            resume.await()
        }

        vm.startRepackFor(context, listOf(mod))
        val task = scope.coroutineContext[Job]!!.children.single()
        try {
            val reachedCommit = select<Boolean> {
                entered.onAwait { true }
                task.onJoin { false }
            }
            assertTrue("Conversion never reached commit: ${vm.installJobs.value}", reachedCommit)
            assertEquals(MoveState.Moving, vm.moveState.value)
            assertEquals("modded game format", File(privateShared, "selected/hash/__data").readText())
            assertEquals("approved", File(shared, "selected/hash/__data").readText())
            assertEquals("clean game format", backups.backupFile("selected", "hash").readText())
            assertEquals(BaselineSource.RESTORE_PRODUCT, backups.trustedBaseline("selected", "hash")?.source)
            assertTrue(backups.hasVerifiedBackup("selected", "hash", forRestore = true))
            verify(exactly = 0) { InstallService.stop(context) }

            vm.clearBackups()
            assertNotNull(vm.backupPurgeBlocker())
            assertTrue(backups.backupFile("selected", "hash").isFile)
        } finally {
            resume.complete(Unit)
            joinMove()
        }
        assertEquals("modded game format", File(game, "selected/hash/__data").readText())
        assertFalse(File(privateShared, "selected/hash/__data").exists())
        assertEquals("approved", File(shared, "selected/hash/__data").readText())
        assertTrue(vm.moveState.value is MoveState.Success)
        verify(exactly = 1) { InstallService.start(context, 1) }
        verify(exactly = 1) { InstallService.stop(context) }
    }

    @Test fun repackStillDownloadsItsBaseButPreservesAnExistingGameDirectoryBackup() = runTest(dispatcher) {
        stubConversionBoundaries()
        val mod = stubCdnRepack()
        val original = temp.newFile().apply { writeText("exact game original") }
        assertTrue(backups.saveBackup("selected", "hash", original,
            BackupProvenance(BaselineSource.GAME_DIR, original.length())))

        vm.startRepackFor(context, listOf(mod))
        joinMove()

        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("exact game original", backups.backupFile("selected", "hash").readText())
        assertEquals(BaselineSource.GAME_DIR, backups.trustedBaseline("selected", "hash")?.source)
        assertTrue(backups.hasVerifiedBackup("selected", "hash", forRestore = true))
        verify(exactly = 1) { engine.downloadBundle("selected", "HD", any(), any(), any()) }
        verify(exactly = 0) { engine.restoreBundle(any(), any(), any()) }
    }

    @Test fun disconnectedConversionStillExportsForManualRootInstall() = runTest(dispatcher) {
        stubConversionBoundaries(shizukuAvailable = false)
        val mod = stubCdnRepack()

        vm.startRepackFor(context, listOf(mod))
        joinMove()

        assertEquals("modded game format", File(privateShared, "selected/hash/__data").readText())
        assertEquals("modded game format", File(shared, "selected/hash/__data").readText())
        assertEquals(MainViewModel.MANUAL_INSTALL_COMMAND, vm.finalInstallResult.value?.command)
        assertEquals(0, copyCalls)
    }

    @Test fun missingConversionOutputFailsMovePreflightWithoutPromptingForRecovery() = runTest(dispatcher) {
        assertTrue(File(shared, "selected/hash/__data").delete())

        vm.moveFilesToGame(silent = true)
        joinMove()

        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals(0, copyCalls)
        assertNull(vm.ledgerResetNotice.value)
        assertFalse(repo.journalFile().exists())
    }

    @Test fun accessDeniedToLegacyStagingTellsTheUserToConvertAgain() = runTest(dispatcher) {
        mockkObject(JournalMoveFacts)
        every { JournalMoveFacts.target(shared, "selected", "selected/hash/__data", any(), any()) } throws
            IOException("open failed: EACCES (Permission denied)")

        vm.moveFilesToGame()
        joinMove()

        assertEquals(
            MoveState.Failed("读取旧暂存文件被系统拦截（卸载重装残留权限冲突），请重新点击应用/转换即可自动修复"),
            vm.moveState.value
        )
        assertEquals(0, copyCalls)
        assertFalse(repo.journalFile().exists())
        assertNull(vm.ledgerResetNotice.value)
    }

    @Test fun unwritableFirstTargetFailsMoveWithoutPromptingForRecovery() = runTest(dispatcher) {
        val preflightAccess = object : GameFileAccess by access, TargetWritePreflight {
            override suspend fun canWriteGameBundleTarget(bundleName: String, hashDir: String?): Boolean = false
        }
        InstallExecutor::class.java.getDeclaredField("access").apply { isAccessible = true }.set(executor, preflightAccess)

        vm.moveFilesToGame()
        joinMove()

        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertTrue((vm.moveState.value as MoveState.Failed).error.contains("游戏内尚未缓存「Original name」的原版资源"))
        assertEquals(0, copyCalls)
        assertFalse(repo.journalFile().exists())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertNull(repo.checkSubmitAllowed())
        assertNull(vm.ledgerResetNotice.value)
        assertEquals("approved", File(shared, "selected/hash/__data").readText())
    }

    @Test fun failedMoveCopyPublishesPendingReconciliationWithoutRestartAndAllowsImmediateRecovery() = runTest(dispatcher) {
        coEvery { access.installConvertedBundle(any(), "selected") } answers {
            copyCalls++
            File(firstArg<String>()).copyRecursively(File(game, "selected"), overwrite = true)
            false to "拷贝到游戏目录失败：selected"
        }
        coEvery { ShizukuManager.copyGameDataForRecovery("selected", "hash", any()) } answers {
            File(game, "selected/hash/__data").copyTo(File(thirdArg<String>()), overwrite = true)
            true
        }

        vm.moveFilesToGame()
        joinMove()

        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertTrue(vm.moveState.value is MoveState.Failed)
        assertTrue(repo.load().isEmpty())
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        assertTrue(vm.recoveryDispositions.value.isNotEmpty())
        assertNotNull(vm.ledgerResetNotice.value)

        vm.reconcilePendingInstalls()
        joinMove()

        assertEquals(setOf("content://mods/selected"), repo.load().keys)
        assertEquals("Original name", repo.load()["content://mods/selected"]?.modName)
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertTrue(vm.recoveryDispositions.value.isEmpty())
        assertFalse(repo.journalFile().exists())
        assertNull(repo.checkSubmitAllowed())
        assertEquals(1, copyCalls)
    }

    @Test fun failedSingleModRemovalLeavesItsLedgerIntactEvenAfterAnOfflineRestoreWasStaged() = runTest(dispatcher) {
        stubConversionBoundaries()
        val installed = record("selected")
        val original = temp.newFile().apply { writeText("pristine game bytes") }
        val modified = data(game, "selected", "modified")
        assertEquals(LedgerWrite.Written, repo.put(installed))
        assertTrue(backups.saveBackup("selected", "hash", original,
            BackupProvenance(BaselineSource.GAME_DIR, original.length())))
        coEvery { ShizukuManager.listGameBundles() } returns mapOf("selected" to ("hash" to modified.length()))
        coEvery { access.installConvertedBundle(any(), "selected") } answers {
            assertEquals("pristine game bytes", File(firstArg<String>(), "hash/__data").readText())
            assertEquals(installed, repo.load()[installed.modUri])
            false to "Shizuku lost"
        }

        vm.removeModUrisFromBundle(context, "selected", setOf(installed.modUri))
        joinMove()

        assertEquals("modified", modified.readText())
        assertEquals(mapOf(installed.modUri to installed), repo.load())
        assertTrue(vm.moveState.value is MoveState.Failed)
        assertTrue(repo.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        verify(exactly = 0) { engine.downloadBundle(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { engine.restoreBundle(any(), any(), any()) }
    }

    @Test fun unreadableRetainedModFailsRemovalBeforeRepackOrBookkeeping() = runTest(dispatcher) {
        stubConversionBoundaries()
        val keep = stubCdnRepack()
        every { context.contentResolver.openInputStream(keep.uri) } returns null
        val keptRecord = record("selected")
        val removedRecord = keptRecord.copy(modUri = "content://mods/remove-me")
        assertEquals(LedgerWrite.Written, repo.putAll(listOf(keptRecord, removedRecord)))
        val current = data(game, "selected", "both mods installed")

        vm.removeModUrisFromBundle(context, "selected", setOf(removedRecord.modUri))
        joinMove()

        assertTrue(vm.installJobs.value.single().status is JobStatus.Failed)
        assertEquals("both mods installed", current.readText())
        assertEquals(setOf(keptRecord.modUri, removedRecord.modUri), repo.load().keys)
        verify(exactly = 0) { engine.repackBundle(any(), any(), any(), any(), any()) }
        assertFalse(repo.journalFile().exists())
    }

    @Test fun bookkeepingFailureKeepsSourcesAndBlocksRetry() = runTest(dispatcher) {
        val failingRepo = spyk(repo)
        every { failingRepo.recordTargetOverwrites(any()) } returns
            LedgerWrite.Failed(OperationError(OperationErrorKind.IO, "disk full"))
        setField("installedModRepository", failingRepo)
        // T22：真正的提交走 installExecutor，它持有自己的一份仓储引用；
        // 只换 VM 的字段够不着它，必须把 executor 手里的也换成同一个故障仓储。
        InstallExecutor::class.java.getDeclaredField("repository").apply { isAccessible = true }.set(executor, failingRepo)
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertTrue("Pending bookkeeping must retain its source output", File(shared, "selected/hash/__data").isFile)
        assertTrue(repo.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        vm.moveFilesToGame()
        joinMove()
        assertEquals(1, copyCalls)
        assertTrue(repo.load().isEmpty())
    }

    @Test fun partialBatchRestoreNeverClearsUnrestoredLedgerRecords() = runTest(dispatcher) {
        assertTrue(repo.putAll(listOf(record("selected"), record("unrestored"))) is LedgerWrite.Written)
        jobs().value = listOf(job("selected", restore = true),
            job("unrestored", restore = true).copy(status = JobStatus.Failed("download failed", "failed")))
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals(setOf("content://mods/unrestored"), repo.load().keys)
    }

    @Test fun sourceChangedDuringCommitIsPreservedWhileFrozenBytesReachGame() = runTest(dispatcher) {
        beforeCopy = { File(shared, "selected/hash/__data").writeText("new user output") }
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertEquals("new user output", File(shared, "selected/hash/__data").readText())
        assertTrue((vm.moveState.value as MoveState.Success).message.contains("保留"))
    }

    @Test fun aLaterBundleCopyFailureRetainsTheEntirePendingBatch() = runTest(dispatcher) {
        jobs().value = listOf(job("selected"), job("second"))
        data(shared, "second", "second output")
        coEvery { access.installConvertedBundle(any(), "second") } returns (false to "Binder disconnected")
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertFalse(File(game, "second").exists())
        assertTrue(File(shared, "selected/hash/__data").exists())
        assertTrue(File(shared, "second/hash/__data").exists())
        assertTrue(repo.load().isEmpty())
        assertTrue(repo.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
    }

    /** A same-size tamper of a later target, after the first copy, must never reach the game. */
    @Test fun tamperingALaterStagedTargetStopsBeforeItsCopy() = runTest(dispatcher) {
        jobs().value = listOf(job("selected"), job("second"))
        data(shared, "second", "second output")
        coEvery { access.installConvertedBundle(any(), "selected") } coAnswers {
            copyCalls++
            File(firstArg<String>()).copyRecursively(File(game, "selected"), overwrite = true)
            val staged = File(File(firstArg<String>()).parentFile, "second/hash/__data")
            staged.writeText("SECOND OUTPUT")
            true to "copied"
        }
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertFalse(File(game, "second").exists())
        assertEquals(1, copyCalls)
        assertTrue(repo.load().isEmpty())
        assertTrue(repo.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
    }

    /** Hash work grows linearly with the batch: each target hashed a bounded number of times. */
    @Test fun commitHashesEachStagedTargetABoundedNumberOfTimes() = runTest(dispatcher) {
        val names = (1..6).map { "b$it" }
        jobs().value = names.map { job(it) }
        names.forEach { data(shared, it, "content-$it") }
        val digests = mutableMapOf<String, Int>()
        mockkObject(com.bd2toolsbox.core.storage.BoundStagingTree)
        every { com.bd2toolsbox.core.storage.BoundStagingTree.snapshot(any(), any()) } answers {
            val select = secondArg<(String) -> Boolean>()
            callOriginal().also { snap ->
                snap.files.keys.filter(select).forEach { path ->
                    val bundle = path.substringBefore('/')
                    digests[bundle] = (digests[bundle] ?: 0) + 1
                }
            }
        }
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals(names.toSet(), digests.keys)
        // manifest (1) + pre-submit whole check (1) + before/after its own copy (2) = 4 per target,
        // independent of batch size; the old per-target whole-tree check was n + 3 (= 9 here).
        assertTrue(digests.toString(), digests.values.all { it <= 4 })
    }

    @Test fun aConvertedBatchCannotMoveUnrelatedDownloadLeftovers() = runTest(dispatcher) {
        jobs().value = listOf(job("selected").copy(producesDownload = false))
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertTrue(game.listFiles()!!.isEmpty())
        assertEquals("approved", File(shared, "selected/hash/__data").readText())
        assertEquals(0, copyCalls)
    }

    /** The direct-install marker belongs to that batch only; it must not block a later repack batch. */
    @Test fun anEarlierConvertedBatchDoesNotBlockALaterRepackBatch() = runTest(dispatcher) {
        jobs().value = listOf(job("selected").copy(producesDownload = false))
        vm.moveFilesToGame()          // rejected for the direct batch
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        vm.closeInstallDialog()
        jobs().value = listOf(job("selected"))
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertEquals(1, copyCalls)
    }

    @Test fun statusRefreshFailureCannotUndoACommittedSuccess() = runTest(dispatcher) {
        every { engine.getBundleMeta(any(), any(), any()) } throws java.io.IOException("metadata unavailable")
        vm.moveFilesToGame()
        joinMove()
        assertEquals("approved", File(game, "selected/hash/__data").readText())
        assertEquals(1, repo.load().size)
        assertFalse(repo.journalFile().exists())
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
    }

    @Test fun cancellationKeepsIntentAndSourcesAndReleasesOwnedStaging() = runTest(dispatcher) {
        beforeCopy = { throw CancellationException("cancel at Binder boundary") }
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Failed)
        assertEquals("approved", File(shared, "selected/hash/__data").readText())
        assertTrue(repo.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        assertTrue(File(cache, "move_staging_owned").listFiles().orEmpty().isEmpty())
        assertNull(repo.beginRecovery())
        repo.releaseRecovery()
    }

    @Test fun moveFilesToGameHoldsShizukuConnectionAcrossCommitAndRefresh() = runTest(dispatcher) {
        val heldTokens = mutableSetOf<Any>()
        var heldDuringCopy = false
        var heldDuringRefresh = false
        every { ShizukuManager.acquireConnection() } answers {
            Any().also { heldTokens.add(it) }
        }
        every { ShizukuManager.releaseConnection(any()) } answers {
            heldTokens.remove(firstArg())
        }
        beforeCopy = {
            heldDuringCopy = heldTokens.isNotEmpty()
        }
        coEvery { ShizukuManager.listGameBundles() } coAnswers {
            heldDuringRefresh = heldTokens.isNotEmpty()
            null
        }
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value is MoveState.Success)
        assertTrue("提交期间必须持有 ShizukuManager 连接占用", heldDuringCopy)
        assertTrue("提交后刷新状态期间仍须持有 ShizukuManager 连接占用", heldDuringRefresh)
        assertTrue("moveFilesToGame 结束后必须释放连接占用", heldTokens.isEmpty())
    }

    @Test fun reconciliationCleansUpObservationDirAndClearsPendingRecoveryState() = runTest(dispatcher) {
        plantPendingRecovery()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } coAnswers {
            val destination = File(thirdArg<String>())
            requireNotNull(destination.parentFile).mkdirs()
            destination.writeText("approved")
            true
        }
        vm.reconcilePendingInstalls()
        joinMove()
        assertEquals(
            OperationJournalStore.RecoveryVerdict.Consistent,
            vm.recoveryVerdict.value
        )
        assertTrue(vm.recoveryDispositions.value.isEmpty())
        assertTrue(cache.listFiles().orEmpty().none { it.name.startsWith("recovery-obs-") })
    }

    @Test fun reconciliationSettlesConfirmedUntouchedTargetsWithoutRequiringManualDiscard() = runTest(dispatcher) {
        plantPendingRecovery()
        field<MutableStateFlow<String?>>("_ledgerResetNotice").value = "旧提示"
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } coAnswers {
            val destination = File(thirdArg<String>())
            requireNotNull(destination.parentFile).mkdirs()
            destination.writeText("unmatched bytes")
            true
        }
        vm.reconcilePendingInstalls()
        joinMove()
        assertFalse(repo.journalFile().exists())
        assertTrue(repo.load().isEmpty())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertTrue(vm.recoveryDispositions.value.isEmpty())
        assertNull(repo.checkSubmitAllowed())
        assertTrue(vm.ledgerResetNotice.value.orEmpty().contains("其中 1 个目标未写入游戏目录"))
    }

    @Test fun reconcileClearsPendingJournalWhenTargetConfirmedAbsentInGameDirectory() = runTest(dispatcher) {
        plantPendingRecovery()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns false
        every { ShizukuManager.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns emptyMap()

        vm.reconcilePendingInstalls()
        joinMove()

        assertFalse(repo.journalFile().exists())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertTrue(vm.recoveryDispositions.value.isEmpty())
        assertNull(repo.checkSubmitAllowed())
        assertTrue(repo.load().isEmpty())
        assertTrue(vm.ledgerResetNotice.value.orEmpty().contains("其中 1 个目标未写入游戏目录"))
        coVerify(exactly = 1) { ShizukuManager.statGameBundles(listOf("selected")) }
    }

    @Test fun reconciliationSettlesWhenTheExpectedHashDirectoryIsAbsent() = runTest(dispatcher) {
        plantPendingRecovery()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns false
        every { ShizukuManager.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns mapOf("selected" to ("other-hash" to 8L))

        vm.reconcilePendingInstalls()
        joinMove()

        assertFalse(repo.journalFile().exists())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertNull(repo.checkSubmitAllowed())
    }

    @Test fun reconciliationPreservesUnreadableJournalUntilTheUserExplicitlyDiscardsIt() = runTest(dispatcher) {
        plantPendingRecovery()
        val before = repo.journalFile().readBytes()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns false
        every { ShizukuManager.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns null

        vm.reconcilePendingInstalls()
        joinMove()

        assertTrue(repo.journalFile().exists())
        assertArrayEquals(before, repo.journalFile().readBytes())
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        assertNotNull(repo.checkSubmitAllowed())
        assertTrue(vm.ledgerResetNotice.value.orEmpty().contains("已保留操作日志"))

        val checkNotice = vm.ledgerResetNotice.value
        vm.discardPendingRecovery()
        val discardNotice = vm.ledgerResetNotice.first { it != checkNotice }
        assertFalse(repo.journalFile().exists())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertTrue(vm.recoveryDispositions.value.isEmpty())
        assertNull(repo.checkSubmitAllowed())
        assertTrue(discardNotice.orEmpty().contains("已清除"))
    }

    @Test fun disconnectedRecoveryCannotConfirmAbsenceOrDiscardTheJournal() = runTest(dispatcher) {
        plantPendingRecovery()
        val before = repo.journalFile().readBytes()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns false
        every { ShizukuManager.isAvailable() } returns false

        vm.reconcilePendingInstalls()
        joinMove()

        assertArrayEquals(before, repo.journalFile().readBytes())
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        coVerify(exactly = 0) { ShizukuManager.statGameBundles(any()) }
    }

    @Test fun successfulCopyWithoutReadableLocalFileKeepsTheJournal() = runTest(dispatcher) {
        plantPendingRecovery()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns true

        vm.reconcilePendingInstalls()
        joinMove()

        assertTrue(repo.journalFile().exists())
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
    }

    private fun prepareTwoMoveTargets() {
        jobs().value = listOf(job("selected"), job("second"))
        data(shared, "second", "second output")
    }

    @Test fun recoveryKeepsMatchedLedgerWritesWhenTheRemainingTargetIsConfirmedAbsent() = runTest(dispatcher) {
        prepareTwoMoveTargets()
        coEvery { access.installConvertedBundle(any(), "second") } returns (false to "Cannot create directory")
        vm.moveFilesToGame()
        joinMove()
        coEvery { ShizukuManager.copyGameDataForRecovery("selected", "hash", any()) } answers {
            File(game, "selected/hash/__data").copyTo(File(thirdArg<String>()), overwrite = true)
            true
        }
        coEvery { ShizukuManager.copyGameDataForRecovery("second", "hash", any()) } returns false
        every { ShizukuManager.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("second")) } returns emptyMap()

        vm.reconcilePendingInstalls()
        joinMove()

        assertEquals(setOf("content://mods/selected"), repo.load().keys)
        assertFalse(repo.journalFile().exists())
        assertEquals(OperationJournalStore.RecoveryVerdict.Consistent, vm.recoveryVerdict.value)
        assertNull(repo.checkSubmitAllowed())
    }

    @Test fun oneUnreadableTargetPreventsDiscardEvenWhenAnotherIsConfirmedAbsent() = runTest(dispatcher) {
        prepareTwoMoveTargets()
        coEvery { access.installConvertedBundle(any(), "second") } returns (false to "Cannot create directory")
        vm.moveFilesToGame()
        joinMove()
        val before = repo.journalFile().readBytes()
        coEvery { ShizukuManager.copyGameDataForRecovery(any(), any(), any()) } returns false
        every { ShizukuManager.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns emptyMap()
        coEvery { ShizukuManager.statGameBundles(listOf("second")) } returns mapOf("second" to ("hash" to 8L))

        vm.reconcilePendingInstalls()
        joinMove()

        assertArrayEquals(before, repo.journalFile().readBytes())
        assertTrue(vm.recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation)
        assertNotNull(repo.checkSubmitAllowed())
    }

    @Test fun finishedInstallJobsDoNotBlockPurgeAndBlockedPreviewPurgeDoesNotFakeZeroDeleteFailure() = runTest(dispatcher) {
        // 已完成的 job 不应阻塞备份/预览缓存清理
        jobs().value = listOf(job("selected"))
        assertNull("已完成的 job 不应被当成进行中任务阻塞备份清理", vm.backupPurgeBlocker())
        assertNull("已完成的 job 不应被当成进行中任务阻塞预览缓存清理", vm.previewCacheBlocker())

        // 进行中的 job 阻塞清理时，只弹提示，不往 previewPurgeResult 写伪造的 "0 项未删除"
        jobs().value = listOf(job("selected").copy(status = JobStatus.Installing("处理中")))
        assertNotNull(vm.previewCacheBlocker())
        vm.clearPreviewCache()
        assertNull("被活跃任务拦截时不得污染 previewPurgeResult", vm.previewPurgeResult.value)
        assertNotNull("被活跃任务拦截时应通知原因", vm.ledgerResetNotice.value)
    }
}
