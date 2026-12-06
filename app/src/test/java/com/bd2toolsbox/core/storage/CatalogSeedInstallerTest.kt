package com.bd2toolsbox.core.storage

import android.content.Context
import android.content.res.AssetManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal val catalogSeedAssets: List<File>
    get() = sequenceOf(File("src/main/assets/catalog_seed"), File("app/src/main/assets/catalog_seed"))
        .first { it.isDirectory }
        .listFiles()!!.filter { it.name.endsWith(".json.gz") }.sortedBy { it.name }

class CatalogSeedInstallerTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun resetSeedState() = CatalogSeedInstaller.resetForTest()
    @After fun clearSeedState() = CatalogSeedInstaller.resetForTest()

    private fun assetManager(seeds: List<File>): AssetManager = mockk {
        every { list("catalog_seed") } returns seeds.map { it.name }.toTypedArray()
        seeds.forEach { seed ->
            every { open("catalog_seed/${seed.name}") } answers { seed.inputStream() }
        }
    }

    private fun context(assetManager: AssetManager): Context = mockk {
        every { filesDir } returns temp.root
        every { assets } returns assetManager
    }

    @Test fun extractsPackagedSeedsOnceAcrossConcurrentCalls() {
        val seeds = catalogSeedAssets
        assertEquals(4, seeds.size)
        val assets = assetManager(seeds)
        val context = context(assets)
        val pool = Executors.newFixedThreadPool(4)
        try {
            pool.invokeAll(List(4) { Callable { CatalogSeedInstaller.ensureSeeded(context) } }, 10, TimeUnit.SECONDS)
                .forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        CatalogSeedInstaller.ensureSeeded(context)

        assertEquals(seeds.map { it.name.removeSuffix(".gz") }.toSet(), temp.root.list()!!.toSet())
        for (seed in seeds) {
            val expected = GZIPInputStream(seed.inputStream()).use { it.readBytes() }
            assertArrayEquals(expected, File(temp.root, seed.name.removeSuffix(".gz")).readBytes())
            verify(exactly = 1) { assets.open("catalog_seed/${seed.name}") }
        }
        verify(exactly = 1) { assets.list("catalog_seed") }
    }

    @Test fun preservesValidEqualOrNewerCachesButRepairsACorruptSeedVersion() {
        val equalName = "pc_exclusive_targets_HD_20261202213730.json"
        val newerName = "bundle_meta_HD_20261203000000.json"
        val brokenName = "pc_exclusive_targets_SD_20261202221255.json"
        val equal = """{"schemaVersion":1,"targetsMap":{"items":[]}}"""
        val newer = """{"schemaVersion":1,"bundleMeta":{"current":[10,"hash"]}}"""
        File(temp.root, equalName).writeText(equal)
        File(temp.root, newerName).writeText(newer)
        File(temp.root, brokenName).writeText("""{"schemaVersion":1,"targetsMap":{}}""")
        File(temp.root, "bundle_meta_SD_20261203000000.json").writeText("""{"schemaVersion":2,"bundleMeta":{}}""")
        val assets = assetManager(catalogSeedAssets)

        CatalogSeedInstaller.ensureSeeded(context(assets))

        assertEquals(equal, File(temp.root, equalName).readText())
        assertEquals(newer, File(temp.root, newerName).readText())
        assertFalse(File(temp.root, "bundle_meta_HD_20261202213730.json").exists())
        assertEquals(30, LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "SD")!!.targets.size)
        assertEquals("20261202221255", LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "SD")!!.first)
        verify(exactly = 0) { assets.open("catalog_seed/$equalName.gz") }
    }

    @Test fun truncatedGzipDoesNotReplaceExistingFileAndCanBeRetried() {
        val seed = catalogSeedAssets.first { it.name == "pc_exclusive_targets_HD_20261202213730.json.gz" }
        val target = File(temp.root, seed.name.removeSuffix(".gz")).apply { writeText("old contents") }
        val compressed = seed.readBytes()
        val assets = assetManager(listOf(seed))
        every { assets.open("catalog_seed/${seed.name}") } returnsMany listOf(
            compressed.copyOf(compressed.size - 4).inputStream(),
            compressed.inputStream(),
        )
        val context = context(assets)

        CatalogSeedInstaller.ensureSeeded(context)
        assertEquals("old contents", target.readText())
        assertEquals(listOf(target.name), temp.root.list()!!.toList())

        CatalogSeedInstaller.ensureSeeded(context)
        assertEquals(30, LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "HD")!!.targets.size)
        assertEquals(listOf(target.name), temp.root.list()!!.toList())
    }

    @Test fun unavailableAssetListingIsASafeNoOp() {
        CatalogSeedInstaller.ensureSeeded(mockk<Context>())
        CatalogSeedInstaller.ensureSeeded(context(mockk<AssetManager>()))

        assertTrue(temp.root.list().orEmpty().isEmpty())
    }
}
