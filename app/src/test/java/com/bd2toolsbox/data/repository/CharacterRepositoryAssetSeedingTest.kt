package com.bd2toolsbox.data.repository

import android.content.Context
import android.content.res.AssetManager
import com.bd2toolsbox.core.storage.ModSnapshotStore
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class CharacterRepositoryAssetSeedingTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun sameVersionOldSchemaIsReplacedAndInvalidatesModCache() {
        val filesDir = temp.newFolder("files")
        val target = File(filesDir, "characters.json")
        target.writeText(
            """{"version":"20261202213730","characters":[{"character":"Palette","file_id":"illust_dating23","costume":"Old","type":"idle","hashed_name":"old"}]}"""
        )
        val modCache = File(filesDir, "mod_cache.json").apply { writeText("stale cache") }
        val modSnapshot = File(filesDir, ModSnapshotStore.SNAPSHOT_FILENAME).apply {
            writeText("stale snapshot")
        }
        val assetText = """{"version":"20261202213730","schemaVersion":2,"characters":[
            {"character":"Luvencia","file_id":"illust_dating23","costume":"Override Santa / DATING SIM","type":"idle","hashed_name":"base"},
            {"character":"Luvencia","file_id":"illust_dating23_1","costume":"Override Santa / DATING SIM","type":"idle","hashed_name":"stage1"},
            {"character":"Luvencia","file_id":"illust_dating23_2","costume":"Override Santa / DATING SIM","type":"idle","hashed_name":"stage2"}
        ]}"""
        val assets = mockk<AssetManager>()
        every { assets.open("characters.json") } returns ByteArrayInputStream(assetText.toByteArray())
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        every { context.assets } returns assets

        val repository = CharacterRepository(context)

        assertEquals(assetText, target.readText())
        assertTrue(target.readText().contains("\"schemaVersion\":2"))
        assertFalse("stale mod cache must be purged when the character table is replaced", modCache.exists())
        assertFalse("stale mod snapshot must be purged when the character table is replaced",
            modSnapshot.exists())
        for (fileId in listOf("illust_dating23_1", "illust_dating23_2")) {
            val filename = "$fileId.json"
            val match = repository.findBestMatch(repository.extractFileId(filename), listOf(filename))
            assertEquals("Luvencia", match?.character)
        }
    }

    @Test fun newerOnlineTableWithCurrentSchemaIsKept() {
        val filesDir = temp.newFolder("files")
        val onlineText = """{"version":"20261203213730","schemaVersion":2,"characters":[
            {"character":"Online","file_id":"char000001","costume":"Online skin","type":"idle","hashed_name":"online"}
        ]}"""
        val target = File(filesDir, "characters.json").apply { writeText(onlineText) }
        val modCache = File(filesDir, "mod_cache.json").apply { writeText("valid cache") }
        val modSnapshot = File(filesDir, ModSnapshotStore.SNAPSHOT_FILENAME).apply {
            writeText("valid snapshot")
        }
        val assetText = """{"version":"20261202213730","schemaVersion":2,"characters":[
            {"character":"Bundled","file_id":"char000002","costume":"Bundled skin","type":"idle","hashed_name":"bundled"}
        ]}"""
        val assets = mockk<AssetManager>()
        every { assets.open("characters.json") } returns ByteArrayInputStream(assetText.toByteArray())
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        every { context.assets } returns assets

        CharacterRepository(context)

        assertEquals(onlineText, target.readText())
        assertTrue(modCache.exists())
        assertTrue("current-schema snapshot must be kept when the character table is current",
            modSnapshot.exists())
    }
}
