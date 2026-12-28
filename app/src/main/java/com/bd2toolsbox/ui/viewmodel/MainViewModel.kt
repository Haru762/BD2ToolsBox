package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import com.bd2toolsbox.core.fileaccess.DirectoryCopyEntry
import com.bd2toolsbox.core.fileaccess.DirectoryCopySource
import com.bd2toolsbox.core.fileaccess.decideBackupGate
import com.bd2toolsbox.core.model.ConvertedOverwritePlan
import com.bd2toolsbox.core.model.AstcRecommendationWarning
import com.bd2toolsbox.core.model.GameRunningWarning
import com.bd2toolsbox.core.model.HashRenameResult
import com.bd2toolsbox.core.model.ModScanProgress
import com.bd2toolsbox.core.model.PcExclusiveCatalogResult
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.core.model.PrepackPlan
import com.bd2toolsbox.core.model.UninstallPlan
import com.bd2toolsbox.core.model.PurgeOutcome
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.operations.RecoveryDisposition
import com.bd2toolsbox.core.i18n.AppLanguage
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.core.storage.ModSnapshotStore
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.core.storage.SettingsRepository
import com.bd2toolsbox.core.storage.SharedPreferencesSettingsStore
import com.bd2toolsbox.core.storage.PristineVerifier
import com.bd2toolsbox.core.storage.SnapshotEntry
import com.bd2toolsbox.core.storage.StreamingDigest
import com.bd2toolsbox.core.storage.VariantAliasStore
import com.bd2toolsbox.core.storage.VariantArtifactCache
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.AvatarRepository
import com.bd2toolsbox.data.repository.BundleBackupRepository
import com.bd2toolsbox.data.repository.CharacterMetaRepository
import com.bd2toolsbox.data.repository.CharacterRepository
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.feature.install.MoveCommitHost
import com.bd2toolsbox.feature.install.UninstallExecutor
import com.bd2toolsbox.feature.mods.ScanExecutor
import com.bd2toolsbox.feature.mods.ScanRunHost
import com.bd2toolsbox.feature.mods.ScanRunProgress
import com.bd2toolsbox.feature.preview.PrepackExecutor
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.data.repository.SpineRuntimeRepository
import com.bd2toolsbox.data.repository.UpdateRepository
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.service.LocalAdbManager
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.service.ScanService
import com.bd2toolsbox.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

@HiltViewModel
class MainViewModel @Inject constructor(
    internal val savedStateHandle: SavedStateHandle,
    // T17：应用上下文与有状态仓储改构造注入（Hilt 单例），不再用
    // initialize(context)+lateinit 装配。appContext 现为非空注入值；旧代码里的
    // appContext?./appContext!! 仍能编译（只是冗余），不强行改写 51 处无关调用点。
    @ApplicationContext internal val appContext: Context,
    internal val characterRepository: CharacterRepository,
    internal val modRepository: ModRepository,
    internal val installedModRepository: InstalledModRepository,
    internal val backupRepository: BundleBackupRepository,
    internal val previewCacheRepository: PreviewCacheRepository,
    internal val modEngine: ModEngine,
    // T20：清理残留的手工 get(context) 单例，改成与其他仓储同样的构造注入。
    internal val characterMetaRepository: CharacterMetaRepository,
    internal val avatarRepository: AvatarRepository,
    internal val spineRuntimeRepository: SpineRuntimeRepository,
    internal val updateRepository: UpdateRepository,
    internal val commitHost: MoveCommitHost,
    internal val uninstallExecutor: UninstallExecutor,
    internal val scanRunHost: ScanRunHost,
    internal val scanExecutor: ScanExecutor,
    internal val prepackExecutor: PrepackExecutor,
) : ViewModel() {

    companion object {
        // Conversion and commit survive the Activity, so the write gate must too.
        internal val bundleWriteActive = AtomicBoolean()

        /** Shizuku 官方 app 的包名，用于「打开 Shizuku」按钮。 */
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

        // T28：只落这两个小型恢复参数（搜索词 + 状态筛选名）。
        internal const val KEY_SEARCH_QUERY = "mod_search_query"
        internal const val KEY_STATE_FILTER = "mod_state_filter"

        /**
         * mod 源目录列表在 SharedPreferences 里的分隔符。
         *
         * 用换行而不是 JSON：URI 规范要求换行必须转义，所以它绝不会出现在值里，
         * 这么写就不必为一个字符串列表专门养一个 Gson 实例。
         */
        internal const val DIR_SEPARATOR = "\n"

        /**
         * 无 Shizuku 时的手动装入命令（需要 root shell）。
         *
         * 转换产物统一暂存于应用专属外置目录 `Android/data/com.bd2toolsbox/files/staged_shared/`
         * （无 Shizuku 时亦会同步导出至 `Download/Shared`）。使用 `cp -rf src/. dst/` 合并覆盖，
         * 完成后一并清理暂存目录与可能残留的 `Download/Shared`。
         */
        /** 系统拒绝启动前台服务时给用户的话（T15）。任务没开跑，所以只需让用户回到前台重试。 */
        const val FGS_REFUSED_MESSAGE = "系统不允许在后台启动任务，请回到应用界面后重试"

        const val MANUAL_INSTALL_COMMAND =
            "cp -rf /storage/emulated/0/Android/data/com.bd2toolsbox/files/staged_shared/. " +
            "/storage/emulated/0/Android/data/com.neowizgames.game.browndust2/files/UnityCache/Shared/ " +
            "&& rm -rf /storage/emulated/0/Android/data/com.bd2toolsbox/files/staged_shared /storage/emulated/0/Download/Shared"

        /** UnityFS bundle 文件头的魔数（"UnityFS" + 结尾 NUL，共 8 字节），产物 __data 的损坏判定用。
         *  用字节字面量而不是字符串：源码字符串里的裸 NUL 既看不见也容易被编辑工具吞掉。 */
        internal val UNITYFS_MAGIC = byteArrayOf(0x55, 0x6E, 0x69, 0x74, 0x79, 0x46, 0x53, 0x00)
    }

    /**
     * 干净判定的纯函数实现（T09）。无状态、无 `Context`，构造一次即可复用。
     *
     * 摘要用默认的流式 SHA-256 —— 最大 bundle 实测 414 MB，读进内存不是选项
     * （`StreamingDigest` 的 64 KiB 分块）。
     */
    internal val verifier = PristineVerifier()

    internal val variantArtifactCache: VariantArtifactCache by lazy {
        val baseDir = runCatching { appContext.getExternalFilesDir(null) }.getOrNull()
            ?: runCatching { appContext.filesDir }.getOrNull()
            ?: appContext.cacheDir
        VariantArtifactCache(File(baseDir, "variant_cache"))
    }

    internal val _variantCacheEpoch = MutableStateFlow(0)
    val variantCacheEpoch: StateFlow<Int> = _variantCacheEpoch.asStateFlow()

    internal val variantAliasStore: VariantAliasStore by lazy {
        val dir = runCatching { appContext.filesDir }.getOrNull() ?: appContext.cacheDir
        VariantAliasStore(File(dir, VariantAliasStore.FILENAME))
    }

    internal val _variantAliases by lazy {
        MutableStateFlow(runCatching { variantAliasStore.loadAll() }.getOrDefault(emptyMap()))
    }
    val variantAliases: StateFlow<Map<String, String>> get() = _variantAliases.asStateFlow()

    internal val _customVariantTags by lazy {
        MutableStateFlow(runCatching { variantAliasStore.loadCustomTags() }.getOrDefault(emptyList()))
    }
    val customVariantTags: StateFlow<List<String>> get() = _customVariantTags.asStateFlow()

    /**
     * 全部 mod 源目录。
     *
     * 原先只记一个：选哪个就只显示哪个，换目录等于把上一个的 mod 全从列表里抹掉 ——
     * 而 mod 本来就常散在好几处（按作者分的、下载堆着的、自己整理过的）。
     *
     * 只存 URI、不把文件拷到一处：拷贝动辄几个 GB，而且会废掉用户原有的目录结构。
     * 扫描时遍历全部目录再合并，按 mod uri 去重（用户可能同时加了 A 和 A/sub）。
     */
    internal val _modSourceDirs = MutableStateFlow<List<Uri>>(emptyList())
    val modSourceDirs: StateFlow<List<Uri>> = _modSourceDirs.asStateFlow()

    /**
     * 「有没有目录」以及「其中某一个」。
     *
     * 保留这个是为了让判空的地方（欢迎页、下拉刷新等）不必都改成查列表长度；
     * 值取列表第一个，null 表示一个目录都没有。
     */
    val modSourceDirectoryUri: StateFlow<Uri?> = _modSourceDirs
        .map { it.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal val _modsList = MutableStateFlow<List<ModInfo>>(emptyList())
    val modsList: StateFlow<List<ModInfo>> = _modsList.asStateFlow()

    internal val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    internal val _modScanProgress = MutableStateFlow<ModScanProgress?>(null)
    val modScanProgress: StateFlow<ModScanProgress?> = _modScanProgress.asStateFlow()

    internal val _isUpdatingCharacters = MutableStateFlow(false)
    val isUpdatingCharacters: StateFlow<Boolean> = _isUpdatingCharacters.asStateFlow()

    val showShimmer: StateFlow<Boolean> =
        combine(_modsList, _isLoading, _isUpdatingCharacters) { mods, isScanning, isUpdating ->
            (isScanning || isUpdating) && mods.isEmpty()
        }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), false)

    internal val _selectedMods = MutableStateFlow<Set<Uri>>(emptySet())
    val selectedMods: StateFlow<Set<Uri>> = _selectedMods.asStateFlow()

    /** T27：用户设置的唯一读写入口（保留 SharedPreferences 键值）。 */
    internal val settingsStore by lazy {
        SharedPreferencesSettingsStore(appContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE))
    }

    internal val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(settingsStore, AppTheme.entries.map { it.name }.toSet())
    }

    /** T27：明/暗/跟随系统。缺失默认 LIGHT；接入主题由 T39/T47。 */
    internal val _themeMode = MutableStateFlow(ThemeMode.LIGHT)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /** 界面语言：跟随系统 / 简体中文 / English，免重启实时生效。 */
    internal val _appLanguage = MutableStateFlow(I18n.userLanguage())
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    internal val _useAstc = MutableStateFlow(false)

    /** 装入前是否自动备份原版 bundle，让卸载能本地秒还原而不必重新下载。默认开。 */
    internal val _backupOriginals = MutableStateFlow(true)
    val backupOriginals: StateFlow<Boolean> = _backupOriginals.asStateFlow()

    /**
     * 跟随壁纸取色（Material You）。默认**关** —— 壁纸配色未必和界面里那套状态色协调，
     * 交给用户主动开。Android 12 以下即便开了也无效（主题里会忽略）。
     */
    internal val _dynamicColor = MutableStateFlow(false)
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    /** 手选的配色预设。开了「跟随壁纸取色」时它让位（系统那套没法再叠预设）。 */
    internal val _appTheme = MutableStateFlow(AppTheme.PURPLE)
    val appTheme: StateFlow<AppTheme> = _appTheme.asStateFlow()

    /**
     * 自定义壁纸的 SAF URI；null = 不用壁纸。
     *
     * 存 URI 而不是把图拷进 app 目录：省一份体积，用户换图也不必再来一趟。
     * 代价是要拿持久化读权限（见 [setWallpaper]），否则重启后读不到。
     */
    internal val _wallpaperUri = MutableStateFlow<Uri?>(null)
    val wallpaperUri: StateFlow<Uri?> = _wallpaperUri.asStateFlow()

    /**
     * 内容层盖在壁纸上的遮罩不透明度，0f = 壁纸全见（字最难读）、1f = 完全挡住壁纸。
     *
     * 有这个滑块是因为「壁纸好看」和「字看得清」天生冲突，而哪张图配多少合适
     * 只有用户自己知道 —— 与其我定死一个值，不如给条滑块。默认 0.82：
     * 实测这个值下浅色图能看清正文，深色图也还能辨认壁纸内容。
     */
    internal val _wallpaperScrim = MutableStateFlow(0.82f)
    val wallpaperScrim: StateFlow<Float> = _wallpaperScrim.asStateFlow()

    internal val wallpaperScrimWrites = Mutex()

    /** 备份占用（字节数, 个数），供设置区显示。 */
    internal val _backupUsage = MutableStateFlow(0L to 0)
    val backupUsage: StateFlow<Pair<Long, Int>> = _backupUsage.asStateFlow()
    val useAstc: StateFlow<Boolean> = _useAstc.asStateFlow()

    internal val _selectedQuality = MutableStateFlow("HD")
    val selectedQuality: StateFlow<String> = _selectedQuality.asStateFlow()

    internal val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    /**
     * 搜索词与状态筛选（T28：**落 SavedStateHandle**）。
     *
     * 以前它们是裸 `MutableStateFlow`，旋转屏幕或进程被回收重建后筛选条件就丢了 ——
     * 用户回到「全部」的几十上百条里重新找一遍。`savedStateHandle` 早就在构造函数里
     * 注入着，但**一次都没被用过**（死参数）。
     *
     * 只存这两个**小型恢复参数**（一个字符串 + 一个枚举名）：不塞 MOD 列表、
     * 不塞图片、不塞大批文件对象 —— 那些由仓库与任务状态自己恢复。
     */
    internal val _searchQuery = MutableStateFlow(savedStateHandle.get<String>(KEY_SEARCH_QUERY) ?: "")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** 状态筛选。null = 全部。上百个 mod 时靠它快速找出「当前生效的是哪些」。 */
    internal val _stateFilter = MutableStateFlow(
        savedStateHandle.get<String>(KEY_STATE_FILTER)
            ?.let { name -> ModInstallState.entries.firstOrNull { it.name == name } }
    )
    val stateFilter: StateFlow<ModInstallState?> = _stateFilter.asStateFlow()

    val filteredModsList: StateFlow<List<ModInfo>> =
        combine(_modsList, _searchQuery, _stateFilter) { mods, query, filter ->
            val byState = if (filter == null) mods else mods.filter { it.installState == filter }
            if (query.isBlank()) {
                byState
            } else {
                val keywords = query.split(" ").filter { it.isNotBlank() }
                byState.filter { modInfo ->
                    keywords.all { keyword -> modMatchesSearchKeyword(modInfo, keyword) }
                }
            }
        }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), emptyList())

    internal val _installJobs = MutableStateFlow<List<InstallJob>>(emptyList())
    val installJobs: StateFlow<List<InstallJob>> = _installJobs.asStateFlow()

    /**
     * 转换 / 装入专用的作用域。**故意不用 viewModelScope，也故意不在 onCleared 里取消。**
     *
     * 用户反馈「装 mod 时放着不管容易被杀」。两个原因叠在一起：
     *   1. 没有前台服务，切后台后系统把整个进程当空闲后台回收
     *   2. 跑在 viewModelScope 上，用户退出界面时 ViewModel onCleared、协程被取消
     * 只补第 1 条（[InstallService]）解决不了第 2 条 —— 这是 v6.5 做预解包时踩过的坑。
     *
     * 重打包断在中途会在游戏目录留下半个 __data，比慢一点严重得多，所以这条流程
     * 一旦开始就该跑完。生命周期挂在进程上（前台服务负责让进程活着），
     * 而不是挂在界面上。
     */
    internal val installScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    internal val _showInstallDialog = MutableStateFlow(false)
    val showInstallDialog: StateFlow<Boolean> = _showInstallDialog.asStateFlow()

    internal val _showTaskCenter = MutableStateFlow(false)
    val showTaskCenter: StateFlow<Boolean> = _showTaskCenter.asStateFlow()

    internal val _isConversionQueueOpen = MutableStateFlow(false)
    val isConversionQueueOpen: StateFlow<Boolean> = _isConversionQueueOpen.asStateFlow()

    /** 当前转换/下载阶段是否允许安全终止（进入最终游戏目录原子写入临界区前为 true）。 */
    internal val _canCancelInstallBatch = MutableStateFlow(false)
    val canCancelInstallBatch: StateFlow<Boolean> = _canCancelInstallBatch.asStateFlow()
    internal val userCancelledInstallBatch = AtomicBoolean(false)
    @Volatile
    internal var activeInstallBatchJob: Job? = null

    internal val repackQueueLock = Any()
    internal var activeRepackSession: LiveRepackSession? = null

    internal enum class RepackQueuePhase { OPEN, CLOSING }

    internal class LiveRepackSession(jobs: List<InstallJob>) {
        var phase = RepackQueuePhase.OPEN
        val pendingQueue = ArrayDeque(jobs)
        val inFlightBundles = HashSet<String>()
        val supersededJobIds = HashSet<String>()
        var workerScope: CoroutineScope? = null
        var activeWorkers = 0
        val cacheKey = jobs.first().jobId
        val baseFetch = Semaphore(6)
        val pythonRepack = Semaphore(2)
    }

    internal val _finalInstallResult = MutableStateFlow<FinalInstallResult?>(null)
    val finalInstallResult: StateFlow<FinalInstallResult?> = _finalInstallResult.asStateFlow()
    
    // 批次處理開始時間（用於計算總耗時）
    internal var batchStartTimeMs: Long = 0L

    internal val _uninstallState = MutableStateFlow<UninstallState>(UninstallState.Idle)
    val uninstallState: StateFlow<UninstallState> = _uninstallState.asStateFlow()

    internal val _unpackState = MutableStateFlow<UnpackState>(UnpackState.Idle)
    val unpackState: StateFlow<UnpackState> = _unpackState.asStateFlow()

    internal val _unpackInputFile = MutableStateFlow<Uri?>(null)
    val unpackInputFile: StateFlow<Uri?> = _unpackInputFile.asStateFlow()

    internal val _mergeState = MutableStateFlow<MergeState>(MergeState.Idle)
    val mergeState: StateFlow<MergeState> = _mergeState.asStateFlow()

    internal val _showMergeDialog = MutableStateFlow(false)
    val showMergeDialog: StateFlow<Boolean> = _showMergeDialog.asStateFlow()

    internal val _moveState = MutableStateFlow<MoveState>(MoveState.Idle)
    val moveState: StateFlow<MoveState> = _moveState.asStateFlow()

    internal val _bundleScanState = MutableStateFlow<BundleScanState>(BundleScanState.Idle)
    val bundleScanState: StateFlow<BundleScanState> = _bundleScanState.asStateFlow()

    internal val _shizukuReady = MutableStateFlow(false)
    val shizukuReady: StateFlow<Boolean> = _shizukuReady.asStateFlow()

    internal val shizukuBinderReceived = Shizuku.OnBinderReceivedListener { reconcileOnShizukuConnect() }
    internal val shizukuBinderDead = Shizuku.OnBinderDeadListener { refreshShizukuReadiness() }
    internal val shizukuPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ ->
        reconcileOnShizukuConnect()
    }
    internal val localAdbAvailabilityListener: () -> Unit = { reconcileOnShizukuConnect() }

    /** 装入/还原前若检测到《棕色尘埃2》仍在运行，弹出此预警供用户一键关闭游戏或仍要继续。 */
    internal val _gameRunningWarning = MutableStateFlow<GameRunningWarning?>(null)
    val gameRunningWarning: StateFlow<GameRunningWarning?> = _gameRunningWarning.asStateFlow()
    internal var pendingGameGuardAction: (() -> Unit)? = null

    /** 低运存设备（< 8 GiB）首次转换含多张高清贴图的普通 PC Mod 时弹出的 ASTC 压缩建议。 */
    internal val _astcRecommendationWarning = MutableStateFlow<AstcRecommendationWarning?>(null)
    val astcRecommendationWarning: StateFlow<AstcRecommendationWarning?> = _astcRecommendationWarning.asStateFlow()
    internal var pendingAstcGuardAction: (() -> Unit)? = null

    internal val _showVersionMismatchWarning = MutableStateFlow(false)
    val showVersionMismatchWarning: StateFlow<Boolean> = _showVersionMismatchWarning.asStateFlow()

    // Stored for deferred scan execution after user confirmation
    internal var pendingCheckResult: BundleCheckResult? = null
    // appContext 已改为构造注入（见主构造器）。

    internal val vmInstanceId: Long = ProcessInstallRegistry.allocateOwnerId()

    internal var initialized = false
    internal var initializationJob: Job? = null
    internal var shizukuCheckJob: Job? = null
    internal var shizukuInitializationChecked = false
    internal var scanJob: Job? = null
    @Volatile internal var pendingScan: Boolean = false
    @Volatile internal var deferredRescanAfterActiveTask: Boolean = false

    /** 媒体隔离标记未能建立时的告知；UI 消费后调 [clearMediaExclusionNotice]。 */
    internal val _mediaExclusionNotice = MutableStateFlow<String?>(null)
    val mediaExclusionNotice: StateFlow<String?> = _mediaExclusionNotice.asStateFlow()

    /** 上一次清空备份的真实结果；null 表示本次会话还没清过。 */
    internal val _backupPurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val backupPurgeResult: StateFlow<PurgeOutcome?> = _backupPurgeResult.asStateFlow()

    // ------------------------------------------------ 批量预解包

    internal val _prepackPlan = MutableStateFlow<PrepackPlan?>(null)
    val prepackPlan: StateFlow<PrepackPlan?> = _prepackPlan.asStateFlow()

    /**
     * 角色表里的全部角色名，供「按角色」主界面用。
     *
     * 必须是全量而非「有 mod 的那些」—— 用户也想看出自己还缺谁。
     * 角色表是启动时下载的，所以在这里按需读一次并缓存。
     */
    internal val _allCharacterNames = MutableStateFlow<List<String>>(emptyList())
    val allCharacterNames: StateFlow<List<String>> = _allCharacterNames.asStateFlow()

    /** NPC（商店/路人模型）角色名，列表里排在可玩角色之后的单独分区。 */
    internal val _npcCharacterNames = MutableStateFlow<List<String>>(emptyList())
    val npcCharacterNames: StateFlow<List<String>> = _npcCharacterNames.asStateFlow()

    /**
     * 头像预取失败（网络类异常、没补齐）—— 角色列表据此在正中提示「请检查网络」。
     *
     * 缓存在本地的那些照常显示：图源在 GitHub，国内直连常常整趟都拿不到，
     * 一片占位图标总得有个说法，否则用户只会以为功能坏了。
     */
    internal val _avatarSyncFailed = MutableStateFlow(false)
    val avatarSyncFailed: StateFlow<Boolean> = _avatarSyncFailed.asStateFlow()

    internal var avatarSyncWatcher: Job? = null

    /** 旧格式账本被清空时的一次性告知；null 表示无需提示。 */
    internal val _ledgerResetNotice = MutableStateFlow<String?>(null)
    val ledgerResetNotice: StateFlow<String?> = _ledgerResetNotice.asStateFlow()

    /** 启动时因授权失效被移出列表的 mod 文件夹（tree URI 字符串）；null = 没有要说的。 */
    internal val _lostSourceDirsNotice = MutableStateFlow<List<String>?>(null)
    val lostSourceDirsNotice: StateFlow<List<String>?> = _lostSourceDirsNotice.asStateFlow()

    /**
     * 启动核对结论：上次那次装入提交有没有留下「文件已换、账本未存」的窗口
     * （T08 二轮整改，复核真缺陷 2）。
     *
     * ## 为什么必须有这条通道
     *
     * T08 一轮把 `InstalledModRepository.checkRecovery()` 的**判据**做扎实了（21 条用例
     * 覆盖三态），但生产代码里**没有一个调用者**，也没有任何 UI 渲染
     * `RecoveryVerdict.PendingReconciliation` —— 于是验收第 2 条「重启后进入明确的
     * 待核对状态」在交付代码里**不可能发生**。初始化路径上调用一次并把结论放进这个
     * StateFlow，就是让那句话真的成立。
     *
     * ## 为什么用三态的 `RecoveryVerdict` 而不是 `Boolean`
     *
     * `Unknown`（journal 读不出来）必须能与 `Consistent`（没问题）区分开 ——
     * 把「不知道」渲染成「一切正常」正是计划验收禁止的「自动伪装成全成功」。
     * UI 侧因此只对 `PendingReconciliation` 弹提示，`Unknown` 只记日志。
     *
     * 初值 `Consistent` 而不是 null：核对是启动路径上的一次同步读，
     * 「还没核对」这个中间态对用户没有意义（它转瞬即逝），
     * 而 null 会让 UI 侧多一个必须处理的分支。
     */
    internal val _recoveryVerdict =
        MutableStateFlow<OperationJournalStore.RecoveryVerdict>(
            OperationJournalStore.RecoveryVerdict.Consistent
        )
    val recoveryVerdict: StateFlow<OperationJournalStore.RecoveryVerdict> =
        _recoveryVerdict.asStateFlow()

    /**
     * T25：启动核对的细分结论（中断 / 已替换待核对 / 已提交 / 未知）。
     * 与 [recoveryVerdict] 同一次启动检查产出；UI 尚未消费，保留为恢复入口。
     */
    /**
     * 初始化完成的一次性信号（T32）。
     *
     * 自动检查更新以前直接在这里调 checkForUpdates(auto = true)；更新逻辑搬进
     * UpdateViewModel 之后，**ViewModel 不互相注入**（T55 的 R6），改由界面观察这个
     * 信号后转交 UpdateViewModel。
     */
    internal val _initializationCompleted = MutableStateFlow(false)
    val initializationCompleted: StateFlow<Boolean> = _initializationCompleted.asStateFlow()

    internal val _recoveryDispositions = MutableStateFlow<List<RecoveryDisposition>>(emptyList())
    val recoveryDispositions: StateFlow<List<RecoveryDisposition>> =
        _recoveryDispositions.asStateFlow()
    internal val reconciliationMutex = Mutex()

    /**
     * 批量预解包进度。null 表示没在跑。
     *
     * 真正的进度源在 [PrepackService]（它与本进程同生共死，直接共享 StateFlow）。
     * 用 Eagerly 而非 WhileSubscribed：设置弹层关掉后仍要能感知任务结束。
     *
     * 直接把 [PrepackService.Progress] 透出去，不压成 Triple —— 加了 detail
     * （「读取 62%」/「解包 12/48」）之后四个字段，Triple 装不下，而且靠位置取值
     * 本来就容易搞错。
     * （「读取 62%」/「解包 12/48」）之后四个字段，Triple 装不下，而且靠位置取值
     * 本来就容易搞错。
     */
    val prepackProgress: StateFlow<PrepackService.Progress?> =
        PrepackService.progress
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    /** 预览缓存占用（字节数, 条目数）。 */
    internal val _previewCacheUsage = MutableStateFlow(0L to 0)
    val previewCacheUsage: StateFlow<Pair<Long, Int>> = _previewCacheUsage.asStateFlow()

    /** 上一次清空预览缓存的真实结果；null 表示本次会话还没清过。 */
    internal val _previewPurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val previewPurgeResult: StateFlow<PurgeOutcome?> = _previewPurgeResult.asStateFlow()

    /**
     * Spine 运行时（pixi-spine）的占用字节数，0 表示还没下过。
     *
     * 它不随安装包分发（专有许可，与本项目 GPLv3 不兼容），首次预览时才下一份，
     * 所以要有个地方让用户看到「它在不在、占多少」，以及下坏了能清掉重下 ——
     * 预览页的失败提示里就是让用户来这儿清的。
     */
    internal val _spineRuntimeUsage = MutableStateFlow(0L)
    val spineRuntimeUsage: StateFlow<Long> = _spineRuntimeUsage.asStateFlow()

    /** 上一次清理 Spine 运行时的真实结果；null 表示本次会话还没清过。 */
    internal val _spinePurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val spinePurgeResult: StateFlow<PurgeOutcome?> = _spinePurgeResult.asStateFlow()

    /**
     * 使用引导看过了没有。false 时盖在主界面之上。
     *
     * 初值给 true（不显示）而不是 false：[initialize] 是在 setContent 之前跑的、
     * 读 prefs 又是同步的，所以真实值第一帧就位；万一哪天调用顺序变了，
     * 宁可老用户少看一次引导，也别让每个人启动时都闪一下引导页。
     */
    internal val _onboardingDone = MutableStateFlow(true)
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    // ------------------------------------------------ 官方 PC 独占资源（_v3 / 反和谐）

    internal val _pcExclusiveState = MutableStateFlow<PcExclusivePlanState>(PcExclusivePlanState.Hidden)
    val pcExclusiveState: StateFlow<PcExclusivePlanState> = _pcExclusiveState.asStateFlow()

    internal var cachedPcExclusiveCatalog: Pair<String, PcExclusiveCatalogResult>? = null
    internal val pcExclusiveCatalogFetch = Mutex()
    internal var pcExclusiveCatalogRevalidation: Pair<Long, Deferred<PcExclusiveCatalogResult?>>? = null
    internal var pcExclusiveDialogJob: Job? = null
    internal var pcExclusiveDialogRequest = 0L
    internal var pcExclusivePrewarmJob: Job? = null
    internal var pcExclusiveIncludeCensorCloud = true
    internal var pcExclusiveSkipModdedBundles = true

    internal val _pcExclusiveActiveCount = MutableStateFlow(0)
    val pcExclusiveActiveCount: StateFlow<Int> = _pcExclusiveActiveCount.asStateFlow()

    // ------------------------------------------------ 一键卸载

    internal val _uninstallPlan = MutableStateFlow<UninstallPlan?>(null)
    val uninstallPlan: StateFlow<UninstallPlan?> = _uninstallPlan.asStateFlow()

    internal val _isUninstallScanning = MutableStateFlow(false)
    val isUninstallScanning: StateFlow<Boolean> = _isUninstallScanning.asStateFlow()

    // --- Bundle Scan Dialog Actions ---

    /** 用户确认后执行启动期发现的 bundle 扫描（Phase 2），结束后收尾初始化。
     *
     * 跑在 [installScope] 而不是 viewModelScope：全量扫描 20–40 分钟，用户必然会
     * 切出去 —— viewModelScope 在界面销毁时取消协程，扫描断一半（与转换/装入
     * 同一条教训，见 [com.bd2toolsbox.service.InstallService] 的类注释）。期间
     * [ScanService] 钉住进程 + 通知栏进度；界面销毁后 in-app 进度条没了就没了，
     * 通知栏是主进度通道。
     */
    /** 扫描进度（由服务驱动的宿主推入；界面状态是它的映射）。 */
    internal val scanProgress = MutableStateFlow(ScanRunProgress(0, 0, "", ""))

    /**
     * 原版备份的尝试结果。
     *
     * 三态而不是布尔：[NotNeeded]（备份关着 / 不是原版 / 已经备份过）与 [Saved]
     * 对调用方是同一个含义，但与 [Failed] **不同** —— 用布尔会把「跳过」和
     * 「做了且成功」压成同一个 `true`，那样 `decideBackupGate` 的输入就失真了。
     */
    internal sealed class BackupAttempt {
        /** 这次不需要备份（或已经备份过）。 */
        object NotNeeded : BackupAttempt()

        /** 备份已落盘。 */
        object Saved : BackupAttempt()

        /** 备份失败，[reason] 是给用户看的原因。 */
        data class Failed(val reason: String) : BackupAttempt()
    }

    /**
     * 本次任务里没做成的备份（T07 二轮整改，裁定 3 附加）。
     *
     * 三处备份失败都记到这里：转换流程顺手备份（`processSingleJob`）、还原产物顺手备份
     * （`restoreBaseBundle`）、以及提交路径上因备份失败被跳过的目标。前两处不中止任务，
     * 只有一闪而过的 toast；都收进来之后 [summarizeResults] 才能在结果对话框里
     * 如实回报「哪些备份没做成」—— 那正是用户原话要的「回报是否全部完成，
     * 如果没有则显示哪些没有」。
     *
     * 用同步列表：`processSingleJob` 的 job 是分阶段并发跑的，
     * 累加必须线程安全。按 [FailedJobInfo.hashedName] 去重，同一个 bundle 只留一条。
     *
     * **不改变** [FinalInstallResult.successfulJobs] / [FinalInstallResult.failedJobs]：
     * 备份失败不是装入失败（CDN 能重下），计数只反映装载结果。
     */
    internal val unfinishedBackups: MutableList<FailedJobInfo> =
        Collections.synchronizedList(mutableListOf())

    /**
     * 「装产物会覆盖同包已装 mod」的预警。
     *
     * 类型本身在 `core.model`（[ConvertedOverwritePlan]）：它只描述业务参数，
     * 存的是产物 uri 字符串而不是 `ModInfo`，所以不依赖 Android 对象。
     */
    internal val _convertedOverwritePlan = MutableStateFlow<ConvertedOverwritePlan?>(null)
    val convertedOverwritePlan: StateFlow<ConvertedOverwritePlan?> = _convertedOverwritePlan.asStateFlow()

    /** Keep the original tree grant when querying the selected hash directory and `__data`. */
    internal class DocumentFileCopySource(
        private val context: Context,
        private val root: Uri
    ) : DirectoryCopySource {
        val rootId: String get() = root.toString()
        private val nodes = hashMapOf(rootId to root)

        override fun listChildren(directoryId: String): List<DirectoryCopyEntry> {
            val directory = nodes[directoryId] ?: throw java.io.IOException("未知源目录")
            val docId = DocumentsContract.getDocumentId(directory)
            val queryUri = DocumentsContract.buildChildDocumentsUriUsingTree(root, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            try {
                val cursor = context.contentResolver.query(queryUri, projection, null, null, null)
                    ?: throw java.io.IOException("源目录查询失败")
                return cursor.use {
                    val extras = it.extras
                    if (extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                        !extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()) {
                        throw java.io.IOException("源目录尚未完整读取")
                    }
                    val idColumn = it.getColumnIndexOrThrow(projection[0])
                    val nameColumn = it.getColumnIndexOrThrow(projection[1])
                    val mimeColumn = it.getColumnIndexOrThrow(projection[2])
                    val out = ArrayList<DirectoryCopyEntry>()
                    while (it.moveToNext()) {
                        val childId = it.getString(idColumn) ?: throw java.io.IOException("源条目缺少标识")
                        val name = it.getString(nameColumn) ?: throw java.io.IOException("源条目缺少名称")
                        val mime = it.getString(mimeColumn) ?: throw java.io.IOException("源条目缺少类型")
                        val uri = DocumentsContract.buildDocumentUriUsingTree(root, childId)
                        val id = uri.toString()
                        nodes[id] = uri
                        out.add(DirectoryCopyEntry(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR))
                    }
                    out
                }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                throw java.io.IOException("源目录读取未完成", failure)
            }
        }

        override fun openFile(fileId: String): java.io.InputStream? {
            val uri = nodes[fileId] ?: throw java.io.IOException("未知源文件")
            return context.contentResolver.openInputStream(uri)
        }
    }

    internal val _hiddenMods = MutableStateFlow<Set<String>>(emptySet())

    /** 已隐藏的条目数，供工作台显示「恢复已隐藏的项」是否有内容可恢复。 */
    val hiddenCount: StateFlow<Int> = _hiddenMods
        .map { it.size }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 0)

    /**
     * 正在删除 / 刚删掉的条目 uri（**墓碑**）。
     *
     * 两个用途：
     *  1. 防重入：同一条正在删时，重复的删除请求直接挡掉；
     *  2. 防「复活」：乐观删除把条目摘掉的那一刻，文件其实还在磁盘上 —— 任何**已经开跑**
     *     的扫描（或 retryCatalogValidation 的整表回写）都还能把它扫回来，行就又跳出来了。
     *     删除成功的 uri **留在集合里**（墓碑），扫描收尾过滤完之后由 [rescanAllModSources]
     *     统一清空；删除失败/中断的则立刻摘掉，否则这个还在的 mod 会被永久挡在扫描结果外。
     *
     * 并发集合：批量删除的循环跑在 IO 线程上。
     */
    internal val deletingModUris: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal val _isDeletingAbnormal = MutableStateFlow(false)

    /** 一键删除异常 mod 是否在进行中：区头按钮据此置灰防重入。 */
    val isDeletingAbnormal: StateFlow<Boolean> = _isDeletingAbnormal.asStateFlow()

    /** 与 [isDeletingAbnormal] 配套的布尔（与 outdatedUpdateBusy 同款）：按钮点击都在主线程上。 */
    internal var abnormalDeleteBusy = false

    /** 通知节流用。下载进度回调一秒来几十次，每次都发 Intent 既没必要也会被系统丢弃。 */
    internal var lastInstallNotifyMs = 0L

    internal val clearSelectionForNextScan = java.util.concurrent.atomic.AtomicBoolean(false)

    // ---------------------------------------------------------------- 冷启动列表快照

    /**
     * 上次扫描落定的整张列表，序列化在 filesDir 里，冷启动先拿它把「全部」填上。
     *
     * 为什么需要：角色表是本地文件、按角色视图秒开，而「全部」必须等整个 SAF 扫描
     * （上千个 mod 要好几秒），于是冷启动时那一页永远是空的 —— 用户以为 mod 没了。
     * 有快照后先显示上次的结果，扫描在后台跑完再整表替换（[rescanAllModSources]）。
     *
     * 快照只是显示用的缓存，**不是**事实来源：它可能过期（用户删了目录、撤销了授权、
     * 在文件管理器里动了文件），这些偏差都由随后的那次扫描收敛；扫描还会把新结果写回去。
     * 因此读写失败、文件损坏都只是「这次没有快照」，不影响任何功能。
     *
     * ## 磁盘格式与读写语义都在 [ModSnapshotStore]（T10 迁出）
     *
     * 本类从这一版起**只做转发**：`ModInfo` ⇄ [SnapshotEntry] 的转换（`Uri` 是 android
     * 类型，Store 刻意不碰）、以及「读出来之后怎么灌进列表」。块里旧实现的三个真缺陷被
     * 一并修掉（失败不上报、改名回退先删目标再改名 → 新旧皆失、schema 校验散在四处），
     * 详见 `ModSnapshotStore` 的类注释与 `docs/refactor/evidence/T10.md` §2。
     *
     * **旧快照仍能读回**：0.2.16 release 写出的 `{"a":…,"b":…,"c":…}`（字段被 R8 改名、
     * `version` 被整个删掉）由 Store 的 legacy 分支按 `mapping.txt` 的无歧义映射迁移读取。
     * 新写出的文件用规范键名，**绝不**再写 `a`/`b`/`c`。
     */
    internal var snapshotStoreDir: File? = null
    internal var snapshotStoreInstance: ModSnapshotStore? = null

    /**
     * 本轮进程里扫描是否已经落定过一次。
     *
     * 快照只许在这次扫描**之前**进场：扫描一旦出过结果，列表就是事实，
     * 迟到的快照不许再把它盖回去 —— 尤其扫出空表（用户把目录清空了）那种情况，
     * 被旧快照覆盖就是「删掉的 mod 又回来了」，而且不会再有下一次扫描来纠正。
     */
    @Volatile
    internal var scanSettled = false

    // ---------------------------------------------------------------- 干净检测

    internal data class BundleCleanVersion(val quality: String, val qualityGeneration: Long, val localGeneration: Long)

    internal data class BundleCleanSnapshot(
        val states: Map<String, BundleCleanState>,
        val hashes: Map<String, String>,
        val meta: Map<String, Pair<Long, String>>?,
        val sizes: Map<String, Long> = emptyMap(),
    )

    internal data class PcExclusiveCleanCache(
        val version: BundleCleanVersion,
        val targets: List<PcExclusiveTarget>,
        val snapshot: BundleCleanSnapshot,
    )

    internal val bundleCleanLock = Any()
    internal val bundleCleanScan = Mutex()
    internal var bundleQualityGeneration = 0L
    internal var bundleCleanGeneration = 0L
    // Only the full snapshot uses this flag; the targeted cache is keyed by local generation.
    internal var pcExclusiveCleanStatesDirty = true
    internal var cachedPcExclusiveCleanStates: PcExclusiveCleanCache? = null

    /** 上次干净检测的结果：bundle 名 -> 干净程度。装 mod 时用它决定基底从哪来。 */
    internal var bundleCleanStates: Map<String, BundleCleanState> = emptyMap()

    /** 同一次检测里记下的 bundle 名 -> hash 目录名，避免每个 job 都重新遍历游戏目录。 */
    internal var gameBundleHashes: Map<String, String> = emptyMap()
    internal var gameBundleSizes: Map<String, Long> = emptyMap()

    /**
     * 上次干净检测失败的原因，null 表示上次检测跑完了（结果可能是空表，那是「确实都干净」）。
     *
     * 有这个字段才能把「都是原版」和「压根没测出来」分开。缺了它，Shizuku 断开或者
     * 连不上 CDN 时，一键卸载会显示「游戏目录里所有资源都是官方原版」—— 用户据此
     * 以为 mod 已经卸干净，实际一个都没动。
     */
    internal var cleanScanError: String? = null

    /**
     * 上面那句的技术细节（哪个域名、底层抛的原文），收进对话框的折叠区。
     *
     * 分开是因为这两段的读者不同：主文案要让玩家一眼知道该干什么，
     * 技术原文只在排查时有用 —— 摊在正文里只会把那句「检查网络后重试」淹掉。
     */
    internal var cleanScanDetail: String? = null

    /** 当前画质 catalog 的 bundle 元数据（bundle 名 -> (原版大小, 内容哈希)）。
     *  null = 这次没拿到（离线且无缓存），查表类的检查只能跳过。 */
    internal var catalogBundleMeta: Map<String, Pair<Long, String>>? = null
    internal var catalogBundleMetaQuality: String? = null

    /**
     * **另一档**画质（HD ↔ SD）的 bundle 元数据，只用于分辨「版本轮换」与「画质错配」。
     *
     * 为什么非要有它：实测同代 HD/SD 两档 catalog 有 1412 个 hex 同名不同哈希
     * （尺寸中位缩放 0.616）。只看当前档的「hash 不符」，分不出这是游戏更新轮换了哈希
     * 还是产物本来就按另一档转的 —— 判错的代价是把另一档画质的产物改到当前档哈希位，
     * 游戏照读不误，静默装错画质（见 [ModDefect.QUALITY_MISMATCH]）。
     *
     * 只与 [catalogBundleMeta] 成对更新，且要求两者都是新鲜表：null（另一档没取到、
     * 或当前档本身是降级表）时，hash 不符一律保守按 STALE 拦住，不错改。
     */
    internal var otherTierBundleMeta: Map<String, Pair<Long, String>>? = null

    /** 元数据是否来自离线降级（磁盘缓存的旧表）：true 时查表判定仍做，但结果
     *  可能基于旧版 catalog，[unverifiedModCount] 照亮「未校验」标识提醒用户。 */
    internal var catalogMetaDegraded = false

    /** 因拿不到 catalog 而没做过期检查的 mod 数，>0 时 Mods 顶栏亮「无信号」标识。
     *  离线降级表查出的异常照常显示 —— 但基于降级表的判定可能误报（游戏刚更新、
     *  缓存表还是旧版时会把新 mod 也判过期），所以降级时全部查表条目都计为未验证。 */
    internal val _unverifiedModCount = MutableStateFlow(0)
    val unverifiedModCount: StateFlow<Int> = _unverifiedModCount.asStateFlow()

    // ---------------------------------------------------------------- 待更新（hash 目录改名）

    // 改名结果类型在 core.model（[HashRenameResult]）：它只描述结果，
    // 「跳过（目标名已存在）不是失败」这条语义由类型本身表达，不依赖 ViewModel。

    /** 「待更新」区在更新期间置 true：按钮置灰防重复点。 */
    internal val _isUpdatingOutdated = MutableStateFlow(false)
    val isUpdatingOutdated: StateFlow<Boolean> = _isUpdatingOutdated.asStateFlow()

    /** 改名任务的防并发标志：单点与一键共用，同一时刻只允许一个跑。只在主线程读写。 */
    internal var outdatedUpdateBusy = false

    internal val _previewState = MutableStateFlow<PreviewState>(PreviewState.Idle)
    val previewState: StateFlow<PreviewState> = _previewState.asStateFlow()

    // ------------------------------------------------ 检查更新

    /**
     * 发现的新版本。非 null = 有新版本可用，界面上挂更新弹窗。
     *
     * 只在手动点「检查更新」且确实有新版本时才有值 —— 没有启动时自动检查，
     * App 不会自己在后台打 GitHub。
     */
    internal val _staticPreviewImages = MutableStateFlow<List<String>>(emptyList())
    val staticPreviewImages: StateFlow<List<String>> = _staticPreviewImages.asStateFlow()
    internal val _staticPreviewTempDir = MutableStateFlow<String?>(null)

    // ------------------------------------------------ 公开动作与测试反射兼容委托入口

    fun variantAliasKeyFor(mod: ModInfo) : String = variantAliasKeyForImpl(mod)
    fun resolveVariantAlias(mod: ModInfo, aliases: Map<String, String> = _variantAliases.value) : String? = resolveVariantAliasImpl(mod, aliases)
    fun updateVariantAlias(mod: ModInfo, alias: String?) = updateVariantAliasImpl(mod, alias)
    fun addCustomVariantTag(tag: String) = addCustomVariantTagImpl(tag)
    fun removeCustomVariantTag(tag: String) = removeCustomVariantTagImpl(tag)
    fun isFastSwitchCached(mod: ModInfo) : Boolean = isFastSwitchCachedImpl(mod)
    fun cachedFastSwitchUrisFor(mods: List<ModInfo>) : Set<String> = cachedFastSwitchUrisForImpl(mods)
    fun setThemeMode(mode: ThemeMode) = setThemeModeImpl(mode)
    fun setAppLanguage(language: AppLanguage) = setAppLanguageImpl(language)
    fun setAppTheme(theme: AppTheme) = setAppThemeImpl(theme)
    fun previewWallpaperScrim(alpha: Float) = previewWallpaperScrimImpl(alpha)
    fun commitWallpaperScrim() = commitWallpaperScrimImpl()
    fun setWallpaperScrim(alpha: Float) = setWallpaperScrimImpl(alpha)
    fun setWallpaper(uri: Uri?) = setWallpaperImpl(uri)
    fun setStateFilter(state: ModInstallState?) = setStateFilterImpl(state)
    internal fun modMatchesSearchKeyword(modInfo: ModInfo, keyword: String) : Boolean = modMatchesSearchKeywordImpl(modInfo, keyword)
    fun initialize() = initializeImpl()
    private fun restoreModSourceDirs(prefs: android.content.SharedPreferences) = bridged_restoreModSourceDirs(prefs)
    fun addModSourceDir(context: Context, uri: Uri?) : Boolean = addModSourceDirImpl(context, uri)
    fun clearMediaExclusionNotice() = clearMediaExclusionNoticeImpl()
    fun removeModSourceDir(uri: Uri) = removeModSourceDirImpl(uri)
    fun setUseAstc(useAstc: Boolean) = setUseAstcImpl(useAstc)
    fun setBackupOriginals(enabled: Boolean) = setBackupOriginalsImpl(enabled)
    fun setDynamicColor(enabled: Boolean) = setDynamicColorImpl(enabled)
    fun refreshBackupUsage() = refreshBackupUsageImpl()
    fun clearBackups() = clearBackupsImpl()
    fun clearBackupPurgeResult() = clearBackupPurgeResultImpl()
    fun backupFingerprint() : String = backupFingerprintImpl()
    private fun hasActiveInstallTask() : Boolean = bridged_hasActiveInstallTask()
    fun backupPurgeBlocker() : String? = backupPurgeBlockerImpl()
    fun prefetchAvatars() = prefetchAvatarsImpl()
    fun retryAvatarSync() = retryAvatarSyncImpl()
    fun dismissLedgerResetNotice() = dismissLedgerResetNoticeImpl()
    fun dismissLostSourceDirsNotice() = dismissLostSourceDirsNoticeImpl()
    private fun checkRecoveryOnStartup() = bridged_checkRecoveryOnStartup()
    fun preparePrepack() = preparePrepackImpl()
    fun dismissPrepackPlan() = dismissPrepackPlanImpl()
    fun startPrepack() = startPrepackImpl()
    fun cancelPrepack() = cancelPrepackImpl()
    fun refreshPreviewCacheUsage() = refreshPreviewCacheUsageImpl()
    fun clearPreviewCache() = clearPreviewCacheImpl()
    fun clearPreviewPurgeResult() = clearPreviewPurgeResultImpl()
    fun previewCacheBlocker() : String? = previewCacheBlockerImpl()
    fun refreshSpineRuntimeUsage() = refreshSpineRuntimeUsageImpl()
    fun clearSpineRuntime() = clearSpineRuntimeImpl()
    fun clearSpinePurgeResult() = clearSpinePurgeResultImpl()
    fun completeOnboarding() = completeOnboardingImpl()
    fun replayOnboarding() = replayOnboardingImpl()
    fun setSelectedQuality(quality: String) = setSelectedQualityImpl(quality)
    fun refreshPcExclusiveActiveCount() = refreshPcExclusiveActiveCountImpl()
    @JvmOverloads fun openPcExclusiveDialog(forceRefresh: Boolean = false) = openPcExclusiveDialogImpl(forceRefresh)
    fun refreshPcExclusiveDialog() = refreshPcExclusiveDialogImpl()
    fun dismissPcExclusiveDialog() = dismissPcExclusiveDialogImpl()
    fun setPcExclusiveIncludeCensorCloud(enabled: Boolean) = setPcExclusiveIncludeCensorCloudImpl(enabled)
    fun setPcExclusiveSkipModdedBundles(enabled: Boolean) = setPcExclusiveSkipModdedBundlesImpl(enabled)
    fun startInstallPcExclusive(context: Context) = startInstallPcExclusiveImpl(context)
    fun startRestorePcExclusive(context: Context) = startRestorePcExclusiveImpl(context)
    fun prepareUninstallAll() = prepareUninstallAllImpl()
    fun dismissUninstallPlan() = dismissUninstallPlanImpl()
    fun uninstallAll(context: Context) = uninstallAllImpl(context)
    fun confirmBundleScan() = confirmBundleScanImpl()
    fun dismissBundleScan() = dismissBundleScanImpl()
    fun dismissVersionMismatchWarning() = dismissVersionMismatchWarningImpl()
    fun exportLogs() = exportLogsImpl()
    fun requestGameScan() = requestGameScanImpl()
    fun setSearchActive(isActive: Boolean) = setSearchActiveImpl(isActive)
    fun onSearchQueryChanged(query: String) = onSearchQueryChangedImpl(query)
    fun toggleModSelection(modUri: Uri) = toggleModSelectionImpl(modUri)
    fun toggleSelectAll() = toggleSelectAllImpl()
    fun toggleSelectAllForUris(uris: Set<Uri>) = toggleSelectAllForUrisImpl(uris)
    fun toggleSelectAllForGroup(groupHash: String) = toggleSelectAllForGroupImpl(groupHash)
    fun initiateBatchRepack(context: Context) = initiateBatchRepackImpl(context)
    fun startRepackFor(context: Context, mods: List<ModInfo>) = startRepackForImpl(context, mods)
    private fun processInstallJobs(context: Context) = bridged_processInstallJobs(context)
    private fun processInstallJobs(context: Context, jobs: List<InstallJob>) = bridged_processInstallJobs(context, jobs)
    private fun processInstallJobs(context: Context, jobs: List<InstallJob>, showModal: Boolean = false, allowLiveAppend: Boolean = false) = bridged_processInstallJobs(context, jobs, showModal, allowLiveAppend)
    fun cancelInstallBatch() = cancelInstallBatchImpl()
    fun removePendingInstallJob(jobId: String) : Boolean = removePendingInstallJobImpl(jobId)
    private fun backupRestoredBundle(hashedName: String, hashDir: String, output: File, provenance: BackupProvenance) = bridged_backupRestoredBundle(hashedName, hashDir, output, provenance)
    private fun tryUseBackup(context: Context, bundleName: String) : String? = bridged_tryUseBackup(context, bundleName)
    private fun tryUseBackup(context: Context, bundleName: String, forRestore: Boolean) : String? = bridged_tryUseBackup(context, bundleName, forRestore)
    private suspend fun tryUseLocalBundle(context: Context, bundleName: String) : String? = bridged_tryUseLocalBundle(context, bundleName)
    private suspend fun backupPristineOriginal(bundleName: String) : BackupAttempt = bridged_backupPristineOriginal(bundleName)
    private fun reportBackupFailure(hashedName: String, message: String) = bridged_reportBackupFailure(hashedName, message)
    fun dismissConvertedOverwritePlan() = dismissConvertedOverwritePlanImpl()
    fun confirmConvertedOverwrite(context: Context) = confirmConvertedOverwriteImpl(context)
    fun dismissGameRunningWarning() = dismissGameRunningWarningImpl()
    fun proceedDespiteGameRunning() = proceedDespiteGameRunningImpl()
    fun forceStopGameAndProceed(context: Context) = forceStopGameAndProceedImpl(context)
    fun enableAstcAndProceed() = enableAstcAndProceedImpl()
    fun keepAstcOffAndProceed() = keepAstcOffAndProceedImpl()
    fun dismissAstcRecommendation() = dismissAstcRecommendationImpl()
    fun installConvertedBundles(context: Context, mods: List<ModInfo>) = installConvertedBundlesImpl(context, mods)
    private fun doInstallConvertedBundles(context: Context, targets: List<ModInfo>) = bridged_doInstallConvertedBundles(context, targets)
    private fun resolveRealPath(uri: Uri) : String? = resolveRealPathImpl(uri)
    internal fun callResolveRealPath(uri: Uri) : String? = resolveRealPath(uri)
    private fun saveFileToDownloads(context: Context, file: File, relativeDestPath: String, rootDir: String) : Uri? = saveFileToDownloadsImpl(context, file, relativeDestPath, rootDir)
    internal fun callSaveFileToDownloads(context: Context, file: File, relativeDestPath: String, rootDir: String) : Uri? = saveFileToDownloads(context, file, relativeDestPath, rootDir)
    fun clearModSourceDirectory() = clearModSourceDirectoryImpl()
    fun hideMod(mod: ModInfo) = hideModImpl(mod)
    fun clearHidden() = clearHiddenImpl()
    fun isModSourceRoot(uri: Uri) : Boolean = isModSourceRootImpl(uri)
    fun deleteModFolder(context: Context, mod: ModInfo, onDone: (Boolean, String) -> Unit) = deleteModFolderImpl(context, mod, onDone)
    fun deleteAbnormalMods(context: Context, targets: List<ModInfo>) = deleteAbnormalModsImpl(context, targets)
    fun aliasOf(bundleName: String) : String = aliasOfImpl(bundleName)
    fun setModAlias(mod: ModInfo, alias: String) = setModAliasImpl(mod, alias)
    private fun summarizeResults() = bridged_summarizeResults()
    fun closeInstallDialog() = closeInstallDialogImpl()
    fun openTaskCenter() = openTaskCenterImpl()
    fun closeTaskCenter() = closeTaskCenterImpl()
    fun hideInstallDialog() = hideInstallDialogImpl()
    fun clearCompletedInstallHistory() = clearCompletedInstallHistoryImpl()
    fun moveFilesToGame(silent: Boolean = false) = moveFilesToGameImpl(silent)
    fun recheckShizuku() : Boolean = recheckShizukuImpl()
    fun resetMoveState() = resetMoveStateImpl()
    fun removeSingleMod(context: Context, mod: ModInfo) = removeSingleModImpl(context, mod)
    fun removeModUrisFromBundle(context: Context, targetHash: String, urisToRemove: Set<String>) = removeModUrisFromBundleImpl(context, targetHash, urisToRemove)
    fun initiateUninstall(context: Context, hashedName: String) = initiateUninstallImpl(context, hashedName)
    fun resetUninstallState() = resetUninstallStateImpl()
    fun setUnpackInputFile(uri: Uri?) = setUnpackInputFileImpl(uri)
    fun initiateUnpack(context: Context) = initiateUnpackImpl(context)
    fun resetUnpackState() = resetUnpackStateImpl()
    fun initiateMerge(context: Context) = initiateMergeImpl(context)
    fun resetMergeState() = resetMergeStateImpl()
    fun refreshModSourcesOnReturn() = refreshModSourcesOnReturnImpl()
    fun rescanAllModSources(preserveSelection: Boolean = false) = rescanAllModSourcesImpl(preserveSelection)
    fun retryCatalogValidation() = retryCatalogValidationImpl()
    fun updateOutdatedMod(context: Context, mod: ModInfo) = updateOutdatedModImpl(context, mod)
    fun updateAllOutdatedMods(context: Context) = updateAllOutdatedModsImpl(context)
    private fun applyInstallState(mods: List<ModInfo>) : List<ModInfo> = bridged_applyInstallState(mods)
    fun dismissPreviewState() = dismissPreviewStateImpl()
    fun installSingle(context: Context, converted: ModInfo?, source: ModInfo?) = installSingleImpl(context, converted, source)
    fun installFromPreviewRequest(context: Context, uriString: String, bakedSpineSkin: String?) = installFromPreviewRequestImpl(context, uriString, bakedSpineSkin)
    fun prepareAndShowPreview(context: Context, modInfo: ModInfo, siblingVariants: List<ModInfo> = emptyList()) = prepareAndShowPreviewImpl(context, modInfo, siblingVariants)
    fun cleanupUpdateApk() = cleanupUpdateApkImpl()
    fun dismissStaticPreview() = dismissStaticPreviewImpl()

    /**
     * **刻意不取消 [installScope]。**
     *
     * onCleared 意味着界面没了（用户退出、或系统回收 Activity），但正在跑的转换/装入
     * 不该跟着断 —— 重打包断在中途会在游戏目录留下半个 __data。那条流程的生命周期
     * 挂在进程上（[InstallService] 让进程活着），不挂在界面上。
     *
     * 代价是 ViewModel 对象会被跑着的协程多留一会儿，跑完自然释放。
     * 用户反馈的「装 mod 时放着不管容易被杀」正是这两件事一起解决的。
     */
    internal fun registerShizukuListeners() {
        Shizuku.addBinderReceivedListener(shizukuBinderReceived)
        Shizuku.addBinderDeadListener(shizukuBinderDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResult)
    }

    internal fun unregisterShizukuListeners() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceived)
        Shizuku.removeBinderDeadListener(shizukuBinderDead)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionResult)
    }

    override fun onCleared() {
        ProcessInstallRegistry.unregisterAttachedUi(this)
        if (initialized) {
            unregisterShizukuListeners()
            LocalAdbManager.removeAvailabilityListener(localAdbAvailabilityListener)
        }
        val running = _installJobs.value.count {
            it.status !is JobStatus.Finished && it.status !is JobStatus.Failed
        }
        if (running > 0) {
            Log.i("MainViewModel", "界面已销毁，但还有 $running 个装入任务在跑，不取消")
        }
        super.onCleared()
    }
    fun reconcilePendingInstalls() = reconcilePendingInstallsImpl()
    fun discardPendingRecovery() = discardPendingRecoveryImpl()
}
