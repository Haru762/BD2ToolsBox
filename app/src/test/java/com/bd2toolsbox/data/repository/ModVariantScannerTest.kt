package com.bd2toolsbox.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModVariantScannerTest {

    @Test
    fun singleVariantArchiveReturnsEmptySoLegacyBehaviorRemainsUnchanged() {
        val entries = listOf(
            "Eclipse_Bunny/cutscene_char000706.skel",
            "Eclipse_Bunny/cutscene_char000706.atlas",
            "Eclipse_Bunny/cutscene_char000706.png"
        )
        assertTrue(ModVariantScanner.analyzeEntries(entries).isEmpty())
    }

    @Test
    fun modfileWithTexturesSubdirIsNotMistakenForTwoVariants() {
        val assets = listOf("Affection_Mod/textures/specialillust01_1.png")
        val modfiles = listOf("Affection_Mod/SpecialIllust01.modfile")
        assertTrue(ModVariantScanner.analyzeEntries(assets, modfiles).isEmpty())
    }

    @Test
    fun parallelCompleteSubdirectoriesSplitIntoCleanlyLabeledVariantsAndSkipOldBackup() {
        val entries = listOf(
            "Eclipse_Pack/01_常服/cutscene_char000706.skel",
            "Eclipse_Pack/01_常服/cutscene_char000706.atlas",
            "Eclipse_Pack/01_常服/cutscene_char000706.png",
            "Eclipse_Pack/02_战损破衣/cutscene_char000706.skel",
            "Eclipse_Pack/02_战损破衣/cutscene_char000706.atlas",
            "Eclipse_Pack/02_战损破衣/cutscene_char000706.png",
            "Eclipse_Pack/03_无遮挡/cutscene_char000706.skel",
            "Eclipse_Pack/03_无遮挡/cutscene_char000706.atlas",
            "Eclipse_Pack/03_无遮挡/cutscene_char000706.png",
            "Eclipse_Pack/.old/cutscene_char000706.png"
        )

        val slices = ModVariantScanner.analyzeEntries(entries)
        assertEquals(3, slices.size)
        assertEquals(listOf("01 常服", "02 战损破衣", "03 无遮挡"), slices.map { it.label })
        assertTrue(slices.all { it.fileNames.size == 3 })
    }

    @Test
    fun unnamedNumericAndDefaultFoldersNormalizeToCleanSequentialLabelsAndPickPreviewImage() {
        val entries = listOf(
            "Pack/1/preview.jpg",
            "Pack/1/cutscene_char000706.skel",
            "Pack/1/cutscene_char000706.atlas",
            "Pack/1/cutscene_char000706.png",
            "Pack/2/cutscene_char000706.skel",
            "Pack/2/cutscene_char000706.atlas",
            "Pack/2/cutscene_char000706.png",
            "Pack/新建文件夹/cutscene_char000706.skel",
            "Pack/新建文件夹/cutscene_char000706.atlas",
            "Pack/新建文件夹/cutscene_char000706.png"
        )

        val slices = ModVariantScanner.analyzeEntries(entries)
        assertEquals(3, slices.size)
        assertEquals(listOf("形态 1", "形态 2", "形态 3"), slices.map { it.label })
        assertEquals(listOf("1/", "2/", "新建文件夹/"), slices.map { it.originDir })
        // 形态 1 优先提取专门的 preview.jpg，形态 2 自动定位主贴图 png
        assertEquals("Pack/1/preview.jpg", slices[0].previewEntryPath)
        assertEquals("Pack/2/cutscene_char000706.png", slices[1].previewEntryPath)
        // preview.jpg 不污染传给 Resolver 的 Spine 资产列表
        assertEquals(3, slices[0].fileNames.size)
    }

    @Test
    fun basePlusDiffPatchSubdirectoriesSynthesizeCompleteOrderedVariantSlices() {
        val entries = listOf(
            "Base/cutscene_char000706.skel",
            "Base/cutscene_char000706.atlas",
            "Base/cutscene_char000706.png",
            "Base/cutscene_char000706_2.png",
            "黑丝图层/cutscene_char000706.png",
            "裸足替换/cutscene_char000706.png"
        )

        val slices = ModVariantScanner.analyzeEntries(entries)
        assertEquals(3, slices.size)
        assertEquals("默认原版", slices[0].label)
        assertEquals("黑丝图层", slices[1].label)
        assertEquals("裸足替换", slices[2].label)

        val blackStocking = slices[1]
        assertEquals(4, blackStocking.entryPaths.size)
        assertEquals("黑丝图层/cutscene_char000706.png", blackStocking.entryPaths.last())
        assertEquals("黑丝图层/cutscene_char000706.png", blackStocking.previewEntryPath)
        assertTrue(blackStocking.entryPaths.none { it == "Base/cutscene_char000706.png" })
        assertTrue(blackStocking.entryPaths.contains("Base/cutscene_char000706_2.png"))
    }
}
