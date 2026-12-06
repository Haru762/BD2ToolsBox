package com.bd2toolsbox.service

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShizukuOwnershipPolicyTest {
    private val gameUid = 10123

    @Test fun matchingUidKeepsEveryPermissionModeForRootAndShell() {
        for (processUid in listOf(0, 2000)) {
            for (mode in listOf(0, 0x81b0, 0x8180, 0x41c0, 0x41e8, 0xffff)) {
                assertSame(PostChownAction.KeepAsIs, decidePostChownAction(processUid, gameUid, gameUid, mode))
            }
        }
    }

    @Test fun shellOwnedFilesBecomeReadableWithoutLosingExistingWritePermissions() {
        assertEquals(
            PostChownAction.EnsureReadableByGame(0b110_110_100, false),
            decidePostChownAction(2000, gameUid, 2000, 0x81b0),
        )
        assertEquals(
            PostChownAction.EnsureReadableByGame(0b110_100_100, false),
            decidePostChownAction(2000, gameUid, 2000, 0x8180),
        )
    }

    @Test fun shellOwnedDirectoriesBecomeReadableAndTraversable() {
        for (mode in listOf(0x41c0, 0x41e8)) {
            assertEquals(
                PostChownAction.EnsureReadableByGame(0b111_101_101, true),
                decidePostChownAction(2000, gameUid, 2000, mode),
            )
        }
    }

    @Test fun rootMustFailWhenOwnershipWasNotPreserved() {
        for (mode in listOf(0x81b0, 0x41c0)) {
            assertSame(PostChownAction.Fail, decidePostChownAction(0, gameUid, 2000, mode))
        }
    }

    // Model the shell group's access result, independent of the JVM runner's UID/OS.
    private fun entry(mode: String, directory: Boolean = false, exists: Boolean = true, parent: File? = null): File =
        mockk<File>().also { file ->
            every { file.absoluteFile } returns file
            every { file.exists() } returns exists
            every { file.isFile } returns (exists && !directory)
            every { file.isDirectory } returns (exists && directory)
            every { file.canWrite() } returns (mode.toInt(8) and 0b000_010_000 != 0)
            every { file.parentFile } returns parent
        }

    @Test fun shellCanOverwriteExistingWritableFileEvenInReadOnlyDirectory() {
        val parent = entry("2750", directory = true)
        assertTrue(canProcessWriteTarget(entry("0660", parent = parent), 2000))
    }

    @Test fun onlyRootCanOverwriteReadOnlyFiles() {
        val target = entry("0440")
        assertFalse(canProcessWriteTarget(target, 2000))
        assertTrue(canProcessWriteTarget(target, 0))
    }

    @Test fun missingFileAndSubdirectoriesRequireWritableExistingAncestorForShell() {
        for (mode in listOf("0550", "0750", "2750", "0770")) {
            val ancestor = entry(mode, directory = true)
            val missingDir = entry("0000", exists = false, parent = ancestor)
            for (parent in listOf(ancestor, missingDir)) {
                val target = entry("0000", exists = false, parent = parent)
                assertEquals(mode, mode == "0770", canProcessWriteTarget(target, 2000))
                assertTrue(mode, canProcessWriteTarget(target, 0))
            }
        }
    }

    @Test fun directoriesAndMissingTargetsWithoutDirectoryAncestorsAreRejectedEvenForRoot() {
        val targets = listOf(
            entry("0770", directory = true),
            entry("0000", exists = false),
            entry("0000", exists = false, parent = entry("0660")),
            entry("0000", exists = false, parent = entry("0000", exists = false)),
        )
        for (uid in listOf(0, 2000)) {
            for (target in targets) assertFalse(canProcessWriteTarget(target, uid))
        }
    }
}
