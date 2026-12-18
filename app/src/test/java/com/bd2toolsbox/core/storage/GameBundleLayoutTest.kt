package com.bd2toolsbox.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class GameBundleLayoutTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun convertedLayoutUsesBundleHashAndData() {
        val root = temp.newFolder("Shared")
        val file = GameBundleLayout.dataFile(root, "bundle-a", "hash-a")
        assertEquals("__data", file.name)
        assertTrue(file.absolutePath.replace('\\', '/').endsWith("Shared/bundle-a/hash-a/__data"))
    }

    @Test
    fun missingHashDirPutsDataDirectlyUnderBundle() {
        val root = temp.newFolder("Shared")
        val file = GameBundleLayout.dataFile(root, "bundle-a", null)
        assertTrue(file.absolutePath.replace('\\', '/').endsWith("Shared/bundle-a/__data"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pathEscapeInBundleNameIsRejected() {
        GameBundleLayout.dataFile(temp.newFolder("Shared"), "..", "hash-a")
    }

    @Test
    fun remoteDataPathUsesForwardSlashesUnderSharedRoot() {
        val path = GameBundleLayout.remoteDataPath(
            "/storage/emulated/0/Android/data/game/files/UnityCache/Shared",
            "bundle-a",
            "hash-a"
        )
        assertEquals(
            "/storage/emulated/0/Android/data/game/files/UnityCache/Shared/bundle-a/hash-a/__data",
            path,
        )
        assertTrue(!path.contains(".."))
    }

    @Test
    fun remoteDataPathHandlesTrailingSlashAndNullHashDir() {
        assertEquals(
            "/storage/emulated/0/Android/data/game/files/UnityCache/Shared/bundle-a/__data",
            GameBundleLayout.remoteDataPath(
                "/storage/emulated/0/Android/data/game/files/UnityCache/Shared/",
                "bundle-a",
                null,
            ),
        )
    }

    @Test
    fun remoteDataPathDoesNotTouchLocalFilesystemOrFailOnBrokenAncestor() {
        // Broken symlink reproduces Android 11-16 FUSE behavior where Files.exists(NOFOLLOW_LINKS)
        // observes a dentry for Android/data/<game> while toRealPath() fails with NoSuchFileException.
        val sandbox = temp.newFolder("fuse-sim")
        val brokenPkg = File(sandbox, "com.neowizgames.game.browndust2").toPath()
        val missingTarget = File(sandbox, "nonexistent-fuse-target").toPath()
        try {
            Files.createSymbolicLink(brokenPkg, missingTarget)
        } catch (_: UnsupportedOperationException) {
            return
        } catch (_: java.io.IOException) {
            return
        }
        val remoteRoot = "${brokenPkg.toAbsolutePath()}/files/UnityCache/Shared"
        val resolved = GameBundleLayout.remoteDataPath(
            remoteRoot,
            "21ae151a4c1f361fe60f0968a3ec8a72",
            "09895cc256e21ebfd4626d839592ff86",
        )
        assertTrue(
            resolved.endsWith(
                "/com.neowizgames.game.browndust2/files/UnityCache/Shared/" +
                    "21ae151a4c1f361fe60f0968a3ec8a72/09895cc256e21ebfd4626d839592ff86/__data"
            )
        )
    }

    @Test
    fun remoteDataPathRejectsTraversalAndMultiSegmentInputs() {
        val root = "/storage/emulated/0/Android/data/game/files/UnityCache/Shared"
        val badSegments = listOf("", ".", "..", "../x", "a/b", "a\\b", "C:foo", "bad\u0000name")
        for (bad in badSegments) {
            try {
                GameBundleLayout.remoteDataPath(root, bad, "hash-a")
                fail("Expected bundleName '$bad' to be rejected")
            } catch (_: IllegalArgumentException) {
            }
            if (bad.isNotEmpty()) {
                try {
                    GameBundleLayout.remoteDataPath(root, "bundle-a", bad)
                    fail("Expected hashDir '$bad' to be rejected")
                } catch (_: IllegalArgumentException) {
                }
            }
        }
        for (badRoot in listOf("", "   ", "/", "/storage/../etc", "/storage/a\u0000b")) {
            try {
                GameBundleLayout.remoteDataPath(badRoot, "bundle-a", "hash-a")
                fail("Expected sharedRoot '$badRoot' to be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
