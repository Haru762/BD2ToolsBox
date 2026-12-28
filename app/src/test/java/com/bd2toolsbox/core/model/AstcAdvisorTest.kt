package com.bd2toolsbox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AstcAdvisorTest {

    private fun fakePngHeader(width: Int, height: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D,
        'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
        ((width ushr 24) and 0xFF).toByte(),
        ((width ushr 16) and 0xFF).toByte(),
        ((width ushr 8) and 0xFF).toByte(),
        (width and 0xFF).toByte(),
        ((height ushr 24) and 0xFF).toByte(),
        ((height ushr 16) and 0xFF).toByte(),
        ((height ushr 8) and 0xFF).toByte(),
        (height and 0xFF).toByte(),
    )

    @Test
    fun suggestsAstcOnlyWhenLowRamAndMultipleHighResTextures() {
        val sixGb = 6L * 1024L * 1024L * 1024L
        val typicalEightGb = (7.6 * 1024 * 1024 * 1024).toLong()
        val twelveGb = 12L * 1024L * 1024L * 1024L

        assertTrue(AstcAdvisor.shouldSuggestAstc(sixGb, false, false, 2))
        assertTrue(AstcAdvisor.shouldSuggestAstc(typicalEightGb, false, false, 3))

        // 单个高清图不弹
        assertFalse(AstcAdvisor.shouldSuggestAstc(sixGb, false, false, 1))
        // 12GB 及以上不弹
        assertFalse(AstcAdvisor.shouldSuggestAstc(twelveGb, false, false, 4))
        // 已经开启 ASTC 不弹
        assertFalse(AstcAdvisor.shouldSuggestAstc(sixGb, true, false, 4))
        // 用户已经表态过不再弹
        assertFalse(AstcAdvisor.shouldSuggestAstc(sixGb, false, true, 4))
        // 非法总内存不弹
        assertFalse(AstcAdvisor.shouldSuggestAstc(0L, false, false, 4))
    }

    @Test
    fun parsesPngDimensionsAndHighResThreshold() {
        assertEquals(4096 to 4096, AstcAdvisor.readPngDimensions(fakePngHeader(4096, 4096)))
        assertTrue(AstcAdvisor.isHighResPng(fakePngHeader(2048, 1024)))
        assertTrue(AstcAdvisor.isHighResPng(fakePngHeader(1024, 2048)))
        assertFalse(AstcAdvisor.isHighResPng(fakePngHeader(1024, 1024)))
        assertNull(AstcAdvisor.readPngDimensions(byteArrayOf(0, 1, 2, 3)))
    }
}
