package com.bd2toolsbox.core.i18n

import java.util.Locale

/**
 * 用户可选的界面语言偏好（纯 JVM，零 Android 依赖）。
 *
 * - [SYSTEM]：跟随设备系统语言（中文系统 → [EffectiveLanguage.ZH]，非中文系统 → [EffectiveLanguage.EN]）；
 * - [ZH]：固定简体中文；
 * - [EN]：固定 English。
 */
enum class AppLanguage {
    ZH,
    EN,
    SYSTEM;

    companion object {
        fun fromName(name: String?): AppLanguage =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: SYSTEM
    }
}

/** 解析后的实际生效界面语言。 */
enum class EffectiveLanguage {
    ZH,
    EN
}

/**
 * 跨层纯 JVM 双语本地化中枢。
 *
 * 设计约束：
 * 1. `core/` 禁止依赖 `android.` 与 `ui.`，因此后台状态流、安装/卸载执行器、前台服务与仓库层统一通过本对象取值；
 * 2. 在未接入 Android Application 的纯 JVM 单元测试环境中，[systemLanguage] 默认保持 [EffectiveLanguage.ZH]，
 *    从而确保既有 970+ 条断言中文提示的 JVM 单测 100% 兼容；真机启动时由 `Bd2Application` 注入真实系统 Locale。
 */
object I18n {

    @Volatile
    private var userChoice: AppLanguage = AppLanguage.SYSTEM

    @Volatile
    private var systemLanguage: EffectiveLanguage = EffectiveLanguage.ZH

    private val MEANINGLESS_VARIANT_ZH_RE = Regex("^形态\\s*(\\d+)$")
    private val MEANINGLESS_VARIANT_EN_RE = Regex("^Variant\\s*(\\d+)$", RegexOption.IGNORE_CASE)

    fun setUserLanguage(language: AppLanguage) {
        userChoice = language
    }

    fun userLanguage(): AppLanguage = userChoice

    fun updateSystemLocale(locale: Locale?) {
        val langCode = locale?.language?.lowercase(Locale.ROOT).orEmpty()
        systemLanguage = if (langCode.startsWith("zh")) {
            EffectiveLanguage.ZH
        } else {
            EffectiveLanguage.EN
        }
    }

    /** 仅供单测固定/重置环境使用。 */
    fun setSystemLanguageForTest(language: EffectiveLanguage) {
        systemLanguage = language
    }

    fun resolve(choice: AppLanguage, sysLang: EffectiveLanguage = systemLanguage): EffectiveLanguage =
        when (choice) {
            AppLanguage.ZH -> EffectiveLanguage.ZH
            AppLanguage.EN -> EffectiveLanguage.EN
            AppLanguage.SYSTEM -> sysLang
        }

    fun effective(): EffectiveLanguage = resolve(userChoice, systemLanguage)

    fun isEn(lang: EffectiveLanguage = effective()): Boolean = lang == EffectiveLanguage.EN

    fun tr(zh: String, en: String): String = if (isEn()) en else zh

    fun tr(lang: EffectiveLanguage, zh: String, en: String): String =
        if (lang == EffectiveLanguage.EN) en else zh

    /**
     * 形态显示名双向本地化：
     * - 自动规整的无意义目录名 `形态 N` <-> `Variant N` 随当前语言实时切换；
     * - `原始 (Base)` / `默认形态` 等内置回退标签同步转换；
     * - 用户自定义别名与作者有意义形态名原样保留。
     */
    fun localizeVariantLabel(label: String, lang: EffectiveLanguage = effective()): String {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return if (lang == EffectiveLanguage.EN) "Default" else "默认"
        MEANINGLESS_VARIANT_ZH_RE.matchEntire(trimmed)?.let { m ->
            val idx = m.groupValues[1]
            return if (lang == EffectiveLanguage.EN) "Variant $idx" else "形态 $idx"
        }
        MEANINGLESS_VARIANT_EN_RE.matchEntire(trimmed)?.let { m ->
            val idx = m.groupValues[1]
            return if (lang == EffectiveLanguage.EN) "Variant $idx" else "形态 $idx"
        }
        if (lang == EffectiveLanguage.EN) {
            return when (trimmed) {
                "原始 (Base)", "基础 (Base)", "原版 (Base)", "默认原版" -> "Base"
                "默认形态" -> "Default Variant"
                "默认" -> "Default"
                else -> label
            }
        } else {
            return when (trimmed) {
                "Default Variant" -> "默认形态"
                else -> label
            }
        }
    }

    fun localizeModDisplayName(name: String, lang: EffectiveLanguage = effective()): String {
        val sepIdx = name.lastIndexOf(" · ")
        if (sepIdx <= 0) return localizeVariantLabel(name, lang)
        val head = name.substring(0, sepIdx)
        val tail = name.substring(sepIdx + 3)
        return "$head · ${localizeVariantLabel(tail, lang)}"
    }

    /**
     * 对 Python 引擎回调、历史缓存状态文本及跨线程阶段文案进行运行时本地化。
     * 当处于中文模式时直接原样返回，零性能开销；处于英文模式时将已知中文进度/报错映射为准确英文。
     */
    fun localizeRuntimeText(text: String?, lang: EffectiveLanguage = effective()): String? {
        if (text == null) return null
        return localizeRuntimeNonNull(text, lang)
    }

    fun localizeRuntimeNonNull(text: String, lang: EffectiveLanguage = effective()): String {
        if (lang != EffectiveLanguage.EN || text.isEmpty()) return text
        EXACT_RUNTIME_MAP[text]?.let { return it }

        var out = text
        for ((pattern, replacer) in REGEX_RUNTIME_RULES) {
            if (pattern.containsMatchIn(out)) {
                out = pattern.replace(out, replacer)
            }
        }
        for ((zhFrag, enFrag) in FRAGMENT_RUNTIME_MAP) {
            if (out.contains(zhFrag)) {
                out = out.replace(zhFrag, enFrag)
            }
        }
        return out
    }

    private val EXACT_RUNTIME_MAP: Map<String, String> = mapOf(
        // Python engine & catalog messages
        "正在读取官方原版..." to "Reading pristine game bundle...",
        "正在转换为游戏缓存格式..." to "Converting to game cache format...",
        "原版已就绪" to "Pristine bundle ready",
        "正在解析原版资源包..." to "Parsing original asset bundle...",
        "该资源包无需转换，已跳过" to "No conversion required, skipped",
        "正在重打包为游戏缓存格式..." to "Repacking into game cache format...",
        "CDN 版本查询失败，使用磁盘缓存的元数据（可能不是最新版）。" to
            "CDN version query failed; using cached metadata (may be outdated).",
        "无法获取 CDN 版本号（可能离线），请检查网络后重试。" to
            "Unable to fetch CDN version (possibly offline). Check network and retry.",
        "catalog 下载失败，使用磁盘缓存的元数据（可能不是最新版）。" to
            "Catalog download failed; using cached metadata (may be outdated).",
        "CDN 版本查询失败，使用磁盘缓存的 bundle 提示表（可能不是最新版）。" to
            "CDN version query failed; using cached bundle hints (may be outdated).",
        "catalog 下载失败，使用磁盘缓存的 bundle 提示表（可能不是最新版）。" to
            "Catalog download failed; using cached bundle hints (may be outdated).",
        "使用离线缓存的 PC 独占资源目标表。" to "Using cached PC-exclusive target table.",
        "使用磁盘缓存 catalog 解析 PC 独占资源目标表。" to "Resolving PC-exclusive targets from cached catalog.",
        "无法获取 CDN 目录（请检查网络后重试）。" to "Unable to fetch CDN catalog. Check network and retry.",
        "文件不存在或过小" to "File missing or too small",
        "不是有效的 UnityFS bundle（头部签名不符，可能不是 Unity 资源）" to
            "Invalid UnityFS bundle (header signature mismatch)",
        "UnityFS 头部损坏（unity 版本串缺失）" to "Corrupted UnityFS header (missing Unity version string)",
        "UnityFS 头部损坏（revision 串缺失）" to "Corrupted UnityFS header (missing revision string)",
        "UnityFS 头部损坏（size 字段缺失）" to "Corrupted UnityFS header (missing size field)",
        "文件头截断，剩余字节不足 8 字节的 size 字段" to "Truncated header: fewer than 8 bytes remaining for size field",
        "bundle 对象表为空" to "Bundle object table is empty",
        // Task & job stages
        "系统不允许在后台启动任务，请回到应用界面后重试" to
            "Android blocked starting a background service. Return to the app and retry.",
        "正在准备环境..." to "Preparing environment...",
        "正在扫描 Mod 目录..." to "Scanning mod folders...",
        "正在检查冲突与依赖..." to "Checking conflicts and dependencies...",
        "正在提交写入游戏目录..." to "Committing files to game directory...",
        "正在还原官方原版资源..." to "Restoring official pristine assets...",
        "正在读取并合并资源。" to "Reading and merging Spine assets.",
        "正在建立文件索引" to "Building bundle index",
        "正在同步官方目录与本地游戏状态..." to "Syncing official catalog and local game state...",
        "正在读取官方目录..." to "Reading official catalog...",
        "无法读取官方资源目录，请检查网络后重试。" to "Unable to read official asset catalog. Check network and retry.",
        "正在准备已转换产物..." to "Preparing pre-converted bundle...",
        "⚡ 已命中形态缓存，免重打包秒切中..." to "⚡ Variant cache hit — instant switching...",
        "已复用本地原版资源，跳过下载" to "Reusing local pristine bundle (download skipped)",
        "开始下载..." to "Starting download...",
        "正在应用官方 PC 独占资源..." to "Applying official PC-exclusive assets...",
        "正在解压 Mod 素材..." to "Extracting Mod assets...",
        "正在重打包资源..." to "Repacking bundle...",
        "发生未知错误" to "Unknown error occurred",
        "未知错误" to "Unknown error",
        "未知原因" to "Unknown reason",
        "未知异常" to "Unknown error",
        "装入完成" to "Installation complete",
        "卸载完成" to "Uninstalled",
        "已装入" to "Installed",
        "已装入游戏目录" to "Installed to game directory",
        "已取消" to "Cancelled",
        "转换已取消" to "Conversion cancelled",
        "转换失败" to "Conversion failed",
        "直接装入失败" to "Direct install failed",
        "这是纯 PC 端 BepInEx 代码插件（.dll），不含可替换资源，无法在安卓端运行" to
            "PC-only BepInEx code plugin (.dll) with no replaceable game assets; cannot run on Android",
        "直装已取消，请先核对装入记录" to "Direct install cancelled; please verify install ledger",
        "等待中" to "Pending",
        "等待中..." to "Pending...",
        "等待中…" to "Pending…",
        "正在初始化..." to "Initializing...",
        "准备中…" to "Preparing…",
        "处理中..." to "Processing...",
        "处理中…" to "Processing…",
        "正在取消…" to "Cancelling…",
        "正在装入…" to "Installing…",
        "转换中..." to "Converting...",
        "写入中..." to "Writing...",
        "读取资源表…" to "Reading asset table…",
        "收尾…" to "Finalizing…",
        "解包中…" to "Unpacking…",
        "正在准备解包..." to "Preparing unpack...",
        "解包完成，文件已保存到 Download/outputs。" to "Unpack complete. Files saved to Download/outputs.",
        "解包失败" to "Unpack failed",
        "准备扫描" to "Preparing scan",
        "校验 mod 状态" to "Verifying mod states",
        "正在读取产物…" to "Reading bundle…",
        "下载原版中..." to "Downloading original bundle...",
        "命中缓存，秒切就绪" to "Cache hit, ready for instant switch",
        "尚未连接 Shizuku" to "Shizuku not connected",
        "游戏运行中，建议先关闭游戏再装入" to "Game is running; close Brown Dust 2 before installing",
        "已关闭游戏，继续执行…" to "Game closed, continuing…",
        "未能自动关闭游戏，已继续执行；装入完成后请重启游戏" to "Could not auto-close the game; continuing anyway — restart the game after installing.",
        "尚未连接游戏目录访问服务，请先连接内置无线调试或启动 Shizuku" to
            "Game folder access not connected. Connect Built-in Wireless ADB or start Shizuku first.",
        "读取游戏资源目录失败：请确认游戏已安装且无线调试或 Shizuku 已连接就绪" to
            "Failed to read game directory: verify Brown Dust 2 is installed and Wireless ADB or Shizuku is connected.",
        "内置无线调试未连接，无法读取游戏目录" to "Built-in Wireless ADB not connected; cannot read game directory",
        "内置无线调试未连接，请先在设置中连接无线调试后再试。" to "Built-in Wireless ADB not connected. Connect it in Settings first.",
        // Toasts, validations & dialogs from MainViewModel / Services / Repositories
        "当前有装入、还原或备份清理任务正在进行，请稍候" to
            "An install, restore, or backup task is currently running. Please wait.",
        "当前有装入或还原任务正在进行，请稍候" to
            "An install or restore task is currently running. Please wait.",
        "有任务正在进行（装入/预解包/预览），先等它收尾再清缓存。" to
            "A task is currently running (install / pre-unpack / preview). Wait for it to finish before clearing cache.",
        "游戏目录尚未下载对应资源包，请先进入游戏下载完整资源或查看对应角色后再应用" to
            "Target assets are not yet downloaded by the game. Download full assets in-game or view the character first.",
        "所有可应用的 PC 独占资源均已生效，无需重复装入" to "All applicable PC-exclusive assets are already active",
        "无法获取兑换码列表，请检查网络后重试" to "Unable to fetch coupon list. Check your network and retry.",
        "当前没有可装入的目标项" to "No applicable targets available to install",
        "当前没有已装入的 PC 独占资源需要还原" to "No active PC-exclusive assets to restore",
        "日志已保存到 Download，可直接分享" to "Diagnostic log saved to Download",
        "日志保存失败，请重试" to "Failed to save diagnostic log. Please retry.",
        "预解包尚未完成，请等待其结束后再建立文件索引" to
            "Pre-unpack is still running. Wait for it to finish before building the bundle index.",
        "Shizuku 未运行，请先在 Shizuku 中启动服务" to
            "Shizuku is not running. Start the Shizuku service first.",
        "Shizuku 未运行，请先启动 Shizuku 再重试。" to
            "Shizuku is not running. Start Shizuku and retry.",
        "已发起 Shizuku 授权请求，请在弹窗中允许后再试一次。" to
            "Shizuku permission requested. Grant access in the prompt and retry.",
        "无法连接 Shizuku 文件服务，请重启 Shizuku 后重试。" to
            "Unable to bind Shizuku file service. Restart Shizuku and retry.",
        "Shizuku 不可用，无法读取游戏目录" to "Shizuku unavailable; cannot read game directory",
        "无法连接 Shizuku 文件服务" to "Unable to connect to Shizuku file service",
        "读取游戏资源目录失败：请确认游戏已安装、Shizuku 正在运行且已授权" to
            "Failed to read game directory: verify Brown Dust 2 is installed and Shizuku is running & authorized.",
        "读取游戏资源目录失败" to "Failed to read game asset directory",
        "建立文件索引失败。" to "Failed to build bundle index.",
        "游戏资源索引已是最新，无需重扫" to "Game bundle index is already up to date",
        "同一个资源包只可选择一个变体，请取消重复选择后再装入" to
            "Only one variant per target bundle can be installed at a time. Deselect duplicates first.",
        "转换已完成，请点顶栏后台任务完成装入" to
            "Conversion finished. Open Background Task Center in the top bar to install.",
        "这些 mod 已不在当前列表（可能刚重扫过），本次装入已取消" to
            "Selected mods are no longer in the current list; installation cancelled.",
        "所选产物已变更或不能装入，请重新选择" to
            "Selected bundles changed or cannot be installed. Please reselect.",
        "删除失败，可能没有该目录的写入权限" to
            "Delete failed (insufficient write permission for this folder)",
        "这些条目就是 mod 源文件夹本身，请到文件管理器里处理" to
            "These items are root Mod folders themselves; manage them in your file manager.",
        "当前没有可删除的条目" to "No deletable items selected",
        "没有需要更新的 mod" to "No mods require updating",
        "这批产物已走直接装入流程，不能再次搬运；如有失败请先核对。" to
            "These bundles used direct installation and cannot be moved again; verify if any failed.",
        "当前资源已是目标状态，无需覆盖游戏文件" to
            "Game assets already match target state; no overwrite required",
        "没有可提交的转换产物或无法访问外部暂存目录" to
            "No converted bundles ready to commit or staging directory is inaccessible",
        "系统拒绝启动前台服务，装入未开始；请保持应用在前台后重试" to
            "Android blocked starting the foreground service; keep the app in the foreground and retry",
        "装入已取消，请先核对游戏文件和安装记录" to
            "Installation cancelled; please verify game files and install ledger",
        "装入已取消，未改动游戏文件" to
            "Installation cancelled; no game files were modified",
        "读取旧暂存文件被系统拦截（卸载重装残留权限冲突），请重新点击应用/转换即可自动修复" to
            "Stale staging files blocked by Android storage isolation (reinstall UID mismatch). Tap Apply/Convert again to auto-heal.",
        "无法读取部分需要保留的 Mod，未修改游戏文件或装入记录" to
            "Could not read some mods that need to be preserved; no game files or ledger entries were modified",
        "无法读取游戏目录。请确认 Shizuku 正在运行，然后在设置里点「重新检测 Shizuku」。" to
            "Cannot read game directory. Ensure Shizuku is running, then tap \"Recheck Shizuku\" in Settings.",
        "无法获取官方资源清单，请检查网络后重试。" to
            "Unable to fetch official asset catalog. Check your network and retry.",
        "无法写入应用暂存目录，请检查手机剩余存储空间" to
            "Cannot write to app staging directory; check free storage space",
        "无法写入系统 Download/Shared 目录，请检查存储空间或权限" to
            "Cannot write to Download/Shared; check storage space or permissions",
        "找不到对应的形态条目" to "Target variant entry not found",
        "该形态未包含可实时渲染的 Spine 骨骼与图集" to
            "This variant does not contain renderable Spine skeleton and atlas files",
        "切换形态加载失败" to "Failed to load variant",
        "没找到可预览的素材（动画需要 .skel/.json + .atlas；静态至少要有一张 .png）" to
            "No previewable assets found (Spine requires .skel/.json + .atlas; static preview requires at least one .png)",
        "无法从产物中取出可预览的素材" to "Could not extract previewable assets from bundle",
        "核对完成：已按游戏文件内容同步装入记录。" to
            "Reconciliation complete: install ledger synced with actual game files.",
        "已清除上次未完成的中断记录，现在可以正常装入。" to
            "Cleared incomplete record from previous interrupted run. Ready to install.",
        "装入记录的格式已升级（旧版把同一资源包里的多个 mod 记成一条，会导致卸载时连带卸掉别的 mod）。旧记录已清空，游戏里的文件没有动。重新装一次即可恢复状态显示。" to
            "Install ledger format upgraded for multi-mod shared bundles. Legacy records were cleared without touching game files; reinstall once to refresh active badges.",
        // ModRepository & ModContentInspector messages
        "目录读取失败，请检查文件夹权限后重试" to "Failed to read folder. Check folder permissions and retry.",
        "文件夹尚未读完，请稍后重试" to "Folder is still being read. Retry shortly.",
        "目录数量超过扫描上限，请分开添加子文件夹" to "Directory count exceeds scan limit; add subfolders separately.",
        "文件夹层级过深，请直接添加内层文件夹" to "Folder hierarchy is too deep; add the inner folder directly.",
        "压缩包读取失败，请检查文件权限后重试" to "Failed to read archive. Check file permissions and retry.",
        "文件大小为 0 字节（空文件）" to "File size is 0 bytes (empty file)",
        "文件头为 RAR 格式（52 61 72 21），只是后缀被改成了 .zip" to
            "File header is RAR (52 61 72 21) renamed to .zip",
        "文件头为 7z 格式（37 7A BC AF），只是后缀被改成了 .zip" to
            "File header is 7z (37 7A BC AF) renamed to .zip",
        "文件本身是裸 UnityFS 产物（__data），后缀被误改成了 .zip" to
            "File is a raw UnityFS bundle (__data) mistakenly renamed to .zip",
        "这是一个空的 ZIP 压缩包，内部没有任何文件" to "Empty ZIP archive containing no files",
        "文件头不是标准 ZIP（可能未下载完整或后缀错误）" to
            "Not a valid ZIP header (incomplete download or wrong file extension)",
        "检测到安卓产物文件 __data 被封装在 ZIP 内，请解压出 <bundle>/<hash>/__data 目录结构" to
            "Pre-converted Android __data bundle is packed inside a ZIP; extract to <bundle>/<hash>/__data folder structure",
        "检测到安卓产物文件 __data 被封装在 ZIP 内，请解压为文件夹放入" to
            "Pre-converted Android __data bundle is inside a ZIP; extract it as a folder",
        "压缩包内没有找到任何 .skel / .atlas / .png / .modfile 资源文件" to
            "No .skel / .atlas / .png / .modfile Mod assets found inside archive",
        "压缩包带有密码加密，无法自动读取，请先手动解压" to
            "Archive is password-protected; extract it manually first",
        "还原产物的备份失败：还原本身不受影响，但卸载后无法本地秒还原。" to
            "Backup of restored bundle failed: restore succeeded, but future uninstalls will download from CDN.",
        "全局去圣光与反和谐白雾（433 处配置）" to "Global Censor Light & Fog Removal (433 entries)",
        "3.5 周年 UP 抽卡横幅原版立绘（4 幅）" to "3.5th Anniversary Gacha Banner Illustrations (4 banners)",
        "游戏资源已被外部修改" to "Game assets modified externally",
        "安装/卸载/PC 独占/扫描/预解包" to "install / uninstall / PC-exclusive / scan / pre-unpack",
        "目录名不完整" to "Incomplete folder name",
        "装入不会生效，请重新拷贝" to "Will not take effect; re-copy folder",
        "已转换" to "Converted",
        "压缩包读取中断，请检查文件权限后重试" to "Archive read interrupted. Check file permissions and retry.",
        "压缩包读取失败，请重新授予文件夹访问权限" to "Failed to read archive. Re-authorize folder access.",
        "无法确认游戏目录中的原版内容" to "Cannot verify pristine bundle content in game directory",
        "写入备份文件失败" to "Failed to write pristine backup file",
        "备份原版出错" to "Error backing up pristine bundle",
        "提交未返回结果" to "Commit returned no result",
        "无法读取所选文件" to "Cannot read selected file",
        "无法创建解包目录" to "Cannot create unpack output directory",
        "解包未生成任何文件" to "Unpack produced no output files",
        "改名失败，可能没有该目录的写入权限" to "Rename failed (insufficient write permission)",
        "读不到产物的 hash 目录名" to "Cannot read bundle hash folder name",
        "读不到产物的目标 bundle 名" to "Cannot read target bundle name",
        "读不到产物目录的标识" to "Cannot read bundle folder ID",
        "读不到产物目录的内容" to "Cannot read bundle folder contents",
        "目标资源包在游戏目录中不存在" to "Target bundle does not exist in game directory",
        "无法读取游戏文件" to "Cannot read game file",
        "读取游戏文件失败" to "Failed to read game file",
        "没有 externalCacheDir，Shizuku 读不到暂存" to "External cache directory unavailable for Shizuku staging",
        "未知源目录" to "Unknown source directory",
        "源目录查询失败" to "Source directory query failed",
        "源目录尚未完整读取" to "Source directory not fully read yet",
        "源条目缺少标识" to "Source entry missing ID",
        "源条目缺少名称" to "Source entry missing name",
        "源条目缺少类型" to "Source entry missing MIME type",
        "源目录读取未完成" to "Source directory read incomplete",
        "未知源文件" to "Unknown source file",
        "DownloadManager 不可用" to "Android DownloadManager unavailable",
        "无法查询下载记录" to "Cannot query download record",
        "APK 下载记录已失效或大小不符" to "APK download record expired or size mismatch",
        "任务标识或目标正被另一任务占用，请等待任务收尾" to
            "Task ID or target bundle is busy with another task. Please wait.",
        "任务执行失败" to "Task execution failed",
        "任务结束但仍有目标未报告结果，请核对后重试" to
            "Task finished with unreported target outcomes; verify and retry.",
        "用户请求取消任务" to "Task cancelled by user",
        "装入未完成，请先核对游戏文件" to "Install incomplete; verify game files first",
        "未持有提交租约（未调 beginSubmit 或已被别的提交占用），拒绝推进操作日志。" to
            "Commit lease not held; refusing to advance operation journal.",
        "正在核对上次装入，不能改账本或开始新的提交。" to
            "Reconciliation is in progress; cannot modify ledger or start a new commit.",
        "日志缺少完整恢复事实，不能自动补账。" to
            "Operation journal lacks complete recovery facts; cannot auto-reconcile.",
        "提交仍在进行中，不能开始恢复。" to "Commit is still running; cannot start recovery.",
        "已有恢复核对进行中，请等它结束后再试。" to "Reconciliation is already running. Please wait.",
        "没有待核对的装入窗口。" to "No pending install window to reconcile.",
        "未持有恢复租约。" to "Recovery lease not held.",
        "操作日志或账本在恢复期间被改动，拒绝补账。" to
            "Journal or ledger changed during recovery; reconciliation aborted.",
        "没有操作日志可恢复。" to "No operation journal to recover.",
        "没有待核对窗口可补账。" to "No pending window requires reconciliation.",
        "本次恢复租约已失效，拒绝应用旧观察结果。" to "Recovery lease expired; discarding stale observation.",
        "提交仍在进行中，不能清除操作日志。" to "Commit is still running; cannot clear journal.",
        "上次装入仍待核对，不能清除操作日志。" to "Previous install awaits reconciliation; cannot clear journal.",
        "暂存已关闭，无法核对内容" to "Staging closed; cannot verify content",
        "暂存目录身份已改变（路径改指/被替换/身份不可确认），拒绝提交" to
            "Staging directory identity changed; commit refused",
        "暂存内容与准备时不一致，拒绝提交" to "Staged content changed after preparation; commit refused",
        "暂存目录身份已改变，拒绝提交" to "Staging directory identity changed; commit refused",
        "无法打开转换产物 __data" to "Cannot open converted bundle __data",
        "打开数据源后暂存目录身份已改变，拒绝复制" to "Staging directory identity changed; copy refused",
        "暂存复制回调返回 false" to "Staging copy callback returned false",
        "复制回调后暂存目录身份已改变（被替换/改指），拒绝" to "Staging directory identity changed after copy; refused",
        "暂存包含未选择的文件或目录" to "Staging directory contains unexpected files",
        "暂存的 __data 为空" to "Staged __data file is empty",
        "枚举后暂存目录身份已改变，拒绝返回 Ready" to "Staging directory identity changed after enumeration",
        "装入记录为空白，无法确认原有记录" to "Install ledger file is blank",
        "文件头签名不是 UnityFS（缺 b\"UnityFS\\x00\" 开头）" to "Invalid header signature (missing UnityFS magic)"
    )

    private val REGEX_RUNTIME_RULES: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("^形态\\s*(\\d+)$") to { m -> "Variant ${m.groupValues[1]}" },
        Regex("^读取\\s*(\\d+)%$") to { m -> "Reading ${m.groupValues[1]}%" },
        Regex("^解包\\s*(\\d+)/(\\d+)$") to { m -> "Unpacking ${m.groupValues[1]}/${m.groupValues[2]}" },
        Regex("^已完成\\s*(\\d+)/(\\d+)$") to { m -> "Completed ${m.groupValues[1]}/${m.groupValues[2]}" },
        Regex("^队列已更新\\s*\\((\\d+)/(\\d+)\\)$") to { m -> "Queue updated (${m.groupValues[1]}/${m.groupValues[2]})" },
        Regex("^扫描目录\\s*(\\d+)/(\\d+)$") to { m -> "Scanning folder ${m.groupValues[1]}/${m.groupValues[2]}" },
        Regex("^已发现\\s*(\\d+)\\s*个\\s*mod$") to { m -> "Found ${m.groupValues[1]} mod(s)" },
        Regex("^准备装入\\s*(.+)$") to { m -> "Preparing ${m.groupValues[1]}" },
        Regex("^扫描完成：成功\\s*(\\d+)\\s*个，失败\\s*(\\d+)\\s*个。$") to { m ->
            "Indexing complete: ${m.groupValues[1]} succeeded, ${m.groupValues[2]} failed."
        },
        Regex("^已实时加入后台转换队列（共\\s*(\\d+)\\s*项）$") to { m ->
            "Appended to active queue (${m.groupValues[1]} total)"
        },
        Regex("^已加入后台转换队列（共\\s*(\\d+)\\s*项），可继续添加$") to { m ->
            "Added to background queue (${m.groupValues[1]} item(s)). You may keep selecting more."
        },
        Regex("^后台转换结束：有\\s*(\\d+)\\s*项失败，可在顶栏任务中心查看$") to { m ->
            "Background conversion finished with ${m.groupValues[1]} failure(s). Check Task Center for details."
        },
        Regex("^后台装入结束：成功\\s*(\\d+)\\s*项，失败\\s*(\\d+)\\s*项$") to { m ->
            "Background install finished: ${m.groupValues[1]} succeeded, ${m.groupValues[2]} failed"
        },
        Regex("^已装入\\s*(\\d+)\\s*个，重启游戏后生效。$") to { m ->
            "Installed ${m.groupValues[1]} item(s). Restart the game to take effect."
        },
        Regex("^已装入\\s*(\\d+)\\s*个（重启游戏后生效），(\\d+)\\s*个未装入。(.*)$") to { m ->
            val tail = m.groupValues[3].trim()
            val enTail = if (tail.isEmpty()) "" else " " + localizeRuntimeNonNull(tail, EffectiveLanguage.EN)
            "Installed ${m.groupValues[1]} item(s) (restart game to take effect), ${m.groupValues[2]} failed.$enTail"
        },
        Regex("^没有装入成功，(\\d+)\\s*个未装入。(.*)$") to { m ->
            val tail = m.groupValues[2].trim()
            val enTail = if (tail.isEmpty()) "" else " " + localizeRuntimeNonNull(tail, EffectiveLanguage.EN)
            "No items were installed; ${m.groupValues[1]} failed.$enTail"
        },
        Regex("^其中\\s*(\\d+)\\s*个可能已改动游戏文件，请先核对，不要直接重试。$") to { m ->
            "${m.groupValues[1]} item(s) may have modified game files; verify before retrying."
        },
        Regex("^已从手机删除「(.+)」$") to { m -> "Deleted \"${m.groupValues[1]}\" from device" },
        Regex("^「(.+)」正在删除，请稍候$") to { m -> "Deleting \"${m.groupValues[1]}\", please wait" },
        Regex("^「(.+)」就是 mod 源文件夹本身，删不得；要处理请到文件管理器里操作$") to { m ->
            "\"${m.groupValues[1]}\" is an authorized root Mod folder; manage it in your file manager"
        },
        Regex("^已更新「(.+)」，现在可以正常装入了$") to { m ->
            "Updated \"${m.groupValues[1]}\" — ready to install"
        },
        Regex("^「(.+)」已有同版本目录，未改动$") to { m ->
            "\"${m.groupValues[1]}\" already has the current hash folder; unchanged"
        },
        Regex("^「(.+)」暂不能更新：游戏资源还是旧版本，请先打开游戏更新资源$") to { m ->
            "Cannot update \"${m.groupValues[1]}\" yet: local game assets are outdated. Update the game first."
        },
        Regex("^更新「(.+)」失败：(.+)$") to { m ->
            "Failed to update \"${m.groupValues[1]}\": ${localizeRuntimeNonNull(m.groupValues[2], EffectiveLanguage.EN)}"
        },
        Regex("^有\\s*(\\d+)\\s*个\\s*mod\\s*已不在当前列表，本次装入不含它们$") to { m ->
            "${m.groupValues[1]} mod(s) are no longer in the list and were skipped"
        },
        Regex("^这个 bundle 里没有可预览的素材（解出\\s*(\\d+)\\s*个文件）$") to { m ->
            "No previewable assets found in this bundle (${m.groupValues[1]} file(s) unpacked)"
        },
        Regex("^bundle 目录名应为 32 位十六进制，实际只有\\s*(\\d+)\\s*位.*$") to { m ->
            "Bundle folder name must be 32 hex chars, got ${m.groupValues[1]} (likely truncated during adb push with non-ASCII path). Re-copy using an ASCII path."
        },
        Regex("^内含子压缩包：(.+?)，未直接包含可识别的 Mod 资源$") to { m ->
            "Contains nested archive(s): ${m.groupValues[1]} without top-level Mod assets"
        },
        Regex("^内含子压缩包：(.+?)（外层仅有预览图或说明文件）$") to { m ->
            "Contains nested archive(s): ${m.groupValues[1]} (outer level only has preview images or readme)"
        },
        Regex("^压缩包结构损坏或下载不完整（(.+)）$") to { m ->
            "Corrupted or incomplete ZIP archive (${m.groupValues[1]})"
        },
        Regex("^检测到\\s*(.+?)，但缺少配套的\\s*(.+?)，无法构成完整 Spine 动画$") to { m ->
            "Found ${m.groupValues[1]}, but missing ${m.groupValues[2]} required for a complete Spine animation"
        },
        Regex("^仅包含 JPG 图片（(.+?)），BD2 贴图与立绘 Mod 必须为 PNG 或完整 Spine 组件$") to { m ->
            "Contains only JPG image(s) (${m.groupValues[1]}); BD2 mods require PNG textures or complete Spine assets"
        },
        Regex("^仅检测到\\s*(.+?)，未发现 Spine 骨骼图集（\\.skel/\\.atlas）或符合 BD2 命名规范的贴图$") to { m ->
            "Found only ${m.groupValues[1]}; no Spine skeleton/atlas or BD2-named textures detected"
        },
        Regex("^已验证包含完整 Spine 组件（(.+?)\\s*等共\\s*(\\d+)\\s*个文件）(.*)$") to { m ->
            "Verified complete Spine assets (${m.groupValues[1]}, ${m.groupValues[2]} files total)" + m.groupValues[3]
        },
        Regex("^已验证包含 \\.modfile 配置与贴图（(.+?)，资源文件共\\s*(\\d+)\\s*个）(.*)$") to { m ->
            "Verified .modfile config and textures (${m.groupValues[1]}, ${m.groupValues[2]} files)" + m.groupValues[3]
        },
        Regex("^已验证包含 \\.modfile 配置（资源文件共\\s*(\\d+)\\s*个）(.*)$") to { m ->
            "Verified .modfile config (${m.groupValues[1]} files)" + m.groupValues[2]
        },
        Regex("^已验证包含 BD2 命名贴图（(.+?)）(.*)$") to { m ->
            "Verified BD2-named textures (${m.groupValues[1]})" + m.groupValues[2]
        },
        Regex("^核对完成：已按游戏目录实际内容同步记录（其中\\s*(\\d+)\\s*个目标未写入游戏目录，已自动清理中断记录）。$") to { m ->
            "Reconciliation complete: synced ledger with game files (${m.groupValues[1]} untouched target(s) cleaned up)."
        },
        Regex("catalog 预筛跳过\\s*(\\d+)\\s*个与 mod 无关的 bundle，待扫\\s*(\\d+)\\s*个") to { m ->
            "Catalog pre-filter skipped ${m.groupValues[1]} unrelated bundles, ${m.groupValues[2]} to scan"
        },
        Regex("头部声明大小\\s*(\\d+)\\s*B 超过实际\\s*(\\d+)\\s*B（文件被截断）") to { m ->
            "Declared header size (${m.groupValues[1]} B) exceeds actual size (${m.groupValues[2]} B, truncated)"
        },
        Regex("UnityFS 头声明的 bundle 总长\\s*(\\d+)\\s*与文件实际字节数\\s*(\\d+)\\s*不一致，文件不完整") to { m ->
            "Declared UnityFS size (${m.groupValues[1]}) mismatches actual bytes (${m.groupValues[2]}); incomplete file"
        },
        Regex("Mod 素材不完整：图集\\s*(.+?)\\s*引用了贴图\\s*(.+?)，但包内缺失该文件.*") to { m ->
            "Incomplete Mod assets: atlas ${m.groupValues[1]} references missing texture ${m.groupValues[2]}. Please re-extract the full Mod archive."
        },
        Regex("Mod 图集与贴图尺寸不匹配：(.+?)\\s*声明\\s*(.+?)\\s*为\\s*(\\d+x\\d+)，但实际贴图为\\s*(\\d+x\\d+).*") to { m ->
            "Atlas/texture size mismatch: ${m.groupValues[1]} declares ${m.groupValues[2]} as ${m.groupValues[3]}, actual is ${m.groupValues[4]}."
        },
        Regex("^正在转换\\s*\\((\\d+)/(\\d+)\\)[:：]?\\s*(.*)$") to { m ->
            val tail = m.groupValues[3].trim()
            if (tail.isEmpty()) "Converting (${m.groupValues[1]}/${m.groupValues[2]})..."
            else "Converting (${m.groupValues[1]}/${m.groupValues[2]}): $tail"
        },
        Regex("^正在装入\\s*\\((\\d+)/(\\d+)\\)[:：]?\\s*(.*)$") to { m ->
            val tail = m.groupValues[3].trim()
            if (tail.isEmpty()) "Installing (${m.groupValues[1]}/${m.groupValues[2]})..."
            else "Installing (${m.groupValues[1]}/${m.groupValues[2]}): $tail"
        },
        Regex("^正在卸载\\s*\\((\\d+)/(\\d+)\\)[:：]?\\s*(.*)$") to { m ->
            val tail = m.groupValues[3].trim()
            if (tail.isEmpty()) "Uninstalling (${m.groupValues[1]}/${m.groupValues[2]})..."
            else "Uninstalling (${m.groupValues[1]}/${m.groupValues[2]}): $tail"
        },
        Regex("^正在下载原版\\s*(.+)$") to { m -> "Downloading pristine bundle ${m.groupValues[1]}" },
        Regex("^正在重打包\\s*(.+)$") to { m -> "Repacking ${m.groupValues[1]}" },
        Regex("^正在解压\\s*(.+)$") to { m -> "Extracting ${m.groupValues[1]}" },
        Regex("^正在扫描\\s*(.+)$") to { m -> "Scanning ${m.groupValues[1]}" },
        Regex("^已装入\\s*(\\d+)\\s*项$") to { m -> "${m.groupValues[1]} installed" },
        Regex("^已选\\s*(\\d+)\\s*项$") to { m -> "${m.groupValues[1]} selected" },
        Regex("^共\\s*(\\d+)\\s*项$") to { m -> "${m.groupValues[1]} items" },
        Regex("^已删除\\s*(\\d+)\\s*个(.*)$") to { m -> "Deleted ${m.groupValues[1]}" + m.groupValues[2] },
        Regex("^已更新\\s*(\\d+)\\s*个(.*)$") to { m -> "Updated ${m.groupValues[1]}" + m.groupValues[2] },
        Regex("^跳过\\s*(\\d+)\\s*个（已有同版本目录）$") to { m -> "Skipped ${m.groupValues[1]} (already up to date)" },
        Regex("^(\\d+)\\s*个暂不能更新：先打开游戏更新资源后再更新\\s*mod$") to { m ->
            "${m.groupValues[1]} cannot update yet (update game assets first)"
        },
        Regex("^(\\d+)\\s*个是源文件夹，未删$") to { m -> "${m.groupValues[1]} root folder(s) skipped" },
        Regex("^失败\\s*(\\d+)\\s*个$") to { m -> "${m.groupValues[1]} failed" },
        Regex("^1\\s*个失败：(.+)$") to { m -> "1 failed: ${localizeRuntimeNonNull(m.groupValues[1], EffectiveLanguage.EN)}" },
        Regex("^(\\d+)\\s*个失败$") to { m -> "${m.groupValues[1]} failed" },
        Regex("^上次装入可能没有完整收尾：游戏里的文件已经换成新的，但装入记录没来得及更新（涉及\\s*(\\d+)\\s*个资源包：(.+?)）。请用「核对并修复记录」按目标内容补账，不要重新安装。$") to { m ->
            "Previous install may not have finalized its ledger (${m.groupValues[1]} bundle(s): ${m.groupValues[2].replace(" 等", " etc.")}). Tap \"Reconcile & Repair\" instead of reinstalling."
        },
        Regex("^已有一次装入提交进行中（(.+?)），请等它结束再试。$") to { m ->
            "Another install commit is in progress (${m.groupValues[1]}). Wait for it to finish."
        },
        Regex("^(装入记账|删除时销账|批量删除销账|旧格式账本清空|账本复原|账本移除|账本清理)时发现装入记录无法读取，已将原文件保留为\\s*(.+?)，并重建了一份新记录。游戏里的文件没有动。$") to { m ->
            "Install ledger was unreadable; preserved original as ${m.groupValues[2]} and initialized a clean ledger. Game files were untouched."
        },
        Regex("^(装入记账|删除时销账|批量删除销账|旧格式账本清空|账本复原|账本移除|账本清理)失败：(.+)$") to { m ->
            "Ledger update failed: ${localizeRuntimeNonNull(m.groupValues[2], EffectiveLanguage.EN)}"
        },
        Regex("^暂存文件字节数与源不一致（源\\s*(\\d+)，暂存\\s*(\\d+)）：(.+)$") to { m ->
            "Staged file size mismatch (source ${m.groupValues[1]} B vs staged ${m.groupValues[2]} B): ${m.groupValues[3]}"
        },
        Regex("^暂存文件为空，拒绝提交：(.+)$") to { m -> "Staged file is empty; commit refused: ${m.groupValues[1]}" },
        Regex("^导出路径(越出输出目录|与输出目录不同根)，拒绝:\\s*(.+)$") to { m ->
            "Export path escapes output directory; refused: ${m.groupValues[2]}"
        },
        Regex("^文件头中\\s*(.+?)\\s*字符串未在\\s*(\\d+)\\s*字节窗口内以.*结尾$") to { m ->
            "Header string ${m.groupValues[1]} not null-terminated within ${m.groupValues[2]} bytes"
        },
        Regex("^已结算\\s*(\\d+)\\s*个目标；有\\s*(\\d+)\\s*个无法核对、(\\d+)\\s*个内容与预期不符。已保留操作日志。$") to { m ->
            "Settled ${m.groupValues[1]} target(s); ${m.groupValues[2]} unverified, ${m.groupValues[3]} mismatched. Operation journal preserved."
        }
    )

    private val FRAGMENT_RUNTIME_MAP: List<Pair<String, String>> = listOf(
        "[PC独占] " to "[PC Exclusive] ",
        "[PC独占]" to "[PC Exclusive]",
        "（角色立绘动画）" to " (Standing Animation)",
        "（技能过场演出）" to " (Skill Cutscene)",
        "（战斗技能演出）" to " (Battle Animation)",
        "（心契之约与特别插画）" to " (Fated Guest & Special)",
        "（抽卡横幅立绘）" to " (Gacha Banner)",
        "（全局去圣光/迷雾）" to " (Global Decensor Fog)",
        "（心契之约 · 阶段 " to " (Fated Guest · Stage ",
        "（心契之约）" to " (Fated Guest)",
        "骨骼（.skel/.json）" to "skeleton (.skel/.json)",
        "图集（.atlas）" to "atlas (.atlas)",
        "贴图（.png）" to "texture (.png)",
        "空目录或无资源文件" to "empty folder or no asset files",
        "，但本次资源索引解析未完成" to ", but bundle index resolution did not complete",
        "，但当前资源索引未匹配到目标包" to ", but current bundle index has no matching target",
        "；若游戏刚更新，请在设置中点「重建资源索引」" to "; if the game recently updated, tap \"Rebuild Bundle Index\" in Settings",
        "判断哪些资源被改过，要先从官方 CDN（cdn.bd2.pmang.cloud）取到一份资源清单（catalog），这一步没成功。" to
            "Fetching the official asset catalog from CDN (cdn.bd2.pmang.cloud) is required to detect modified bundles, and that request failed.",
        "请确认 Shizuku 已启动并授权后重试。若决定放弃核对，可手动选择「忽略并清除记录」。" to
            "Ensure Shizuku is running and authorized, then retry. To abandon reconciliation, choose \"Discard Record\".",
        "游戏尚未下载该资源包，无线/ADB Shizuku 无权新建目录（请先进入游戏下载完整资源或查看对应角色）：" to
            "Game has not downloaded this bundle yet, and ADB Shizuku cannot create missing folders (download assets in-game first): ",
        "重打包失败：" to "Repack failed: ",
        "官方原版基底下载失败：" to "Failed to download pristine base bundle: ",
        "PC 独占资源转换失败: " to "PC-exclusive conversion failed: ",
        "官方原版还原失败：" to "Failed to restore pristine bundle: ",
        "原版备份失败：" to "Pristine backup failed: ",
        "原版备份未完成，未覆盖游戏文件：" to "Pristine backup incomplete; game files untouched: ",
        "已跳过装入（未能备份原版）：" to "Skipped install (pristine backup failed): ",
        "校验未通过，已跳过：" to "Validation failed, skipped: ",
        "装入预检失败，未改动游戏文件：" to "Install preflight failed; game files untouched: ",
        "装入未完成，请先核对游戏文件和安装记录：" to "Install incomplete; verify game files and ledger: ",
        "装入未完成：" to "Install incomplete: ",
        "解包失败：" to "Unpack failed: ",
        "扫描未完成：" to "Scan incomplete: ",
        "扫描检查失败：" to "Scan check failed: ",
        "预解包没能启动：" to "Failed to start pre-unpack: ",
        "导出日志失败：" to "Failed to export log: ",
        "导出失败：" to "Export failed: ",
        "预览准备失败：" to "Failed to prepare preview: ",
        "核对失败：" to "Reconciliation failed: ",
        "装入核对异常：" to "Install reconciliation error: ",
        "装入记录读取异常：" to "Failed to read install ledger: ",
        "装入记录读取失败：" to "Failed to read install ledger: ",
        "装入记录写入失败（旧账本保持原样）：" to "Failed to write install ledger (previous ledger kept): ",
        "装入记录序列化失败：" to "Failed to serialize install ledger: ",
        "装入记录清空失败：" to "Failed to clear install ledger: ",
        "装入记录销账异常：" to "Failed to remove ledger entry: ",
        "装入记录损坏，不能安全补账：" to "Corrupted install ledger; cannot reconcile safely: ",
        "装入记录损坏，无法核对上次装入是否收尾：" to "Corrupted install ledger; cannot verify previous install: ",
        "无法读取装入恢复状态：" to "Cannot read install recovery state: ",
        "无法确认上次装入是否收尾（账本或操作日志读取失败），暂不允许再次装入：" to
            "Cannot confirm previous install finalized (ledger/journal read error); new install blocked: ",
        "暂存阶段记录失败，未触碰游戏文件：" to "Failed to record staging journal; game files untouched: ",
        "游戏文件已替换，但替换标记未能保存，请先核对：" to
            "Game files replaced, but journal marker save failed; reconcile first: ",
        "游戏文件已替换，但记账未完成，请先核对：" to
            "Game files replaced, but ledger update did not finish; reconcile first: ",
        "写前意图记录失败：" to "Failed to record pre-write journal intent: ",
        "操作日志无法安全恢复：" to "Operation journal cannot be safely recovered: ",
        "操作日志中的还原事实无效：" to "Invalid restore facts in operation journal: ",
        "还原事实无效：" to "Invalid restore facts: ",
        "待恢复操作对同一个资源包的事实冲突：" to "Conflicting recovery facts for bundle: ",
        "待恢复操作对同一 URI 的账本事实冲突：" to "Conflicting recovery facts for mod URI: ",
        "获取 bundle 元数据失败：" to "Failed to fetch bundle metadata: ",
        "获取 bundle 命名提示失败：" to "Failed to fetch bundle naming hints: ",
        "无效的资源包名称：" to "Invalid bundle name: ",
        "缺少有效的 convertedHashDir：" to "Missing valid convertedHashDir: ",
        "缺少 convertedHashDir，拒绝覆盖：" to "Missing convertedHashDir; overwrite refused: ",
        "无法读取已转换产物：" to "Cannot read pre-converted bundle: ",
        "已转换产物为空：" to "Pre-converted bundle is empty: ",
        "形态缓存读取为空：" to "Variant cache entry is empty: ",
        "无效的原版资源路径：" to "Invalid pristine bundle path: ",
        "无法读取 Mod 目录：" to "Cannot read Mod folder: ",
        "无法读取 Mod 文件：" to "Cannot read Mod file: ",
        "Mod 未提供可用的文件：" to "Mod provides no usable files: ",
        "无法创建 Mod 暂存目录：" to "Cannot create Mod staging directory: ",
        "找不到 hash 目录 " to "Hash folder not found: ",
        "意外中断：" to "Unexpected interruption: ",
        "暂存内容核对失败：" to "Staged content verification failed: ",
        "无法创建或读取暂存根：" to "Cannot create or read staging root: ",
        "无法创建独占暂存目录：" to "Cannot create exclusive staging directory: ",
        "暂存复制失败：" to "Staging copy failed: ",
        "暂存树枚举失败：" to "Staging tree enumeration failed: ",
        "清理失败：" to "Cleanup failed: ",
        "加载失败：" to "Load failed: ",
        "拷贝到游戏目录失败：" to "Failed to copy into game directory: ",
        "游戏目录读取失败：" to "Failed to read game directory: ",
        "游戏目录列举失败" to "Failed to list game directory",
        "已有一次装入提交进行中" to "Another install commit is already in progress",
        "上次装入还有未核对的记录" to "Unreconciled records remain from previous install",
        "请先核对后再装入，以免重复覆盖。" to "please reconcile before installing again.",
        "；目标未改动" to "; target unchanged",
        "；请先核对游戏文件和装入记录" to "; please verify game files and install ledger",
        "还原失败: " to "Restore failed: ",
        "还原失败：" to "Restore failed: ",
        "保存 bundle 失败: " to "Failed to save bundle: ",
        "原版 bundle 文件不存在: " to "Original bundle not found: ",
        "写出后 UnityFS 完整性校验未通过: " to "Post-write UnityFS integrity check failed: ",
        "原子替换输出文件失败: " to "Atomic output replacement failed: ",
        "处理 PC 独占资源包异常: " to "PC-exclusive bundle processing error: ",
        "无法读取文件大小: " to "Cannot read file size: ",
        "无法读取文件头: " to "Cannot read file header: ",
        "文件头解析失败: " to "Header parse failed: ",
        "bundle 加载失败：" to "Bundle load failed: ",
        "bundle 对象表解析失败：" to "Bundle object table parse failed: ",
        " — 安装不受影响，仅无法预览" to " — install unaffected, preview unavailable",
        "（输出目录 " to " (output dir ",
        "）" to ")",
        "（" to " (",
        "出错：" to "Error: ",
        "读取中断" to "read interrupted",
        "未连接 Shizuku" to "Shizuku disconnected",
        "下载失败" to "Download failed",
        "转换失败" to "Conversion failed",
        "校验失败" to "Verification failed",
        "装入失败" to "Install failed",
        "卸载失败" to "Uninstall failed",
        "、" to ", "
    )
}
