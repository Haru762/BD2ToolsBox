package com.bd2toolsbox.core.fileaccess.localadb

import com.bd2toolsbox.service.LocalAdbBridgeMain
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class LocalAdbBridgeProtocolAndServerTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun readyLineRoundTripsAndIgnoresPrefixNoise() {
        val formatted = LocalAdbBridgeProtocol.formatReadyLine(port = 43210, uid = 2000, pid = 9876, protocolVersion = 1)
        val parsed = LocalAdbBridgeProtocol.parseReadyLine("ART warning prefix $formatted")
        assertEquals(LocalAdbBridgeProtocol.ReadyLine(43210, 2000, 9876, 1), parsed)
        assertNull(LocalAdbBridgeProtocol.parseReadyLine("BD2_BRIDGE_READY port=99999 uid=2000 pid=1 proto=1"))
        assertNull(LocalAdbBridgeProtocol.parseReadyLine("unrelated output"))
    }

    @Test
    fun pathPolicyAllowsGameAndAppDirsAndBlocksTraversalAndArbitraryPaths() {
        assertTrue(LocalAdbBridgePolicy.isAllowedPath("/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared/abc/def/__data"))
        assertTrue(LocalAdbBridgePolicy.isAllowedPath("/storage/emulated/0/Android/data/com.bd2toolsbox/cache/stage/x"))
        assertTrue(LocalAdbBridgePolicy.isAllowedPath("/sdcard/Download/Shared/foo"))

        assertFalse(LocalAdbBridgePolicy.isAllowedPath("/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/../../../etc/passwd"))
        assertFalse(LocalAdbBridgePolicy.isAllowedPath("/data/system/packages.xml"))
        assertFalse(LocalAdbBridgePolicy.isAllowedPath("/storage/emulated/0/DCIM/Camera/secret.jpg"))
        assertFalse(LocalAdbBridgePolicy.isAllowedPath("relative/path"))
        assertFalse(LocalAdbBridgePolicy.isAllowedPath(""))

        assertTrue(LocalAdbBridgePolicy.isAllowedForceStopPackage("com.neowizgames.game.browndust2"))
        assertFalse(LocalAdbBridgePolicy.isAllowedForceStopPackage("com.android.systemui"))
        assertFalse(LocalAdbBridgePolicy.isAllowedForceStopPackage("com.bd2toolsbox"))
    }

    @Test
    fun bridgeServerAndClientRoundTripAuthStreamingAndOps() {
        val allowedRoot = temp.newFolder("sandbox_root")
        val remoteFile = File(allowedRoot, "big_bundle.bin")
        val payload = ByteArray(256 * 1024 + 137).also { Random(42L).nextBytes(it) }
        remoteFile.writeBytes(payload)

        var gameRunning = true
        var lastCopiedPair: Pair<String, String>? = null
        val ops = object : LocalAdbBridgeMain.Operations {
            override fun processUid(): Int = 2000
            override fun lastError(): String? = "sample_error"
            override fun drainDiagnosticLogs(): String = "[log] line1\n[log] line2"
            override fun canWriteTarget(destFilePath: String): Boolean = destFilePath.endsWith("__data")
            override fun copyFile(sourcePath: String, destPath: String): Boolean {
                lastCopiedPair = sourcePath to destPath
                return true
            }
            override fun copyDirectory(sourceDirPath: String, destDirPath: String): Boolean {
                lastCopiedPair = sourceDirPath to destDirPath
                return true
            }
            override fun listBundleDirectoryPaged(sharedDirPath: String, offset: Int, limit: Int): String =
                """{"ok":true,"entries":[{"name":"b1","hash":"h1","size":123}]}"""
            override fun statBundles(sharedDirPath: String, bundleNames: Array<String>): String =
                """{"ok":true,"entries":[{"name":"${bundleNames.firstOrNull().orEmpty()}","hash":"h1","size":123}]}"""
            override fun isPackageRunning(packageName: String): Boolean =
                packageName == LocalAdbBridgePolicy.GAME_PACKAGE && gameRunning
            override fun forceStopPackage(packageName: String): Boolean {
                if (packageName == LocalAdbBridgePolicy.GAME_PACKAGE) {
                    gameRunning = false
                    return true
                }
                return false
            }
        }

        val token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val server = LocalAdbBridgeMain.BridgeServer(
            token = token,
            ops = ops,
            extraAllowedRoots = listOf(allowedRoot.absolutePath),
        )
        val port = server.bind()
        val serverThread = Thread { server.serveLoop() }.apply {
            isDaemon = true
            start()
        }
        try {
            val badClient = LocalAdbBridgeClient(port, "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")
            assertFalse(badClient.ping())
            assertNull(badClient.processUid())

            val client = LocalAdbBridgeClient(port, token)
            assertTrue(client.ping())
            assertEquals(2000, client.processUid())
            assertEquals("sample_error", client.lastError())
            assertEquals("[log] line1\n[log] line2", client.drainDiagnosticLogs())

            val gameBundlePath = "${allowedRoot.absolutePath}/__data"
            assertTrue(client.canWriteTarget(gameBundlePath))
            assertFalse(client.canWriteTarget("/etc/hosts"))

            assertTrue(client.copyFile(remoteFile.absolutePath, "${allowedRoot.absolutePath}/dst.bin"))
            assertEquals(remoteFile.absolutePath to "${allowedRoot.absolutePath}/dst.bin", lastCopiedPair)
            assertFalse(client.copyFile("/etc/hosts", "${allowedRoot.absolutePath}/dst.bin"))

            val listJson = client.listBundleDirectoryPaged(allowedRoot.absolutePath, 0, 500)
            assertTrue(listJson.contains("\"name\":\"b1\""))
            val statJson = client.statBundles(allowedRoot.absolutePath, listOf("b1"))
            assertTrue(statJson.contains("\"name\":\"b1\""))

            val streamedDest = File(temp.root, "streamed_out.bin")
            assertTrue(client.readFileToLocal(remoteFile.absolutePath, streamedDest))
            assertArrayEquals(payload, streamedDest.readBytes())
            assertFalse(client.readFileToLocal("/etc/passwd", File(temp.root, "nope.bin")))

            // Verify OP_READ_FILE_RANGE persistent session: prefetch hit + tail range + policy rejection
            val opened = client.openRangeSession(remoteFile.absolutePath, initialPrefetchBytes = 32 * 1024)
            assertTrue("Expected Opened, got $opened", opened is LocalAdbBridgeClient.RangeOpenResult.Opened)
            (opened as LocalAdbBridgeClient.RangeOpenResult.Opened).session.use { session ->
                assertEquals(payload.size.toLong(), session.fileSize)
                assertArrayEquals(payload.copyOfRange(0, 4096), session.readRange(0, 4096))
                assertArrayEquals(payload.copyOfRange(1024, 9216), session.readRange(1024, 8192))
                val tailOff = payload.size - 1024
                assertArrayEquals(payload.copyOfRange(tailOff, payload.size), session.readRange(tailOff.toLong(), 2048))
                val midOff = 128 * 1024 + 7
                assertArrayEquals(payload.copyOfRange(midOff, midOff + 5000), session.readRange(midOff.toLong(), 5000))
            }
            assertTrue(
                client.openRangeSession("/etc/passwd") is LocalAdbBridgeClient.RangeOpenResult.Unavailable
            )

            assertTrue(client.isPackageRunning(LocalAdbBridgePolicy.GAME_PACKAGE))
            assertFalse(client.forceStopPackage("com.android.settings"))
            assertTrue(client.forceStopPackage(LocalAdbBridgePolicy.GAME_PACKAGE))
            assertFalse(client.isPackageRunning(LocalAdbBridgePolicy.GAME_PACKAGE))

            assertTrue(client.shutdown())
            serverThread.join(2_000L)
            assertFalse(client.ping(timeoutMs = 300))
        } finally {
            server.stop()
        }
    }
}
