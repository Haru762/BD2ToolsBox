package com.bd2toolsbox.core.fileaccess

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.bd2toolsbox.IFileService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShizukuServiceHelpersTest {
    @get:Rule val temp = TemporaryFolder()
    private val service = mockk<IFileService>()
    private val gamePath = "/game/Shared/selected/hash/__data"

    @Test fun lastServiceErrorReturnsTrimmedNonBlankText() {
        every { service.lastError() } returns "  IOException: permission denied\n"

        assertEquals("IOException: permission denied", queryLastServiceError(service))
    }

    @Test fun lastServiceErrorIgnoresNullAndBlankReplies() {
        every { service.lastError() } returnsMany listOf(null, "", " \t\n")

        repeat(3) { assertNull(queryLastServiceError(service)) }
    }

    @Test fun lastServiceErrorToleratesRemoteLegacyAndUnexpectedFailures() {
        every { service.lastError() } throwsMany listOf(
            mockk<RemoteException>(), NoSuchMethodError(), IllegalStateException("disconnected"),
        )

        repeat(3) { assertNull(queryLastServiceError(service)) }
    }

    @Test fun descriptorCopySucceedsWithoutAskingShellToWriteTheCache() = runBlocking {
        val descriptor = mockk<ParcelFileDescriptor>(relaxUnitFun = true)
        val destination = File(temp.newFolder("recovery-obs-test"), "__data")
        every { service.openReadOnly(gamePath) } returns descriptor
        var descriptorCopies = 0

        val copied = copyRemoteGameFileToLocal(service, gamePath, destination) { fd, target ->
            descriptorCopies++
            assertSame(descriptor, fd)
            assertEquals(destination.absoluteFile, target)
            target.writeText("game bytes")
            true
        }

        assertTrue(copied)
        assertEquals(1, descriptorCopies)
        assertEquals("game bytes", destination.readText())
        verify(exactly = 1) { service.openReadOnly(gamePath) }
        verify(exactly = 1) { descriptor.close() }
        verify(exactly = 0) { service.copyFile(any(), any()) }
    }

    @Test fun unavailableDescriptorFallsBackToTheServiceCopyResult() = runBlocking {
        val destination = File(temp.root, "__data")
        every { service.openReadOnly(gamePath) } returns null

        for (expected in listOf(true, false)) {
            every { service.copyFile(gamePath, destination.absolutePath) } returns expected
            assertEquals(expected, copyRemoteGameFileToLocal(service, gamePath, destination) { _, _ ->
                error("A missing descriptor must not be copied")
            })
        }

        verify(exactly = 2) { service.openReadOnly(gamePath) }
        verify(exactly = 2) { service.copyFile(gamePath, destination.absolutePath) }
        verifyOrder {
            service.openReadOnly(gamePath)
            service.copyFile(gamePath, destination.absolutePath)
            service.openReadOnly(gamePath)
            service.copyFile(gamePath, destination.absolutePath)
        }
    }

    @Test fun failedDescriptorCopyClosesTheDescriptorBeforeFallingBack() = runBlocking {
        val descriptor = mockk<ParcelFileDescriptor>(relaxUnitFun = true)
        val destination = File(temp.root, "__data")
        every { service.openReadOnly(gamePath) } returns descriptor
        every { service.copyFile(gamePath, destination.absolutePath) } returns true

        assertTrue(copyRemoteGameFileToLocal(service, gamePath, destination) { fd, target ->
            assertSame(descriptor, fd)
            assertEquals(destination.absoluteFile, target)
            false
        })

        verify(exactly = 1) { descriptor.close() }
        verify(exactly = 1) { service.copyFile(gamePath, destination.absolutePath) }
        verifyOrder {
            service.openReadOnly(gamePath)
            descriptor.close()
            service.copyFile(gamePath, destination.absolutePath)
        }
    }

    @Test fun cancellationAfterDescriptorCopyClosesItAndPreventsFallback() = runBlocking {
        val descriptor = mockk<ParcelFileDescriptor>(relaxUnitFun = true)
        every { service.openReadOnly(gamePath) } returns descriptor

        val task = launch {
            copyRemoteGameFileToLocal(service, gamePath, File(temp.root, "__data")) { _, _ ->
                currentCoroutineContext().cancel()
                false
            }
        }
        task.join()

        assertTrue(task.isCancelled)
        verify(exactly = 1) { descriptor.close() }
        verify(exactly = 0) { service.copyFile(any(), any()) }
    }
}
