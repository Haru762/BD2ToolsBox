package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.model.InstalledModRef
import com.bd2toolsbox.core.model.PlannedMod
import com.bd2toolsbox.core.model.RepackPlanBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VariantArtifactCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeValidUnityFs(file: File, payload: String) {
        val header = byteArrayOf('U'.code.toByte(), 'n'.code.toByte(), 'i'.code.toByte(), 't'.code.toByte(),
            'y'.code.toByte(), 'F'.code.toByte(), 'S'.code.toByte(), 0)
        file.outputStream().use {
            it.write(header)
            it.write(payload.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun cacheStoresAndVerifiesUnityFsOutputAndInvalidatesOnHashOrSkinChange() {
        val cache = VariantArtifactCache(tempFolder.newFolder("variant_cache"), maxEntries = 2)
        val src = tempFolder.newFile("bundle_a.bin")
        writeValidUnityFs(src, "variant-01-payload")

        val keyV1 = VariantCacheKeyInput(
            bundleName = "0123456789abcdef0123456789abcdef",
            officialHashDir = "hash_v1",
            quality = "HD",
            useAstc = true,
            mods = listOf(ModVariantFingerprint("content://mods/pack.zip#bd2variant=01", "sig1", ""))
        )
        assertTrue(cache.put(keyV1, src))
        assertTrue(cache.hasCached(keyV1))
        val fetched = cache.getVerified(keyV1)
        assertNotNull(fetched)
        assertArrayEquals(src.readBytes(), fetched!!.readBytes())

        // 游戏更新轮换了 officialHashDir 或切换了 bakedSkin 时必须自动 miss
        assertFalse(cache.hasCached(keyV1.copy(officialHashDir = "hash_v2")))
        assertFalse(cache.hasCached(keyV1.copy(mods = listOf(ModVariantFingerprint("content://mods/pack.zip#bd2variant=01", "sig1", "skin_b")))))

        // 非 UnityFS 损坏文件拒绝入库
        val bad = tempFolder.newFile("corrupt.bin").apply { writeText("not-a-bundle") }
        assertFalse(cache.put(keyV1.copy(officialHashDir = "hash_bad"), bad))
    }

    @Test
    fun cacheInvalidatesWhenEngineOrHotfixRevisionChanges() {
        val cache = VariantArtifactCache(tempFolder.newFolder("hotfix_stamp_cache"), maxEntries = 4)
        val src = tempFolder.newFile("bundle_r4.bin")
        writeValidUnityFs(src, "r4-payload")

        val keyR4 = VariantCacheKeyInput(
            bundleName = "88f0bfe521a48ea71bdf9515c25009de",
            officialHashDir = "official_hash",
            quality = "HD",
            useAstc = false,
            mods = listOf(ModVariantFingerprint("content://mods/luvencia_part2", "sig", "")),
            engineStamp = "vc52:r4",
        )
        assertTrue(cache.put(keyR4, src))
        assertTrue(cache.hasCached(keyR4))

        // 热补丁升级 r4 -> r5 或 APK 升级 vc52 -> vc53 时，旧缓存必须自动 miss
        assertFalse(cache.hasCached(keyR4.copy(engineStamp = "vc52:r5")))
        assertFalse(cache.hasCached(keyR4.copy(engineStamp = "vc53:r0")))
    }

    @Test
    fun cacheEvictsLeastRecentlyUsedEntriesBeyondMaxLimit() {
        val cache = VariantArtifactCache(tempFolder.newFolder("lru_cache"), maxEntries = 2)
        val files = (1..3).map { idx ->
            tempFolder.newFile("b$idx.bin").also { writeValidUnityFs(it, "payload-$idx") }
        }
        val keys = (1..3).map { idx ->
            VariantCacheKeyInput(
                bundleName = "bundle",
                officialHashDir = "h1",
                quality = "HD",
                useAstc = true,
                mods = listOf(ModVariantFingerprint("uri://$idx", "s$idx"))
            )
        }
        assertTrue(cache.put(keys[0], files[0]))
        Thread.sleep(15)
        assertTrue(cache.put(keys[1], files[1]))
        Thread.sleep(15)
        assertTrue(cache.put(keys[2], files[2]))

        assertNull(cache.getVerified(keys[0]))
        assertNotNull(cache.getVerified(keys[1]))
        assertNotNull(cache.getVerified(keys[2]))
    }

    @Test
    fun repackPlanBuilderReplacesOldVariantWhileKeepingOtherCharactersAndMultiPartCutscenes() {
        val sharedBundle = "shared_illust_bundle_hash"

        val oldVariant = PlannedMod(
            modUri = "content://mods/eclipse.zip#bd2variant=01_normal",
            name = "Eclipse · 01 常服",
            targetHash = sharedBundle,
            familyKey = "cutscene_char000706",
            variantGroupKey = "content://mods/eclipse.zip",
            assetKeys = setOf("cutscene_char000706.skel", "cutscene_char000706.png")
        )
        val newVariant = PlannedMod(
            modUri = "content://mods/eclipse.zip#bd2variant=02_damaged",
            name = "Eclipse · 02 战损",
            targetHash = sharedBundle,
            familyKey = "cutscene_char000706",
            variantGroupKey = "content://mods/eclipse.zip",
            assetKeys = setOf("cutscene_char000706.skel", "cutscene_char000706.png")
        )
        val otherCharacter = PlannedMod(
            modUri = "content://mods/justia.zip",
            name = "Justia",
            targetHash = sharedBundle,
            familyKey = "cutscene_char000101",
            assetKeys = setOf("cutscene_char000101.skel", "cutscene_char000101.png")
        )
        val partA = PlannedMod(
            modUri = "content://mods/part_a.zip",
            name = "Part A",
            targetHash = sharedBundle,
            familyKey = "cutscene_char004091",
            assetKeys = setOf("cutscene_char004091.skel")
        )
        val partB = PlannedMod(
            modUri = "content://mods/part_b.zip",
            name = "Part B",
            targetHash = sharedBundle,
            familyKey = "cutscene_char004091",
            assetKeys = setOf("cutscene_char004091_1.skel")
        )

        val installed = listOf(
            InstalledModRef(oldVariant.modUri, sharedBundle, oldVariant.name),
            InstalledModRef(otherCharacter.modUri, sharedBundle, otherCharacter.name),
            InstalledModRef(partA.modUri, sharedBundle, partA.name)
        )
        val available = listOf(oldVariant, newVariant, otherCharacter, partA, partB)
            .associateBy { it.modUri }

        val plan = RepackPlanBuilder.build(
            selected = listOf(newVariant, partB),
            installed = installed,
            availableByUri = available
        )

        assertEquals(1, plan.jobs.size)
        val finalUris = plan.jobs.single().mods.map { it.modUri }
        // 旧形态 01_normal 被新形态 02_damaged 自动顶替；同包其他角色 Justia 与同 familyKey 的 Part A 均完整保留！
        assertEquals(
            listOf(otherCharacter.modUri, partA.modUri, newVariant.modUri, partB.modUri),
            finalUris
        )
        assertTrue(plan.droppedInstalled.isEmpty())
    }
}
