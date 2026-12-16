package com.bd2toolsbox.core.fileaccess.localadb

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * 持久化管理内置无线调试所需的 RSA-2048 密钥对、X.509 证书、配对标记与桥接会话。
 *
 * 仅落盘于应用私有沙箱目录（`filesDir/local_adb/`）并收紧至 owner-only (`0600`)，
 * 不依赖 AndroidKeyStore 厂商差异，亦可在 JVM 单测中直接验证。
 */
internal class LocalAdbKeyStore(private val rootDir: File) {

    @Serializable
    data class BridgeSession(
        val port: Int,
        val token: String,
        val protocolVersion: Int,
        val uid: Int,
        val apkPath: String,
    )

    private val lock = Any()
    private val keyFile get() = File(rootDir, "adb_key.pkcs8")
    private val certFile get() = File(rootDir, "adb_cert.der")
    private val pairedFlagFile get() = File(rootDir, "paired.flag")
    private val sessionFile get() = File(rootDir, "bridge_session.json")

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedIdentity: Pair<PrivateKey, X509Certificate>? = null

    fun loadOrCreateIdentity(commonName: String = "BD2ToolsBox"): Pair<PrivateKey, X509Certificate> {
        cachedIdentity?.let { return it }
        synchronized(lock) {
            cachedIdentity?.let { return it }
            ensureRootDir()
            val existing = tryLoadIdentityLocked()
            if (existing != null) {
                cachedIdentity = existing
                return existing
            }
            val generator = KeyPairGenerator.getInstance("RSA").apply {
                initialize(2048, SecureRandom())
            }
            val keyPair: KeyPair = generator.generateKeyPair()
            val cert = SelfSignedX509Generator.generate(keyPair, commonName = commonName)
            writePrivateAtomic(keyFile, keyPair.private.encoded)
            writePrivateAtomic(certFile, cert.encoded)
            val created = keyPair.private to cert
            cachedIdentity = created
            return created
        }
    }

    fun isPaired(): Boolean = synchronized(lock) { pairedFlagFile.isFile }

    fun markPaired(paired: Boolean) = synchronized(lock) {
        ensureRootDir()
        if (paired) {
            writePrivateAtomic(pairedFlagFile, "1".toByteArray(Charsets.UTF_8))
        } else {
            runCatching { pairedFlagFile.delete() }
        }
    }

    fun loadSession(): BridgeSession? = synchronized(lock) {
        if (!sessionFile.isFile) return null
        runCatching {
            json.decodeFromString<BridgeSession>(sessionFile.readText(Charsets.UTF_8))
        }.getOrNull()?.takeIf { it.port in 1..65535 && it.token.length >= 32 }
    }

    fun saveSession(session: BridgeSession) = synchronized(lock) {
        ensureRootDir()
        writePrivateAtomic(sessionFile, json.encodeToString(session).toByteArray(Charsets.UTF_8))
    }

    fun clearSession() = synchronized(lock) {
        runCatching { sessionFile.delete() }
    }

    /** 清除配对标记、会话与密钥（用户点击「清除配对 / 重新生成密钥」时调用）。 */
    fun resetAll() = synchronized(lock) {
        cachedIdentity = null
        runCatching { sessionFile.delete() }
        runCatching { pairedFlagFile.delete() }
        runCatching { keyFile.delete() }
        runCatching { certFile.delete() }
    }

    fun generateRandomTokenHex(numBytes: Int = 32): String {
        val bytes = ByteArray(numBytes)
        SecureRandom().nextBytes(bytes)
        val hex = StringBuilder(numBytes * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    private fun tryLoadIdentityLocked(): Pair<PrivateKey, X509Certificate>? {
        if (!keyFile.isFile || !certFile.isFile) return null
        return runCatching {
            val keySpec = PKCS8EncodedKeySpec(keyFile.readBytes())
            val privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
            cert.verify(cert.publicKey)
            privateKey to cert
        }.getOrNull()
    }

    private fun ensureRootDir() {
        if (!rootDir.exists()) rootDir.mkdirs()
        restrictDirectoryPermissions(rootDir)
    }

    private fun writePrivateAtomic(target: File, content: ByteArray) {
        val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(content)
            restrictFilePermissions(tmp)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            restrictFilePermissions(target)
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    private fun restrictFilePermissions(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setExecutable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }
    }

    private fun restrictDirectoryPermissions(dir: File) {
        runCatching {
            dir.setReadable(false, false)
            dir.setWritable(false, false)
            dir.setExecutable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
        }
    }

    private companion object {
        val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
