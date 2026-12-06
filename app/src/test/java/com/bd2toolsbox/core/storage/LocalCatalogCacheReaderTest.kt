package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.model.PcExclusiveCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPInputStream

class LocalCatalogCacheReaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun readsRealSeedDataWithoutPythonAndKeepsQualityVariantsSeparate() {
        for (seed in catalogSeedAssets) {
            GZIPInputStream(seed.inputStream()).use { input ->
                File(temp.root, seed.name.removeSuffix(".gz")).outputStream().use { input.copyTo(it) }
            }
        }
        val hd = LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "FHD")!!
        val sd = LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "SD")!!
        val (hdVersion, hdMeta) = LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "HD")!!
        val (sdVersion, sdMeta) = LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "SD")!!
        val bundle = "244808e93432cba71ad763dd4623cac4"
        val target = hd.targets.single { it.bundleName == bundle }

        assertEquals("20261202213730", hd.version)
        assertEquals("20261202221255", sd.version)
        assertEquals(hd.version, hdVersion)
        assertEquals(sd.version, sdVersion)
        assertFalse(hd.degraded)
        assertEquals(30, hd.targets.size)
        assertEquals(30, sd.targets.size)
        assertEquals(PcExclusiveCategory.STANDING, target.category)
        assertEquals("char003502", target.fileId)
        assertEquals("char003502.skel.bytes", target.assetHint)
        assertEquals(1499495L to "5dd49fac9c4d2ad8571a76e5286d296f", hdMeta[bundle])
        assertEquals(920923L to "6ec13d87ecd1abd61401fe8cb7b6f612", sdMeta[bundle])
        assertEquals(hdMeta[bundle], target.sizeBytes to target.bundleHash)
        assertEquals(hdVersion to hdMeta, LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "FHD"))
    }

    @Test fun skipsInvalidNewerVersionsWithoutFallingBackToAnotherQuality() {
        write("pc_exclusive_targets_HD_20261204000000.json", "{")
        write("pc_exclusive_targets_HD_20261203000000.json", """{"schemaVersion":2,"targetsMap":{"items":[]}}""")
        write("pc_exclusive_targets_HD_20261202000000.json", """{"schemaVersion":1,"targetsMap":{"items":[{}]}}""")
        write("pc_exclusive_targets_HD_20261201000000.json", """{"schemaVersion":1}""")
        write("pc_exclusive_targets_HD_20261130000000.json", """{"schemaVersion":1,"targetsMap":{"items":[]}}""")
        write("pc_exclusive_targets_HD_20261129000000.json", """{"schemaVersion":1,"targetsMap":{"items":[]}}""")
            .setLastModified(System.currentTimeMillis() + 60_000L)

        val catalog = LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "HD")!!
        assertEquals("20261130000000", catalog.version)
        assertTrue(catalog.targets.isEmpty())
        assertNull(LocalCatalogCacheReader.readLatestPcExclusiveCatalog(temp.root, "SD"))
    }

    @Test fun rejectsBrokenMetadataRowsAndKeeps64BitSizes() {
        write("bundle_meta_HD_20261204000000.json", """{"schemaVersion":1,"bundleMeta":{"x":[5]}}""")
        write("bundle_meta_HD_20261203000000.json", """{"schemaVersion":1,"bundleMeta":{"x":[123,true]}}""")
        write("bundle_meta_HD_20261202000000.json", """{"schemaVersion":1,"bundleMeta":{"x":[4294967296,"hash"]}}""")
        write("bundle_meta_HD_20261205000000.json.tmp", """{"schemaVersion":1,"bundleMeta":{}}""")
        write("bundle_meta_SD_20261204000000.json", """{"schemaVersion":"1","bundleMeta":{}}""")

        assertEquals(
            "20261202000000" to mapOf("x" to (4294967296L to "hash")),
            LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "HD"),
        )
        assertNull(LocalCatalogCacheReader.readLatestBundleMeta(temp.root, "SD"))
        assertNull(LocalCatalogCacheReader.readLatestBundleMeta(File(temp.root, "missing"), "HD"))
    }

    private fun write(name: String, contents: String): File = File(temp.root, name).apply { writeText(contents) }
}
