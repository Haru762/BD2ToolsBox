package com.bd2toolsbox.core.model

import com.bd2toolsbox.core.i18n.I18n

/** 官方 PC 独占资源在安装账本中的专用 URI 前缀（与 SAF content:// 条目严格隔离）。 */
const val PC_EXCLUSIVE_URI_PREFIX = "pc_exclusive://"

fun isPcExclusiveModUri(modUri: String): Boolean = modUri.startsWith(PC_EXCLUSIVE_URI_PREFIX)

fun pcExclusiveUriFor(bundleName: String): String = "$PC_EXCLUSIVE_URI_PREFIX$bundleName"

enum class PcExclusiveCategory(val wireName: String, val label: String, val labelEn: String) {
    STANDING("standing", "角色立绘动画", "Standing Animation"),
    CUTSCENE("cutscene", "技能过场演出", "Skill Cutscene"),
    BATTLE("battle", "战斗技能演出", "Battle Animation"),
    DATING("dating", "心契之约与特别插画", "Fated Guest & Special"),
    GACHA("gacha", "抽卡横幅立绘", "Gacha Banner"),
    CENSOR_CLOUD("censor_cloud", "全局去圣光/迷雾", "Global Decensor Fog");

    fun localizedLabel(isEn: Boolean = I18n.isEn()): String = if (isEn) labelEn else label

    companion object {
        fun fromWire(value: String): PcExclusiveCategory =
            entries.firstOrNull { it.wireName.equals(value.trim(), ignoreCase = true) } ?: CUTSCENE
    }
}

data class PcExclusiveTarget(
    val bundleName: String,
    val bundleHash: String,
    val sizeBytes: Long,
    val category: PcExclusiveCategory,
    val fileId: String,
    val assetHint: String,
    val displayTitle: String = fileId,
    val isInstalled: Boolean = false,
    val isLocallyCached: Boolean = false,
    val conflictingModNames: List<String> = emptyList(),
    val requiresGameDownload: Boolean = false,
)

data class PcExclusiveCatalogResult(
    val version: String,
    val degraded: Boolean,
    val targets: List<PcExclusiveTarget>,
)

sealed class PcExclusivePlanState {
    data object Hidden : PcExclusivePlanState()

    data class Loading(val message: String = "正在读取官方目录...") : PcExclusivePlanState()

    data class Ready(
        val version: String,
        val degraded: Boolean,
        val targets: List<PcExclusiveTarget>,
        val includeCensorCloud: Boolean = true,
        val skipModdedBundles: Boolean = true,
        val activeInstalledBundles: Set<String> = emptySet(),
    ) : PcExclusivePlanState() {
        val effectiveTargets: List<PcExclusiveTarget>
            get() = targets.filter { target ->
                !target.requiresGameDownload &&
                    (includeCensorCloud || target.category != PcExclusiveCategory.CENSOR_CLOUD) &&
                    (!skipModdedBundles || target.conflictingModNames.isEmpty())
            }

        /** 增量待装入目标：从有效目标中排除已在游戏中生效（[PcExclusiveTarget.isInstalled]）的项。 */
        val pendingTargets: List<PcExclusiveTarget>
            get() = effectiveTargets.filterNot { it.isInstalled }

        val missingInGameTargets: List<PcExclusiveTarget>
            get() = targets.filter {
                (includeCensorCloud || it.category != PcExclusiveCategory.CENSOR_CLOUD) && it.requiresGameDownload
            }

        val conflictingTargets: List<PcExclusiveTarget>
            get() = targets.filter { target ->
                (includeCensorCloud || target.category != PcExclusiveCategory.CENSOR_CLOUD) &&
                    target.conflictingModNames.isNotEmpty()
            }

        val locallyCachedCount: Int
            get() = pendingTargets.count { it.isLocallyCached }

        val estimatedDownloadBytes: Long
            get() = pendingTargets.filterNot { it.isLocallyCached }.sumOf { it.sizeBytes }
    }

    data class Failed(val error: String) : PcExclusivePlanState()
}
