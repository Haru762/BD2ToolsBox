package com.bd2toolsbox.core.fileaccess

import android.os.RemoteException
import com.bd2toolsbox.IFileService
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BundleStatTest {
    private val sharedPath = "/game/Shared"

    private class LegacyAccess(private val listing: DirectoryListingResult) : GameFileAccess by mockk<GameFileAccess>() {
        override suspend fun listGameBundles(): DirectoryListingResult = listing

        override suspend fun statGameBundles(bundleNames: Collection<String>): DirectoryListingResult =
            super<GameFileAccess>.statGameBundles(bundleNames)
    }

    @Test fun defaultStatFiltersTheFullListingAndPreservesItsFailures() = runBlocking {
        val wanted = DirectoryEntry("wanted", "hash", 8L)
        val full = DirectoryListingResult.Success(listOf(DirectoryEntry("other"), wanted))
        val failure = DirectoryListingResult.Failure(OperationError(OperationErrorKind.IO, "I/O denied"))

        assertEquals(
            DirectoryListingResult.Success(listOf(wanted)),
            LegacyAccess(full).statGameBundles(listOf("missing", "wanted", "wanted")),
        )
        assertSame(failure, LegacyAccess(failure).statGameBundles(listOf("wanted")))
    }

    @Test fun thirtyDistinctNamesUseOneBinderCallAndDecode64BitSizes() = runBlocking {
        val service = mockk<IFileService>()
        val wanted = List(30) { "bundle-$it" }
        every { service.statBundles(sharedPath, any()) } answers {
            assertEquals(wanted, secondArg<Array<String>>().toList())
            """{"ok":true,"entries":[{"name":"bundle-29","hash":"found","size":4294967296}]}"""
        }

        val result = requestBundleStats(service, sharedPath, wanted + wanted.first()) { error("Unexpected fallback") }

        assertEquals(DirectoryListingResult.Success(listOf(DirectoryEntry("bundle-29", "found", 4294967296L))), result)
        verify(exactly = 1) { service.statBundles(sharedPath, any()) }
    }

    @Test fun chunksLargeRequestsAndDoesNotReturnPartialResultsAfterAnError() = runBlocking {
        val service = mockk<IFileService>()
        val received = mutableListOf<List<String>>()
        val wanted = List(501) { "bundle-$it" }
        every { service.statBundles(sharedPath, any()) } answers {
            received += secondArg<Array<String>>().toList()
            if (received.size == 1) """{"ok":true,"entries":[{"name":"bundle-0","hash":"first","size":8}]}"""
            else """{"ok":false,"error":"Shared directory disappeared"}"""
        }

        val result = requestBundleStats(service, sharedPath, wanted) { error("Unexpected fallback") }

        assertEquals(listOf(500, 1), received.map { it.size })
        assertEquals(wanted, received.flatten())
        result as DirectoryListingResult.Failure
        assertEquals(OperationErrorKind.IO, result.error.kind)
    }

    @Test fun unsupportedTransactionFallsBackToTheLegacyListing() = runBlocking {
        val service = mockk<IFileService>()
        val fallbackResult = DirectoryListingResult.Success(listOf(DirectoryEntry("wanted", "old", 16L)))
        var fallbackCalls = 0
        val fallback: suspend () -> DirectoryListingResult = {
            fallbackCalls++
            fallbackResult
        }
        every { service.statBundles(sharedPath, any()) } throwsMany listOf(NoSuchMethodError(), mockk<RemoteException>())

        assertSame(fallbackResult, requestBundleStats(service, sharedPath, listOf("wanted"), fallback))
        assertSame(fallbackResult, requestBundleStats(service, sharedPath, listOf("wanted"), fallback))

        every { service.statBundles(sharedPath, any()) } returns null
        assertSame(fallbackResult, requestBundleStats(service, sharedPath, listOf("wanted"), fallback))
        assertEquals(3, fallbackCalls)
    }

    @Test fun malformedReplyIsAFailureRatherThanAnEmptyListingOrFallback() = runBlocking {
        val service = mockk<IFileService>()
        every { service.statBundles(sharedPath, any()) } returns """{"ok":true,"entries":[{"name":"wanted"}]}"""

        val result = requestBundleStats(service, sharedPath, listOf("wanted")) { error("Unexpected fallback") }

        result as DirectoryListingResult.Failure
        assertEquals(OperationErrorKind.MALFORMED_DATA, result.error.kind)
    }
}
