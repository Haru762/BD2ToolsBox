package com.bd2toolsbox.core.log

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppLogTest {

    @After
    fun tearDown() {
        AppLog.clearSinksForTest()
    }

    @Test
    fun `rolling file store persists structured trace fields and rotates within budget`() {
        val dir = Files.createTempDirectory("bd2_log_test_").toFile()
        val store = RollingFileLogStore(dir, maxBytesPerFile = 1024L, maxCrashEntries = 2)
        try {
            AppLog.installSinks(listOf(store))
            AppLog.withTrace("batch#a1b2") {
                for (i in 1..25) {
                    AppLog.i(
                        "Repack",
                        "Processing mod step $i",
                        traceId = "job#$i",
                        fields = mapOf("astc" to true, "costMs" to i * 10),
                    )
                }
            }
            val text = store.readPersistedLogs()
            assertTrue("Expected combined trace id", text.contains("[batch#a1b2|job#25]"))
            assertTrue("Expected structured fields", text.contains("astc=true, costMs=250"))
            assertTrue("Expected rotation to create previous log", store.previousFile.isFile)
            assertTrue("Active file bounded by maxBytesPerFile", store.activeFile.length() <= 1024L)
        } finally {
            store.closeForTest()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `fatal crash records preserve cause chain and cap crash history entries`() {
        val dir = Files.createTempDirectory("bd2_crash_test_").toFile()
        val store = RollingFileLogStore(dir, maxBytesPerFile = 64_000L, maxCrashEntries = 2)
        try {
            AppLog.installSinks(listOf(store))
            AppLog.withTrace("job#99|char000104") {
                store.recordFatalCrash("worker-1", IllegalStateException("first boom"), "jvmHeap=40/256MB")
                store.recordFatalCrash("worker-2", IllegalArgumentException("second boom"), "jvmHeap=55/256MB")
                store.recordFatalCrash(
                    "worker-3",
                    RuntimeException("third outer", java.io.IOException("disk full ENOSPC")),
                    "jvmHeap=80/256MB internalFree=0MB",
                )
            }
            val crashes = store.readCrashHistory()
            assertFalse("Oldest crash beyond cap should be evicted", crashes.contains("first boom"))
            assertTrue("Second crash retained", crashes.contains("second boom"))
            assertTrue("Latest crash cause chain retained", crashes.contains("disk full ENOSPC"))
            assertTrue("Active trace captured in crash block", crashes.contains("job#99|char000104"))
        } finally {
            store.closeForTest()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `log redactor masks nicknames and query secrets`() {
        val masked = LogRedactor.maskNickname("Haru762")
        assertFalse(masked.contains("aru76"))
        assertTrue(masked.startsWith("Ha***2"))

        val sanitized = LogRedactor.sanitizeText("GET https://api.example.com/dl?file=a&token=secret123&sig=abcd")
        assertFalse(sanitized.contains("secret123"))
        assertFalse(sanitized.contains("abcd"))
        assertTrue(sanitized.contains("token=<redacted>"))
    }
}
