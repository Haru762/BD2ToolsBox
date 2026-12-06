package com.bd2toolsbox.data.repository

import com.bd2toolsbox.data.model.ModDefect
import com.bd2toolsbox.data.model.ResolutionState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModContentInspectorTest {
    private val spine = listOf("char099901.skel", "char099901.atlas", "char099901.png")

    @Test
    fun rarDisguisedAsZipIsUnsupported() {
        val result = inspect(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0))
        assertEquals(ModDefect.UNSUPPORTED_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("RAR"))
    }

    @Test
    fun sevenZipDisguisedAsZipIsUnsupported() {
        val result = inspect(byteArrayOf(0x37, 0x7a, 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c))
        assertEquals(ModDefect.UNSUPPORTED_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("7z"))
    }

    @Test
    fun zeroByteFileIsCorrupt() {
        val result = inspect(byteArrayOf())
        assertEquals(ModDefect.CORRUPT_ARCHIVE, result.defect)
        assertEquals("文件大小为 0 字节（空文件）", result.reason)
    }

    @Test
    fun nonZipGarbageIsCorrupt() {
        val result = inspect("this is not a zip".toByteArray())
        assertEquals(ModDefect.CORRUPT_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("文件头不是标准 ZIP"))
    }

    @Test
    fun emptyZipIsCorrupt() {
        val result = inspect(zip(emptyList()))
        assertEquals(ModDefect.CORRUPT_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("空的 ZIP"))
    }

    @Test
    fun truncatedLocalHeaderIsCorruptEvenWhenNextEntryWouldReturnNull() {
        assertEquals(ModDefect.CORRUPT_ARCHIVE, inspect(zip(spine).copyOf(12)).defect)
    }

    @Test
    fun truncatedEntryPayloadIsCorrupt() {
        val name = "char099901.skel"
        val bytes = zip(listOf(name), stored = true)
        assertEquals(
            ModDefect.CORRUPT_ARCHIVE,
            inspect(bytes.copyOf(30 + name.toByteArray().size + 1)).defect
        )
    }

    @Test
    fun missingCentralDirectoryIsCorruptDespiteCompleteLocalEntries() {
        val bytes = zip(spine)
        val centralOffset = signatureOffset(bytes, 0x01, 0x02)
        assertTrue(centralOffset > 0)
        assertEquals(ModDefect.CORRUPT_ARCHIVE, inspect(bytes.copyOf(centralOffset)).defect)
    }

    @Test
    fun truncatedEndRecordIsCorrupt() {
        val bytes = zip(spine)
        assertEquals(ModDefect.CORRUPT_ARCHIVE, inspect(bytes.copyOf(bytes.size - 5)).defect)
    }

    @Test
    fun badEntryCrcIsCorrupt() {
        val name = "char099901.png"
        val bytes = zip(listOf(name), stored = true)
        val payloadOffset = 30 + name.toByteArray().size
        bytes[payloadOffset] = (bytes[payloadOffset].toInt() xor 0x7f).toByte()
        assertEquals(ModDefect.CORRUPT_ARCHIVE, inspect(bytes).defect)
    }

    @Test
    fun encryptedZipExplainsThatManualExtractionIsRequired() {
        val bytes = zip(spine)
        bytes[6] = (bytes[6].toInt() or 1).toByte()
        val result = inspect(bytes)
        assertEquals(ModDefect.CORRUPT_ARCHIVE, result.defect)
        assertEquals("压缩包带有密码加密，无法自动读取，请先手动解压", result.reason)
    }

    @Test
    fun archiveContainingOnlyNestedArchivesIsNested() {
        val result = inspect(zip(listOf("inner_mod.zip", "inner_mod.7z")))
        assertEquals(ModDefect.NESTED_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("inner_mod.zip、inner_mod.7z"))
    }

    @Test
    fun previewImageDoesNotHideNestedArchives() {
        for (extension in listOf("rar", "zip", "7z", "tar", "gz")) {
            val result = inspect(zip(listOf("inner_mod.$extension", "preview.jpg", "封面.png")))
            assertEquals(extension, ModDefect.NESTED_ARCHIVE, result.defect)
            assertTrue(result.reason.orEmpty().contains("inner_mod.$extension"))
        }
    }

    @Test
    fun nestedBackupsDoNotInvalidateDirectModAssets() {
        assertNull(inspect(zip(spine + "backup.zip")).defect)
        assertNull(inspect(zip(listOf("illust_01.png", "backup.rar"))).defect)
    }

    @Test
    fun zippedAndroidBundleNeedsExtraction() {
        val result = inspect(zip(listOf("abc123/__data")))
        assertEquals(ModDefect.PACKED_BUNDLE_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("<bundle>/<hash>/__data"))
    }

    @Test
    fun zippedAndroidBundleWithPreviewStillNeedsExtraction() {
        val result = inspect(zip(listOf("abc123/__data", "preview.png")))
        assertEquals(ModDefect.PACKED_BUNDLE_ARCHIVE, result.defect)
    }

    @Test
    fun bareUnityFsRenamedToZipIsNotAnUnknownSourceMod() {
        val result = inspect("UnityFS\u0000binary data".toByteArray())
        assertEquals(ModDefect.PACKED_BUNDLE_ARCHIVE, result.defect)
        assertTrue(result.reason.orEmpty().contains("裸 UnityFS"))
    }

    @Test
    fun gbkChineseZipNamesDecodeWithoutLosingAssets() {
        val names = listOf("中文目录/char000104.skel", "中文目录/char000104.atlas", "中文目录/char000104.png")
        val result = inspect(zip(names, Charset.forName("GBK")))
        assertNull(result.defect)
        assertEquals(names, result.fileNames)
        assertNull(structure(result.fileNames))
    }

    @Test
    fun gbkFallbackAlsoWorksAfterAnAsciiEntry() {
        val names = listOf("readme.txt") + spine.map { "中文目录/$it" }
        val result = inspect(zip(names, Charset.forName("GBK")))
        assertNull(result.defect)
        assertEquals(names, result.fileNames)
    }

    @Test
    fun utf8ChineseZipNamesRemainUtf8() {
        val names = spine.map { "中文目录/$it" }
        val result = inspect(zip(names))
        assertNull(result.defect)
        assertEquals(names, result.fileNames)
    }

    @Test
    fun unflaggedUtf8NamesAreTriedBeforeGbk() {
        val names = spine.map { "中文目录/$it" }
        val bytes = zip(names)
        for (index in 0 until bytes.size - 10) {
            if (bytes[index] == 0x50.toByte() && bytes[index + 1] == 0x4b.toByte()) {
                val flagHighOffset = when {
                    bytes[index + 2] == 3.toByte() && bytes[index + 3] == 4.toByte() -> index + 7
                    bytes[index + 2] == 2.toByte() && bytes[index + 3] == 1.toByte() -> index + 9
                    else -> continue
                }
                bytes[flagHighOffset] = (bytes[flagHighOffset].toInt() and 0xf7).toByte()
            }
        }
        val result = inspect(bytes)
        assertNull(result.defect)
        assertEquals(names, result.fileNames)
    }

    @Test
    fun maximumZipCommentDoesNotLookLikeTruncation() {
        val result = inspect(zip(spine, comment = "x".repeat(65535)))
        assertNull(result.defect)
        assertEquals(spine, result.fileNames)
    }

    @Test
    fun directoriesOnlyAreNotModContent() {
        assertEquals(ModDefect.NOT_MOD_CONTENT, inspect(zip(listOf("empty/"))).defect)
    }

    @Test
    fun ignoredAndUnsafeEntriesNeverProvideStructuralProof() {
        val bytes = zip(listOf("../char099901.skel", "../char099901.atlas", "__MACOSX/char099901.png"))
        val result = ModContentInspector.inspectZipStream(
            ByteArrayInputStream(bytes),
            shouldIgnoreEntry = { it.startsWith("__MACOSX/") },
            entryRejectionReason = { if (it.startsWith("../")) "unsafe" else null }
        )
        assertEquals(ModDefect.NOT_MOD_CONTENT, result.defect)
        assertTrue(result.fileNames.isEmpty())
    }

    @Test
    fun modfileMarkerSurvivesAssetIgnorePredicate() {
        val result = ModContentInspector.inspectZipStream(
            ByteArrayInputStream(zip(listOf("illust_01.modfile", "textures/001.png", "preview.jpg"))),
            shouldIgnoreEntry = { it.endsWith(".modfile") },
            entryRejectionReason = { null }
        )
        assertNull(result.defect)
        assertTrue(result.hasModfile)
        assertEquals(listOf("illust_01"), result.modfileStems)
        assertEquals(listOf("textures/001.png", "preview.jpg"), result.fileNames)
        assertNull(structure(result.fileNames, result.hasModfile))
    }

    @Test
    fun missingAtlasIsIncompleteSpineForBothFoldersAndZips() {
        val names = listOf("char009901.skel", "char009901.png")
        for (files in listOf(names, inspect(zip(names)).fileNames)) {
            val issue = structure(files)
            assertEquals(ModDefect.INCOMPLETE_SPINE, issue?.defect)
            assertTrue(issue?.reason.orEmpty().contains("缺少配套的 图集（.atlas）"))
            assertTrue(issue?.reason.orEmpty().contains("骨骼（.skel/.json）"))
            assertTrue(issue?.reason.orEmpty().contains("贴图（.png）"))
        }
    }

    @Test
    fun incompleteSpineListsEveryMissingComponent() {
        val issue = structure(listOf("mod.atlas"))
        assertEquals(ModDefect.INCOMPLETE_SPINE, issue?.defect)
        assertTrue(issue?.reason.orEmpty().contains("缺少配套的 骨骼（.skel/.json）、贴图（.png）"))
        assertEquals(ModDefect.INCOMPLETE_SPINE, structure(listOf("mod.skel", "mod.atlas"))?.defect)
    }

    @Test
    fun modfileDoesNotConcealAnIncompleteSpineSet() {
        assertEquals(ModDefect.INCOMPLETE_SPINE, structure(listOf("mod.skel"), hasModfile = true)?.defect)
    }

    @Test
    fun previewAndDocumentationFolderIsNotModContent() {
        val names = listOf("preview.jpg", "封面.png", "1.png", "readme.json")
        val result = structure(names)
        assertEquals(ModDefect.NOT_MOD_CONTENT, result?.defect)
        assertTrue(result?.reason.orEmpty().contains("preview.jpg"))
        assertEquals(ModDefect.NOT_MOD_CONTENT, structure(inspect(zip(names)).fileNames)?.defect)
        assertEquals(ModDefect.NOT_MOD_CONTENT, structure(listOf("config.json", "info.json"))?.defect)
    }

    @Test
    fun jpegOnlyFolderExplainsPngRequirement() {
        val result = structure(listOf("char009901.jpg", "preview.jpeg"))
        assertEquals(ModDefect.NOT_MOD_CONTENT, result?.defect)
        assertTrue(result?.reason.orEmpty().contains("BD2 贴图与立绘 Mod 必须为 PNG"))
    }

    @Test
    fun modfileTextureModStaysGenuinelyUnknown() {
        val names = listOf("001.png")
        assertNull(structure(names, hasModfile = true))
        val reason = ModContentInspector.describeGenuineUnknownMod(names, true, "No matching bundle found in local index")
        assertTrue(reason.contains(".modfile 配置与贴图"))
        assertTrue(reason.contains("001.png"))
        assertTrue(reason.contains("重建资源索引"))
        assertFalse(reason.contains("No matching bundle"))
    }

    @Test
    fun modfileAloneDoesNotInventTextureEvidence() {
        val result = inspect(zip(listOf("target.modfile")))
        assertNull(result.defect)
        assertTrue(result.hasModfile)
        assertNull(structure(result.fileNames, result.hasModfile))
        val reason = ModContentInspector.describeGenuineUnknownMod(result.fileNames, result.hasModfile, null)
        assertTrue(reason.contains(".modfile 配置"))
        assertFalse(reason.contains("与贴图"))
    }

    @Test
    fun completeUnindexedSpineHasActualFileEvidenceAndChineseGuidance() {
        assertNull(structure(spine))
        for (resolverReason in listOf("No matching bundle found in local index", "No matching bundle found in catalog", "Resolver failed", null)) {
            val reason = ModContentInspector.describeGenuineUnknownMod(spine, false, resolverReason)
            assertTrue(reason.contains("完整 Spine 组件"))
            spine.forEach { assertTrue(reason.contains(it)) }
            assertTrue(reason.contains("共 3 个文件"))
            assertTrue(reason.contains("重建资源索引"))
            assertFalse(reason.contains("No matching bundle"))
            assertFalse(reason.contains("Resolver failed"))
        }
    }

    @Test
    fun jsonSkeletonAndCompoundExtensionsAreSupportedCaseInsensitively() {
        assertNull(structure(listOf("MOD.JSON", "MOD.ATLAS.TXT", "MOD.PNG")))
        assertNull(structure(listOf("folder/MOD.SKEL.BYTES", "folder/MOD.ATLAS", "folder/MOD.PNG")))
    }

    @Test
    fun indexedPartialReplacementsAndResolverInvalidAreNeverOverridden() {
        for (state in listOf(ResolutionState.KNOWN, ResolutionState.MISC, ResolutionState.INVALID)) {
            for (files in listOf(listOf("char000104.png"), listOf("char000104.skel"), listOf("mod.atlas"))) {
                assertNull(ModContentInspector.inspectModStructure(files, false, state))
            }
        }
    }

    @Test
    fun bd2NamedPngsRemainUnknownWithEvidence() {
        val names = listOf(
            "char000104", "cutscene_01", "illust_01", "specialillust01", "sepcialillust01", "npc1",
            "storypack01", "pack1", "rhythm01", "ui_01", "icon_01", "bg_01", "monster01", "skill01",
            "guild01", "lobby01", "minigame01", "event01", "atlas_01", "title01", "spine01", "skeleton01"
        )
        for (name in names) {
            val files = listOf("folder/${name.uppercase()}.PNG")
            assertNull(name, structure(files))
            val reason = ModContentInspector.describeGenuineUnknownMod(files, false, null)
            assertTrue(reason.contains("BD2 命名贴图"))
            assertTrue(reason.contains("${name.uppercase()}.PNG"))
        }
        assertNotNull(structure(listOf("char123.png", "preview_char000104.png")))
    }

    @Test(expected = IOException::class)
    fun providerReadFailureIsNotMisreportedAsCorruptContent() {
        ModContentInspector.inspectZipStream(
            object : InputStream() {
                override fun read(): Int = throw IOException("provider unavailable")
            },
            shouldIgnoreEntry = { false },
            entryRejectionReason = { null }
        )
    }

    @Test
    fun sourceDefectFlagDoesNotIncludeCatalogOrConvertedBundleDefects() {
        val expected = setOf(
            ModDefect.UNSUPPORTED_ARCHIVE, ModDefect.CORRUPT_ARCHIVE, ModDefect.NESTED_ARCHIVE,
            ModDefect.PACKED_BUNDLE_ARCHIVE, ModDefect.INCOMPLETE_SPINE, ModDefect.NOT_MOD_CONTENT
        )
        assertEquals(expected, ModDefect.values().filter { it.isSourceContentDefect }.toSet())
    }

    private fun structure(names: List<String>, hasModfile: Boolean = false) =
        ModContentInspector.inspectModStructure(names, hasModfile, ResolutionState.UNKNOWN)

    private fun inspect(bytes: ByteArray) = ModContentInspector.inspectZipStream(
        ByteArrayInputStream(bytes), shouldIgnoreEntry = { false }, entryRejectionReason = { null }
    )

    private fun zip(
        names: List<String>,
        charset: Charset = Charsets.UTF_8,
        stored: Boolean = false,
        comment: String? = null
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output, charset).use { zip ->
            if (comment != null) zip.setComment(comment)
            for (name in names) {
                val payload = if (name.endsWith('/')) byteArrayOf() else "test mod payload".toByteArray()
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = payload.size.toLong()
                    entry.compressedSize = entry.size
                    entry.crc = CRC32().apply { update(payload) }.value
                }
                zip.putNextEntry(entry)
                zip.write(payload)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun signatureOffset(bytes: ByteArray, third: Int, fourth: Int): Int =
        (0 until bytes.size - 3).firstOrNull {
            bytes[it] == 0x50.toByte() && bytes[it + 1] == 0x4b.toByte() &&
                bytes[it + 2] == third.toByte() && bytes[it + 3] == fourth.toByte()
        } ?: -1
}
