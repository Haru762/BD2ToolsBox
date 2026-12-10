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

        // 差分形态必须保留 Base 的 skel/atlas/_2.png，且差分 png 排在最后覆盖 Base 的同名主贴图
        val blackStocking = slices[1]
        assertEquals(4, blackStocking.entryPaths.size)
        assertEquals("黑丝图层/cutscene_char000706.png", blackStocking.entryPaths.last())
        assertTrue(blackStocking.entryPaths.none { it == "Base/cutscene_char000706.png" })
        assertTrue(blackStocking.entryPaths.contains("Base/cutscene_char000706_2.png"))
    }
}
