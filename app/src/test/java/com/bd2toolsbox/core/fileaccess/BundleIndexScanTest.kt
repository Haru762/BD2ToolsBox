package com.bd2toolsbox.core.fileaccess

import com.bd2toolsbox.IFileService
import com.bd2toolsbox.core.engine.ModEngine
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class BundleIndexScanTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun threeWorkersReportEachCompletionAndCheckpointEveryFifty() = runBlocking {
        val names = List(105) { "bundle-$it" }
        val started = AtomicInteger()
        val active = AtomicInteger()
        val firstTeamReady = CompletableDeferred<Unit>()
        val progress = mutableListOf<Pair<Int, String>>()
        val checkpoints = mutableListOf<Int>()

        val result = withTimeout(5_000) {
            scanBundlesConcurrently(names, scan = { name ->
                assertTrue(active.incrementAndGet() <= 3)
                try {
                    if (started.incrementAndGet() == 3) firstTeamReady.complete(Unit)
                    firstTeamReady.await()
                    (name != names.last()) to "done"
                } finally {
                    active.decrementAndGet()
                }
            }, onProgress = { completed, _, name, _ ->
                progress += completed to name
            }, checkpoint = {
                checkpoints += progress.size
            })
        }

        assertEquals(104 to 1, result)
        assertEquals(names.indices.toList(), progress.map { it.first })
        assertEquals(names.toSet(), progress.map { it.second }.toSet())
        assertEquals(listOf(50, 100), checkpoints)
    }

    @Test
    fun cancellingTheScanJoinsActiveWorkersWithoutPublishingCompletion() = runBlocking {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        val ready = CompletableDeferred<Unit>()
        val reports = AtomicInteger()
        val job = launch {
            scanBundlesConcurrently(List(10) { "bundle-$it" }, scan = {
                if (started.incrementAndGet() == 3) ready.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.incrementAndGet()
                }
            }, onProgress = { _, _, _, _ -> reports.incrementAndGet() }, checkpoint = {})
        }
        withTimeout(5_000) { ready.await() }
        job.cancelAndJoin()
        assertEquals(3, started.get())
        assertEquals(3, stopped.get())
        assertEquals(0, reports.get())
    }

    @Test
    fun unavailableDescriptorFallsBackToAPathThatIsCleanedAfterScanning() = runBlocking {
        val cache = temp.newFolder()
        val service = mockk<IFileService>()
        val engine = mockk<ModEngine>()
        val path = "/shared/bundle/hash/__data"
        every { service.openReadOnly(path) } returns null
        every { service.copyFile(path, any()) } answers {
            File(secondArg<String>()).writeText("fixture")
            true
        }
        every { engine.scanSingleBundle("bundle", "hash", any(), any()) } answers {
            assertEquals("fixture", File(thirdArg<String>()).readText())
            Triple(true, 1, "ok")
        }
        every { engine.finalizeScan("files", any()) } returns (true to "ok")

        val result = runBundleIndexScan(
            service, engine, "/shared", "files", cache.path, listOf("bundle"),
            mapOf("bundle" to "hash"),
        ) { _, _, _, _ -> }

        assertEquals(Triple(true, 1, 0), result)
        assertTrue(cache.list().orEmpty().isEmpty())
    }
}
