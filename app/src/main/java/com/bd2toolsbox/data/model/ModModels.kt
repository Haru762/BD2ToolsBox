package com.bd2toolsbox.data.model

import android.net.Uri
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.LocalizedBundleSiblings
import com.bd2toolsbox.core.model.RepackPlanJob
import kotlinx.serialization.Serializable

enum class ResolutionState {
    KNOWN,
    MISC,
    UNKNOWN,
    INVALID
}

/** mod 当前在游戏里的装入状态。由「干净检测」叠加装入记账推导，不是用户勾选状态。 */
enum class ModInstallState {
    /** 未装入 —— 目标 bundle 是干净原版，且记账里没有它 */
    NOT_INSTALLED,

    /** 生效中 —— 目标 bundle 已被修改，且记账显示是本 app 装的这个 mod */
    INSTALLED,

    /** 需重新应用 —— 记账里有，但游戏侧已变（游戏更新换了 bundle，或已被还原） */
    STALE,

    /** 目标 bundle 被非本 app 修改（旧版工具 / 手动装入）—— 装入前会先取回官方原版做基底 */
    MODIFIED_BY_OTHER,

    /** 无法校验 —— Shizuku 不可用，拿不到游戏目录的实际情况 */
    UNVERIFIED,
}

/**
 * 一条装入记录 —— **一个 mod 一条**。
 *
 * 主键是 [modUri]。曾经用 [familyKey] 做主键、一个 bundle 只记一条（modUris 是列表），
 * 那是错的：一个 bundle 往往装着多个角色的 mod（实测某个立绘包被 45 个角色共用），
 * 而记录的 familyKey 只取了包内第一个 mod 的。后果有两个，都实测过：
 *   · 卸载包内第二个 mod 时按它自己的 familyKey 查不到记录，被判定为「该包已无 mod」，
 *     于是整包还原原版，把第一个 mod 也一起卸掉；
 *   · 状态推导同样查不到，第二个 mod 显示成「被其他工具改过」而不是「生效中」。
 *
 * 也不能改用 familyKey 一 mod 一条 —— 它不唯一：`_extract_family_key` 会剥掉 `_1`
 * 后缀，所以拆成 Part A / Part B 的 mod（`cutscene_char004091` 与
 * `cutscene_char004091_1`，实为两个资源、需同时装）算出同一个 key，记录会互相覆盖。
 * mod 的 uri 才是真正唯一的。
 *
 * [familyKey] 仍然保留，但降为普通字段：游戏更新后 [snapshotTargetHash] 会失效，
 * 靠资源身份才能认出「这个 mod 需要重新应用」。
 *
 * 不存装入时的大小/哈希快照 —— 干净检测直接拿 catalog 的权威值比对，比自己的快照可信。
 */
data class InstalledModRecord(
    val modUri: String,
    val modName: String,
    val familyKey: String,
    val snapshotTargetHash: String,
    val quality: String,
    val usedAstc: Boolean,
    val installedAt: Long
)

/** 某个 bundle 当前在游戏目录里的干净程度。catalog 权威值 vs 本地实际值的比对结果。 */
enum class BundleCleanState {
    /** 目录名与内容哈希一致、大小等于官方原版 —— 可直接用作重打包基底 */
    PRISTINE,

    /** 目录名对得上但大小不符 —— 里面装着 mod */
    MODIFIED,

    /** 目录名与 catalog 的内容哈希不同 —— 游戏更新过 */
    VERSION_MISMATCH,

    /** 游戏目录里没有这个 bundle（未下载该资源） */
    ABSENT,

    /** 拿不到判定依据（Shizuku 不可用或 catalog 缺失） */
    UNKNOWN,
}

enum class MatchStrategy {
    EXACT,
    NORMALIZED,
    EXTENSION_MAPPING,
    LOCAL_SCAN,
    FALLBACK,
    NONE
}

@Serializable
data class ResolvedTarget(
    val originalFileName: String,
    val normalizedCandidates: List<String> = emptyList(),
    val resolvedAssetKey: String? = null,
    val resolvedBundleName: String? = null,
    val resolvedBundlePath: String? = null,
    val assetType: String? = null,
    val targetHash: String? = null,
    val familyKey: String? = null,
    val matchStrategy: MatchStrategy = MatchStrategy.NONE,
    val confidence: Float = 0f
)

/** 一个条目是「待转换的 PC mod」还是「已经转换好的安卓产物」。 */
enum class ModKind {
    /** PC 版 mod 源文件（.skel/.atlas/.png 或 zip）—— 需要重打包成 bundle 才能装 */
    PC_SOURCE,

    /**
     * 已转换好的安卓产物（`<bundle名>/<hash>/__data`）。
     * 它本身就是完整的 Unity bundle，装入只是放到正确位置，不需要重打包。
     */
    CONVERTED_BUNDLE,
}

/**
 * 扫描期检查判定的「异常 mod」原因。无缺陷（null）= 四道检查全过。
 *
 * 与 [ResolutionState] 的分工：ResolutionState 说的是「文件名解析到了哪个 bundle」
 * （UNKNOWN 只是没认出来，未必是坏的）；ModDefect 说的是「装进游戏也无法正常工作」，
 * 只有确定无效才标。带缺陷的条目进 Mods 列表顶部的「异常mod」折叠区，不进正常
 * 分组，也不可选中 —— 这种 mod 装进游戏要么不被加载、要么在特定界面崩。
 */
enum class ModDefect(val label: String, val labelEn: String) {
    /** bundle 目录名残缺（拷贝路径编码被截断）—— 路径对不上，装入不会生效 */
    TRUNCATED(
        "文件名损坏：拷贝时被截断，请重新拷贝",
        "Corrupted folder name: truncated during copy, please re-copy"
    ),
    STALE(
        "该资源已从当前游戏移除，无法更新或装入",
        "Asset removed from current game build; cannot update or install"
    ),
    QUALITY_MISMATCH(
        "画质不匹配",
        "Asset quality mismatch (HD vs SD)"
    ),
    /** 产物 __data 文件头对不上（不是 UnityFS / 声明的总长度与实际不符）—— 半截文件 */
    CORRUPT(
        "文件损坏（截断或不完整），装入会导致游戏崩溃",
        "Corrupted bundle (truncated or incomplete); installing would crash the game"
    ),
    /** 一个文件夹混入了多个 bundle 的文件，resolver 判定需要拆分 */
    INVALID(
        "此文件夹混入了多个角色的文件，请拆分后再导入",
        "Folder mixes assets from multiple characters; split into separate folders"
    ),
    UNSUPPORTED_ARCHIVE(
        "压缩包格式不支持（实为 RAR/7z，请解压为文件夹或转成标准 ZIP）",
        "Unsupported archive format (RAR/7z detected; extract to a folder or repack as ZIP)"
    ),
    CORRUPT_ARCHIVE(
        "压缩包损坏、为空或已加密，无法读取内部文件",
        "Archive is corrupted, empty, or password-protected"
    ),
    NESTED_ARCHIVE(
        "套娃压缩包（内含子压缩包），请先解压出一层",
        "Nested archive detected (contains inner archives); extract one level first"
    ),
    PACKED_BUNDLE_ARCHIVE(
        "已转换的安卓产物被装在 ZIP 内，请解压成文件夹放入",
        "Pre-converted Android bundle is inside a ZIP; extract it as a folder first"
    ),
    INCOMPLETE_SPINE(
        "Mod 源文件残缺（Spine 动画需同时包含骨骼、图集与贴图）",
        "Incomplete Spine mod (requires skeleton .skel/.json, .atlas, and .png texture)"
    ),
    NOT_MOD_CONTENT(
        "非有效 Mod 文件（仅含预览图、说明文档或无关杂物）",
        "Not a valid Mod package (contains only preview images, readme, or unrelated files)"
    );

    fun localizedLabel(isEn: Boolean = I18n.isEn()): String = if (isEn) labelEn else label

    val isSourceContentDefect: Boolean
        get() = this == UNSUPPORTED_ARCHIVE ||
            this == CORRUPT_ARCHIVE ||
            this == NESTED_ARCHIVE ||
            this == PACKED_BUNDLE_ARCHIVE ||
            this == INCOMPLETE_SPINE ||
            this == NOT_MOD_CONTENT
}

/**
 * mod 按玩家的认知分成哪一类。用于 PC 页「角色 → 类别」的两级导航。
 *
 * 顺序即列表里的展示顺序：过场动画最常被替换，放最前；「其他」兜底垫底。
 */
enum class ModCategory(val label: String, val labelEn: String) {
    CUTSCENE("过场动画", "Cutscene"),
    ILLUST("立绘", "Idle / Illustration"),
    DATING("心契之约", "Fated Guest"),
    OTHER("其他", "Other");

    fun localizedLabel(isEn: Boolean = I18n.isEn()): String = if (isEn) labelEn else label
}

/**
 * 判断一个 mod 属于哪一类。
 *
 * 两个坑：
 *
 * 1. **`type` 有两种写法**。PC 版 mod 走 ModRepository 解析，拿到的是角色表里的原值
 *    `cutscene`/`idle`/`misc`；已转换产物走 [BundleNameResolver.resolve]，那边已经
 *    翻成了中文「过场动画」/「立绘」。两条来源都要认，否则 PC 页和移动端页会分错。
 *
 * 2. **「心契之约」必须先判**。它在角色表里没有独立的 type —— 实测 411 条里 20 条属于
 *    心契之约，其 type 既有 `idle` 也有 `cutscene`（如 Scheherazade 两条都有）。
 *    靠 costume 末尾的 `/ DATING SIM` 标记识别，且要在 type 判断之前，
 *    否则它们会被拆进过场动画和立绘两堆里。
 */
fun categoryOf(type: String?, costume: String?): ModCategory {
    if (costume?.contains("DATING SIM", ignoreCase = true) == true) return ModCategory.DATING
    val t = type?.trim().orEmpty()
    return when {
        t.equals("cutscene", true) || t == "过场动画" -> ModCategory.CUTSCENE
        t.equals("idle", true) || t == "立绘" -> ModCategory.ILLUST
        else -> ModCategory.OTHER
    }
}

/** 角色表没收录时 character 会是这些值，列表里要归到末尾的「未识别」组。 */
fun isUnknownCharacter(character: String?): Boolean {
    val c = character?.trim().orEmpty()
    return c.isEmpty() || c == "Unknown" || c == "Unknown Character" ||
            c == "未识别" || c == "未知角色"
}

/**
 * 多形态 Mod 虚拟 URI 编解码辅助：
 * 通过 `#bd2variant=<encodedId>` 让同一个 `.zip` 或 `Base+差分` 目录下的不同形态拥有
 * 唯一且稳定的 `mod.uri.toString()`（供账本、缓存、选中集独立寻址），同时调用 [baseUri]
 * 可一键还原底层真实 SAF Document Uri 交给 `ContentResolver` / `DocumentFile`。
 */
object ModVariantUri {
    private const val FRAGMENT_PREFIX = "bd2variant="

    fun withVariant(base: Uri, variantId: String): Uri =
        base.buildUpon().encodedFragment(FRAGMENT_PREFIX + Uri.encode(variantId)).build()

    fun baseUri(uri: Uri): Uri {
        val raw = uri.toString()
        val idx = raw.indexOf("#$FRAGMENT_PREFIX")
        if (idx < 0) return uri
        return runCatching { Uri.parse(raw.substring(0, idx)) }.getOrDefault(uri)
    }

    fun baseUriString(uriString: String): String {
        val idx = uriString.indexOf("#$FRAGMENT_PREFIX")
        return if (idx >= 0) uriString.substring(0, idx) else uriString
    }

    fun extractVariantId(uri: Uri): String? {
        val raw = uri.toString()
        val idx = raw.indexOf("#$FRAGMENT_PREFIX")
        if (idx < 0) return null
        val encoded = raw.substring(idx + 1 + FRAGMENT_PREFIX.length)
        if (encoded.isEmpty()) return null
        return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
            .takeIf { it.isNotEmpty() }
    }
}

object ModVariantNaming {
    private val meaninglessLabelRegex = Regex(
        "^(?:" +
            "\\d{1,3}|" +
            "[a-zA-Z]|" +
            "(?:v|ver|version|type|form|style|mode|opt|option|part|set)\\s*[-_.]?\\s*\\d{1,3}|" +
            "\\(\\s*\\d{1,3}\\s*\\)|" +
            "新建文件夹(?:\\s*\\(?\\d+\\)?)?|" +
            "new\\s*folder(?:\\s*\\(?\\d+\\)?)?|" +
            "copy(?:\\s*\\(?\\d+\\)?)?|" +
            "副本(?:\\s*\\(?\\d+\\)?)?" +
            ")$",
        RegexOption.IGNORE_CASE
    )

    fun isMeaninglessRawLabel(label: String): Boolean {
        val t = label.trim()
        return t.isEmpty() || meaninglessLabelRegex.matches(t)
    }
}

data class ModInfo(
    val name: String,
    val character: String,
    val costume: String,
    val type: String,
    val isEnabled: Boolean,
    val uri: Uri,
    val targetHashedName: String?,
    val isDirectory: Boolean,
    val resolutionState: ResolutionState = ResolutionState.UNKNOWN,
    val targetHash: String? = targetHashedName,
    val resolvedFamilyKey: String? = null,
    val resolvedTargets: List<ResolvedTarget> = emptyList(),
    val unresolvedFiles: List<String> = emptyList(),
    val errorReason: String? = null,
    /** 装入状态。不进 ModCacheInfo —— 它与扫描缓存是两份独立数据，
     *  扫描缓存会随 bundle 索引整体作废，而装入状态必须在游戏更新后存活。 */
    val installState: ModInstallState = ModInstallState.NOT_INSTALLED,
    val kind: ModKind = ModKind.PC_SOURCE,
    /** 仅 CONVERTED_BUNDLE：产物里的 hash 目录名，装入时要保持这层结构 */
    val convertedHashDir: String? = null,
    /** 仅 CONVERTED_BUNDLE：__data 字节数，用于显示体积与装入前的空间预估 */
    val convertedDataSize: Long = 0L,
    /** 仅 CONVERTED_BUNDLE：__data 的 document uri（字符串形态），文件头校验开流用 */
    val convertedDataUri: String? = null,
    /** 扫描期检查出的异常原因，null = 检查全过。与 installState 一样每次重算、不进缓存。 */
    val defect: ModDefect? = null,
    /**
     * 仅 CONVERTED_BUNDLE：内层 hash 目录名落后于当前 catalog 时的**当前官方哈希**。
     * 非空 = 「待更新」，不是异常 —— 游戏更新只轮换了内容哈希，bundle 的 hex 名与内容
     * 都没变，把这个 hash 目录原地改名即可救活，零下载。
     *
     * 与 [defect] 一样每次重算、不进缓存。取不到可信 catalog 时（离线/降级表）一律为
     * null：降级表的哈希来自旧版 catalog，拿它当改名目标可能把好 mod 改坏。
     */
    val outdatedCurrentHash: String? = null,
    /** 源内容检查结果随解析缓存保存，不依赖角色表或当前 catalog。 */
    val sourceDefect: ModDefect? = null,
    /** 源文件元数据签名（用于多形态秒切缓存校验源是否改动）。 */
    val sourceSignature: String? = null,
    /** 同包多形态分支标识；单形态普通 Mod 为 null。 */
    val variantId: String? = null,
    /** 界面胶囊展示的形态短名（如 `01 常服`、`02 战损破衣`）；单形态为 null。 */
    val variantLabel: String? = null,
    /** 同源多形态组标识（通常为剥离 `#bd2variant=` 后的底层归档/目录 URI 字符串）。 */
    val variantGroupKey: String? = null,
    /** 该形态按提取先后顺序排列的包内相对路径（先基底后差分覆盖）；空列表表示整包提取。 */
    val variantEntryPaths: List<String> = emptyList(),
    /** 形态原始子目录或后缀（用于源路径溯源展示）。 */
    val variantOrigin: String? = null,
    /** 包内代表性预览图或主贴图相对路径（用于缩略图提取与图像对比）。 */
    val variantPreviewEntry: String? = null,
    /** 可选：装入重打包时烘焙进 `default` 的 Spine Skin 名称。 */
    val bakedSpineSkin: String? = null,
    /** 是否同时检测到 PC 端 BepInEx 代码插件（.dll）—— 骨骼贴图可重打包，但 DLL 交互控件仅限 PC。 */
    val hasPcPluginDll: Boolean = false
)

@Serializable
data class ModCacheInfo(
    val uriString: String,
    val lastModified: Long,
    val name: String,
    val character: String,
    val costume: String,
    val type: String,
    val targetHashedName: String?,
    val isDirectory: Boolean,
    val resolutionState: ResolutionState = ResolutionState.UNKNOWN,
    val targetHash: String? = targetHashedName,
    val resolvedFamilyKey: String? = null,
    val unresolvedFiles: List<String> = emptyList(),
    val errorReason: String? = null,
    /** 子文件元数据签名；旧缓存无此字段，重扫时自动重建。 */
    val sourceSignature: String? = null,
    val resolvedTargets: List<ResolvedTarget> = emptyList(),
    val sourceDefect: ModDefect? = null,
    val variantId: String? = null,
    val variantLabel: String? = null,
    val variantGroupKey: String? = null,
    val variantEntryPaths: List<String> = emptyList(),
    val variantOrigin: String? = null,
    val variantPreviewEntry: String? = null,
    val hasPcPluginDll: Boolean = false
)

data class CharacterInfo(val character: String, val costume: String, val type: String, val hashedName: String)

data class ModVariantCandidate(
    val variantId: String,
    val variantLabel: String,
    val entryPaths: List<String>,
    val fileId: String?,
    val fileNames: List<String>,
    val hasModfile: Boolean = false,
    val resolverFileNames: List<String> = fileNames,
    val originDir: String? = null,
    val previewEntryPath: String? = null
)

data class ModDetails(
    val fileId: String?,
    val fileNames: List<String>,
    val hasModfile: Boolean = false,
    val sourceDefect: ModDefect? = null,
    val defectReason: String? = null,
    /** .modfile 产生的目标名只用于解析，不能作为实际存在的文件展示。 */
    val resolverFileNames: List<String> = fileNames,
    /** 当单包内识别出 >= 2 个多形态分支时非空。 */
    val variants: List<ModVariantCandidate> = emptyList(),
    val hasPcPluginDll: Boolean = false
)

data class RepackJob(val hashedName: String, val modsToInstall: List<ModInfo>)

/**
 * 领域计划（`core.model.RepackPlanJob`）→ 装入流程使用的 [RepackJob]。
 *
 * 这是**迁移期的显式 adapter**，不是第二份事实模型：计划的唯一来源是
 * `RepackPlanBuilder`，这里的转换只是因为装入流程仍以 [ModInfo]（其 `uri` 是
 * `android.net.Uri`）为载体，而计划模型刻意不依赖 Android 对象。
 *
 * [byUri] 查不到的条目直接丢弃 —— 它本来也装不了了（用户删源文件 / 重扫）。
 *
 * 刻意不改 [ModInfo] 的字段名与类型：持久化字段名的冻结归 T10，本项不动。
 */
fun RepackPlanJob.toRepackJob(byUri: Map<String, ModInfo>): RepackJob =
    RepackJob(targetHash, mods.mapNotNull { byUri[it.modUri] })

sealed class JobStatus {
    object Pending : JobStatus()
    data class Downloading(val progressMessage: String = "等待中...") : JobStatus()
    data class Installing(val progressMessage: String = "正在初始化...") : JobStatus()
    data class Finished(val relativePath: String) : JobStatus()
    data class Failed(
        val displayMessage: String,
        val detailedLog: String,
        val cancelled: Boolean = false
    ) : JobStatus()
}

data class InstallJob(
    val job: RepackJob,
    val status: JobStatus = JobStatus.Pending,
    /**
     * false = this job writes straight into the game directory (direct converted install),
     * so it has no Download/Shared output that a later move may pick up. Travels with the
     * job through every status copy, instead of living in a ViewModel flag that can go stale.
     */
    val producesDownload: Boolean = true,
    /** true = 官方 PC 独占资源（_v3 / 反和谐）无损转换任务，不走 SAF mod 解包。 */
    val pcExclusive: Boolean = false,
    /** PC 独占任务写入账本时使用的可读名称。 */
    val pcExclusiveLabel: String? = null,
    val jobId: String = java.util.UUID.randomUUID().toString(),
    /** Localized sibling writes after the first share output but must not own ledger rows. */
    val ledgerMirror: Boolean = false,
)

fun InstallJob.readableTitle(): String {
    val title = when {
        !pcExclusiveLabel.isNullOrBlank() -> I18n.localizeRuntimeNonNull(pcExclusiveLabel)
        job.modsToInstall.isEmpty() -> I18n.tr(
            "原版还原 · ${job.hashedName.take(12)}…",
            "Restore Pristine · ${job.hashedName.take(12)}…"
        )
        else -> {
            val mods = job.modsToInstall
            val mod = mods.first()
            val firstLabel = when {
                mod.character.isNotBlank() && mod.costume.isNotBlank() -> "${mod.character} · ${mod.costume}"
                mod.character.isNotBlank() -> "${mod.character} · ${mod.name}"
                else -> mod.name
            }
            if (mods.size > 1) {
                I18n.tr("$firstLabel 等 ${mods.size} 项", "$firstLabel + ${mods.size - 1} more")
            } else firstLabel
        }
    }
    val langLabel = LocalizedBundleSiblings.localizedLanguageLabel(job.hashedName)
    return if (langLabel == null) title else "$title [$langLabel]"
}

data class FailedJobInfo(
    val hashedName: String,
    val error: String,
    val displayLabel: String? = null
)

data class FinalInstallResult(
    val successfulJobs: Int,
    val failedJobs: Int,
    val command: String?,
    val elapsedTimeMs: Long = 0L,
    val failedJobDetails: List<FailedJobInfo> = emptyList(),
    val cancelledJobs: Int = 0,
    /**
     * **本次任务里没做成的备份**（T07 二轮整改，裁定 3 附加）。
     *
     * 与 [failedJobDetails] 分开列，是因为这两件事的用户含义不同：装失败 = 这次
     * mod 没生效，要处理；备份没做成 = mod 照样生效了，只是**卸载时没法本地还原**
     * （得重新下载），属于「要知道但不阻断」的信息。
     *
     * 三处备份失败都收进这里：转换流程顺手备份、还原产物顺手备份（两处不中止任务，
     * 只有一闪而过的 toast，任务随后被置成 Finished —— 不汇总的话用户在结果对话框里
     * 根本看不到），以及提交路径上因备份失败被跳过的目标（那一处同时也在
     * [failedJobDetails] 里，因为它确实没装成）。
     *
     * **不会**改变 [successfulJobs] / [failedJobs] 的计数：备份失败不是装入失败
     * （CDN 能重下），计数只反映装载结果。
     */
    val unfinishedBackups: List<FailedJobInfo> = emptyList(),
    val shizukuAvailable: Boolean = false,
    /**
     * true = 产物是**直接写进游戏目录**的，压根不存在「再装一次」这一步。
     *
     * 显式标出来，是因为这条路（已转换产物直拷）与「转换后落在 Download/Shared、
     * 需要再装一次」那条路共用同一个对话框和同一个 moveState。早先只靠 command
     * 恰好为 null 来区分，结果被状态更新的时序钻了空子：finalResult 先到、
     * moveState 还是 Idle 的那一帧，对话框弹出了「一键装入游戏」，一点就报
     * 「未找到 Download/Shared 目录」。判断要落在这个字段上，不能靠巧合。
     */
    val alreadyInGame: Boolean = false
)

sealed class UninstallState {
    object Idle : UninstallState()
    data class Downloading(val hashedName: String, val progressMessage: String = "正在初始化...") : UninstallState()
    /**
     * [command] 是手动装入的命令文本；装入游戏成功后会被置为 null，
     * 借此让「一键装入游戏」按钮消失 —— 那时 Download/Shared 已被移空，
     * 再点只会报「未找到 Download/Shared 目录」。
     */
    data class Finished(val command: String?, val shizukuAvailable: Boolean = false) : UninstallState()
    data class Failed(val error: String) : UninstallState()
}

sealed class MoveState {
    object Idle : MoveState()
    object Moving : MoveState()
    data class Success(val message: String) : MoveState()
    data class Failed(val error: String) : MoveState()
}

/**
 * 长按预览的准备过程。
 *
 * PC 版 mod 只是拷几个散文件，快到不需要状态；但已转换产物得先把二进制 bundle 解包出
 * skel/atlas/png，要几秒（还得解码贴图），所以需要让用户看到进度，失败也要说清原因 ——
 * 旧版这里失败是静默的，长按毫无反应，分不清是不支持还是坏了。
 */
sealed class PreviewState {
    object Idle : PreviewState()
    data class Preparing(val message: String) : PreviewState()
    data class Failed(val error: String) : PreviewState()
}

sealed class UnpackState {
    object Idle : UnpackState()
    data class Unpacking(val progressMessage: String = "正在初始化...") : UnpackState()
    data class Finished(val message: String) : UnpackState()
    data class Failed(val error: String) : UnpackState()
}

sealed class MergeState {
    object Idle : MergeState()
    data class Merging(val progressMessage: String = "正在初始化...") : MergeState()
    data class Finished(val message: String) : MergeState()
    data class Failed(val error: String) : MergeState()
}

sealed class BundleScanState {
    object Idle : BundleScanState()
    data class Confirmation(val bundleCount: Int) : BundleScanState()
    data class Scanning(
        val currentIndex: Int,
        val totalCount: Int,
        val currentBundle: String,
        val progressMessage: String = ""
    ) : BundleScanState()
    data class Finished(
        val scannedCount: Int,
        val failedCount: Int,
        val message: String
    ) : BundleScanState()
    data class Failed(val error: String) : BundleScanState()
}

data class BundleCheckResult(
    val bundleListJson: String,
    val needsScanJson: String,
    val hashMap: Map<String, String>,
    val needsScanCount: Int
)
