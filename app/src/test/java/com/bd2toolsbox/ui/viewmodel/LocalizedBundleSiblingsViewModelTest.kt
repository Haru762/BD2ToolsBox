package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.storage.LedgerRecord
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.clearTargetLedger
import com.bd2toolsbox.data.model.BundleCleanState
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.InstalledModRecord
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.data.model.ModKind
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LocalizedBundleSiblingsViewModelTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    private val jp = "32299504ae004449fef2559a11f47d12"
    private val tw = "37800ef6dc4a49f7c19d6bdf7200e560"
    private val cn = "40094fcd40478cdd642b76a1514375db"
    private val en = "b2079afd5dbe2e40c29225144e058b1c"
    private val kr = "e0dd9a1f0c1be9a8301ee9fddee1c38c"

    private lateinit var context: Context
    private lateinit var repo: InstalledModRepository
    private lateinit var vm: MainViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any<Throwable>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any<Throwable>()) } returns 0

        context = mockk(relaxed = true)
        every { context.filesDir } returns temp.newFolder("files")
        every { context.cacheDir } returns temp.newFolder("cache")
        every { context.externalCacheDir } returns temp.newFolder("external-cache")
        every { context.getExternalFilesDir(null) } returns temp.newFolder("external-files")
        every { context.applicationContext } returns context

        repo = InstalledModRepository(context)
        val engine = mockk<ModEngine>(relaxed = true)
        val access = mockk<GameFileAccess>(relaxed = true)
        val character = CharacterRepository(context)
        vm = MainViewModel(
            SavedStateHandle(), context, character, ModRepository(context, character), repo,
            BundleBackupRepository(context), PreviewCacheRepository(context), engine,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            DirectMoveCommitHost(InstallExecutor(repo, access)), UninstallExecutor(repo),
            DirectScanRunHost(mockk(relaxed = true)), mockk(relaxed = true), mockk(relaxed = true),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun wallpaperMod(uriStr: String, hash: String = jp, kind: ModKind = ModKind.PC_SOURCE): ModInfo =
        ModInfo(
            name = uriStr.substringAfterLast('/'),
            character = "Other",
            costume = "Other",
            type = "misc",
            isEnabled = false,
            uri = mockk<Uri>().also { every { it.toString() } returns uriStr },
            targetHashedName = hash,
            isDirectory = false,
            resolutionState = ResolutionState.KNOWN,
            kind = kind,
        )

    @Test
    fun applyInstallStateHandlesPartialSyncFullSyncCnOnlyAndExternalEdits() {
        val w1 = wallpaperMod("content://mods/pack5_title1.zip", jp)
        val w2 = wallpaperMod("content://mods/pack6_title1.zip", jp)

        // 1. Beta.4 upgrade scenario: JP modified, CN/TW/EN/KR still pristine -> STALE ("需重新应用")
        assertTrue(
            repo.put(
                InstalledModRecord(
                    modUri = w1.uri.toString(),
                    modName = w1.name,
                    familyKey = "pack5_title1",
                    snapshotTargetHash = jp,
                    quality = "HD",
                    usedAstc = false,
                    installedAt = 100L,
                )
            ) is LedgerWrite.Written
        )
        vm.bundleCleanStates = mapOf(
            jp to BundleCleanState.MODIFIED,
            tw to BundleCleanState.PRISTINE,
            cn to BundleCleanState.PRISTINE,
            en to BundleCleanState.PRISTINE,
            kr to BundleCleanState.PRISTINE,
        )
        var evaluated = vm.applyInstallState(listOf(w1, w2))
        assertEquals(listOf(ModInstallState.STALE, ModInstallState.NOT_INSTALLED), evaluated.map { it.installState })

        // 2. After beta.5 multi-language sync: all present languages modified -> INSTALLED
        vm.bundleCleanStates = mapOf(
            jp to BundleCleanState.MODIFIED,
            tw to BundleCleanState.MODIFIED,
            cn to BundleCleanState.MODIFIED,
            en to BundleCleanState.MODIFIED,
            kr to BundleCleanState.MODIFIED,
        )
        evaluated = vm.applyInstallState(listOf(w1, w2))
        assertEquals(listOf(ModInstallState.INSTALLED, ModInstallState.NOT_INSTALLED), evaluated.map { it.installState })

        // 3. CN-only device (other languages ABSENT) with ledger recorded on CN -> INSTALLED
        assertTrue(
            repo.recordTargetOverwrites(
                mapOf(
                    cn to listOf(
                        LedgerRecord(
                            modUri = w1.uri.toString(),
                            modName = w1.name,
                            familyKey = "pack5_title1",
                            snapshotTargetHash = cn,
                            quality = "HD",
                            usedAstc = false,
                            installedAt = 200L,
                        )
                    )
                )
            ) is LedgerWrite.Written
        )
        vm.bundleCleanStates = mapOf(
            jp to BundleCleanState.ABSENT,
            tw to BundleCleanState.ABSENT,
            cn to BundleCleanState.MODIFIED,
            en to BundleCleanState.ABSENT,
            kr to BundleCleanState.ABSENT,
        )
        evaluated = vm.applyInstallState(listOf(w1, w2))
        assertEquals(listOf(ModInstallState.INSTALLED, ModInstallState.NOT_INSTALLED), evaluated.map { it.installState })

        // 4. External edit on CN with no app ledger record -> MODIFIED_BY_OTHER
        assertTrue(repo.recordTargetOverwrites(mapOf(cn to emptyList())) is LedgerWrite.Written)
        assertTrue(repo.load().isEmpty())
        evaluated = vm.applyInstallState(listOf(w1))
        assertEquals(listOf(ModInstallState.MODIFIED_BY_OTHER), evaluated.map { it.installState })
    }

    @Test
    fun ledgerOverwriteOnOneLanguageClearsLegacyRowsAcrossEntireLocalizedGroup() {
        assertTrue(
            repo.put(
                InstalledModRecord(
                    modUri = "content://mods/old_wallpaper.zip",
                    modName = "old_wallpaper",
                    familyKey = "pack5_title1",
                    snapshotTargetHash = jp,
                    quality = "HD",
                    usedAstc = false,
                    installedAt = 100L,
                )
            ) is LedgerWrite.Written
        )
        val replacement = LedgerRecord(
            modUri = "content://mods/new_wallpaper.zip",
            modName = "new_wallpaper",
            familyKey = "pack6_title1",
            snapshotTargetHash = cn,
            quality = "HD",
            usedAstc = false,
            installedAt = 200L,
        )
        assertTrue(repo.recordTargetOverwrites(mapOf(cn to listOf(replacement))) is LedgerWrite.Written)

        val stored = repo.load()
        assertEquals(setOf("content://mods/new_wallpaper.zip"), stored.keys)
        assertEquals(cn, stored.getValue("content://mods/new_wallpaper.zip").snapshotTargetHash)
    }

    @Test
    fun journalTargetsForJobsEmitsEmptyUpsertsAndRecoveryShaForMirrors() {
        val sharedRoot = temp.newFolder("shared")
        fun stage(hash: String): String {
            val rel = "$hash/h1/__data"
            File(sharedRoot, rel).apply { parentFile!!.mkdirs(); writeText("payload-$hash") }
            return rel
        }
        val w1 = wallpaperMod("content://mods/pack5_title1.zip", jp)
        val primary = InstallJob(
            job = RepackJob(jp, listOf(w1)),
            status = JobStatus.Finished(stage(jp)),
            ledgerMirror = false,
        )
        val mirror = InstallJob(
            job = RepackJob(cn, listOf(w1)),
            status = JobStatus.Finished(stage(cn)),
            ledgerMirror = true,
        )

        val targets = vm.journalTargetsForJobs(sharedRoot, listOf(primary, mirror), "HD", false, 999L)
        assertEquals(2, targets.size)

        val primaryFacts = targets[0].recoveryFacts
        assertNotNull(primaryFacts)
        assertFalse(primaryFacts!!.clearTargetLedger)
        assertEquals(listOf(w1.uri.toString()), targets[0].modUris)
        assertEquals(jp, primaryFacts.ledgerUpserts.single().snapshotTargetHash)

        val mirrorFacts = targets[1].recoveryFacts
        assertNotNull(mirrorFacts)
        assertTrue(mirrorFacts!!.clearTargetLedger)
        assertTrue(targets[1].modUris.isEmpty())
        assertTrue(mirrorFacts.ledgerUpserts.isEmpty())
    }

    @Test
    fun pruneLocalizedSiblingJobsPromotesRemainingOwnerAndNeverEmptiesSingleJobBatch() {
        val w1 = wallpaperMod("content://mods/pack5_title1.zip", jp)
        val fanout = LocalizedBundleSiblings.LOCAL_PACK_TITLE.mapIndexed { idx, hash ->
            InstallJob(RepackJob(hash, listOf(w1)), ledgerMirror = idx > 0)
        }

        // Only CN and TW exist locally -> prune JP/EN/KR and promote TW (first remaining) to ledger owner
        val pruned = pruneLocalizedSiblingJobs(fanout, setOf(tw, cn))
        assertEquals(listOf(tw, cn), pruned.map { it.job.hashedName })
        assertFalse(pruned[0].ledgerMirror)
        assertTrue(pruned[1].ledgerMirror)

        // Single job targeting JP when only CN is local must NOT be pruned down to empty
        val singleJob = listOf(InstallJob(RepackJob(jp, listOf(w1)), ledgerMirror = false))
        assertEquals(singleJob, pruneLocalizedSiblingJobs(singleJob, setOf(cn)))
    }

    @Test
    fun buildInstallJobsForSelectionPrefersPcSourceAndFansOutToLocalSiblings() {
        vm.gameBundleHashes = mapOf(tw to "h_tw", cn to "h_cn")
        val pcWallpaper = wallpaperMod("content://mods/pack5_title1.zip", jp, ModKind.PC_SOURCE)
        val convertedSameGroup = wallpaperMod("content://mods/converted_jp", jp, ModKind.CONVERTED_BUNDLE)

        val jobs = vm.buildInstallJobsForSelection(listOf(pcWallpaper, convertedSameGroup))
        assertEquals(listOf(tw, cn), jobs.map { it.job.hashedName })
        assertFalse(jobs[0].ledgerMirror)
        assertTrue(jobs[1].ledgerMirror)
        assertEquals(listOf(pcWallpaper.uri), jobs[0].job.modsToInstall.map { it.uri })
    }
}
