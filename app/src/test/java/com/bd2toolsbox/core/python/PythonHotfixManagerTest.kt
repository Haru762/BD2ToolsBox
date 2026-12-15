package com.bd2toolsbox.core.python

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonHotfixManagerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun generateEcP256KeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    private fun spkiBase64(kp: KeyPair): String =
        Base64.getEncoder().encodeToString(kp.public.encoded)

    private fun signBase64(kp: KeyPair, payload: ByteArray): String {
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(payload)
            sign()
        }
        return Base64.getEncoder().encodeToString(sig)
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }

    private fun buildPatchZip(
        targetFile: File,
        keyPair: KeyPair,
        targetVersionCode: Long,
        revision: Int,
        files: Map<String, String>,
        tamperedZipEntries: Map<String, String> = files,
        rawExtraEntries: Map<String, ByteArray> = emptyMap(),
    ): File {
        val filesJson = files.entries.joinToString(",") { (k, v) ->
            "\"$k\":\"${sha256Hex(v.toByteArray(Charsets.UTF_8))}\""
        }
        val manifestBytes = """
            {
              "schemaVersion": 1,
              "targetVersionCode": $targetVersionCode,
              "revision": $revision,
              "note": "unit-test-patch",
              "files": {$filesJson}
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val sigText = signBase64(keyPair, manifestBytes)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("manifest.sig"))
            zos.write(sigText.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            for ((rel, body) in tamperedZipEntries) {
                zos.putNextEntry(ZipEntry("files/$rel"))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            for ((rawName, rawBytes) in rawExtraEntries) {
                zos.putNextEntry(ZipEntry(rawName))
                zos.write(rawBytes)
                zos.closeEntry()
            }
        }
        targetFile.writeBytes(baos.toByteArray())
        return targetFile
    }

    @Test
    fun signedHotfixInstallsUpgradesAndAutoExpiresOnApkVersionBump() {
        val filesDir = temp.newFolder("files")
        val kp = generateEcP256KeyPair()
        val pubB64 = spkiBase64(kp)

        val r1Zip = buildPatchZip(
            targetFile = temp.newFile("BD2-ToolsBox-pypatch-vc45-r1.zip"),
            keyPair = kp,
            targetVersionCode = 45L,
            revision = 1,
            files = mapOf(
                "resolver.py" to "REV = 1\n",
                "repacker/repacker.py" to "REPACK_REV = 1\n",
            ),
        )
        val installedR1 = PythonHotfixManager.installVerifiedArchive(filesDir, r1Zip, 45L, pubB64)
        assertEquals(1, installedR1.revision)
        assertEquals("45:1", PythonHotfixManager.activeStamp(filesDir, 45L))
        assertEquals("REV = 1\n", File(installedR1.overlayDir, "resolver.py").readText())
        assertEquals("REPACK_REV = 1\n", File(installedR1.overlayDir, "repacker/repacker.py").readText())

        // Replay or downgrade must be rejected
        assertThrows(IllegalArgumentException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, r1Zip, 45L, pubB64)
        }

        // Smooth upgrade to r2 cleans up r1 dir
        val r2Zip = buildPatchZip(
            targetFile = temp.newFile("BD2-ToolsBox-pypatch-vc45-r2.zip"),
            keyPair = kp,
            targetVersionCode = 45L,
            revision = 2,
            files = mapOf("resolver.py" to "REV = 2\n"),
        )
        val installedR2 = PythonHotfixManager.installVerifiedArchive(filesDir, r2Zip, 45L, pubB64)
        assertEquals(2, installedR2.revision)
        assertFalse("Old r1 directory should be pruned", installedR1.overlayDir.exists())
        assertTrue(installedR2.overlayDir.isDirectory)

        // Upgrading APK to versionCode=46 automatically expires and purges vc45 overlays
        assertNull(PythonHotfixManager.resolveActiveOverlay(filesDir, 46L))
        assertFalse("Old vc45 directory must be purged after APK upgrade", installedR2.overlayDir.exists())
        assertEquals("", PythonHotfixManager.activeStamp(filesDir))
    }

    @Test
    fun forgedSignatureTamperedPayloadDisallowedPathsAndVersionMismatchAreRejected() {
        val filesDir = temp.newFolder("files")
        val trustedKp = generateEcP256KeyPair()
        val attackerKp = generateEcP256KeyPair()
        val trustedPub = spkiBase64(trustedKp)

        // 1. Signed by attacker key
        val forgedZip = buildPatchZip(
            targetFile = temp.newFile("forged.zip"),
            keyPair = attackerKp,
            targetVersionCode = 45L,
            revision = 1,
            files = mapOf("resolver.py" to "EVIL = True\n"),
        )
        assertThrows(SecurityException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, forgedZip, 45L, trustedPub)
        }

        // 2. Valid signature on manifest, but payload .py modified inside zip
        val tamperedZip = buildPatchZip(
            targetFile = temp.newFile("tampered.zip"),
            keyPair = trustedKp,
            targetVersionCode = 45L,
            revision = 1,
            files = mapOf("resolver.py" to "SAFE = True\n"),
            tamperedZipEntries = mapOf("resolver.py" to "SAFE = False\n"),
        )
        assertThrows(SecurityException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, tamperedZip, 45L, trustedPub)
        }

        // 3. Disallowed vendor/ override or non-.py entry
        val vendorZip = buildPatchZip(
            targetFile = temp.newFile("vendor.zip"),
            keyPair = trustedKp,
            targetVersionCode = 45L,
            revision = 1,
            files = mapOf("vendor/UnityPy/__init__.py" to "X = 1\n"),
        )
        assertThrows(SecurityException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, vendorZip, 45L, trustedPub)
        }

        // 4. Target versionCode mismatch
        val wrongVcZip = buildPatchZip(
            targetFile = temp.newFile("wrong_vc.zip"),
            keyPair = trustedKp,
            targetVersionCode = 44L,
            revision = 1,
            files = mapOf("resolver.py" to "X = 1\n"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, wrongVcZip, 45L, trustedPub)
        }

        assertNull("No failed archive may leave an active overlay", PythonHotfixManager.resolveActiveOverlay(filesDir, 45L))
    }

    @Test
    fun brokenRevisionCircuitBreakerRollsBackAndBlocksReinstallUntilNextRevision() {
        val filesDir = temp.newFolder("files")
        val kp = generateEcP256KeyPair()
        val pub = spkiBase64(kp)

        val r1Zip = buildPatchZip(
            targetFile = temp.newFile("r1.zip"),
            keyPair = kp,
            targetVersionCode = 45L,
            revision = 1,
            files = mapOf("resolver.py" to "X = 1\n"),
        )
        PythonHotfixManager.installVerifiedArchive(filesDir, r1Zip, 45L, pub)
        assertNotNull(PythonHotfixManager.resolveActiveOverlay(filesDir, 45L))

        // Simulate runtime import failure triggering circuit breaker
        PythonHotfixManager.markRevisionBroken(filesDir, 45L, 1, "SyntaxError")
        assertNull(PythonHotfixManager.resolveActiveOverlay(filesDir, 45L))
        assertTrue(PythonHotfixManager.isRevisionBroken(filesDir, 45L, 1))
        assertThrows(IllegalStateException::class.java) {
            PythonHotfixManager.installVerifiedArchive(filesDir, r1Zip, 45L, pub)
        }

        // Subsequent r2 patch succeeds cleanly
        val r2Zip = buildPatchZip(
            targetFile = temp.newFile("r2.zip"),
            keyPair = kp,
            targetVersionCode = 45L,
            revision = 2,
            files = mapOf("resolver.py" to "X = 2\n"),
        )
        val r2 = PythonHotfixManager.installVerifiedArchive(filesDir, r2Zip, 45L, pub)
        assertEquals(2, r2.revision)
        assertEquals(2, PythonHotfixManager.activeRevision(filesDir, 45L))
    }

    @Test
    fun assetNameParserMatchesReleaseNamingContract() {
        val parsed = PythonHotfixManager.parsePatchAssetName(
            name = "BD2-ToolsBox-pypatch-vc45-r3.zip",
            url = "https://github.com/Haru762/BD2ToolsBox/releases/download/v0.5.0/BD2-ToolsBox-pypatch-vc45-r3.zip",
            bytes = 12345L,
        )
        assertNotNull(parsed)
        assertEquals(45L, parsed!!.targetVersionCode)
        assertEquals(3, parsed.revision)
        assertNull(PythonHotfixManager.parsePatchAssetName("BD2-ToolsBox-0.5.0-arm64-v8a.apk"))
    }

    @Test
    fun cliPackerOutputVerifiesAgainstEmbeddedProductionPublicKeyWhenLocalKeyPresent() {
        val repoRoot = File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (File(cwd, "tools/pack_py_hotfix.py").isFile) cwd else cwd.parentFile
        } ?: return
        val privKey = File(repoRoot, "local/signing/py_hotfix_ecdsa_p256.pem")
        val script = File(repoRoot, "tools/pack_py_hotfix.py")
        if (!privKey.isFile || !script.isFile) return // Skipped on CI where local/signing is absent

        val outDir = temp.newFolder("cli_out")
        val hotfixBranchDir = temp.newFolder("hotfix_branch")
        val proc = ProcessBuilder(
            "python3",
            script.absolutePath,
            "--version-code", "46",
            "--revision", "1",
            "--out-dir", outDir.absolutePath,
            "--update-index", hotfixBranchDir.absolutePath,
            "--note", "cli-e2e-check",
            "resolver.py",
            "repacker/repacker.py",
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        assertEquals("CLI packer failed: $output", 0, proc.waitFor())

        val indexFile = File(hotfixBranchDir, "index.json")
        assertTrue(indexFile.isFile)
        val parsedList = PythonHotfixManager.parseHotfixIndex(indexFile.readText())
        assertEquals(1, parsedList.size)
        val entry = parsedList.single()
        assertEquals(46L, entry.targetVersionCode)
        assertEquals(1, entry.revision)
        assertEquals(
            "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/hotfix/patches/BD2-ToolsBox-pypatch-vc46-r1.zip",
            entry.url,
        )
        assertEquals(64, entry.sha256.length)

        val produced = File(hotfixBranchDir, "patches/BD2-ToolsBox-pypatch-vc46-r1.zip")
        assertTrue(produced.isFile)
        assertEquals(sha256Hex(produced.readBytes()), entry.sha256)

        val filesDir = temp.newFolder("verify_prod_key")
        val installed = PythonHotfixManager.installVerifiedArchive(
            filesDir = filesDir,
            zipFile = produced,
            currentVersionCode = 46L,
            // Uses DEFAULT_PUBLIC_KEY_SPKI_BASE64 embedded in production APK!
        )
        assertEquals(46L, installed.targetVersionCode)
        assertEquals(1, installed.revision)
        assertEquals(setOf("resolver.py", "repacker/repacker.py"), installed.relativeFiles)
    }

    @Test
    fun hotfixIndexParserEnforcesOfficialDomainAllowlistAndMetadataConsistency() {
        val body = """
            {
              "schemaVersion": 1,
              "patches": [
                {
                  "targetVersionCode": 46,
                  "revision": 2,
                  "name": "BD2-ToolsBox-pypatch-vc46-r2.zip",
                  "url": "patches/BD2-ToolsBox-pypatch-vc46-r2.zip",
                  "size": 18000,
                  "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                },
                {
                  "targetVersionCode": 46,
                  "revision": 3,
                  "name": "BD2-ToolsBox-pypatch-vc46-r3.zip",
                  "url": "https://evil.example.com/BD2-ToolsBox-pypatch-vc46-r3.zip"
                },
                {
                  "targetVersionCode": 99,
                  "revision": 4,
                  "name": "BD2-ToolsBox-pypatch-vc46-r4.zip",
                  "url": "patches/BD2-ToolsBox-pypatch-vc46-r4.zip"
                }
              ]
            }
        """.trimIndent()
        val parsed = PythonHotfixManager.parseHotfixIndex(body)
        assertEquals(1, parsed.size)
        assertEquals(2, parsed.single().revision)
        assertEquals(
            "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/hotfix/patches/BD2-ToolsBox-pypatch-vc46-r2.zip",
            parsed.single().url,
        )
    }
}
