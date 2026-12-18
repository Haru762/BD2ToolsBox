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

    @Test
    fun folderModWithTopLevelSpineAndTexturesSubdirRetainsSpineAssets() {
        val ownFiles = listOf(
            "cutscene_char060706.atlas",
            "cutscene_char060706.json",
            "cutscene_char060706.png",
            "cutscene_char060706_2.png",
            "readme.txt",
            "helper.dll",
        )
        val combinedAssets = buildFolderModfileAssetNames(
            ownFileNames = ownFiles,
            texturesDirName = "textures",
            textureFileNames = listOf("char060706_back1 new.png"),
            isModAsset = { name ->
                name.substringAfterLast('.', "").lowercase() in setOf("skel", "json", "atlas", "png", "jpg", "jpeg") ||
                    name.endsWith(".skel.bytes", ignoreCase = true) ||
                    name.endsWith(".atlas.txt", ignoreCase = true)
            },
            isNonAssetAuxiliary = { name ->
                name.substringAfterLast('.', "").lowercase() in setOf("dll", "cfg", "ini", "md", "url", "exe", "pdb", "bat", "sh")
            },
        )
        val resolverNames = buildModfileResolverFileNames(
            assetFileNames = combinedAssets,
            modfileStems = listOf("cutscene_char060706"),
            existingFileId = "char060706",
        )

        assertEquals(
            listOf(
                "cutscene_char060706.atlas",
                "cutscene_char060706.json",
                "cutscene_char060706.png",
                "cutscene_char060706_2.png",
                "textures/char060706_back1 new.png",
            ),
            resolverNames,
        )
    }

    @Test
    fun folderModWithWallpaperModfileAndTopLevelPreviewStillResolvesByModfileStem() {
        val combinedAssets = buildFolderModfileAssetNames(
            ownFileNames = listOf("preview.png"),
            texturesDirName = "textures",
            textureFileNames = listOf("wallpaper.png"),
            isModAsset = { it.endsWith(".png", ignoreCase = true) },
            isNonAssetAuxiliary = { false },
        )
        assertEquals(
            listOf("pack5_title1.png"),
            buildModfileResolverFileNames(
                assetFileNames = combinedAssets,
                modfileStems = listOf("pack5_title1"),
                existingFileId = null,
            ),
        )
    }
}
