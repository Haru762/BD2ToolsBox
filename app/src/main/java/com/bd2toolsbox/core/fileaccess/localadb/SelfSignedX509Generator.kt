package com.bd2toolsbox.core.fileaccess.localadb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 纯 JDK/Kotlin 自签名 X.509 v3 证书生成器（RFC 5280 ASN.1 DER）。
 *
 * 刻意不引入 `bcpkix` / `sun-security-android` 等重型证书库，零额外体积，
 * 直接使用标准 `SHA256withRSA` 签发并交由系统 `CertificateFactory("X.509")` 解析校验。
 */
internal object SelfSignedX509Generator {

    // sha256WithRSAEncryption: 1.2.840.113549.1.1.11
    private val OID_SHA256_WITH_RSA = byteArrayOf(
        0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B
    )

    // commonName (CN): 2.5.4.3
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)

    // basicConstraints: 2.5.29.19
    private val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13)

    fun generate(
        keyPair: KeyPair,
        commonName: String = "BD2ToolsBox",
        validityYears: Int = 20,
        nowMillis: Long = System.currentTimeMillis(),
    ): X509Certificate {
        val serial = BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE)
        val notBefore = Date(nowMillis - 24L * 60 * 60 * 1000)
        val notAfter = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = nowMillis
            add(Calendar.YEAR, validityYears.coerceAtLeast(1))
        }.time

        val sigAlgId = derSequence(
            derOid(OID_SHA256_WITH_RSA),
            derNull()
        )
        val name = derNameCn(commonName)
        val validity = derSequence(
            derTime(notBefore),
            derTime(notAfter)
        )
        // publicKey.encoded is already DER-encoded SubjectPublicKeyInfo.
        val spki = keyPair.public.encoded
        val basicConstraintsExt = derSequence(
            derOid(OID_BASIC_CONSTRAINTS),
            derOctetString(derSequence())
        )
        val extensions = derExplicitTag(3, derSequence(basicConstraintsExt))

        val tbsCertificate = derSequence(
            derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // X.509 v3
            derInteger(serial),
            sigAlgId,
            name, // issuer
            validity,
            name, // subject
            spki,
            extensions
        )

        val signatureBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbsCertificate)
            sign()
        }

        val certDer = derSequence(
            tbsCertificate,
            sigAlgId,
            derBitString(signatureBytes)
        )

        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derNameCn(cn: String): ByteArray {
        val attr = derSequence(
            derOid(OID_COMMON_NAME),
            derUtf8String(cn)
        )
        return derSequence(derSet(attr))
    }

    private fun derTime(date: Date): ByteArray {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
        val year = cal.get(Calendar.YEAR)
        return if (year in 1950..2049) {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
        } else {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            derTag(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))

    private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))

    private fun derExplicitTag(tagNumber: Int, content: ByteArray): ByteArray =
        derTag(0xA0 or (tagNumber and 0x1F), content)

    private fun derOid(encodedOidBody: ByteArray): ByteArray = derTag(0x06, encodedOidBody)

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(value: String): ByteArray =
        derTag(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun derOctetString(content: ByteArray): ByteArray = derTag(0x04, content)

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size + 1)
        out[0] = 0x00 // 0 unused bits
        System.arraycopy(bytes, 0, out, 1, bytes.size)
        return derTag(0x03, out)
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 8)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, length: Int) {
        if (length < 0x80) {
            out.write(length)
            return
        }
        val bytes = ByteArray(4)
        var count = 0
        var n = length
        while (n > 0) {
            bytes[3 - count] = (n and 0xFF).toByte()
            n = n ushr 8
            count++
        }
        out.write(0x80 or count)
        out.write(bytes, 4 - count, count)
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, offset, part.size)
            offset += part.size
        }
        return out
    }
}
