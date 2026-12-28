package com.bd2toolsbox.core.model

/**
 * 当检测到低运存设备（< 8 GiB）且本次待转换普通 PC Mod 含多张高清贴图时，
 * 弹出一次性 ASTC 压缩建议提示。
 */
data class AstcRecommendationWarning(
    val id: Long,
    val totalRamBytes: Long,
    val highResTextureCount: Int,
)

/**
 * 低运存设备的 ASTC 贴图压缩建议判定（纯 Kotlin，便于单测）。
 */
object AstcAdvisor {
    /**
     * 8 GiB 阈值（8,589,934,592 B）。
     * Android 6GB 机型实际报告总运存约 5.5~5.8 GiB，8GB 机型约 7.3~7.8 GiB（均 < 8 GiB），
     * 12GB 及以上机型约 11.1+ GiB（不触发）。
     */
    const val LOW_RAM_THRESHOLD_BYTES: Long = 8L * 1024L * 1024L * 1024L

    /** 宽或高达到此像素值视为高清贴图（涵盖 2K / 4K Spine 图集）。 */
    const val HIGH_RES_EDGE_PX: Int = 2048

    /** 至少包含多少张高清贴图才触发提示（避免单个小 Mod 误弹）。 */
    const val MIN_HIGH_RES_TEXTURES: Int = 2

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    fun shouldSuggestAstc(
        totalRamBytes: Long,
        useAstcEnabled: Boolean,
        userAlreadyDecided: Boolean,
        highResTextureCount: Int,
    ): Boolean {
        if (useAstcEnabled || userAlreadyDecided) return false
        if (totalRamBytes <= 0L || totalRamBytes >= LOW_RAM_THRESHOLD_BYTES) return false
        return highResTextureCount >= MIN_HIGH_RES_TEXTURES
    }

    /**
     * 仅凭 PNG 前 24 字节（签名 + IHDR 块头）解析宽高，零解码耗时。
     */
    fun readPngDimensions(header: ByteArray, length: Int = header.size): Pair<Int, Int>? {
        if (length < 24 || header.size < 24) return null
        for (i in PNG_SIGNATURE.indices) {
            if (header[i] != PNG_SIGNATURE[i]) return null
        }
        // IHDR chunk type at bytes 12..15
        if (header[12] != 'I'.code.toByte() ||
            header[13] != 'H'.code.toByte() ||
            header[14] != 'D'.code.toByte() ||
            header[15] != 'R'.code.toByte()
        ) {
            return null
        }
        val width = readBigEndianInt(header, 16)
        val height = readBigEndianInt(header, 20)
        if (width <= 0 || height <= 0) return null
        return width to height
    }

    fun isHighResPng(header: ByteArray, length: Int = header.size): Boolean {
        val dims = readPngDimensions(header, length) ?: return false
        return maxOf(dims.first, dims.second) >= HIGH_RES_EDGE_PX
    }

    fun formatRamGb(totalRamBytes: Long): String {
        if (totalRamBytes <= 0L) return ""
        val gib = totalRamBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        // Android 内核保留部分物理内存，接近 6 / 8 GB 时直接展示标称或一位小数
        return String.format(java.util.Locale.US, "%.1f GB", gib)
    }

    private fun readBigEndianInt(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
}
