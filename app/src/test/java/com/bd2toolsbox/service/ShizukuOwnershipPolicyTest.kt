package com.bd2toolsbox.service

import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShizukuOwnershipPolicyTest {
    @get:Rule val temp = TemporaryFolder()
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

    @Test fun shellCanOverwriteWhenFuseAllowsReadWriteOpenDespiteCanWriteFalse() {
        val parent = entry("2750", directory = true)
        val target = entry("0660", parent = parent)
        // Android 14-16 can report the game's u0_aXXX_ext group to faccessat, not the shell's group.
        every { target.canWrite() } returns false
        assertFalse(target.canWrite())
        assertTrue(canProcessWriteTarget(
            target, 2000,
            isFileWritable = { assertSame(target, it); true },
            isDirCreatable = { _, _ -> error("An existing file must not require directory creation") },
        ))
    }

    @Test fun onlyRootCanOverwriteReadOnlyFiles() {
        val target = entry("0440")
        assertFalse(canProcessWriteTarget(target, 2000, isFileWritable = { false }))
        assertTrue(canProcessWriteTarget(target, 0, isFileWritable = { error("Root must not probe") }))
    }

    @Test fun missingFileAndSubdirectoriesRequireWritableExistingAncestorForShell() {
        for (mode in listOf("0550", "0750", "2750", "0770")) {
            val ancestor = entry(mode, directory = true)
            val missingDir = entry("0000", exists = false, parent = ancestor)
            for (parent in listOf(ancestor, missingDir)) {
                val target = entry("0000", exists = false, parent = parent)
                assertEquals(mode, mode == "0770", canProcessWriteTarget(
                    target, 2000,
                    isFileWritable = { error("A missing target must not be opened") },
                    isDirCreatable = { dir, needSubdirectory ->
                        assertSame(ancestor, dir)
                        assertEquals(parent === missingDir, needSubdirectory)
                        dir.canWrite()
                    },
                ))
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

    @Test fun readWriteProbeDoesNotModifyBytesOrLength() {
        val bytes = byteArrayOf(0, 17, -1, 0, 42)
        val target = temp.newFile("__data").apply { writeBytes(bytes) }
        assertTrue(probeFileOpenReadWrite(target))
        assertEquals(bytes.size.toLong(), target.length())
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun createProbesLeaveNoFilesOrDirectoriesBehind() {
        val dir = temp.newFolder("game-cache")
        File(dir, "__data").writeText("original")
        assertTrue(probeDirCanCreate(dir, needSubdirectory = false))
        assertTrue(probeDirCanCreate(dir, needSubdirectory = true))
        assertEquals(listOf("__data"), dir.list()?.toList())
    }

    @Test fun writeFallbackUsesTheSameOpenProbeWhenItCannotStageBesideTheTarget() {
        val backing = temp.newFile("__data").apply { writeText("original bundle") }
        val unavailableParent = object : File(temp.root, "unavailable") {
            override fun isDirectory() = true
        }
        val target = object : File(backing.path) {
            override fun getParentFile() = unavailableParent
            override fun canWrite() = false
        }
        AtomicFileWriter(::probeFileOpenReadWrite).write(target) { it.write("new bundle".toByteArray()) }
        assertEquals("new bundle", backing.readText())
    }
}
