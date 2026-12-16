package com.bd2toolsbox.core.fileaccess.localadb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.SecureRandom

class LocalAdbCryptoAndKeyStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun selfSignedX509CertParsesAndVerifiesWithPublicKey() {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
        val keyPair = kpg.generateKeyPair()
        val now = 1_797_000_000_000L

        val cert = SelfSignedX509Generator.generate(keyPair, commonName = "BD2ToolsBox", validityYears = 20, nowMillis = now)
        cert.verify(keyPair.public)
        assertEquals(3, cert.version)
        assertTrue(cert.subjectX500Principal.name.contains("CN=BD2ToolsBox"))
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertArrayEquals(keyPair.public.encoded, cert.publicKey.encoded)
        assertTrue(cert.notBefore.time < now)
        assertTrue(cert.notAfter.time > now + 10L * 365 * 24 * 60 * 60 * 1000)
    }

    @Test
    fun keyStorePersistsIdentityPairedFlagAndBridgeSession() {
        val dir = File(temp.root, "local_adb")
        val ks1 = LocalAdbKeyStore(dir)
        assertFalse(ks1.isPaired())
        assertNull(ks1.loadSession())

        val (priv1, cert1) = ks1.loadOrCreateIdentity()
        ks1.markPaired(true)
        val token = ks1.generateRandomTokenHex()
        assertEquals(64, token.length)
        val session = LocalAdbKeyStore.BridgeSession(
            port = 41234,
            token = token,
            protocolVersion = 1,
            uid = 2000,
            apkPath = "/data/app/base.apk",
        )
        ks1.saveSession(session)

        // Fresh instance reads the exact same key, certificate, paired state, and session.
        val ks2 = LocalAdbKeyStore(dir)
        assertTrue(ks2.isPaired())
        val (priv2, cert2) = ks2.loadOrCreateIdentity()
        assertArrayEquals(priv1.encoded, priv2.encoded)
        assertArrayEquals(cert1.encoded, cert2.encoded)
        assertEquals(session, ks2.loadSession())

        ks2.clearSession()
        assertNull(ks2.loadSession())
        assertTrue(ks2.isPaired())

        ks2.resetAll()
        assertFalse(ks2.isPaired())
        val (_, cert3) = ks2.loadOrCreateIdentity()
        assertNotNull(cert3)
        assertFalse(cert1.encoded.contentEquals(cert3.encoded))
    }
}
