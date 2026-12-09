package com.bd2toolsbox.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModRepositoryCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cacheKeyChangesWithQualityAndCurrentCatalogEvenWhenIndexDoesNotChange() {
        val stamp = 1_700_000_000_000L
        temp.newFile("local_bundle_index.json").apply { check(setLastModified(stamp)) }
        temp.newFile("catalog_HD_v1.json").apply {
            writeText("{}")
            check(setLastModified(stamp))
        }
        val hd = ModCacheKey.from(temp.root, "HD")
        val sd = ModCacheKey.from(temp.root, "SD")
        assertEquals(hd.indexStamp, sd.indexStamp)
        assertNotEquals(hd, sd)

        temp.newFile("catalog_HD_v2.json").apply {
            writeText("{}")
            check(setLastModified(stamp))
        }
        val updated = ModCacheKey.from(temp.root, "HD")
        assertEquals(hd.indexStamp, updated.indexStamp)
        assertNotEquals(hd.catalogStamp, updated.catalogStamp)
        assertEquals(sd, ModCacheKey.from(temp.root, "SD"))
    }

    @Test fun cacheKeyChangesWhenCharactersJsonChanges() {
        val characters = temp.newFile("characters.json").apply { writeText("old") }
        val before = ModCacheKey.from(temp.root, "HD")

        characters.writeText("new character mappings")
        check(characters.setLastModified(characters.lastModified() + 2_000L))
        val after = ModCacheKey.from(temp.root, "HD")

        assertNotEquals(before.charactersStamp, after.charactersStamp)
        assertNotEquals(before, after)
    }

    @Test fun officialHashWinsOverNewerSiblingsWithNewestAsTheFallback() {
        assertTrue(preferConvertedHash("current", 1, "old", 10, "current"))
        assertFalse(preferConvertedHash("old", 10, "current", 1, "current"))
        assertTrue(preferConvertedHash("a", 10, "z", 1, null))
        assertFalse(preferConvertedHash("z", 1, "a", 10, null))
    }
}
