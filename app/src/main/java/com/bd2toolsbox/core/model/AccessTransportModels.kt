package com.bd2toolsbox.core.model

/**
 * 访问游戏目录所使用的底层传输策略。
 *
 * - [AUTO]：优先使用当前已连接的通道（已就绪的内置无线调试或已授权的 Shizuku），
 *   老用户无感兼容 Shizuku，新用户亦可不装 Shizuku 直接用内置无线调试。
 * - [LOCAL_ADB]：仅使用应用内置无线调试直连（Android 11+，免装 Shizuku）。
 * - [SHIZUKU]：仅使用 Shizuku（支持 Root / Android 10 电脑 ADB / 无线调试）。
 */
enum class AccessTransportMode {
    AUTO,
    LOCAL_ADB,
    SHIZUKU;

    companion object {
        fun fromName(raw: String?): AccessTransportMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

/** 当前实际生效的访问通道。 */
enum class ActiveAccessBackend {
    NONE,
    SHIZUKU,
    LOCAL_ADB,
}

/** 内置无线调试直连生命周期状态。 */
enum class LocalAdbPhase {
    UNSUPPORTED_API,
    NOT_PAIRED,
    PAIRING_LISTENING,
    PAIRING_SUBMITTING,
    PAIRED_DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/** 内置无线调试实时状态快照（纯模型，供服务、ViewModel 与 UI 共享）。 */
data class LocalAdbStatus(
    val phase: LocalAdbPhase = LocalAdbPhase.NOT_PAIRED,
    val paired: Boolean = false,
    val bridgeUid: Int? = null,
    val discoveredPairingPort: Int? = null,
    val discoveredConnectPort: Int? = null,
    val message: String = "",
    val errorDetail: String? = null,
) {
    val isReady: Boolean get() = phase == LocalAdbPhase.CONNECTED
    val isBusy: Boolean
        get() = phase == LocalAdbPhase.PAIRING_LISTENING ||
            phase == LocalAdbPhase.PAIRING_SUBMITTING ||
            phase == LocalAdbPhase.CONNECTING
}

/** 装入/还原前的游戏运行中预警（纯模型）。 */
data class GameRunningWarning(
    val id: Long,
    val isRestore: Boolean,
    val bundleCount: Int,
    val canForceStop: Boolean,
)

/** 各厂商系统的开发者选项与无线调试配对指引。 */
data class OemPairGuidance(
    val vendorKey: String,
    val labelZh: String,
    val labelEn: String,
    val devOptionsPathZh: String,
    val devOptionsPathEn: String,
    val extraTipsZh: List<String>,
    val extraTipsEn: List<String>,
)

/** 根据设备厂商/品牌返回对应的开发者选项路径与系统注意事项。 */
fun resolveOemPairGuidance(
    manufacturer: String,
    brand: String = "",
    model: String = "",
): OemPairGuidance {
    val fingerprint = "$manufacturer $brand $model".lowercase()
    return when {
        listOf("xiaomi", "redmi", "poco", "blackshark").any { it in fingerprint } -> OemPairGuidance(
            vendorKey = "xiaomi",
            labelZh = "小米 / HyperOS",
            labelEn = "Xiaomi / HyperOS",
            devOptionsPathZh = "我的设备 → 全部参数 → 连点 7 次「OS 版本」",
            devOptionsPathEn = "My device → Detailed info → Tap OS version 7×",
            extraTipsZh = listOf("若未弹出横幅通知，可下拉通知栏或使用分屏输入"),
            extraTipsEn = listOf("If no banner appears, pull down notifications or use split-screen")
        )

        listOf("oppo", "oneplus", "realme").any { it in fingerprint } -> OemPairGuidance(
            vendorKey = "oplus",
            labelZh = "OPPO / 一加 / 真我",
            labelEn = "OPPO / OnePlus / realme",
            devOptionsPathZh = "关于本机 → 版本信息 → 连点 7 次「版本号」",
            devOptionsPathEn = "About device → Version → Tap Build number 7×",
            extraTipsZh = listOf("如写入受限，在开发者选项底部关闭「禁止权限监控」"),
            extraTipsEn = listOf("If access fails, toggle Disable permission monitoring")
        )

        listOf("vivo", "iqoo").any { it in fingerprint } -> OemPairGuidance(
            vendorKey = "vivo",
            labelZh = "vivo / iQOO",
            labelEn = "vivo / iQOO",
            devOptionsPathZh = "关于手机 → 版本信息 → 连点 7 次「软件版本号」",
            devOptionsPathEn = "About phone → Version → Tap Software version 7×",
            extraTipsZh = listOf("若通知被折叠，可展开通知以显示输入框"),
            extraTipsEn = listOf("Expand the notification if collapsed to reveal the input box")
        )

        "samsung" in fingerprint -> OemPairGuidance(
            vendorKey = "samsung",
            labelZh = "三星",
            labelEn = "Samsung",
            devOptionsPathZh = "关于手机 → 软件信息 → 连点 7 次「编译编号」",
            devOptionsPathEn = "About phone → Software info → Tap Build number 7×",
            extraTipsZh = listOf("支持在通知栏直接输入，或使用分屏模式配对"),
            extraTipsEn = listOf("Reply directly in the notification or pair in split-screen")
        )

        listOf("huawei", "honor").any { it in fingerprint } -> OemPairGuidance(
            vendorKey = "huawei_honor",
            labelZh = "华为 / 荣耀",
            labelEn = "Huawei / Honor",
            devOptionsPathZh = "关于手机 → 连点 7 次「版本号」",
            devOptionsPathEn = "About phone → Tap Build number 7×",
            extraTipsZh = listOf("若无「无线调试」，请改用底部 Shizuku"),
            extraTipsEn = listOf("If Wireless debugging is missing, use Shizuku below")
        )

        else -> OemPairGuidance(
            vendorKey = "generic",
            labelZh = "通用 Android",
            labelEn = "Android",
            devOptionsPathZh = "关于手机 → 连点 7 次「版本号」",
            devOptionsPathEn = "About phone → Tap Build number 7×",
            extraTipsZh = listOf(
                "连上 Wi-Fi，进入「开发者选项」开启「无线调试」，再点「使用配对码配对设备」。",
                "请保持配对码弹窗开启，在通知栏输入 6 位配对码后将自动连接。"
            ),
            extraTipsEn = listOf(
                "Connect to Wi-Fi, enable \"Wireless debugging\" in Developer options, and tap \"Pair device with pairing code\".",
                "Keep the pairing dialog open, pull down the notification shade, and enter the 6-digit code in BD2 ToolsBox's notification."
            )
        )
    }
}
