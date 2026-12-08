package com.bd2toolsbox.data.repository

import android.content.Context
import io.mockk.mockk
import com.bd2toolsbox.data.model.CharacterInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CharacterDatingIdentificationTest {
    @Test
    fun `stage filenames keep exact dating id and fall back to base page entry`() {
        val repository = repositoryWithLut(
            mapOf(
                "illust_dating23" to listOf(info("Luvencia", "Override Santa / DATING SIM")),
                "illust_dating23_1" to listOf(info("Luvencia", "Override Santa stage 1")),
                "illust_dating23_2" to listOf(info("Luvencia", "Override Santa stage 2")),
                "illust_dating6" to listOf(info("Wilhelmina", "White Cat")),
            )
        )

        for ((filename, fileId, costume) in listOf(
            Triple("illust_dating23_1.json", "illust_dating23_1", "Override Santa stage 1"),
            Triple("illust_dating23_2.json", "illust_dating23_2", "Override Santa stage 2"),
        )) {
            assertEquals(fileId, repository.extractFileId(filename))
            val match = repository.findBestMatch(fileId, listOf(filename))
            assertNotNull(match)
            assertEquals("Luvencia", match!!.character)
            assertEquals(costume, match.costume)
        }

        val pageTwoId = repository.extractFileId("illust_dating6_2.png")
        assertEquals("illust_dating6_2", pageTwoId)
        val pageTwo = repository.findBestMatch(pageTwoId, listOf("illust_dating6_2.png"))
        assertNotNull(pageTwo)
        assertEquals("Wilhelmina", pageTwo!!.character)
        assertEquals("White Cat", pageTwo.costume)
    }

    @Test
    fun `dating metadata resolves base and multi stage filenames to Luvencia`() {
        val repository = CharacterMetaRepository(mockk<Context>(relaxed = true))
        val costume = CharacterMetaRepository.Costume(
            costumeId = "067592",
            character = "Luvencia",
            characterCn = "卢班希亚",
            costume = "Override Santa",
            costumeCn = "疾驰圣诞",
            gender = "female",
            isCollab = false,
            datingId = "23",
            headImage = "",
            illustImage = "",
            element = "dark",
            grade = 5,
            skinType = "prestige",
        )
        val metadataClass = Class.forName(
            "com.bd2toolsbox.data.repository.CharacterMetaRepository\$Metadata"
        )
        val constructor = metadataClass.declaredConstructors.single().apply { isAccessible = true }
        val metadata = constructor.newInstance(
            mapOf("067592" to costume),
            emptyMap<String, CharacterMetaRepository.CharacterMeta>(),
            emptyList<Pair<Regex, CharacterMetaRepository.CharacterMeta>>(),
            "test",
        )
        // Seed the parsed data directly; this JVM test intentionally avoids Android's org.json stubs.
        CharacterMetaRepository::class.java.getDeclaredField("metadata").apply {
            isAccessible = true
            set(repository, metadata)
        }

        for (fileId in listOf("illust_dating23", "illust_dating23_1", "illust_dating23_2")) {
            val costume = repository.forDatingId(fileId)
            assertNotNull(costume)
            assertEquals("Luvencia", costume!!.character)
            assertEquals("Override Santa", costume.costume)
        }
    }

    private fun repositoryWithLut(lut: Map<String, List<CharacterInfo>>): CharacterRepository {
        // Lookup tests need no Context/asset loading, which uses Android's org.json implementation.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val repository = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, CharacterRepository::class.java) as CharacterRepository
        CharacterRepository::class.java.getDeclaredField("characterLut").apply {
            isAccessible = true
            set(repository, lut)
        }
        return repository
    }

    private fun info(character: String, costume: String) =
        CharacterInfo(character, costume, "idle", "")
}
