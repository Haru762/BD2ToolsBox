package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.PcExclusiveCatalogResult
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.core.model.pcExclusiveUriFor
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.core.storage.Digester
import com.bd2toolsbox.core.storage.JvmTestStagingIdentity
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.StagingDirectoryLease
import com.bd2toolsbox.core.storage.StreamingDigest
import com.bd2toolsbox.data.model.BundleCleanState
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.InstalledModRecord
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.data.model.RepackJob
import com.bd2toolsbox.data.model.ResolutionState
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
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PcExclusiveInstallWiringTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val backupDigests = AtomicInteger()
    private lateinit var scope: CoroutineScope
    private lateinit var vm: MainViewModel
    private lateinit var repo: InstalledModRepository
    private lateinit var context: Context
    private lateinit var access: GameFileAccess
    private lateinit var engine: com.bd2toolsbox.core.engine.ModEngine
    private lateinit var shared: File
    private lateinit var game: File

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
        val cache = temp.newFolder("external-cache")
        val files = temp.newFolder("files")
        every { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) } returns downloads

        context = mockk(relaxed = true)
        every { context.filesDir } returns files
        every { context.externalCacheDir } returns cache
        every { context.getExternalFilesDir(null) } returns temp.newFolder("external-files")
        every { context.applicationContext } returns context

        repo = InstalledModRepository(context)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
        val character = CharacterRepository(context)
        engine = mockk(relaxed = true)
        every { engine.getBundleMeta(any(), any(), any()) } returns null

        access = mockk()
        every { access.acquire() } returns Any()
        every { access.release(any()) } just Runs
        coEvery { access.installConvertedBundle(any(), any()) } coAnswers {
            File(firstArg<String>()).copyRecursively(File(game, secondArg<String>()), overwrite = true)
            true to "copied"
        }

        val executor = InstallExecutor(repo, access)
        val uninstallExecutor = UninstallExecutor(repo)
        val sha256 = StreamingDigest.sha256()
        vm = MainViewModel(
            SavedStateHandle(),
            context,
            character,
            ModRepository(context, character),
            repo,
            BundleBackupRepository(context, Digester { file ->
                backupDigests.incrementAndGet()
                sha256.digest(file)
            }),
            PreviewCacheRepository(context),
            engine,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            DirectMoveCommitHost(executor),
            uninstallExecutor,
            DirectScanRunHost(mockk(relaxed = true)),
            mockk(relaxed = true),
            mockk(relaxed = true),
        )
        setField("installScope", scope)

        mockkObject(StagingDirectoryLease.Companion)
        every { StagingDirectoryLease.NIO_FILE_KEY } returns JvmTestStagingIdentity
        mockkObject(ShizukuManager)
        every { ShizukuManager.acquireConnection() } returns Any()
        every { ShizukuManager.releaseConnection(any()) } just Runs
        every { ShizukuManager.isRunning() } returns true
        coEvery { ShizukuManager.listGameBundles() } returns null
        coEvery { ShizukuManager.canWriteGameBundleTarget(any(), any()) } returns true
        mockkObject(GameFileAccess.Companion)
        every { GameFileAccess.get() } returns access
        every { access.isAvailable() } returns false
    }

    @After fun cleanup() {
        scope.cancel()
        vm.viewModelScope.cancel()
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun setField(name: String, value: Any?) {
        MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(name: String): T = MainViewModel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(vm) as T

    private fun jobs() = field<MutableStateFlow<List<InstallJob>>>("_installJobs")

    private fun stageData(bundle: String, content: String) =
        File(shared, "$bundle/hash/__data").apply { parentFile!!.mkdirs(); writeText(content) }

    private suspend fun joinMove() {
        scope.coroutineContext[Job]!!.children.toList().joinAll()
    }

    @Test
    fun pcExclusiveCommitWritesDedicatedLedgerAndRestoresWithoutTouchingUserMods() = runTest(dispatcher) {
        // 1. Pre-existing user mod installed on another bundle ("user_bundle")
        assertTrue(
            repo.put(
                InstalledModRecord(
                    modUri = "content://mods/user_bundle",
                    modName = "User Custom Mod",
                    familyKey = "char000101",
                    snapshotTargetHash = "user_bundle",
                    quality = "HD",
                    usedAstc = true,
                    installedAt = 100L,
                )
            ) is LedgerWrite.Written
        )

        // 2. Stage and commit a PC-exclusive bundle ("pc_bundle")
        stageData("pc_bundle", "PC_V3_CONTENT")
        jobs().value = listOf(
            InstallJob(
                job = RepackJob("pc_bundle", emptyList()),
                status = JobStatus.Finished("pc_bundle/hash/__data"),
                pcExclusive = true,
                pcExclusiveLabel = "[PC独占] 神圣悠丝缇亚 · 纯白圣诞",
            )
        )
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value.toString(), vm.moveState.value is MoveState.Success)
        assertEquals("PC_V3_CONTENT", File(game, "pc_bundle/hash/__data").readText())
        assertEquals(
            setOf("content://mods/user_bundle", pcExclusiveUriFor("pc_bundle")),
            repo.load().keys,
        )

        // 3. Uninstalled user mod targeting "pc_bundle" stays NOT_INSTALLED rather than MODIFIED_BY_OTHER
        setField("bundleCleanStates", mapOf("pc_bundle" to BundleCleanState.MODIFIED))
        val uninstalledUri = mockk<Uri>()
        every { uninstalledUri.toString() } returns "content://mods/uninstalled_same_bundle"
        val sampleMod = ModInfo(
            name = "Uninstalled Mod",
            character = "Sacred Justia",
            costume = "Pure Santa",
            type = "idle",
            isEnabled = false,
            uri = uninstalledUri,
            targetHashedName = "pc_bundle",
            isDirectory = true,
            resolutionState = ResolutionState.KNOWN,
        )
        val applyMethod = MainViewModel::class.java.getDeclaredMethod("applyInstallState", List::class.java)
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val evaluated = applyMethod.invoke(vm, listOf(sampleMod)) as List<ModInfo>
        assertEquals(ModInstallState.NOT_INSTALLED, evaluated.single().installState)

        // 4. Targeted restore of PC-exclusive bundle removes only pc_exclusive:// record, keeping user_bundle
        stageData("pc_bundle", "RESTORED_PRISTINE")
        jobs().value = listOf(
            InstallJob(
                job = RepackJob("pc_bundle", emptyList()),
                status = JobStatus.Finished("pc_bundle/hash/__data"),
            )
        )
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value is MoveState.Success)
        assertEquals("RESTORED_PRISTINE", File(game, "pc_bundle/hash/__data").readText())
        assertEquals(setOf("content://mods/user_bundle"), repo.load().keys)
    }

    @Test
    fun installingUserModOverPcExclusiveBundleSupersedesPcExclusiveLedgerEntry() = runTest(dispatcher) {
        assertTrue(
            repo.put(
                InstalledModRecord(
                    modUri = pcExclusiveUriFor("shared_bundle"),
                    modName = "[PC独占] 杰尼斯",
                    familyKey = pcExclusiveUriFor("shared_bundle"),
                    snapshotTargetHash = "shared_bundle",
                    quality = "HD",
                    usedAstc = true,
                    installedAt = 100L,
                )
            ) is LedgerWrite.Written
        )

        val userUri = mockk<Uri>()
        every { userUri.toString() } returns "content://mods/custom_zenith"
        val userMod = ModInfo(
            name = "Custom Zenith",
            character = "Zenith",
            costume = "Stranger Bunny",
            type = "idle",
            isEnabled = true,
            uri = userUri,
            targetHashedName = "shared_bundle",
            isDirectory = true,
            resolutionState = ResolutionState.KNOWN,
            resolvedFamilyKey = "char061492",
        )
        stageData("shared_bundle", "CUSTOM_ZENITH_DATA")
        jobs().value = listOf(
            InstallJob(
                job = RepackJob("shared_bundle", listOf(userMod)),
                status = JobStatus.Finished("shared_bundle/hash/__data"),
            )
        )
        vm.moveFilesToGame()
        joinMove()
        assertTrue(vm.moveState.value is MoveState.Success)
        assertEquals(setOf("content://mods/custom_zenith"), repo.load().keys)
    }

    @Test
    fun externallyModifiedBundleIsSkippedByDefaultEvenWithoutLedgerRecords() = runTest(dispatcher, timeout = 20.seconds) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { access.isAvailable() } returns true
        val raw = PcExclusiveTarget("external", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v1", false, listOf(raw)))
        coEvery { ShizukuManager.statGameBundles(listOf("external")) } returns mapOf("external" to ("hash" to 42L))

        val fullScan = field<Mutex>("bundleCleanScan")
        fullScan.lock()
        val ready = try {
            vm.openPcExclusiveDialog()
            awaitPcExclusiveReady()
        } finally {
            fullScan.unlock()
        }
        assertTrue(repo.load().isEmpty())
        assertEquals(listOf("external"), ready.conflictingTargets.map { it.bundleName })
        assertTrue(ready.effectiveTargets.isEmpty())
        assertEquals(0L, ready.estimatedDownloadBytes)
        coVerify(exactly = 1) { ShizukuManager.statGameBundles(listOf("external")) }
        coVerify(exactly = 0) { ShizukuManager.listGameBundles() }
    }

    @Test
    fun diskCatalogPublishesReadyWithoutLoadingWhileLiveFetchIsBlocked() = runTest(dispatcher, timeout = 20.seconds) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { ShizukuManager.isRunning() } returns false
        val cachedVersion = "20261202213730"
        val liveVersion = "20261203213730"
        val trusted = "0123456789abcdef0123456789abcdef"
        val legacy = "1123456789abcdef0123456789abcdef"
        val hash = "fedcba9876543210fedcba9876543210"
        val size = 4L * 1024 * 1024
        val writer = BundleBackupRepository(context)
        val source = temp.newFile("large-original")
        RandomAccessFile(source, "rw").use { it.setLength(size) }
        val provenance = BackupProvenance(BaselineSource.CATALOG_DOWNLOAD, catalogSize = size, quality = "HD")
        assertTrue(writer.saveBackup(trusted, hash, source, provenance))
        // An unchanged size makes this still eligible for estimation, but not actual byte-verified reuse.
        RandomAccessFile(writer.backupFile(trusted, hash), "rw").use { it.writeByte(1) }
        assertFalse(writer.hasVerifiedBackup(trusted, hash, forRestore = false))
        source.copyTo(writer.backupFile(legacy, hash))

        File(context.filesDir, "pc_exclusive_targets_HD_$cachedVersion.json").writeText(
            """
            {"schemaVersion":1,"targetsMap":{"items":[
                {"bundleName":"$trusted","bundleHash":"$hash","sizeBytes":$size,
                 "category":"gacha","fileId":"gacha","assetHint":"gacha_v3.png"},
                {"bundleName":"$legacy","bundleHash":"$hash","sizeBytes":$size,
                 "category":"gacha","fileId":"gacha","assetHint":"gacha_v3.png"}
            ]}}
            """.trimIndent()
        )
        val liveFetchStarted = CompletableDeferred<Unit>()
        val releaseLiveFetch = CountDownLatch(1)
        val liveTarget = PcExclusiveTarget(legacy, hash, 120L, PcExclusiveCategory.GACHA, "gacha", "gacha_v3.png")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } answers {
            liveFetchStarted.complete(Unit)
            check(releaseLiveFetch.await(15, TimeUnit.SECONDS)) { "Test did not release the live catalog fetch" }
            true to PcExclusiveCatalogResult(liveVersion, false, listOf(liveTarget))
        }
        val sawLoading = AtomicBoolean()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.pcExclusiveState.collect { if (it is PcExclusivePlanState.Loading) sawLoading.set(true) }
        }

        try {
            vm.openPcExclusiveDialog()
            assertFalse(vm.pcExclusiveState.value is PcExclusivePlanState.Loading)
            val cached = awaitPcExclusiveReady()
            liveFetchStarted.await()
            assertEquals(cachedVersion, cached.version)
            assertEquals(listOf(trusted), cached.targets.filter { it.isLocallyCached }.map { it.bundleName })
            assertEquals(1, cached.locallyCachedCount)
            assertEquals(size, cached.estimatedDownloadBytes)
            assertEquals("Opening the plan must not digest multi-MB backups", 0, backupDigests.get())
            assertEquals(cached, vm.pcExclusiveState.value)
            assertFalse("A valid disk catalog must not show Loading", sawLoading.get())

            vm.dismissPcExclusiveDialog()
            assertEquals(PcExclusivePlanState.Hidden, vm.pcExclusiveState.value)
            vm.openPcExclusiveDialog()
            assertEquals(cached, awaitPcExclusiveReady())
            vm.setPcExclusiveIncludeCensorCloud(false)
        } finally {
            releaseLiveFetch.countDown()
        }

        val refreshed = awaitPcExclusiveReady { it.version == liveVersion }
        assertEquals(120L, refreshed.estimatedDownloadBytes)
        assertFalse(refreshed.includeCensorCloud)
        assertFalse("Live revalidation must not show Loading", sawLoading.get())
        verify(exactly = 1) { engine.listPcExclusiveTargets(any(), "HD", true, any()) }
        verify(exactly = 0) { engine.getBundleMeta(any(), any(), any()) }
    }

    @Test
    fun cleanReopenReusesCatalogAndReflectsInstalledAndRemovedLedgerRecords() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        val target = PcExclusiveTarget("pc_bundle", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v1", false, listOf(target)))
        coEvery { ShizukuManager.listGameBundles() } returns mapOf(target.bundleName to ("hash" to 42L))

        vm.openPcExclusiveDialog()
        val initial = awaitPcExclusiveReady { it.conflictingTargets.isNotEmpty() }
        assertFalse(initial.targets.single().isInstalled)
        assertTrue(initial.targets.single().conflictingModNames.isNotEmpty())
        vm.setPcExclusiveIncludeCensorCloud(false)
        vm.setPcExclusiveSkipModdedBundles(false)
        vm.dismissPcExclusiveDialog()

        val uri = pcExclusiveUriFor(target.bundleName)
        assertEquals(LedgerWrite.Written, repo.put(
            InstalledModRecord(uri, "PC", uri, target.bundleName, "HD", true, 1L)
        ))
        vm.openPcExclusiveDialog()
        assertFalse(vm.pcExclusiveState.value is PcExclusivePlanState.Loading)
        val installed = awaitPcExclusiveReady { target.bundleName in it.activeInstalledBundles }
        assertTrue(installed.targets.single().isInstalled)
        assertTrue(installed.targets.single().conflictingModNames.isEmpty())
        assertEquals(setOf(target.bundleName), installed.activeInstalledBundles)
        assertEquals(1, vm.pcExclusiveActiveCount.value)
        assertFalse(installed.includeCensorCloud)
        assertFalse(installed.skipModdedBundles)
        vm.dismissPcExclusiveDialog()

        assertEquals(LedgerWrite.Written, repo.remove(uri))
        vm.setSelectedQuality("FHD")
        vm.openPcExclusiveDialog()
        assertFalse(vm.pcExclusiveState.value is PcExclusivePlanState.Loading)
        val restored = awaitPcExclusiveReady()
        assertFalse(restored.targets.single().isInstalled)
        assertTrue(restored.activeInstalledBundles.isEmpty())
        assertEquals(0, vm.pcExclusiveActiveCount.value)
        verify(exactly = 1) { engine.listPcExclusiveTargets(any(), "HD", true, any()) }
        verify(exactly = 0) { engine.getBundleMeta(any(), any(), any()) }
        coVerify(exactly = 1) { ShizukuManager.listGameBundles() }
    }

    @Test
    fun restoreProductSizeCollisionOnlyLooksPristineWithoutAnInstalledRecord() = runTest(dispatcher) {
        val target = PcExclusiveTarget(
            "cutscene_bundle", "hash", 302_265L, PcExclusiveCategory.CUTSCENE, "char003502", "Char003502_Skill_v3.playable",
        )
        val name = target.bundleName
        val hash = target.bundleHash
        val restored = temp.newFile("restore-product")
        RandomAccessFile(restored, "rw").use { it.setLength(306_210L) }
        val backups = BundleBackupRepository(context)
        val provenance = BackupProvenance(
            BaselineSource.RESTORE_PRODUCT,
            catalogSize = target.sizeBytes,
            anchoredInputSize = target.sizeBytes,
        )
        assertTrue(backups.saveBackup(name, hash, restored, provenance))
        assertEquals(306_210L, backups.byteAnchoredBaseline(name, hash)?.size)

        val uri = pcExclusiveUriFor(name)
        assertEquals(LedgerWrite.Written, repo.put(InstalledModRecord(uri, "PC", uri, name, "HD", true, 1L)))
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, listOf(target)))
        every { access.isAvailable() } returns true
        val collision = mapOf(name to (hash to restored.length()))
        coEvery { ShizukuManager.statGameBundles(listOf(name)) } returns collision
        coEvery { ShizukuManager.listGameBundles() } returns collision
        every { engine.getBundleMeta(any(), "HD", any()) } returns (mapOf(name to (target.sizeBytes to hash)) to false)

        vm.openPcExclusiveDialog()
        assertEquals(setOf(name), awaitPcExclusiveReady().activeInstalledBundles)
        assertEquals(1, vm.pcExclusiveActiveCount.value)
        vm.dismissPcExclusiveDialog()
        assertEquals(listOf(name), scanModifiedBundles())

        coEvery { ShizukuManager.listGameBundles() } returns mapOf(name to (hash to target.sizeBytes))
        assertTrue("A reset to catalog size is pristine even with a ledger record", scanModifiedBundles().isEmpty())

        assertEquals(LedgerWrite.Written, repo.remove(uri))
        coEvery { ShizukuManager.listGameBundles() } returns collision
        assertTrue(scanModifiedBundles().isEmpty())
        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()
        assertEquals(0, vm.pcExclusiveActiveCount.value)
        assertTrue(ready.conflictingTargets.isEmpty())
        assertEquals(BundleCleanState.PRISTINE, field<Map<String, BundleCleanState>>("bundleCleanStates")[name])
        coVerify(exactly = 1) { ShizukuManager.statGameBundles(listOf(name)) }
    }

    @Test
    fun firstPcExclusiveRunAnchorsAndReusesRestoreBackupWithoutFullMetadata() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        mockkObject(InstallService.Companion)
        every { InstallService.start(context, 1) } returns true
        every { InstallService.update(context, any(), any(), any()) } just Runs
        every { InstallService.stop(context) } just Runs
        every { ShizukuManager.isAvailable() } returns false
        val cache = temp.newFolder("cache")
        every { context.cacheDir } returns cache
        val cdn = File(temp.newFolder("cdn"), "pc_bundle/hash/__data").apply {
            parentFile!!.mkdirs()
            writeText("original")
        }
        val target = PcExclusiveTarget("pc_bundle", "hash", cdn.length(), PcExclusiveCategory.GACHA, "id", "asset")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v1", false, listOf(target)))
        every { engine.downloadBundle("pc_bundle", "HD", any(), any(), any()) } returns (true to cdn.absolutePath)
        every { engine.restoreBundle(cdn.absolutePath, any(), any()) } answers {
            File(secondArg<String>()).writeText("restored original")
            true to "restored"
        }
        every { engine.applyPcExclusiveBundle(any(), any(), any()) } returns (true to "NOOP")

        vm.openTaskCenter()
        vm.openPcExclusiveDialog()
        awaitPcExclusiveReady()
        vm.startInstallPcExclusive(context)
        joinMove()
        val backups = BundleBackupRepository(context)
        assertTrue(backups.hasVerifiedBackup(target.bundleName, target.bundleHash, forRestore = false))

        vm.openPcExclusiveDialog()
        awaitPcExclusiveReady()
        vm.startInstallPcExclusive(context)
        joinMove()
        verify(exactly = 1) { engine.downloadBundle("pc_bundle", "HD", any(), any(), any()) }
        verify(exactly = 1) { engine.applyPcExclusiveBundle(File(cache, "pc_bundle/hash/__data").absolutePath, any(), any()) }
    }

    @Test
    fun dirtyReopenRelistsGameBundlesWithoutRefetchingCatalogOrMetadata() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { ShizukuManager.isAvailable() } returns true
        val target = PcExclusiveTarget("pc_bundle", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v1", false, listOf(target)))
        coEvery { ShizukuManager.listGameBundles() } returns mapOf(target.bundleName to ("hash" to 100L))

        vm.openPcExclusiveDialog()
        assertEquals(listOf(target.bundleName), awaitPcExclusiveReady().effectiveTargets.map { it.bundleName })
        vm.dismissPcExclusiveDialog()
        coEvery { ShizukuManager.listGameBundles() } returns mapOf(target.bundleName to ("hash" to 42L))
        assertTrue(vm.recheckShizuku())
        vm.openPcExclusiveDialog()
        val modified = awaitPcExclusiveReady { it.conflictingTargets.isNotEmpty() }
        assertEquals(listOf(target.bundleName), modified.conflictingTargets.map { it.bundleName })
        assertTrue(modified.effectiveTargets.isEmpty())
        verify(exactly = 1) { engine.listPcExclusiveTargets(any(), "HD", true, any()) }
        verify(exactly = 0) { engine.getBundleMeta(any(), any(), any()) }
        coVerify(exactly = 2) { ShizukuManager.listGameBundles() }
    }

    @Test
    fun offlineReopenSettlesUntilShizukuReturnsAndForcedRefreshRetainsLastGoodCatalog() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { ShizukuManager.isRunning() } returns false
        val target = PcExclusiveTarget("pc_bundle", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v1", false, listOf(target)))
        every { engine.listPcExclusiveTargets(any(), "HD", true, onProgress = any(), forceRefresh = true) } returns
            (true to PcExclusiveCatalogResult("offline", true, listOf(target)))

        vm.openPcExclusiveDialog()
        assertEquals("v1", awaitPcExclusiveReady().version)
        vm.dismissPcExclusiveDialog()
        vm.refreshPcExclusiveDialog()
        assertTrue(awaitPcExclusiveReady { it.degraded }.degraded)
        vm.dismissPcExclusiveDialog()

        vm.openPcExclusiveDialog()
        assertFalse(vm.pcExclusiveState.value is PcExclusivePlanState.Loading)
        assertEquals("v1", awaitPcExclusiveReady().version)
        vm.dismissPcExclusiveDialog()

        every { ShizukuManager.isRunning() } returns true
        coEvery { ShizukuManager.listGameBundles() } returns mapOf(target.bundleName to ("hash" to 42L))
        vm.openPcExclusiveDialog()
        val recovered = awaitPcExclusiveReady { it.conflictingTargets.isNotEmpty() }
        assertEquals(listOf(target.bundleName), recovered.conflictingTargets.map { it.bundleName })
        verify(exactly = 1) { engine.listPcExclusiveTargets(any(), "HD", true, any()) }
        verify(exactly = 1) { engine.listPcExclusiveTargets(any(), "HD", true, onProgress = any(), forceRefresh = true) }
        verify(exactly = 0) { engine.getBundleMeta(any(), any(), any()) }
        coVerify(exactly = 1) { ShizukuManager.listGameBundles() }
    }

    private suspend fun awaitPcExclusiveReady(
        predicate: (PcExclusivePlanState.Ready) -> Boolean = { true },
    ): PcExclusivePlanState.Ready {
        val state = vm.pcExclusiveState.first {
            it is PcExclusivePlanState.Failed || (it is PcExclusivePlanState.Ready && predicate(it))
        }
        if (state is PcExclusivePlanState.Failed) throw AssertionError(state.error)
        return state as PcExclusivePlanState.Ready
    }

    private suspend fun scanModifiedBundles(): List<String> {
        vm.dismissUninstallPlan()
        vm.prepareUninstallAll()
        val plan = vm.uninstallPlan.filterNotNull().first()
        assertNull(plan.failure)
        return plan.bundles
    }

    @Test fun nonRootPlanSkipsMissingBundlesAndHashDirectoriesButKeepsDownloadedTargets() = runTest(dispatcher) {
        val names = listOf("downloaded", "missing", "wrong-hash", "parallel-hash")
        val targets = names.map { PcExclusiveTarget(it, "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset") }
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, targets))
        every { access.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(names) } returns mapOf(
            "downloaded" to ("hash" to 100L), "wrong-hash" to ("old" to 100L),
            "parallel-hash" to ("other-hash" to 100L),
        )
        coEvery { ShizukuManager.canWriteGameBundleTarget(any(), any()) } returns false
        coEvery { ShizukuManager.canWriteGameBundleTarget("parallel-hash", "hash") } returns true

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()

        assertEquals(listOf("downloaded", "parallel-hash"), ready.effectiveTargets.map { it.bundleName })
        assertEquals(listOf("missing", "wrong-hash"), ready.missingInGameTargets.map { it.bundleName })
        assertEquals(200L, ready.estimatedDownloadBytes)
        coVerify(exactly = 1) { ShizukuManager.canWriteGameBundleTarget("parallel-hash", "hash") }
        vm.dismissPcExclusiveDialog()
        coEvery { ShizukuManager.canWriteGameBundleTarget("__bd2_probe_nonexistent__", "__probe__") } returns true
        vm.openPcExclusiveDialog()
        val rootPlan = awaitPcExclusiveReady()
        assertEquals(names, rootPlan.effectiveTargets.map { it.bundleName })
        assertTrue(rootPlan.missingInGameTargets.isEmpty())
    }

    @Test fun failedGameListingDoesNotClassifyTargetsAsUndownloaded() = runTest(dispatcher) {
        val target = PcExclusiveTarget("selected", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, listOf(target)))
        every { access.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns null

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()

        assertEquals(listOf("selected"), ready.effectiveTargets.map { it.bundleName })
        assertTrue(ready.missingInGameTargets.isEmpty())
        coVerify(exactly = 0) { ShizukuManager.canWriteGameBundleTarget(any(), any()) }
    }

    @Test fun emptyGameListingSkipsAllTargetsWhenMissingDirectoriesCannotBeCreated() = runTest(dispatcher) {
        val target = PcExclusiveTarget("selected", "hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, listOf(target)))
        every { access.isAvailable() } returns true
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns emptyMap()
        coEvery { ShizukuManager.canWriteGameBundleTarget(any(), any()) } returns false

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()

        assertTrue(ready.effectiveTargets.isEmpty())
        assertEquals(listOf("selected"), ready.missingInGameTargets.map { it.bundleName })
    }

    @Test fun pcExclusivePlanAutomaticallySwitchesToTheQualityMatchingGameHashes() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { access.isAvailable() } returns true
        val target = PcExclusiveTarget("selected", "hd-hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, listOf(target)))
        File(context.filesDir, "pc_exclusive_targets_SD_v2.json").writeText(
            """{"schemaVersion":1,"targetsMap":{"items":[
                {"bundleName":"selected","bundleHash":"sd-hash","sizeBytes":100,
                 "category":"gacha","fileId":"id","assetHint":"asset"}
            ]}}""".trimIndent()
        )
        every { engine.listPcExclusiveTargets(any(), "SD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v2", false, listOf(target.copy(bundleHash = "sd-hash"))))
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns mapOf("selected" to ("sd-hash" to 100L))
        coEvery { ShizukuManager.canWriteGameBundleTarget(any(), any()) } returns false

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()

        assertEquals("SD", vm.selectedQuality.value)
        assertEquals("v2", ready.version)
        assertEquals(listOf("sd-hash"), ready.effectiveTargets.map { it.bundleHash })
        assertTrue(ready.missingInGameTargets.isEmpty())
        coVerify(exactly = 2) { ShizukuManager.statGameBundles(listOf("selected")) }
    }

    @Test fun pcExclusivePlanPrefersPristineSdBundlesOverMoreModifiedHdHashes() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { access.isAvailable() } returns true
        val hd = List(30) { index ->
            PcExclusiveTarget("bundle-$index", "hd-$index", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        }
        val sd = hd.mapIndexed { index, target ->
            if (index < 13) target else target.copy(bundleHash = "sd-$index", sizeBytes = 80L)
        }
        setField("cachedPcExclusiveCatalog", "HD" to PcExclusiveCatalogResult("v1", false, hd))
        val sdItems = sd.joinToString(",") {
            """{"bundleName":"${it.bundleName}","bundleHash":"${it.bundleHash}","sizeBytes":${it.sizeBytes},
                "category":"gacha","fileId":"${it.fileId}","assetHint":"${it.assetHint}"}"""
        }
        File(context.filesDir, "pc_exclusive_targets_SD_v2.json").writeText(
            """{"schemaVersion":1,"targetsMap":{"items":[$sdItems]}}"""
        )
        every { engine.listPcExclusiveTargets(any(), "SD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v2", false, sd))

        // Root left 10 modified HD versions alongside 13 shared and 7 pristine SD bundles.
        val names = hd.map { it.bundleName }
        val local = names.withIndex().associate { (index, name) ->
            name to when (index) {
                in 0..12 -> hd[index].bundleHash to hd[index].sizeBytes
                in 13..22 -> hd[index].bundleHash to 150L
                else -> sd[index].bundleHash to sd[index].sizeBytes
            }
        }
        coEvery { ShizukuManager.statGameBundles(names) } returns local

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()
        assertEquals("SD", vm.selectedQuality.value)
        assertEquals(sd.map { it.bundleHash }, ready.targets.map { it.bundleHash })
        coVerify(exactly = 2) { ShizukuManager.statGameBundles(names) }
    }

    @Test fun cleanScanDetectsSdWhenEightyPercentOfHashesAreShared() = runTest(dispatcher) {
        val names = List(10) { "bundle-$it" }
        val hdMeta = names.associateWith { 100L to "hd-$it" }
        val sdMeta = hdMeta + names.takeLast(2).associateWith { 80L to "sd-$it" }
        every { engine.getBundleMeta(any(), "HD", any()) } returns (hdMeta to false)
        every { engine.getBundleMeta(any(), "SD", any()) } returns (sdMeta to false)
        coEvery { ShizukuManager.listGameBundles() } returns sdMeta.mapValues { (_, entry) -> entry.second to entry.first }

        assertEquals("HD", vm.selectedQuality.value)
        assertTrue(scanModifiedBundles().isEmpty())
        assertEquals("SD", vm.selectedQuality.value)
        assertEquals(sdMeta, field<Map<String, Pair<Long, String>>>("catalogBundleMeta"))
    }

    @Test fun liveCatalogRevalidationReloadsThePlanAfterDetectingAnotherQuality() = runTest(dispatcher, timeout = 20.seconds) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        every { access.isAvailable() } returns true
        val target = PcExclusiveTarget("selected", "hd-hash", 100L, PcExclusiveCategory.GACHA, "id", "asset")
        File(context.filesDir, "pc_exclusive_targets_HD_v1.json").writeText(
            """{"schemaVersion":1,"targetsMap":{"items":[]}}"""
        )
        File(context.filesDir, "pc_exclusive_targets_SD_v2.json").writeText(
            """{"schemaVersion":1,"targetsMap":{"items":[
                {"bundleName":"selected","bundleHash":"sd-hash","sizeBytes":100,
                 "category":"gacha","fileId":"id","assetHint":"asset"}
            ]}}""".trimIndent()
        )
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v2", false, listOf(target)))
        every { engine.listPcExclusiveTargets(any(), "SD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v2", false, listOf(target.copy(bundleHash = "sd-hash"))))
        coEvery { ShizukuManager.statGameBundles(emptyList()) } returns emptyMap()
        coEvery { ShizukuManager.statGameBundles(listOf("selected")) } returns mapOf("selected" to ("sd-hash" to 100L))
        coEvery { ShizukuManager.canWriteGameBundleTarget(any(), any()) } returns false

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady { it.targets.singleOrNull()?.bundleHash == "sd-hash" }

        assertEquals("SD", vm.selectedQuality.value)
        assertEquals(listOf("selected"), ready.effectiveTargets.map { it.bundleName })
        assertTrue(ready.missingInGameTargets.isEmpty())
    }

    @Test
    fun removingTheLastOrdinaryModKeepsPcExclusiveUnlessItWasAlsoSelectedForRemoval() = runTest(dispatcher) {
        mockkObject(InstallService.Companion)
        every { InstallService.start(context, 1) } returns false
        val user = InstalledModRecord("content://mods/user", "User", "family", "b", "HD", false, 1L)
        val pc = user.copy(modUri = pcExclusiveUriFor("b"), modName = "PC")
        assertEquals(LedgerWrite.Written, repo.putAll(listOf(user, pc)))

        vm.removeModUrisFromBundle(context, "b", setOf(user.modUri))
        joinMove()
        val kept = vm.installJobs.value.single()
        assertTrue(kept.pcExclusive)
        assertEquals("PC", kept.pcExclusiveLabel)
        assertTrue(kept.job.modsToInstall.isEmpty())
        assertEquals(setOf(user.modUri, pc.modUri), repo.load().keys)

        vm.removeModUrisFromBundle(context, "b", setOf(user.modUri, pc.modUri))
        joinMove()
        val restore = vm.installJobs.value.single()
        assertFalse(restore.pcExclusive)
        assertTrue(restore.job.modsToInstall.isEmpty())
        assertEquals(setOf(user.modUri, pc.modUri), repo.load().keys)
    }

    @Test
    fun planStateReadyFiltersCensorCloudAndConflictsCorrectly() {
        val tStanding = PcExclusiveTarget(
            bundleName = "b_stand",
            bundleHash = "h1",
            sizeBytes = 1000L,
            category = PcExclusiveCategory.STANDING,
            fileId = "char003502",
            assetHint = "char003502.skel.bytes",
            isLocallyCached = true,
        )
        val tConflict = PcExclusiveTarget(
            bundleName = "b_conflict",
            bundleHash = "h2",
            sizeBytes = 2000L,
            category = PcExclusiveCategory.CUTSCENE,
            fileId = "char061492",
            assetHint = "cut_A_v3.asset",
            conflictingModNames = listOf("My Custom Cutscene"),
        )
        val tCloud = PcExclusiveTarget(
            bundleName = "b_cloud",
            bundleHash = "h3",
            sizeBytes = 500L,
            category = PcExclusiveCategory.CENSOR_CLOUD,
            fileId = "censor_cloud",
            assetHint = "CensorCloud/Entries",
        )
        val readyDefault = PcExclusivePlanState.Ready(
            version = "20261202213730",
            degraded = false,
            targets = listOf(tStanding, tConflict, tCloud),
            includeCensorCloud = true,
            skipModdedBundles = true,
        )
        assertEquals(listOf("b_stand", "b_cloud"), readyDefault.effectiveTargets.map { it.bundleName })
        assertEquals(1, readyDefault.locallyCachedCount)
        assertEquals(500L, readyDefault.estimatedDownloadBytes)

        val readyNoCloudOverwrite = readyDefault.copy(includeCensorCloud = false, skipModdedBundles = false)
        assertEquals(listOf("b_stand", "b_conflict"), readyNoCloudOverwrite.effectiveTargets.map { it.bundleName })
        assertEquals(2000L, readyNoCloudOverwrite.estimatedDownloadBytes)

        val missingStanding = tStanding.copy(requiresGameDownload = true)
        val missingCloud = tCloud.copy(requiresGameDownload = true)
        val missingPlan = readyDefault.copy(targets = listOf(missingStanding, tConflict, missingCloud))
        assertTrue(missingPlan.effectiveTargets.isEmpty())
        assertEquals(listOf("b_stand", "b_cloud"), missingPlan.missingInGameTargets.map { it.bundleName })
        assertEquals(0, missingPlan.locallyCachedCount)
        assertEquals(0L, missingPlan.estimatedDownloadBytes)
        val noCloud = missingPlan.copy(includeCensorCloud = false, skipModdedBundles = false)
        assertEquals(listOf("b_stand"), noCloud.missingInGameTargets.map { it.bundleName })
        assertEquals(listOf("b_conflict"), noCloud.effectiveTargets.map { it.bundleName })

        // 已生效（isInstalled=true）的项仍属于 effectiveTargets，但从 pendingTargets、缓存复用数与预计下载体积中自动排除
        val installedStanding = tStanding.copy(isInstalled = true)
        val incrementalPlan = readyDefault.copy(
            targets = listOf(installedStanding, tConflict, tCloud),
            activeInstalledBundles = setOf("b_stand"),
        )
        assertEquals(listOf("b_stand", "b_cloud"), incrementalPlan.effectiveTargets.map { it.bundleName })
        assertEquals(listOf("b_cloud"), incrementalPlan.pendingTargets.map { it.bundleName })
        assertEquals(0, incrementalPlan.locallyCachedCount)
        assertEquals(500L, incrementalPlan.estimatedDownloadBytes)

        val allActivePlan = readyDefault.copy(
            targets = listOf(installedStanding, tConflict, tCloud.copy(isInstalled = true)),
            activeInstalledBundles = setOf("b_stand", "b_cloud"),
        )
        assertTrue(allActivePlan.pendingTargets.isEmpty())
        assertEquals(0, allActivePlan.locallyCachedCount)
        assertEquals(0L, allActivePlan.estimatedDownloadBytes)
    }

    @Test
    fun incrementalInstallSkipsActiveBundlesAndReappliesGameResetOrNewlyAddedBundles() = runTest(dispatcher) {
        mockkStatic(PythonRuntime::class)
        every { PythonRuntime.ensureStarted(context) } just Runs
        mockkObject(InstallService.Companion)
        every { InstallService.start(context, any()) } returns false
        every { ShizukuManager.isAvailable() } returns false
        every { access.isAvailable() } returns true

        val activeTarget = PcExclusiveTarget("b_active", "h1", 100L, PcExclusiveCategory.STANDING, "char000101", "a.skel.bytes")
        val resetByGameTarget = PcExclusiveTarget("b_reset", "h2", 200L, PcExclusiveCategory.CUTSCENE, "char000201", "b_v3.asset")
        val newCatalogTarget = PcExclusiveTarget("b_new", "h3", 300L, PcExclusiveCategory.GACHA, "gacha", "g_v3.png")
        val allTargets = listOf(activeTarget, resetByGameTarget, newCatalogTarget)
        every { engine.listPcExclusiveTargets(any(), "HD", true, any()) } returns
            (true to PcExclusiveCatalogResult("v2", false, allTargets))

        // 账本里曾记录过 b_active 和 b_reset
        assertEquals(
            LedgerWrite.Written,
            repo.putAll(
                listOf(
                    InstalledModRecord(pcExclusiveUriFor("b_active"), "PC A", pcExclusiveUriFor("b_active"), "b_active", "HD", true, 1L),
                    InstalledModRecord(pcExclusiveUriFor("b_reset"), "PC B", pcExclusiveUriFor("b_reset"), "b_reset", "HD", true, 1L),
                )
            ),
        )
        // 游戏目录实际状态：b_active 仍为修改态（42L != 100L），b_reset 被游戏更新重置回原版（200L == 200L），b_new 为原版未装（300L == 300L）
        coEvery { ShizukuManager.statGameBundles(allTargets.map { it.bundleName }) } returns mapOf(
            "b_active" to ("h1" to 42L),
            "b_reset" to ("h2" to 200L),
            "b_new" to ("h3" to 300L),
        )

        vm.openPcExclusiveDialog()
        val ready = awaitPcExclusiveReady()
        assertEquals(setOf("b_active"), ready.activeInstalledBundles)
        assertEquals(listOf("b_reset", "b_new"), ready.pendingTargets.map { it.bundleName })
        assertEquals(500L, ready.estimatedDownloadBytes)

        // 点击应用：只入队 b_reset（需补装）和 b_new（新增），绝不重装 b_active
        vm.startInstallPcExclusive(context)
        joinMove()
        assertEquals(listOf("b_reset", "b_new"), vm.installJobs.value.map { it.job.hashedName })
        assertTrue(vm.installJobs.value.all { it.pcExclusive })
    }

    @Test
    fun uninstalledModSharingBundleWithInstalledAppModStaysNotInstalledWhileUntrackedModifiedBundleReportsExternal() {
        assertTrue(
            repo.put(
                InstalledModRecord(
                    modUri = "content://mods/installed_mod_a",
                    modName = "Installed Mod A",
                    familyKey = "char000101",
                    snapshotTargetHash = "shared_bundle",
                    quality = "HIGH",
                    usedAstc = true,
                    installedAt = 100L,
                )
            ) !is com.bd2toolsbox.core.storage.LedgerWrite.Failed
        )
        setField(
            "bundleCleanStates",
            mapOf(
                "shared_bundle" to BundleCleanState.MODIFIED,
                "external_bundle" to BundleCleanState.MODIFIED,
            ),
        )

        fun mod(uriStr: String, bundle: String) = ModInfo(
            name = uriStr,
            character = "Lathel",
            costume = "Default",
            type = "idle",
            isEnabled = false,
            uri = mockk<Uri>().also { every { it.toString() } returns uriStr },
            targetHashedName = bundle,
            isDirectory = true,
            resolutionState = ResolutionState.KNOWN,
        )

        val applyMethod = MainViewModel::class.java.getDeclaredMethod("applyInstallState", List::class.java)
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val evaluated = applyMethod.invoke(
            vm,
            listOf(
                mod("content://mods/installed_mod_a", "shared_bundle"),
                mod("content://mods/uninstalled_mod_b", "shared_bundle"),
                mod("content://mods/uninstalled_mod_c", "external_bundle"),
            ),
        ) as List<ModInfo>

        assertEquals(
            listOf(
                ModInstallState.INSTALLED,
                ModInstallState.NOT_INSTALLED,
                ModInstallState.MODIFIED_BY_OTHER,
            ),
            evaluated.map { it.installState },
        )
    }
}
