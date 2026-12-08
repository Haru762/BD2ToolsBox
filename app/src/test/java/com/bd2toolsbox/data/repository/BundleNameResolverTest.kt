package com.bd2toolsbox.data.repository

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BundleNameResolverTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `partitions supported origins regardless of prefix case`() {
        val resolver = resolverFor(
            "CHAR000001" to "Justia",
            "Illust_Dating_002" to "celia",
            "NPC000003" to "Roche",
            "SpecialIllust_004" to "Special",
            "ILLUST_SPECIAL_005" to "Guest",
            "Illust_Talk_006" to "Eleanor",
            "StoryPack_007" to "Narrator",
            "RhythmHitAnim_008" to "dancer"
        )

        assertEquals(listOf("celia", "Justia"), resolver.listAllCharacters())
        assertEquals(listOf("dancer", "Eleanor", "Guest", "Narrator", "Roche", "Special"), resolver.listNpcCharacters())
    }

    @Test
    fun `playable appearances win over NPC and special appearances`() {
        val resolver = resolverFor(
            "npc000004" to " ailee ",
            "char000004" to "Ailee",
            "char000005" to "Ailee",
            "illust_dating_001" to "Celia",
            "illust_special_001" to "Celia",
            "illust_talk_001" to "Eleanor",
            "npc000006" to "Eleanor"
        )

        assertEquals(listOf("Ailee", "Celia"), resolver.listAllCharacters())
        assertEquals(listOf("Eleanor"), resolver.listNpcCharacters())
    }

    @Test
    fun `omits unsupported origins and placeholder names from both lists`() {
        val resolver = resolverFor(
            "other000001" to "Other",
            "" to "No ID",
            "cutscene_char000001" to "Not a playable file ID",
            "char000001" to " unknown character ",
            "npc000002" to "UNKNOWN",
            "specialillust_003" to " "
        )

        assertEquals(emptyList<String>(), resolver.listAllCharacters())
        assertEquals(emptyList<String>(), resolver.listNpcCharacters())
    }

    @Test
    fun `multi stage dating skeleton names resolve through their base id`() {
        val resolver = resolverFor("illust_dating23_1" to "Luvencia")
        val fileIdOf = BundleNameResolver::class.java.getDeclaredMethod("fileIdOf", String::class.java)
            .apply { isAccessible = true }
        val characters = mutableMapOf<String, Triple<String, String, String>>()
        indexCharacterFileId(characters, "illust_dating23_1", Triple("Luvencia", "Override Santa", "idle"))

        for (asset in listOf("illust_dating23_1.skel", "illust_dating23_2.skel")) {
            val baseId = fileIdOf.invoke(resolver, asset) as String
            assertEquals("illust_dating23", baseId)
            assertEquals("Luvencia", characters[baseId]?.first)
        }
    }

    private fun resolverFor(vararg entries: Pair<String, String>): BundleNameResolver {
        val data = buildJsonObject {
            put("characters", buildJsonArray {
                for ((fileId, name) in entries) {
                    add(buildJsonObject {
                        put("file_id", fileId)
                        put("character", name)
                    })
                }
            })
        }
        val filesDir = temp.newFolder()
        File(filesDir, "characters.json").writeText(data.toString())
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        return BundleNameResolver(context)
    }
}
