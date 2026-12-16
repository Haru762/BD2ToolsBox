package com.bd2toolsbox.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class ModfileResolverFileNamesTest {
    @Test
    fun typoSpecialIllustrationTextureDoesNotAddConflictingModfileName() {
        val resolverNames = buildModfileResolverFileNames(
            assetFileNames = listOf("textures/sepcialillust_42_2.png"),
            modfileStems = listOf("specialillust42"),
            existingFileId = null,
        )

        assertEquals(listOf("textures/sepcialillust_42_2.png"), resolverNames)
    }

    @Test
    fun wallpaperModfileStemReplacesTextureNames() {
        assertEquals(
            listOf("pack5_title1.png"),
            buildModfileResolverFileNames(
                assetFileNames = listOf("textures/wallpaper.png"),
                modfileStems = listOf("pack5_title1"),
                existingFileId = null,
            ),
        )
    }

    @Test
    fun eventPackAtlasModfileStemReplacesTextureNames() {
        val stem = "p12002_ui_eventpackgui_atlas_eventpackgui"
        assertEquals(
            listOf("$stem.png"),
            buildModfileResolverFileNames(
                assetFileNames = listOf("textures/texture.png"),
                modfileStems = listOf(stem),
                existingFileId = null,
            ),
        )
    }
}
