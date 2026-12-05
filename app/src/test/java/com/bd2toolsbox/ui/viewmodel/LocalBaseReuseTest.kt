package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import com.bd2toolsbox.feature.install.DirectMoveCommitHost
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.data.model.BundleCleanState
import com.bd2toolsbox.data.repository.BundleBackupRepository
import com.bd2toolsbox.data.repository.CharacterRepository
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.service.ShizukuManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Audit item 1 at the real call site: a game-directory bundle that the listing marked
 * PRISTINE (catalog name + size match) must not be reused as a conversion base unless a
 * byte-anchored digest confirms it. Only the Shizuku/Log boundaries are replaced.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalBaseReuseTest {
    @get:Rule val temp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var vm: MainViewModel
    private lateinit var cacheDir: File
    private lateinit var externalCache: File
    private lateinit var context: Context
    private lateinit var backups: BundleBackupRepository

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(android.util.Log::class)
        every { android.util.Log.w(any<String>(), any<String>()) } returns 0
        every { android.util.Log.d(any<String>(), any<String>()) } returns 0
        cacheDir = temp.newFolder("cache")
        externalCache = temp.newFolder("external-cache")
        context = mockk(relaxed = true)
        every { context.cacheDir } returns cacheDir
        every { context.externalCacheDir } returns externalCache
        every { context.filesDir } returns temp.newFolder("files")
        every { context.getExternalFilesDir(null) } returns temp.newFolder("external-files")
        every { context.applicationContext } returns context
        val character = CharacterRepository(context)
        backups = BundleBackupRepository(context)
        vm = MainViewModel(
            SavedStateHandle(),
            context,
            character,
            ModRepository(context, character),
            InstalledModRepository(context),
            backups,
            PreviewCacheRepository(context),
            com.bd2toolsbox.core.engine.ChaquopyModEngine(),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            DirectMoveCommitHost(mockk(relaxed = true)),
            mockk(relaxed = true), // uninstall executor is not used by base selection
            com.bd2toolsbox.feature.mods.DirectScanRunHost(mockk(relaxed = true)),
            mockk(relaxed = true), // scan executor is not used by base selection
            mockk(relaxed = true), // prepack executor is not used by base selection
        )
        setField("bundleCleanStates", mapOf("b" to BundleCleanState.PRISTINE))
        setField("gameBundleHashes", mapOf("b" to "h1"))
        mockkObject(ShizukuManager)
        // Same-size, modified bytes: exactly what a size-only check would accept.
        coEvery { ShizukuManager.copyLocalBundleToCache("b", "h1", any()) } answers {
            File(thirdArg<String>()).writeBytes(ByteArray(2966) { 0x4D })
            true
        }
    }

    @After fun cleanup() {
        vm.viewModelScope.cancel()
        unmockkAll()
        Dispatchers.resetMain()
    }

    private fun setField(name: String, value: Any) {
        MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, value)
    }

    private suspend fun tryUseLocalBundle(): String? {
        val m = MainViewModel::class.java.declaredMethods.single { it.name == "tryUseLocalBundle" }
        m.isAccessible = true
        return kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn { cont ->
            m.invoke(vm, context, "b", cont)
        }
    }

    @Test fun sizeOnlyPristineWithoutTrustedDigestIsNotReused() = runTest(dispatcher) {
        assertNull(tryUseLocalBundle())
        coVerify(exactly = 0) { ShizukuManager.copyLocalBundleToCache(any(), any(), any()) }
    }

    @Test fun nonPristineListingIsNeverCopied() = runTest(dispatcher) {
        setField("bundleCleanStates", mapOf("b" to BundleCleanState.MODIFIED))
        assertNull(tryUseLocalBundle())
        assertFalse(File(cacheDir, "b").exists())
    }

    @Test fun trustedOriginalIsCopiedOnlyToExternalCacheAndDigestChecked() = runTest(dispatcher) {
        val original = temp.newFile().apply { writeBytes(ByteArray(2966) { 0x4D }) }
        assertTrue(backups.saveBackup("b", "h1", original, BackupProvenance(BaselineSource.CATALOG_DOWNLOAD, 2966L)))
        val copy = File(requireNotNull(tryUseLocalBundle()))
        assertTrue(copy.toPath().startsWith(externalCache.toPath()))
        assertArrayEquals(original.readBytes(), copy.readBytes())
        assertFalse(File(cacheDir, "b").exists())

        coEvery { ShizukuManager.copyLocalBundleToCache("b", "h1", any()) } answers {
            File(thirdArg<String>()).writeBytes(ByteArray(2966) { 0x11 })
            true
        }
        assertNull(tryUseLocalBundle())
        assertFalse(copy.exists())
    }

    @Test fun capturedGameOriginalCanRestoreOfflineButIsNotARepackBase() {
        val original = temp.newFile().apply { writeText("original") }
        assertTrue(backups.saveBackup("b", "h1", original, BackupProvenance(BaselineSource.GAME_DIR, original.length())))
        val method = MainViewModel::class.java.getDeclaredMethod(
            "tryUseBackup", Context::class.java, String::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        assertNull(method.invoke(vm, context, "b", false))
        assertEquals("original", File(method.invoke(vm, context, "b", true) as String).readText())

        backups.backupFile("b", "h1").writeText("modified")
        assertNull(method.invoke(vm, context, "b", true))
    }

    @Test fun directInstallCapturesGameOriginalViaExternalCacheWithVerifiableSidecar() = runTest(dispatcher) {
        setField("catalogBundleMeta", mapOf("b" to (2966L to "h1")))
        val method = MainViewModel::class.java.declaredMethods.single { it.name == "backupPristineOriginal" }
        method.isAccessible = true
        kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any> { cont ->
            method.invoke(vm, "b", cont)
        }

        coVerify(exactly = 1) {
            ShizukuManager.copyLocalBundleToCache("b", "h1",
                File(externalCache, "backup_stage/b/h1/__data").absolutePath)
        }
        assertEquals(BaselineSource.GAME_DIR, backups.trustedBaseline("b", "h1")?.source)
        assertTrue(backups.hasVerifiedBackup("b", "h1", forRestore = true))
        assertFalse(backups.hasVerifiedBackup("b", "h1", forRestore = false))
        assertFalse(File(externalCache, "backup_stage/b/h1/__data").exists())
    }
}
