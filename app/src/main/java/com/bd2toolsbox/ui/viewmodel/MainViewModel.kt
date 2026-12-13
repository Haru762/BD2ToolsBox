package com.bd2toolsbox.ui.viewmodel

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.SpinePreviewActivity
// 领域结果/计划模型已迁出本类（T05）。它们不依赖 android.* / UI 包，也不持有
// ViewModel、Context、Composable 或 PyObject，因此可以在 JVM 单测里直接构造。
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.fileaccess.DirectoryCopyEntry
import com.bd2toolsbox.core.fileaccess.DirectoryCopySource
import com.bd2toolsbox.core.fileaccess.FILE_COPY_BUFFER_BYTES
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.SafeArchivePaths
import com.bd2toolsbox.core.fileaccess.decideBackupGate
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.ConvertedOverwritePlan
import com.bd2toolsbox.core.model.HashRenameResult
import com.bd2toolsbox.core.model.InstalledModRef
import com.bd2toolsbox.core.model.ModScanProgress
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.model.PC_EXCLUSIVE_URI_PREFIX
import com.bd2toolsbox.core.model.PcExclusiveCatalogResult
import com.bd2toolsbox.core.model.PcExclusiveCategory
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.model.PcExclusiveTarget
import com.bd2toolsbox.core.model.PlannedMod
import com.bd2toolsbox.core.model.PrepackPlan
import com.bd2toolsbox.core.model.PreviewAssets
import com.bd2toolsbox.core.model.RepackPlanBuilder
import com.bd2toolsbox.core.model.UninstallPlan
import com.bd2toolsbox.core.model.BackupPurge
import com.bd2toolsbox.core.model.PurgeOutcome
import com.bd2toolsbox.core.model.isPcExclusiveModUri
import com.bd2toolsbox.core.model.pcExclusiveUriFor
import com.bd2toolsbox.core.storage.BackupProvenance
import com.bd2toolsbox.core.storage.BaselineSource
import com.bd2toolsbox.core.storage.CatalogAnchor
import com.bd2toolsbox.core.storage.CatalogSeedInstaller
import com.bd2toolsbox.core.storage.ConvertedInstallPreparation
import com.bd2toolsbox.core.storage.ConvertedInstallStaging
import com.bd2toolsbox.core.storage.JournalMoveFacts
import com.bd2toolsbox.core.storage.clearTargetLedger
import com.bd2toolsbox.core.operations.OperationRecovery
import com.bd2toolsbox.core.operations.RecoveryDisposition
import com.bd2toolsbox.core.i18n.AppLanguage
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.core.storage.JournalTarget
import com.bd2toolsbox.core.storage.LedgerRecord
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.LocalCatalogCacheReader
import com.bd2toolsbox.core.storage.ModSnapshotStore
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.core.storage.PreparedConvertedInstall
import com.bd2toolsbox.core.storage.SafMediaExclusion
import com.bd2toolsbox.core.storage.SettingsRepository
import com.bd2toolsbox.core.storage.SharedPreferencesSettingsStore
import com.bd2toolsbox.data.repository.RecoveryApplyResult
import com.bd2toolsbox.core.storage.TargetObservation
import com.bd2toolsbox.core.storage.TargetObservations
import com.bd2toolsbox.core.storage.RecoveryObservationLayout

import com.bd2toolsbox.core.storage.PendingWrite
import com.bd2toolsbox.core.storage.PristineVerifier
import com.bd2toolsbox.core.storage.SnapshotCommit
import com.bd2toolsbox.core.storage.SnapshotEntry
import com.bd2toolsbox.core.storage.SnapshotLoad
import com.bd2toolsbox.core.storage.StreamingDigest
import com.bd2toolsbox.core.storage.ModVariantFingerprint
import com.bd2toolsbox.core.storage.VariantAliasStore
import com.bd2toolsbox.core.storage.VariantArtifactCache
import com.bd2toolsbox.core.storage.VariantCacheKeyInput
import com.bd2toolsbox.core.storage.Verdict
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.feature.preview.PreparedPreviewPaths
import com.bd2toolsbox.feature.preview.PreviewVariantBridge
import com.bd2toolsbox.feature.preview.PreviewVariantOption
import com.bd2toolsbox.feature.preview.PreviewVariantSession
import com.bd2toolsbox.data.repository.AvatarRepository
import com.bd2toolsbox.data.repository.BundleBackupRepository
import com.bd2toolsbox.data.repository.BundleNameResolver
import com.bd2toolsbox.data.repository.CharacterMetaRepository
import com.bd2toolsbox.data.repository.CharacterRepository
import com.bd2toolsbox.data.repository.ConvertedInstallSubmitter
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.feature.install.MoveCommitHost
import com.bd2toolsbox.feature.install.MoveCommitRequest
import com.bd2toolsbox.feature.install.UninstallExecutor
import com.bd2toolsbox.feature.mods.ScanCheck
import com.bd2toolsbox.feature.mods.ScanExecutor
import com.bd2toolsbox.feature.mods.ScanRunHost
import com.bd2toolsbox.feature.mods.ScanRunProgress
import com.bd2toolsbox.feature.mods.ScanRunRequest
import com.bd2toolsbox.feature.mods.ScanRun
import com.bd2toolsbox.feature.preview.PrepackExecutor
import com.bd2toolsbox.data.repository.LedgerTake
import com.bd2toolsbox.data.repository.ModRepository
import com.bd2toolsbox.data.repository.PreviewCacheRepository
import com.bd2toolsbox.data.repository.SpineRuntimeRepository
import com.bd2toolsbox.data.repository.UpdateRepository
import com.bd2toolsbox.service.InstallService
import com.bd2toolsbox.core.engine.ModEngine
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.service.ScanService
import com.bd2toolsbox.service.ShizukuManager
import com.bd2toolsbox.ui.theme.AppTheme
import com.bd2toolsbox.utils.SafManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

@HiltViewModel
class MainViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    // T17：应用上下文与有状态仓储改构造注入（Hilt 单例），不再用
    // initialize(context)+lateinit 装配。appContext 现为非空注入值；旧代码里的
    // appContext?./appContext!! 仍能编译（只是冗余），不强行改写 51 处无关调用点。
    @ApplicationContext private val appContext: Context,
    private val characterRepository: CharacterRepository,
    private val modRepository: ModRepository,
    private val installedModRepository: InstalledModRepository,
    private val backupRepository: BundleBackupRepository,
    private val previewCacheRepository: PreviewCacheRepository,
    private val modEngine: ModEngine,
    // T20：清理残留的手工 get(context) 单例，改成与其他仓储同样的构造注入。
    private val characterMetaRepository: CharacterMetaRepository,
    private val avatarRepository: AvatarRepository,
    private val spineRuntimeRepository: SpineRuntimeRepository,
    private val updateRepository: UpdateRepository,
    private val commitHost: MoveCommitHost,
    private val uninstallExecutor: UninstallExecutor,
    private val scanRunHost: ScanRunHost,
    private val scanExecutor: ScanExecutor,
    private val prepackExecutor: PrepackExecutor,
) : ViewModel() {

    companion object {
        // Conversion and commit survive the Activity, so the write gate must too.
        private val bundleWriteActive = AtomicBoolean()

        /** Shizuku 官方 app 的包名，用于「打开 Shizuku」按钮。 */
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

        // T28：只落这两个小型恢复参数（搜索词 + 状态筛选名）。
        private const val KEY_SEARCH_QUERY = "mod_search_query"
        private const val KEY_STATE_FILTER = "mod_state_filter"


        /**
         * mod 源目录列表在 SharedPreferences 里的分隔符。
         *
         * 用换行而不是 JSON：URI 规范要求换行必须转义，所以它绝不会出现在值里，
         * 这么写就不必为一个字符串列表专门养一个 Gson 实例。
         */
        private const val DIR_SEPARATOR = "\n"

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
        private val UNITYFS_MAGIC = byteArrayOf(0x55, 0x6E, 0x69, 0x74, 0x79, 0x46, 0x53, 0x00)
    }

    private fun shouldIgnoreModEntry(entryName: String?): Boolean {
        val name = entryName?.substringAfterLast('/')?.trim()?.lowercase() ?: return true
        // T62：`.nomedia` 媒体扫描隔离标记同样不参与 MOD 枚举/签名/重打包输入。
        return name.isEmpty() || name == ".modfile" || name.endsWith(".modfile") ||
            com.bd2toolsbox.core.storage.MediaExclusionManager.shouldSkipInModScan(name)
    }


    /**
     * 干净判定的纯函数实现（T09）。无状态、无 `Context`，构造一次即可复用。
     *
     * 摘要用默认的流式 SHA-256 —— 最大 bundle 实测 414 MB，读进内存不是选项
     * （`StreamingDigest` 的 64 KiB 分块）。
     */
    private val verifier = PristineVerifier()

    private val variantArtifactCache: VariantArtifactCache by lazy {
        val baseDir = runCatching { appContext.getExternalFilesDir(null) }.getOrNull()
            ?: runCatching { appContext.filesDir }.getOrNull()
            ?: appContext.cacheDir
        VariantArtifactCache(File(baseDir, "variant_cache"))
    }

    private val _variantCacheEpoch = MutableStateFlow(0)
    val variantCacheEpoch: StateFlow<Int> = _variantCacheEpoch.asStateFlow()

    private val variantAliasStore: VariantAliasStore by lazy {
        val dir = runCatching { appContext.filesDir }.getOrNull() ?: appContext.cacheDir
        VariantAliasStore(File(dir, VariantAliasStore.FILENAME))
    }

    private val _variantAliases by lazy {
        MutableStateFlow(runCatching { variantAliasStore.loadAll() }.getOrDefault(emptyMap()))
    }
    val variantAliases: StateFlow<Map<String, String>> get() = _variantAliases.asStateFlow()

    private val _customVariantTags by lazy {
        MutableStateFlow(runCatching { variantAliasStore.loadCustomTags() }.getOrDefault(emptyList()))
    }
    val customVariantTags: StateFlow<List<String>> get() = _customVariantTags.asStateFlow()

    fun variantAliasKeyFor(mod: ModInfo): String =
        VariantAliasStore.bindingKey(
            sourceSignature = mod.sourceSignature,
            variantId = mod.variantId ?: ModVariantUri.extractVariantId(mod.uri),
            fallbackUri = mod.uri.toString()
        )

    fun resolveVariantAlias(mod: ModInfo, aliases: Map<String, String> = _variantAliases.value): String? {
        val primaryKey = variantAliasKeyFor(mod)
        return aliases[primaryKey] ?: aliases["uri:${mod.uri}"]
    }

    fun updateVariantAlias(mod: ModInfo, alias: String?) {
        val key = variantAliasKeyFor(mod)
        var snapshot = variantAliasStore.setAlias(key, alias)
        if (key.startsWith("sig:") && alias.isNullOrBlank()) {
            snapshot = variantAliasStore.setAlias("uri:${mod.uri}", null)
        }
        _variantAliases.value = snapshot.aliases
        _customVariantTags.value = snapshot.customTags
    }

    fun addCustomVariantTag(tag: String) {
        _customVariantTags.value = variantAliasStore.addCustomTag(tag)
    }

    fun removeCustomVariantTag(tag: String) {
        _customVariantTags.value = variantAliasStore.removeCustomTag(tag)
    }

    private fun buildVariantCacheInput(
        bundleName: String,
        officialHashDir: String,
        mods: List<ModInfo>
    ): VariantCacheKeyInput? {
        if (mods.isEmpty() || mods.any { it.kind != ModKind.PC_SOURCE }) return null
        return VariantCacheKeyInput(
            bundleName = bundleName,
            officialHashDir = officialHashDir,
            quality = selectedQuality.value,
            useAstc = useAstc.value,
            mods = mods.map { mod ->
                ModVariantFingerprint(
                    modUri = mod.uri.toString(),
                    sourceSignature = mod.sourceSignature.orEmpty(),
                    bakedSkin = mod.bakedSpineSkin.orEmpty()
                )
            }
        )
    }

    /**
     * 判断某个 PC 形态 Mod 当前是否可直接命中本地 `VariantArtifactCache` 秒切（免 ASTC 重转）。
     */
    fun isFastSwitchCached(mod: ModInfo): Boolean {
        if (mod.kind != ModKind.PC_SOURCE) return true
        val hash = mod.targetHash?.takeIf { it.isNotBlank() } ?: return false
        val officialHash = originalHashDir(hash) ?: return false
        val plannedJob = buildRepackJobs(listOf(mod)).firstOrNull { it.hashedName == hash } ?: return false
        val input = buildVariantCacheInput(hash, officialHash, plannedJob.modsToInstall) ?: return false
        return variantArtifactCache.hasCached(input)
    }

    /** 批量计算一组候选形态中已命中秒切缓存的 URI 集合。 */
    fun cachedFastSwitchUrisFor(mods: List<ModInfo>): Set<String> {
        if (mods.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (m in mods) {
            if (m.kind == ModKind.CONVERTED_BUNDLE || isFastSwitchCached(m)) {
                out.add(m.uri.toString())
            }
        }
        return out
    }

    /**
     * 全部 mod 源目录。
     *
     * 原先只记一个：选哪个就只显示哪个，换目录等于把上一个的 mod 全从列表里抹掉 ——
     * 而 mod 本来就常散在好几处（按作者分的、下载堆着的、自己整理过的）。
     *
     * 只存 URI、不把文件拷到一处：拷贝动辄几个 GB，而且会废掉用户原有的目录结构。
     * 扫描时遍历全部目录再合并，按 mod uri 去重（用户可能同时加了 A 和 A/sub）。
     */
    private val _modSourceDirs = MutableStateFlow<List<Uri>>(emptyList())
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

    private val _modsList = MutableStateFlow<List<ModInfo>>(emptyList())
    val modsList: StateFlow<List<ModInfo>> = _modsList.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _modScanProgress = MutableStateFlow<ModScanProgress?>(null)
    val modScanProgress: StateFlow<ModScanProgress?> = _modScanProgress.asStateFlow()

    private val _isUpdatingCharacters = MutableStateFlow(false)
    val isUpdatingCharacters: StateFlow<Boolean> = _isUpdatingCharacters.asStateFlow()

    val showShimmer: StateFlow<Boolean> =
        combine(_modsList, _isLoading, _isUpdatingCharacters) { mods, isScanning, isUpdating ->
            (isScanning || isUpdating) && mods.isEmpty()
        }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), false)

    private val _selectedMods = MutableStateFlow<Set<Uri>>(emptySet())
    val selectedMods: StateFlow<Set<Uri>> = _selectedMods.asStateFlow()

    /** T27：用户设置的唯一读写入口（保留 SharedPreferences 键值）。 */
    private val settingsStore by lazy {
        SharedPreferencesSettingsStore(appContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE))
    }

    private val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(settingsStore, AppTheme.entries.map { it.name }.toSet())
    }

    /** T27：明/暗/跟随系统。缺失默认 LIGHT；接入主题由 T39/T47。 */
    private val _themeMode = MutableStateFlow(ThemeMode.LIGHT)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        settingsStore.put(mapOf(SettingsRepository.KEY_THEME_MODE to mode.name))
    }

    /** 界面语言：跟随系统 / 简体中文 / English，免重启实时生效。 */
    private val _appLanguage = MutableStateFlow(I18n.userLanguage())
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    fun setAppLanguage(language: AppLanguage) {
        I18n.setUserLanguage(language)
        _appLanguage.value = language
        settingsRepository.setAppLanguage(language)
    }

    private val _useAstc = MutableStateFlow(false)

    /** 装入前是否自动备份原版 bundle，让卸载能本地秒还原而不必重新下载。默认开。 */
    private val _backupOriginals = MutableStateFlow(true)
    val backupOriginals: StateFlow<Boolean> = _backupOriginals.asStateFlow()

    /**
     * 跟随壁纸取色（Material You）。默认**关** —— 壁纸配色未必和界面里那套状态色协调，
     * 交给用户主动开。Android 12 以下即便开了也无效（主题里会忽略）。
     */
    private val _dynamicColor = MutableStateFlow(false)
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    /** 手选的配色预设。开了「跟随壁纸取色」时它让位（系统那套没法再叠预设）。 */
    private val _appTheme = MutableStateFlow(AppTheme.PURPLE)
    val appTheme: StateFlow<AppTheme> = _appTheme.asStateFlow()

    fun setAppTheme(theme: AppTheme) {
        _appTheme.value = theme
        settingsStore.put(mapOf(SettingsRepository.KEY_APP_THEME to theme.name))
    }

    /**
     * 自定义壁纸的 SAF URI；null = 不用壁纸。
     *
     * 存 URI 而不是把图拷进 app 目录：省一份体积，用户换图也不必再来一趟。
     * 代价是要拿持久化读权限（见 [setWallpaper]），否则重启后读不到。
     */
    private val _wallpaperUri = MutableStateFlow<Uri?>(null)
    val wallpaperUri: StateFlow<Uri?> = _wallpaperUri.asStateFlow()

    /**
     * 内容层盖在壁纸上的遮罩不透明度，0f = 壁纸全见（字最难读）、1f = 完全挡住壁纸。
     *
     * 有这个滑块是因为「壁纸好看」和「字看得清」天生冲突，而哪张图配多少合适
     * 只有用户自己知道 —— 与其我定死一个值，不如给条滑块。默认 0.82：
     * 实测这个值下浅色图能看清正文，深色图也还能辨认壁纸内容。
     */
    private val _wallpaperScrim = MutableStateFlow(0.82f)
    val wallpaperScrim: StateFlow<Float> = _wallpaperScrim.asStateFlow()

    private val wallpaperScrimWrites = Mutex()

    fun previewWallpaperScrim(alpha: Float) {
        if (alpha.isFinite()) _wallpaperScrim.value = alpha.coerceIn(0f, 1f)
    }

    fun commitWallpaperScrim() {
        val alpha = _wallpaperScrim.value
        viewModelScope.launch {
            wallpaperScrimWrites.withLock {
                withContext(Dispatchers.IO) {
                    settingsStore.put(mapOf(SettingsRepository.KEY_WALLPAPER_SCRIM to alpha))
                }
            }
        }
    }

    fun setWallpaperScrim(alpha: Float) {
        previewWallpaperScrim(alpha)
        commitWallpaperScrim()
    }

    /** 选好壁纸后调用。会尝试拿持久化读权限，拿不到也照存 —— 本次运行仍能显示。 */
    fun setWallpaper(uri: Uri?) {
        val oldUri = settingsRepository.appearance().wallpaperUri?.let(Uri::parse) ?: _wallpaperUri.value
        if (uri != null) {
            try {
                appContext.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // 有些来源（相册的临时项等）给不了持久权限。不拦：本次能看，
                // 重启后读不到时 loadWallpaper 会返回 null，界面自动退回纯色。
                Log.w("MainViewModel", "壁纸未能取得持久权限，重启后可能失效", e)
            }
        }
        _wallpaperUri.value = uri
        val saved = settingsStore.put(mapOf(SettingsRepository.KEY_WALLPAPER_URI to uri?.toString()))
        if (saved && oldUri != null && oldUri != uri && oldUri !in _modSourceDirs.value) {
            releasePersistedPermission(oldUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 备份占用（字节数, 个数），供设置区显示。 */
    private val _backupUsage = MutableStateFlow(0L to 0)
    val backupUsage: StateFlow<Pair<Long, Int>> = _backupUsage.asStateFlow()
    val useAstc: StateFlow<Boolean> = _useAstc.asStateFlow()

    private val _selectedQuality = MutableStateFlow("HD")
    val selectedQuality: StateFlow<String> = _selectedQuality.asStateFlow()

    private val _isSearchActive = MutableStateFlow(false)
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
    private val _searchQuery = MutableStateFlow(savedStateHandle.get<String>(KEY_SEARCH_QUERY) ?: "")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** 状态筛选。null = 全部。上百个 mod 时靠它快速找出「当前生效的是哪些」。 */
    private val _stateFilter = MutableStateFlow(
        savedStateHandle.get<String>(KEY_STATE_FILTER)
            ?.let { name -> ModInstallState.entries.firstOrNull { it.name == name } }
    )
    val stateFilter: StateFlow<ModInstallState?> = _stateFilter.asStateFlow()

    fun setStateFilter(state: ModInstallState?) {
        _stateFilter.value = if (_stateFilter.value == state) null else state
        persistFilterState()
    }

    private fun persistFilterState() {
        savedStateHandle[KEY_SEARCH_QUERY] = _searchQuery.value
        savedStateHandle[KEY_STATE_FILTER] = _stateFilter.value?.name
    }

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

    internal fun modMatchesSearchKeyword(modInfo: ModInfo, keyword: String): Boolean {
        if (modInfo.name.contains(keyword, ignoreCase = true) ||
            modInfo.character.contains(keyword, ignoreCase = true) ||
            modInfo.costume.contains(keyword, ignoreCase = true) ||
            modInfo.type.contains(keyword, ignoreCase = true)
        ) {
            return true
        }

        val characterCn = characterMetaRepository.forCharacter(modInfo.character)?.nameCn
        if (!characterCn.isNullOrBlank() && characterCn.contains(keyword, ignoreCase = true)) {
            return true
        }

        val fileId = modInfo.resolvedFamilyKey
        val costumeMeta = characterMetaRepository.forFileId(fileId)
            ?: characterMetaRepository.forDatingId(fileId)
            ?: characterMetaRepository.forCharacterAndCostume(modInfo.character, modInfo.costume)
        if (costumeMeta?.characterCn?.contains(keyword, ignoreCase = true) == true ||
            costumeMeta?.costumeCn?.contains(keyword, ignoreCase = true) == true
        ) {
            return true
        }

        val categoryLabel = when (categoryOf(modInfo.type, modInfo.costume)) {
            ModCategory.CUTSCENE -> "过场动画 cutscene skill"
            ModCategory.ILLUST -> "角色立绘 idle standing illustration"
            ModCategory.DATING -> "心契之约 有缘 fated guest dating"
            ModCategory.OTHER -> "NPC 特殊 other special"
        }
        return categoryLabel.contains(keyword, ignoreCase = true)
    }

    private val _installJobs = MutableStateFlow<List<InstallJob>>(emptyList())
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
    private val installScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _showInstallDialog = MutableStateFlow(false)
    val showInstallDialog: StateFlow<Boolean> = _showInstallDialog.asStateFlow()

    private val _showTaskCenter = MutableStateFlow(false)
    val showTaskCenter: StateFlow<Boolean> = _showTaskCenter.asStateFlow()

    private val _isConversionQueueOpen = MutableStateFlow(false)
    val isConversionQueueOpen: StateFlow<Boolean> = _isConversionQueueOpen.asStateFlow()

    /** 当前转换/下载阶段是否允许安全终止（进入最终游戏目录原子写入临界区前为 true）。 */
    private val _canCancelInstallBatch = MutableStateFlow(false)
    val canCancelInstallBatch: StateFlow<Boolean> = _canCancelInstallBatch.asStateFlow()
    private val userCancelledInstallBatch = AtomicBoolean(false)
    @Volatile
    private var activeInstallBatchJob: Job? = null

    private val repackQueueLock = Any()
    private var activeRepackSession: LiveRepackSession? = null

    private enum class RepackQueuePhase { OPEN, CLOSING }

    private class LiveRepackSession(jobs: List<InstallJob>) {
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

    private val _finalInstallResult = MutableStateFlow<FinalInstallResult?>(null)
    val finalInstallResult: StateFlow<FinalInstallResult?> = _finalInstallResult.asStateFlow()
    
    // 批次處理開始時間（用於計算總耗時）
    private var batchStartTimeMs: Long = 0L

    private val _uninstallState = MutableStateFlow<UninstallState>(UninstallState.Idle)
    val uninstallState: StateFlow<UninstallState> = _uninstallState.asStateFlow()

    private val _unpackState = MutableStateFlow<UnpackState>(UnpackState.Idle)
    val unpackState: StateFlow<UnpackState> = _unpackState.asStateFlow()

    private val _unpackInputFile = MutableStateFlow<Uri?>(null)
    val unpackInputFile: StateFlow<Uri?> = _unpackInputFile.asStateFlow()

    private val _mergeState = MutableStateFlow<MergeState>(MergeState.Idle)
    val mergeState: StateFlow<MergeState> = _mergeState.asStateFlow()

    private val _showMergeDialog = MutableStateFlow(false)
    val showMergeDialog: StateFlow<Boolean> = _showMergeDialog.asStateFlow()

    private val _moveState = MutableStateFlow<MoveState>(MoveState.Idle)
    val moveState: StateFlow<MoveState> = _moveState.asStateFlow()

    private val _bundleScanState = MutableStateFlow<BundleScanState>(BundleScanState.Idle)
    val bundleScanState: StateFlow<BundleScanState> = _bundleScanState.asStateFlow()

    private val _shizukuReady = MutableStateFlow(false)
    val shizukuReady: StateFlow<Boolean> = _shizukuReady.asStateFlow()

    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener { reconcileOnShizukuConnect() }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener { refreshShizukuReadiness() }
    private val shizukuPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ ->
        reconcileOnShizukuConnect()
    }

    private val _showVersionMismatchWarning = MutableStateFlow(false)
    val showVersionMismatchWarning: StateFlow<Boolean> = _showVersionMismatchWarning.asStateFlow()

    // Stored for deferred scan execution after user confirmation
    private var pendingCheckResult: BundleCheckResult? = null
    // appContext 已改为构造注入（见主构造器）。

    private var initialized = false
    private var initializationJob: Job? = null
    private var shizukuCheckJob: Job? = null
    private var shizukuInitializationChecked = false
    private var scanJob: Job? = null
    @Volatile private var pendingScan: Boolean = false

    /**
     * 清掉上次遗留的预览临时目录。
     *
     * SpinePreviewActivity.onDestroy 会删自己那份，但预览界面被强杀、或 app 整体被系统
     * 回收时不会走到，残留就永久留在 cache 里。一次预览解出的素材有好几 MB（实测约 5 MB），
     * 攒多了不小。启动时统一收一遍，比在各处补 try/finally 可靠。
     */
    private fun cleanStalePreviewDirs(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var freed = 0L
                var n = 0
                context.cacheDir.listFiles()?.forEach { f ->
                    if (f.isDirectory && f.name.startsWith("spine_preview_")) {
                        freed += f.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                        if (f.deleteRecursively()) n++
                    }
                }
                if (n > 0) {
                    Log.d("MainViewModel", "清理遗留预览目录 $n 个，释放 ${freed / 1024 / 1024} MB")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * T17：仓储与 appContext 都已构造注入，本方法不再需要传 context，只负责一次性启动
     * 装配（恢复设置 / 壁纸 / 目录、启动核对与迁移、异步初始化）。仍用 initialized 幂等守卫。
     */
    fun initialize() {
        if (initialized) return
        initialized = true
        val context = appContext
        Shizuku.addBinderReceivedListener(shizukuBinderReceived)
        Shizuku.addBinderDeadListener(shizukuBinderDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResult)
        refreshShizukuReadiness()

        // 界面重建恢复：扫描在 installScope（进程级）上跑，MIUI 等激进 ROM 会把
        // 后台 Activity 连同 ViewModel 回收掉 —— 用户从通知栏点回来时拿到的是新
        // VM，_bundleScanState 归零成 Idle，进度框消失（真机场景 B）。扫描还在跑
        // （scanRunning 是进程级标志），这里把 Scanning 状态接回来，后续进度由
        // 扫描循环的 viewModelScope 更新继续驱动。总进度未知就显示 -1（不确定态）。
        if (ShizukuManager.scanRunning && _bundleScanState.value is BundleScanState.Idle) {
            _bundleScanState.value = BundleScanState.Scanning(
                currentIndex = -1, totalCount = -1, currentBundle = "", progressMessage = "正在建立文件索引"
            )
        }

        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        restoreSettings(prefs)
        restoreWallpaper(prefs)
        restoreModSourceDirs(prefs)
        watchPrepackCompletion()
        cleanStalePreviewDirs(context)  // context == appContext
        // 核对必须**早于**旧格式迁移：迁移会 clear() 掉账本，之后再核对就是拿着一张
        // 被清空的表去判「账本里有没有这条记录」，会凭空多出一次待核对。
        // 两者都触发时对话框归核对那条（它可操作：别把这些 mod 重复装入），
        // 迁移那条仍有 Log.i（`检测到旧格式账本（n 条），已清空`）留痕，不是静默丢弃。
        checkRecoveryOnStartup()
        migrateLegacyLedgerIfNeeded()
        // 冷启动先把上次扫描的结果填上（几毫秒的事），真正的扫描随后在后台跑完再整表替换 ——
        // 「全部」那一页因此不用再对着空列表等整个 SAF 扫描
        restoreModListSnapshot()

        startAsyncInitialization(context)
    }

    /** 读回全部用户设置项。 */
    private fun restoreSettings(prefs: android.content.SharedPreferences) {
        val appearance = settingsRepository.appearance()
        _useAstc.value = settingsRepository.useAstc()
        _backupOriginals.value = settingsRepository.backupOriginals()
        _dynamicColor.value = appearance.dynamicColor
        // 画质只认 SD/HD；历史版本存过 FHD（与 HD 同源的假档位），读回归一成 HD
        updateSelectedQuality(settingsRepository.quality())
        _appTheme.value = AppTheme.fromName(appearance.colorPreset)
        _themeMode.value = appearance.themeMode
        val savedLanguage = settingsRepository.appLanguage()
        I18n.setUserLanguage(savedLanguage)
        _appLanguage.value = savedLanguage
        _onboardingDone.value = settingsRepository.onboardingDone()
        _wallpaperScrim.value = appearance.scrim
    }

    /** 恢复壁纸，但只在持久读权限还在时 —— 权限被系统回收后那个 URI 读不出图，
     *  界面会是一片空白背景，不如退回纯色（顺手把死键清掉）。 */
    private fun restoreWallpaper(prefs: android.content.SharedPreferences) {
        settingsRepository.appearance().wallpaperUri?.let { saved ->
            try {
                val uri = Uri.parse(saved)
                val readable = appContext!!.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
                if (readable) _wallpaperUri.value = uri
                else settingsRepository.clearWallpaperUri()
            } catch (e: Exception) {
                settingsRepository.clearWallpaperUri()
            }
        }
    }

    /** 恢复上次的 mod 文件夹们，避免每次启动都回到欢迎页。
     *  只保留持久权限还在的 —— 权限被回收的目录读不出任何东西，留在列表里
     *  只会让人以为 mod 丢了。v9.3 及以前存的是单目录键，这里一并迁移。
     *
     *  T15：去掉的目录要告诉用户（[lostSourceDirsNotice]）。之前是静默去掉，
     *  全部目录都被撤销时界面直接回到欢迎页 / 空列表，看起来像「mod 全没了」，
     *  用户无从知道其实是授权没了、重新选一次目录就好。 */
    private fun restoreModSourceDirs(prefs: android.content.SharedPreferences) {
        val raw: List<String> = settingsRepository.sourceDirs()
        val granted = appContext!!.contentResolver.persistedUriPermissions
        val alive = raw.mapNotNull { s ->
            try {
                val uri = Uri.parse(s)
                if (granted.any { it.uri == uri && it.isReadPermission }) uri else null
            } catch (e: Exception) {
                null
            }
        }
        _modSourceDirs.value = alive
        val lost = raw.filter { s -> alive.none { it.toString() == s } }
        if (lost.isNotEmpty()) {
            Log.w("MainViewModel", "${lost.size} 个 mod 文件夹的访问授权已失效，已移出列表")
            _lostSourceDirsNotice.value = lost
        }
        if (alive.size != raw.size) {
            // 有目录被移除（或完成了旧单键迁移）：落一次新格式
            settingsRepository.setSourceDirs(alive.map { it.toString() })
        }
    }

    /** 预解包结束（进度由非空变回 null）后刷新缓存用量。
     *  解包循环在前台服务里，服务够不到 ViewModel，只能由这边观察它的进度收尾。 */
    private fun watchPrepackCompletion() {
        viewModelScope.launch {
            var wasRunning = false
            PrepackService.progress.collect { p ->
                val running = p != null
                if (wasRunning && !running) refreshPreviewCacheUsage()
                wasRunning = running
            }
        }
    }

    /** 旧版账本一条记录含多个 modUris 却只有一个 familyKey，还原不出 uri 与 familyKey
     *  的对应关系，没法安全迁移，只能丢弃重建。账本仅是记账：清空不动游戏里的实际
     *  文件；装过的 mod 会暂时显示成「被其他工具改过」，重装一次即恢复。 */
    private fun migrateLegacyLedgerIfNeeded() {
        if (!installedModRepository.needsReset()) return
        val n = try {
            installedModRepository.load().size
        } catch (e: Exception) {
            0
        }
        installedModRepository.clear()?.let { reportLedgerWrite(LedgerWrite.Failed(it), "旧格式账本清空") }
        // 走 notifyLedgerNotice 而不是直接赋值：T08 二轮整改在它之前加了启动核对
        // （见 checkRecoveryOnStartup），两者都有话说时不能互相覆盖 ——
        // 先发生的（核对）更接近根因，且它给的是可操作的提示。
        notifyLedgerNotice(
            "装入记录的格式已升级（旧版把同一资源包里的多个 mod 记成一条，会导致卸载时" +
                "连带卸掉别的 mod）。旧记录已清空，游戏里的文件没有动。" +
                "重新装一次即可恢复状态显示。"
        )
        Log.i("MainViewModel", "检测到旧格式账本（$n 条），已清空")
    }

    /**
     * 启动期的异步两步：
     *   1. 刷新角色表（顺带拉起 Python 运行时）
     *   2. Shizuku 在线时对照缓存检查游戏 bundle，要重扫就弹确认框
     *
     * 第 2 步排在第 1 步后，沿用角色表刷新后再检查游戏资源的业务顺序；PythonRuntime 统一同步初始化。
     * 角色表刚换版本、游戏 bundle 却没变化时，多半是游戏还没更新 —— 提醒用户去更新。
     * 需要用户确认扫描的话，初始化收尾推迟到确认之后（finishInitialization）。
     */
    private fun startAsyncInitialization(context: Context) {
        initializationJob = viewModelScope.launch {
            var requiresDeferredInitialization = false
            try {
                _isUpdatingCharacters.value = true
                withContext(Dispatchers.IO) { CatalogSeedInstaller.ensureSeeded(context) }
                val hadLocalCharacters = characterRepository.hasLocalCharactersJson()
                // 本地已有角色表就先读出来把界面填上：版本检查只是一次网络确认
                //（常态几秒钟、结果多为「没新版」），没必要让用户对着「首次启动
                // 需要联网下载」的空屏干等 —— 缓存明明是好的，观感像缓存坏了。
                if (hadLocalCharacters) refreshCharacterNames()

                val updateStatus = characterRepository.updateCharacterData(_selectedQuality.value)
                val charactersWereRefreshed = (updateStatus == "SUCCESS" && hadLocalCharacters)
                if (!hadLocalCharacters || updateStatus == "SUCCESS") {
                    // 首次启动（空模板，必须等下载完才有得读）或刚换新版本（重读）
                    refreshCharacterNames()
                }

                requiresDeferredInitialization = checkShizukuInitialization(context, charactersWereRefreshed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e("MainViewModel", "Error during initialization", e)
            }
            if (!requiresDeferredInitialization) finishInitialization()
        }
    }

    private suspend fun checkShizukuInitialization(context: Context, charactersWereRefreshed: Boolean = false): Boolean {
        if (!ShizukuManager.isAvailable() || ShizukuManager.scanRunning || pendingCheckResult != null) return false
        val result = withContext(Dispatchers.IO) {
            ShizukuManager.checkLocalBundles(context.filesDir.absolutePath) { progress ->
                Log.d("MainViewModel", "Bundle check: $progress")
            }
        } ?: return false
        shizukuInitializationChecked = true
        if (result.needsScanCount <= 0) {
            if (charactersWereRefreshed) _showVersionMismatchWarning.value = true
            return false
        }
        pendingCheckResult = result
        _bundleScanState.value = BundleScanState.Confirmation(result.needsScanCount)
        return true
    }

    private fun supplementShizukuInitialization() {
        if (!initialized || shizukuInitializationChecked || initializationJob?.isActive == true ||
            shizukuCheckJob?.isActive == true || hasActiveInstallTask() || ShizukuManager.scanRunning) return
        shizukuCheckJob = viewModelScope.launch {
            try {
                val deferred = checkShizukuInitialization(appContext)
                if (!deferred && modSourceDirs.value.isNotEmpty()) rescanAllModSources(preserveSelection = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("MainViewModel", "授权后检查游戏资源失败", failure)
            }
        }
    }

    /**
     * 添加一个 mod 源目录。返回 false 表示这个目录已经被覆盖、列表没有变化。
     *
     * 嵌套目录要处理，但**方向只能是一个**：新目录是某个已记住目录的下级时，什么都不做
     * （它的 mod 本来就已经在列表里了）；反过来新目录是上级时，把它下面那几条收掉。
     * 早先两个方向一起剔，于是「加了 BD2mods/pc_test」会把「BD2mods」顶掉 ——
     * 用户本想再添一个目录，眼前 50 个 mod 反而缩成几个。往小的方向改列表永远是错的。
     */
    fun addModSourceDir(context: Context, uri: Uri?): Boolean {
        if (uri == null) return false
        val grantFlags = SafManager.consumeDirectoryGrant(uri)
        val incoming = SafManager.treeIdentity(uri) ?: return false
        val existing = _modSourceDirs.value
        val coveredBy = existing.firstOrNull { old ->
            SafManager.treeIdentity(old)?.contains(incoming) == true
        }
        try {
            if ((coveredBy == null || coveredBy == uri) && grantFlags != 0) {
                context.contentResolver.takePersistableUriPermission(uri, grantFlags)
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "目录未能取得持久权限: $uri", e)
        }

        if (coveredBy != null) {
            Log.d("MainViewModel", "目录已被覆盖，不重复添加: $uri（已有 $coveredBy）")
            rescanAllModSources()
            return false
        }

        val kept = existing.filterNot { old -> SafManager.treeIdentity(old)?.let(incoming::contains) == true }
        _modSourceDirs.value = kept + uri
        persistModSourceDirs()
        rescanAllModSources()

        // T62：给这个 MOD 专用目录放一个 `.nomedia`，否则解出来的贴图会进系统相册。
        // 这是 SAF（content URI）路径 —— 以前只实现了普通目录（java.io.File）那一半，
        // 用户通过目录选择器加的 MOD 目录**从来没有**被保护过。
        // 混合用途根默认拒绝（往 BD2mods 这种根上放标记会连带影响别的东西）。
        val exclusion = SafMediaExclusion.ensureMarker(context, uri)
        SafMediaExclusion.message(exclusion)?.let { message ->
            Log.w("MainViewModel", "媒体隔离：$message")
            _mediaExclusionNotice.value = message
        }
        return true
    }

    /** 媒体隔离标记未能建立时的告知；UI 消费后调 [clearMediaExclusionNotice]。 */
    private val _mediaExclusionNotice = MutableStateFlow<String?>(null)
    val mediaExclusionNotice: StateFlow<String?> = _mediaExclusionNotice.asStateFlow()

    fun clearMediaExclusionNotice() {
        _mediaExclusionNotice.value = null
    }

    /** 移除一个目录，并把它的持久权限一并放掉（不然会一直占着配额）。 */
    fun removeModSourceDir(uri: Uri) {
        _modSourceDirs.value = _modSourceDirs.value.filterNot { it == uri }
        persistModSourceDirs()
        val flags = if (uri == _wallpaperUri.value) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else SafManager.ACCESS_FLAGS
        releasePersistedPermission(uri, flags)
        if (_modSourceDirs.value.isEmpty()) {
            _modsList.value = emptyList()
            _selectedMods.value = emptySet()
            _stateFilter.value = null
            // 一个目录都不剩：快照里的条目再也扫不到了，留着只会在下次冷启动显出一批
            // 点不动的幽灵行
            clearModListSnapshot()
        } else {
            rescanAllModSources()
        }
    }

    private fun releasePersistedPermission(uri: Uri, modes: Int) {
        try {
            val resolver = appContext.contentResolver
            val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
            val read = if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            val grantedModes = (read or write) and modes
            if (grantedModes != 0) resolver.releasePersistableUriPermission(uri, grantedModes)
        } catch (failure: Exception) {
            Log.w("MainViewModel", "释放文件权限失败: $uri", failure)
        }
    }

    private fun persistModSourceDirs() {
        // 换行分隔而不是 JSON：URI 规范要求换行必须转义，所以它绝不会出现在值里，
        // 这么写就不必为一个字符串列表专门养一个 Gson 实例。
        settingsRepository.setSourceDirs(_modSourceDirs.value.map { it.toString() })
    }

    fun setUseAstc(useAstc: Boolean) {
        _useAstc.value = useAstc
        settingsRepository.setUseAstc(useAstc)
    }

    fun setBackupOriginals(enabled: Boolean) {
        _backupOriginals.value = enabled
        settingsRepository.setBackupOriginals(enabled)
    }

    fun setDynamicColor(enabled: Boolean) {
        _dynamicColor.value = enabled
        settingsStore.put(mapOf(SettingsRepository.KEY_DYNAMIC_COLOR to enabled))
    }

    /** 重算备份占用（遍历备份目录，放 IO 线程）。 */
    fun refreshBackupUsage() {
        if (!true) return
        viewModelScope.launch(Dispatchers.IO) {
            val usage = backupRepository.totalBytes() to backupRepository.count()
            _backupUsage.value = usage
        }
    }

    /**
     * 清空原版备份（T44）。
     *
     * 与旧实现的区别（都是真实缺陷，不是风格）：
     * - 旧版直接 `clearAll()`（裸 `deleteRecursively()`）+ `_backupUsage.value = 0L to 0`，
     *   **删除失败时也把用量报成 0**；
     * - 新版逐 bundle 删除、**重新统计**剩余量，并把真实结果写进 [backupPurgeResult]，
     *   由界面如实展示（成功/部分成功/全失败三种）。
     *
     * 确认步骤（数量/空间/后果 + 复核目标集合）在界面层，见 `BackupPurge`。
     */
    fun clearBackups() {
        val blocker = backupPurgeBlocker()
        if (blocker != null) {
            notifyLedgerNotice(blocker)
            return
        }
        if (!bundleWriteActive.compareAndSet(false, true)) return
        // Release even if the UI scope is cancelled before the purge starts.
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = backupRepository.clearAllTracked()
            _backupUsage.value = backupRepository.totalBytes() to backupRepository.count()
            _backupPurgeResult.value = outcome
        }.invokeOnCompletion {
            bundleWriteActive.set(false)
        }
    }

    /** 上一次清空备份的真实结果；null 表示本次会话还没清过。 */
    private val _backupPurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val backupPurgeResult: StateFlow<PurgeOutcome?> = _backupPurgeResult.asStateFlow()

    fun clearBackupPurgeResult() {
        _backupPurgeResult.value = null
    }

    /** 当前备份集合的指纹（确认后执行前复核用，T44）。 */
    fun backupFingerprint(): String = backupRepository.fingerprint()

    /** 是否仍有尚未收尾的转换/装入任务在跑（已完成待关闭弹窗的列表不算活跃任务）。 */
    private fun hasActiveInstallTask(): Boolean =
        bundleWriteActive.get() || _moveState.value is MoveState.Moving ||
            _uninstallState.value is UninstallState.Downloading || _installJobs.value.any {
            it.status !is JobStatus.Finished && it.status !is JobStatus.Failed
        }

    private fun rejectActiveInstall(context: Context): Boolean {
        if (!hasActiveInstallTask()) return false
        toast(context, "当前有装入、还原或备份清理任务正在进行，请稍候")
        return true
    }

    /**
     * 活跃任务与清空互斥（T44）：有任务在用时不允许清空。
     *
     * 返回阻塞原因，null 表示可以清。
     */
    fun backupPurgeBlocker(): String? {
        val busy = hasActiveInstallTask() ||
            _isUninstallScanning.value || _pcExclusiveState.value is PcExclusivePlanState.Loading ||
            prepackProgress.value != null ||
            ShizukuManager.scanRunning
        return if (busy) BackupPurge.blockedByActiveTask("安装/卸载/PC 独占/扫描/预解包") else null
    }

    // ------------------------------------------------ 批量预解包

    private val _prepackPlan = MutableStateFlow<PrepackPlan?>(null)
    val prepackPlan: StateFlow<PrepackPlan?> = _prepackPlan.asStateFlow()

    /**
     * 角色表里的全部角色名，供「按角色」主界面用。
     *
     * 必须是全量而非「有 mod 的那些」—— 用户也想看出自己还缺谁。
     * 角色表是启动时下载的，所以在这里按需读一次并缓存。
     */
    private val _allCharacterNames = MutableStateFlow<List<String>>(emptyList())
    val allCharacterNames: StateFlow<List<String>> = _allCharacterNames.asStateFlow()

    /** NPC（商店/路人模型）角色名，列表里排在可玩角色之后的单独分区。 */
    private val _npcCharacterNames = MutableStateFlow<List<String>>(emptyList())
    val npcCharacterNames: StateFlow<List<String>> = _npcCharacterNames.asStateFlow()

    private fun refreshCharacterNames() {
        val ctx = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = BundleNameResolver(ctx)
            val names = resolver.listAllCharacters()
            _allCharacterNames.value = names
            _npcCharacterNames.value = resolver.listNpcCharacters()
            Log.d("MainViewModel", "角色表收录 ${names.size} 个角色")

            // 顺手把随包的角色附加信息（性别/联动/中文名/头像文件名）建好索引。
            // 它读并解析 52 KB 的 assets json —— 放在这里做掉，界面就不会在
            // 第一次点筛选或画第一个头像时卡一下。
            val meta = characterMetaRepository
            val (male, female, collab) = meta.counts()
            Log.d(
                "MainViewModel",
                "角色附加信息 v${meta.version()}：男 $male / 女 $female / 联动 $collab"
            )
        }
    }

    /**
     * 头像预取失败（网络类异常、没补齐）—— 角色列表据此在正中提示「请检查网络」。
     *
     * 缓存在本地的那些照常显示：图源在 GitHub，国内直连常常整趟都拿不到，
     * 一片占位图标总得有个说法，否则用户只会以为功能坏了。
     */
    private val _avatarSyncFailed = MutableStateFlow(false)
    val avatarSyncFailed: StateFlow<Boolean> = _avatarSyncFailed.asStateFlow()

    private var avatarSyncWatcher: Job? = null

    /**
     * 启动后把全部角色头像补进本地缓存。**不阻塞扫描**：自己在后台协程里跑，
     * 初始化那两步该怎么走还怎么走。
     *
     * 只认「走过一趟没」：重复调用（初始化收尾、用户点重试）不会叠起来跑，
     * [AvatarRepository.syncAll] 自己也上了锁。
     */
    fun prefetchAvatars() {
        val repo = avatarRepository
        if (avatarSyncWatcher == null) {
            // 状态跟着仓库走：重试成功后提示要能自己消失
            avatarSyncWatcher = viewModelScope.launch {
                repo.syncState.collect {
                    _avatarSyncFailed.value = it == AvatarRepository.SyncState.FAILED
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) { repo.syncAll() }
    }

    /** 用户点「请检查网络」那条提示时的手动重试。 */
    fun retryAvatarSync() = prefetchAvatars()

    /** 旧格式账本被清空时的一次性告知；null 表示无需提示。 */
    private val _ledgerResetNotice = MutableStateFlow<String?>(null)
    val ledgerResetNotice: StateFlow<String?> = _ledgerResetNotice.asStateFlow()

    fun dismissLedgerResetNotice() {
        _ledgerResetNotice.value = null
    }

    /** 启动时因授权失效被移出列表的 mod 文件夹（tree URI 字符串）；null = 没有要说的。 */
    private val _lostSourceDirsNotice = MutableStateFlow<List<String>?>(null)
    val lostSourceDirsNotice: StateFlow<List<String>?> = _lostSourceDirsNotice.asStateFlow()

    fun dismissLostSourceDirsNotice() {
        _lostSourceDirsNotice.value = null
    }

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
    private val _recoveryVerdict =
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
    private val _initializationCompleted = MutableStateFlow(false)
    val initializationCompleted: StateFlow<Boolean> = _initializationCompleted.asStateFlow()

    private val _recoveryDispositions = MutableStateFlow<List<RecoveryDisposition>>(emptyList())
    val recoveryDispositions: StateFlow<List<RecoveryDisposition>> =
        _recoveryDispositions.asStateFlow()
    private val reconciliationMutex = Mutex()

    /**
     * 启动时核对一次「文件已换、账本未存」的窗口，并把结论交给 UI。
     *
     * 先只读判断；Shizuku 可用时尝试后台核对，不重新装入。
     */
    private fun checkRecoveryOnStartup() {
        if (!true) return
        val verdict = try {
            installedModRepository.checkRecovery()
        } catch (e: Exception) {
            // 核对本身抛了也不能挡住启动：降级成 Unknown，如实告诉上层「不知道」，
            // 而不是悄悄当成「没问题」。
            Log.w("MainViewModel", "启动核对失败", e)
            OperationJournalStore.RecoveryVerdict.Unknown(
                OperationError(
                    kind = OperationErrorKind.UNKNOWN,
                    message = "装入核对异常：" + e.message.orEmpty(),
                    detail = e.toString()
                )
            )
        }
        _recoveryVerdict.value = verdict
        // T25：同一次启动检查里再给一份按操作细分的处置（只读 journal，不重放）。
        _recoveryDispositions.value = try {
            OperationRecovery(installedModRepository).classify()
        } catch (e: Exception) {
            Log.w("MainViewModel", "启动恢复分类失败", e)
            emptyList()
        }
        val autoReconcile = verdict is OperationJournalStore.RecoveryVerdict.PendingReconciliation &&
            ShizukuManager.isAvailable()
        when (verdict) {
            is OperationJournalStore.RecoveryVerdict.PendingReconciliation -> {
                Log.w(
                    "MainViewModel",
                    "启动核对：上次装入可能有「文件已换、账本未存」的窗口 —— " +
                        "bundle=${verdict.bundleNames} mod=${verdict.modUris}"
                )
                // 与账本提示共用一条通道：都是「装入记录出了一件你必须知道的事」，
                // 分成两个对话框只会让用户要连着关两次。
                if (!autoReconcile) {
                    notifyLedgerNotice(
                        "上次装入可能没有完整收尾：游戏里的文件已经换成新的，但装入记录没来得及更新" +
                            "（涉及 ${verdict.bundleNames.size} 个资源包：" +
                            verdict.bundleNames.take(3).joinToString("、") +
                            (if (verdict.bundleNames.size > 3) " 等" else "") +
                            "）。请用「核对并修复记录」按目标内容补账，不要重新安装。"
                    )
                }
            }
            is OperationJournalStore.RecoveryVerdict.Unknown -> {
                // 不打扰用户：journal 读不出来不损失用户数据（真实事实在游戏目录与账本里），
                // 但也不能当成「没问题」—— 记日志留痕。
                Log.w("MainViewModel", "启动核对：操作日志读不出来，本次无法确认：${verdict.error.message}")
            }
            OperationJournalStore.RecoveryVerdict.Consistent -> Unit
        }
        if (autoReconcile) launchAutomaticReconciliation()
    }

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

    /**
     * 估算「把所有已转换产物都预解包」需要多少空间，并与剩余可用空间比对。
     *
     * 膨胀比优先用已有缓存实测出来的（解包后素材 ÷ 源 `__data`），没有样本时退回 1.6 ——
     * 这个数来自实测：4.0 MB 的产物解出约 6.4 MB 素材。拍系数不如量，但总比不提示好。
     */
    fun preparePrepack() {
        val context = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val free = try {
                (context.getExternalFilesDir(null) ?: context.filesDir).freeSpace
            } catch (e: Exception) {
                0L
            }
            // T24：计划与实际目标同源（PrepackExecutor），负缓存不再被算成待办。
            _prepackPlan.value = prepackExecutor.plan(_modsList.value, free)
        }
    }

    fun dismissPrepackPlan() {
        _prepackPlan.value = null
    }

    /**
     * 批量预解包：把所有还没缓存的产物依次解包填进缓存，之后预览都是秒开。
     *
     * 实际的解包循环在 [PrepackService] 里跑，本函数只负责挑出待办目标并把它交出去。
     * 之所以不留在 viewModelScope：那样用户一退出界面 ViewModel 就 onCleared、
     * 协程随之取消，十几分钟的任务几乎不可能跑完。前台服务才撑得住。
     *
     * 串行执行 —— 解包是 CPU 密集（要解 ASTC 再压 PNG），并行只会互相抢核，还更容易 OOM。
     * 缓存逐个提交，所以即便中途被杀，下次再点也会跳过已完成的接着做，不会白干。
     */
    fun startPrepack() {
        val context = appContext ?: return
        val plan = _prepackPlan.value
        _prepackPlan.value = null
        if (plan == null || plan.todo == 0) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // T24：目标筛选收进 PrepackExecutor，与计划同源；执行器产出的
                // PrepackTarget 直接就是服务要的类型（不再是两套同形类型互转）。
                val targets = prepackExecutor.selectTargets(_modsList.value)
                if (targets.isEmpty()) return@launch
                Log.d("MainViewModel", "交给前台服务预解包 ${targets.size} 个")
                if (!PrepackService.start(context, targets)) {
                    withContext(Dispatchers.Main) { toast(context, FGS_REFUSED_MESSAGE) }
                }
            } catch (e: Exception) {
                // 这里抛过的最真实事故：大批量目标走 Intent 顶爆 Binder 上限
                // （TransactionTooLargeException）。目标已改进程内直传，但兜底要留 ——
                // 启动服务这条路再出任何意外，用户至少能看到一句话而不是无声无息。
                Log.e("MainViewModel", "预解包启动失败", e)
                withContext(Dispatchers.Main) {
                    toast(context, "预解包没能启动：${e.message ?: "未知错误"}")
                }
            }
        }
    }

    fun cancelPrepack() {
        val context = appContext ?: return
        PrepackService.cancel(context)
        refreshPreviewCacheUsage()
    }

    /** 预览缓存占用（字节数, 条目数）。 */
    private val _previewCacheUsage = MutableStateFlow(0L to 0)
    val previewCacheUsage: StateFlow<Pair<Long, Int>> = _previewCacheUsage.asStateFlow()

    fun refreshPreviewCacheUsage() {
        if (!true) return
        viewModelScope.launch(Dispatchers.IO) {
            _previewCacheUsage.value =
                previewCacheRepository.totalBytes() to previewCacheRepository.count()
        }
    }

    /**
     * 清空预览缓存（T29）。
     *
     * 与旧实现的区别（真实缺陷，不是风格）：
     * - 旧版 `clearAll()` 返回 `Unit`，删完**无条件**把用量置 `0L to 0` ——
     *   删除失败时界面上显示「已清空」，实际一个字节没删；
     * - 新版拿 `PurgeOutcome`，并**重新测量**剩余量（来自实际磁盘，
     *   不是从「应该删了多少」推出来的），由界面如实展示。
     *
     * 与活跃任务互斥：预解包正在往这个目录里写，边写边删会把在途产物弄坏。
     */
    fun clearPreviewCache() {
        previewCacheBlocker()?.let { reason ->
            notifyLedgerNotice(reason)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = previewCacheRepository.clearAll()
            _previewCacheUsage.value = outcome.remainingBytes to outcome.remainingCount
            _previewPurgeResult.value = outcome
        }
    }

    /** 上一次清空预览缓存的真实结果；null 表示本次会话还没清过。 */
    private val _previewPurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val previewPurgeResult: StateFlow<PurgeOutcome?> = _previewPurgeResult.asStateFlow()

    fun clearPreviewPurgeResult() {
        _previewPurgeResult.value = null
    }

    /**
     * 预览缓存清理与活跃任务互斥（T29）。
     *
     * 返回阻塞原因，null 表示可以清。预解包/预览正在跑时不能清 ——
     * 它们正在往这个目录里写。
     */
    fun previewCacheBlocker(): String? {
        val busy = hasActiveInstallTask() ||
            prepackProgress.value != null ||
            previewState.value is PreviewState.Preparing
        return if (busy) "有任务正在进行（装入/预解包/预览），先等它收尾再清缓存。" else null
    }

    /**
     * Spine 运行时（pixi-spine）的占用字节数，0 表示还没下过。
     *
     * 它不随安装包分发（专有许可，与本项目 GPLv3 不兼容），首次预览时才下一份，
     * 所以要有个地方让用户看到「它在不在、占多少」，以及下坏了能清掉重下 ——
     * 预览页的失败提示里就是让用户来这儿清的。
     */
    private val _spineRuntimeUsage = MutableStateFlow(0L)
    val spineRuntimeUsage: StateFlow<Long> = _spineRuntimeUsage.asStateFlow()

    fun refreshSpineRuntimeUsage() {
        viewModelScope.launch(Dispatchers.IO) {
            _spineRuntimeUsage.value = spineRuntimeRepository.usage()
        }
    }

    /**
     * 清掉 Spine 运行时组件（T29）。
     *
     * 与旧实现一样要**如实反馈**：`clear()` 现在返回 `PurgeOutcome`，
     * 用量来自重新测量而不是「删过了就当 0」。
     */
    fun clearSpineRuntime() {
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = spineRuntimeRepository.clear()
            _spineRuntimeUsage.value = outcome.remainingBytes
            _spinePurgeResult.value = outcome
        }
    }

    /** 上一次清理 Spine 运行时的真实结果；null 表示本次会话还没清过。 */
    private val _spinePurgeResult = MutableStateFlow<PurgeOutcome?>(null)
    val spinePurgeResult: StateFlow<PurgeOutcome?> = _spinePurgeResult.asStateFlow()

    fun clearSpinePurgeResult() {
        _spinePurgeResult.value = null
    }

    /**
     * 使用引导看过了没有。false 时盖在主界面之上。
     *
     * 初值给 true（不显示）而不是 false：[initialize] 是在 setContent 之前跑的、
     * 读 prefs 又是同步的，所以真实值第一帧就位；万一哪天调用顺序变了，
     * 宁可老用户少看一次引导，也别让每个人启动时都闪一下引导页。
     */
    private val _onboardingDone = MutableStateFlow(true)
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    fun completeOnboarding() {
        _onboardingDone.value = true
        settingsRepository.setOnboardingDone(true)
    }

    /** 设置里「重看使用引导」。只改内存状态，不动 prefs —— 看完照样算看过。 */
    fun replayOnboarding() {
        _onboardingDone.value = false
    }

    fun setSelectedQuality(quality: String) {
        updateSelectedQuality(quality)
        settingsRepository.setQuality(quality)
    }

    private fun updateSelectedQuality(quality: String) = synchronized(bundleCleanLock) {
        val tier = LocalCatalogCacheReader.normalizeQuality(quality)
        if (tier != _selectedQuality.value) {
            _selectedQuality.value = tier
            bundleQualityGeneration++
            markBundleCleanStatesDirty()
            if (_pcExclusiveState.value is PcExclusivePlanState.Ready) {
                _pcExclusiveState.value = PcExclusivePlanState.Hidden
            }
        }
    }

    // ------------------------------------------------ 官方 PC 独占资源（_v3 / 反和谐）

    private val _pcExclusiveState = MutableStateFlow<PcExclusivePlanState>(PcExclusivePlanState.Hidden)
    val pcExclusiveState: StateFlow<PcExclusivePlanState> = _pcExclusiveState.asStateFlow()

    private var cachedPcExclusiveCatalog: Pair<String, PcExclusiveCatalogResult>? = null
    private val pcExclusiveCatalogFetch = Mutex()
    private var pcExclusiveCatalogRevalidation: Pair<Long, Deferred<PcExclusiveCatalogResult?>>? = null
    private var pcExclusiveDialogJob: Job? = null
    private var pcExclusiveDialogRequest = 0L
    private var pcExclusivePrewarmJob: Job? = null
    private var pcExclusiveIncludeCensorCloud = true
    private var pcExclusiveSkipModdedBundles = true

    private val _pcExclusiveActiveCount = MutableStateFlow(0)
    val pcExclusiveActiveCount: StateFlow<Int> = _pcExclusiveActiveCount.asStateFlow()

    fun refreshPcExclusiveActiveCount() {
        viewModelScope.launch(Dispatchers.IO) {
            val records = installedModRepository.load()
            val states = bundleCleanStates
            val count = records.values.count { rec ->
                isPcExclusiveModUri(rec.modUri) &&
                    (states.isEmpty() || states[rec.snapshotTargetHash] == BundleCleanState.MODIFIED)
            }
            _pcExclusiveActiveCount.value = count
        }
    }

    @JvmOverloads
    fun openPcExclusiveDialog(forceRefresh: Boolean = false) {
        if (hasActiveInstallTask()) {
            toast(appContext, "当前有装入或还原任务正在进行，请稍候")
            return
        }
        val loading = PcExclusivePlanState.Loading("正在同步官方目录与本地游戏状态...")
        val request = synchronized(bundleCleanLock) {
            if (forceRefresh) _pcExclusiveState.value = loading
            ++pcExclusiveDialogRequest
        }
        pcExclusiveDialogJob?.cancel()
        pcExclusiveDialogJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                val (version, cached) = synchronized(bundleCleanLock) {
                    if (pcExclusiveDialogRequest != request) return@launch
                    bundleCleanVersion() to if (forceRefresh) null else pcExclusiveCatalogFor(_selectedQuality.value)
                }
                val failure = try {
                    val fromDisk = if (cached == null) {
                        CatalogSeedInstaller.ensureSeeded(appContext)
                        if (forceRefresh) null else {
                            LocalCatalogCacheReader.readLatestPcExclusiveCatalog(
                                appContext.filesDir, version.quality,
                            )
                        }
                    } else null
                    val catalog = cached ?: fromDisk ?: run {
                        synchronized(bundleCleanLock) {
                            if (pcExclusiveDialogRequest != request) return@launch
                            if (version.qualityGeneration == bundleQualityGeneration) _pcExclusiveState.value = loading
                        }
                        fetchPcExclusiveCatalog(appContext.filesDir.absolutePath, version, forceRefresh) { message ->
                            synchronized(bundleCleanLock) {
                                if (pcExclusiveDialogRequest == request &&
                                    version.qualityGeneration == bundleQualityGeneration &&
                                    _pcExclusiveState.value is PcExclusivePlanState.Loading) {
                                    _pcExclusiveState.value = PcExclusivePlanState.Loading(message)
                                }
                            }
                        }
                    }
                    if (catalog != null) {
                        if (!displayPcExclusivePlan(request, version, catalog, forceStat = forceRefresh)) continue
                        // This IO job waits on the CDN only after the disk-backed plan is visible.
                        if (fromDisk != null && !revalidatePcExclusivePlan(request, version, fromDisk)) continue
                        return@launch
                    }
                    PcExclusivePlanState.Failed("无法读取官方资源目录，请检查网络后重试。")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    Log.e("MainViewModel", "加载 PC 独占资源列表失败", e)
                    PcExclusivePlanState.Failed("加载失败：${e.message ?: "未知异常"}")
                }
                ensureActive()
                synchronized(bundleCleanLock) {
                    if (pcExclusiveDialogRequest != request) return@launch
                    if (version.qualityGeneration == bundleQualityGeneration) {
                        _pcExclusiveState.value = failure
                        return@launch
                    }
                }
            }
        }
    }

    private suspend fun displayPcExclusivePlan(
        request: Long,
        requestedVersion: BundleCleanVersion,
        catalog: PcExclusiveCatalogResult,
        forceStat: Boolean,
        onlyIfReady: Boolean = false,
    ): Boolean {
        fun canPublish() = pcExclusiveDialogRequest == request &&
            requestedVersion.qualityGeneration == bundleQualityGeneration &&
            (!onlyIfReady || _pcExclusiveState.value is PcExclusivePlanState.Ready)

        while (true) {
            currentCoroutineContext().ensureActive()
            val version = synchronized(bundleCleanLock) {
                if (!canPublish()) return false
                bundleCleanVersion()
            }
            val snapshot = statPcExclusiveBundles(catalog.targets, version, force = forceStat)
            if (snapshot.hashes.isNotEmpty()) {
                val otherQuality = if (version.quality == "HD") "SD" else "HD"
                val otherCatalog = synchronized(bundleCleanLock) { pcExclusiveCatalogFor(otherQuality) }
                    ?: LocalCatalogCacheReader.readLatestPcExclusiveCatalog(appContext.filesDir, otherQuality)
                if (otherCatalog != null) {
                    val curByName = catalog.targets.associateBy { it.bundleName }
                    val othByName = otherCatalog.targets.associateBy { it.bundleName }
                    val names = curByName.keys union othByName.keys
                    val discriminatingNames = names.filter { curByName[it]?.bundleHash != othByName[it]?.bundleHash }
                    val pool = if (discriminatingNames.isNotEmpty()) discriminatingNames else names
                    fun pristineCount(targets: Map<String, PcExclusiveTarget>) = pool.count { name ->
                        val target = targets[name]
                        target != null && snapshot.hashes[name] == target.bundleHash &&
                            snapshot.sizes[name] == target.sizeBytes
                    }
                    fun hashCount(targets: Map<String, PcExclusiveTarget>) = pool.count { name ->
                        val target = targets[name]
                        target != null && snapshot.hashes[name] == target.bundleHash
                    }
                    val curPristine = pristineCount(curByName)
                    val othPristine = pristineCount(othByName)
                    // Pristine downloads are stronger evidence than leftover modded hash directories.
                    if (othPristine > curPristine ||
                        (othPristine == curPristine && hashCount(othByName) > hashCount(curByName))
                    ) {
                        synchronized(bundleCleanLock) {
                            if (canPublish() && version == bundleCleanVersion()) {
                                Log.i("MainViewModel", "PC独占画质自检：游戏资源匹配 $otherQuality（原设置 ${version.quality}），已自动切换")
                                setSelectedQuality(otherQuality)
                            }
                        }
                        return false
                    }
                }
            }
            val probeConnection = if (snapshot.states.isNotEmpty() && GameFileAccess.get().isAvailable()) {
                ShizukuManager.acquireConnection()
            } else null
            val plan = try {
                val canCreateMissing = probeConnection == null ||
                    ShizukuManager.canWriteGameBundleTarget("__bd2_probe_nonexistent__", "__probe__")
                buildPcExclusivePlan(catalog, snapshot, canCreateMissing = canCreateMissing)
            } finally {
                probeConnection?.let(ShizukuManager::releaseConnection)
            }
            currentCoroutineContext().ensureActive()
            synchronized(bundleCleanLock) {
                if (!canPublish()) return false
                if (version == bundleCleanVersion()) {
                    _pcExclusiveActiveCount.value = plan.activeInstalledBundles.size
                    _pcExclusiveState.value = plan.copy(
                        includeCensorCloud = pcExclusiveIncludeCensorCloud,
                        skipModdedBundles = pcExclusiveSkipModdedBundles,
                    )
                    return true
                }
            }
        }
    }

    private suspend fun revalidatePcExclusivePlan(
        request: Long,
        version: BundleCleanVersion,
        displayed: PcExclusiveCatalogResult,
    ): Boolean {
        return try {
            val fresh = revalidatePcExclusiveCatalog(appContext.filesDir.absolutePath, version).await() ?: return true
            if (fresh.degraded || (fresh.version == displayed.version && fresh.targets == displayed.targets)) return true
            displayPcExclusivePlan(request, version, fresh, forceStat = true, onlyIfReady = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("MainViewModel", "后台校验 PC 独占资源目录失败，继续使用本地目录", e)
            true
        }
    }

    fun refreshPcExclusiveDialog() = openPcExclusiveDialog(forceRefresh = true)

    private fun pcExclusiveCatalogFor(quality: String): PcExclusiveCatalogResult? =
        cachedPcExclusiveCatalog?.takeIf { it.first == quality }?.second

    private fun revalidatePcExclusiveCatalog(outputDir: String, version: BundleCleanVersion) =
        synchronized(bundleCleanLock) {
            // The live check belongs to the session, not the dialog that first requested it.
            pcExclusiveCatalogRevalidation
                ?.takeIf { it.first == version.qualityGeneration && !it.second.isCompleted }
                ?.second
                ?: viewModelScope.async(Dispatchers.IO) { fetchPcExclusiveCatalog(outputDir, version) }.also {
                    pcExclusiveCatalogRevalidation = version.qualityGeneration to it
                }
        }

    private suspend fun fetchPcExclusiveCatalog(
        outputDir: String,
        version: BundleCleanVersion,
        force: Boolean = false,
        onProgress: (String) -> Unit = {},
    ): PcExclusiveCatalogResult? = pcExclusiveCatalogFetch.withLock {
        synchronized(bundleCleanLock) {
            if (version.qualityGeneration != bundleQualityGeneration) return@withLock null
            if (!force) pcExclusiveCatalogFor(version.quality)?.let { return@withLock it }
        }
        PythonRuntime.ensureStarted(appContext)
        val (ok, result) = if (force) {
            modEngine.listPcExclusiveTargets(
                outputDir, version.quality, includeCensorCloud = true, onProgress = onProgress, forceRefresh = true,
            )
        } else {
            modEngine.listPcExclusiveTargets(outputDir, version.quality, includeCensorCloud = true, onProgress = onProgress)
        }
        currentCoroutineContext().ensureActive()
        if (!ok || result == null) return@withLock null
        synchronized(bundleCleanLock) {
            if (version.qualityGeneration == bundleQualityGeneration && !result.degraded) {
                cachedPcExclusiveCatalog = version.quality to result
            }
        }
        result
    }

    private fun prewarmPcExclusiveCatalog() {
        if (!initialized || pcExclusivePrewarmJob?.isActive == true) return
        val version = bundleCleanVersion()
        if (synchronized(bundleCleanLock) { pcExclusiveCatalogFor(version.quality) != null }) return
        pcExclusivePrewarmJob = viewModelScope.launch(Dispatchers.IO) {
            val outputDir = runCatching {
                appContext.filesDir.takeIf { it.exists() }?.absolutePath
            }.getOrNull() ?: return@launch
            try {
                revalidatePcExclusiveCatalog(outputDir, version).await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A foreground open can still retry if startup prewarming fails.
            }
        }
    }

    private suspend fun buildPcExclusivePlan(
        catalog: PcExclusiveCatalogResult,
        snapshot: BundleCleanSnapshot,
        canCreateMissing: Boolean,
    ): PcExclusivePlanState.Ready {
        val records = installedModRepository.load()
        val byBundle = records.values.groupBy { it.snapshotTargetHash }
        val states = snapshot.states
        val activeBundles = records.values
            .filter { isPcExclusiveModUri(it.modUri) }
            .map { it.snapshotTargetHash }
            // Unobserved bundles still rely on the ledger, including targets removed from the catalog.
            .filter { states[it] == null || states[it] == BundleCleanState.MODIFIED }
            .toSet()
        val enriched = catalog.targets.map { raw ->
            val name = raw.bundleName
            val bundleRecords = byBundle[name].orEmpty()
            val conflicts = if (states[name] == BundleCleanState.MODIFIED && bundleRecords.isEmpty()) {
                listOf("游戏资源已被外部修改")
            } else bundleRecords.filterNot { isPcExclusiveModUri(it.modUri) }.map { it.modName }
            raw.copy(
                displayTitle = resolvePcExclusiveDisplayTitle(raw),
                isInstalled = name in activeBundles,
                isLocallyCached = canEstimateLocalReuse(name, raw.bundleHash, snapshot),
                conflictingModNames = conflicts,
                requiresGameDownload = !canCreateMissing && states.isNotEmpty() &&
                    snapshot.hashes[name] != raw.bundleHash &&
                    !ShizukuManager.canWriteGameBundleTarget(name, raw.bundleHash),
            )
        }
        return PcExclusivePlanState.Ready(catalog.version, catalog.degraded, enriched, activeInstalledBundles = activeBundles)
    }

    private fun canEstimateLocalReuse(
        bundleName: String,
        targetHashDir: String,
        snapshot: BundleCleanSnapshot,
    ): Boolean {
        val hashDir = targetHashDir.ifBlank { snapshot.meta?.get(bundleName)?.second.orEmpty() }
        return JournalMoveFacts.isSafeSegment(bundleName) && JournalMoveFacts.isSafeSegment(hashDir) &&
            backupRepository.hasTrustedReusableBackup(bundleName, hashDir, forRestore = false)
    }

    fun dismissPcExclusiveDialog() {
        synchronized(bundleCleanLock) {
            pcExclusiveDialogRequest++
            _pcExclusiveState.value = PcExclusivePlanState.Hidden
        }
        pcExclusiveDialogJob?.cancel()
    }

    fun setPcExclusiveIncludeCensorCloud(enabled: Boolean) {
        synchronized(bundleCleanLock) {
            val current = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
            pcExclusiveIncludeCensorCloud = enabled
            _pcExclusiveState.value = current.copy(includeCensorCloud = enabled)
        }
    }

    fun setPcExclusiveSkipModdedBundles(enabled: Boolean) {
        synchronized(bundleCleanLock) {
            val current = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
            pcExclusiveSkipModdedBundles = enabled
            _pcExclusiveState.value = current.copy(skipModdedBundles = enabled)
        }
    }

    fun startInstallPcExclusive(context: Context) {
        if (rejectActiveInstall(context)) return
        val ready = _pcExclusiveState.value as? PcExclusivePlanState.Ready ?: return
        val targets = ready.effectiveTargets
        if (targets.isEmpty()) {
            toast(context, if (ready.missingInGameTargets.isNotEmpty()) {
                "游戏目录尚未下载对应资源包，请先进入游戏下载完整资源或查看对应角色后再应用"
            } else "当前没有可装入的目标项")
            return
        }
        dismissPcExclusiveDialog()
        processInstallJobs(context, targets.map { target ->
            InstallJob(
                job = RepackJob(target.bundleName, emptyList()),
                pcExclusive = true,
                pcExclusiveLabel = "[PC独占] ${target.displayTitle}",
            )
        })
    }

    fun startRestorePcExclusive(context: Context) {
        if (rejectActiveInstall(context)) return
        val ready = _pcExclusiveState.value as? PcExclusivePlanState.Ready
        val bundles = ready?.activeInstalledBundles?.takeIf { it.isNotEmpty() }
            ?: installedModRepository.load().values
                .filter { isPcExclusiveModUri(it.modUri) }
                .map { it.snapshotTargetHash }
                .toSet()
        if (bundles.isEmpty()) {
            toast(context, "当前没有已装入的 PC 独占资源需要还原")
            return
        }
        dismissPcExclusiveDialog()
        processInstallJobs(context, bundles.map { bundleName ->
            InstallJob(RepackJob(bundleName, emptyList()))
        })
    }

    private fun resolvePcExclusiveDisplayTitle(target: PcExclusiveTarget): String {
        val isEn = I18n.isEn()
        return when (target.category) {
            PcExclusiveCategory.CENSOR_CLOUD ->
                if (isEn) "Global Censor Light & Fog Removal (433 entries)"
                else "全局去圣光与反和谐白雾（433 处配置）"
            PcExclusiveCategory.GACHA ->
                if (isEn) "3.5th Anniversary Gacha Banner Illustrations (4 banners)"
                else "3.5 周年 UP 抽卡横幅原版立绘（4 幅）"
            PcExclusiveCategory.DATING -> {
                val meta = characterMetaRepository.forDatingId(target.fileId)
                val partSuffix = Regex("dating\\d+_(\\d+)", RegexOption.IGNORE_CASE)
                    .find(target.fileId)?.groupValues?.getOrNull(1)
                    ?.let { if (isEn) " · Stage $it" else " · 阶段 $it" }.orEmpty()
                if (meta != null) {
                    val charLabel = if (isEn) meta.character.ifBlank { meta.characterCn } else meta.characterCn.ifBlank { meta.character }
                    val cosLabel = if (isEn) meta.costume.ifBlank { meta.costumeCn } else meta.costumeCn.ifBlank { meta.costume }
                    if (isEn) "$charLabel · $cosLabel (Fated Guest$partSuffix)"
                    else "$charLabel · $cosLabel（心契之约$partSuffix）"
                } else {
                    val fallback = characterRepository.findBestMatch(target.fileId.substringBeforeLast('_'), emptyList())
                        ?: characterRepository.findBestMatch(target.fileId, emptyList())
                    if (fallback != null) {
                        "${fallback.character} · ${fallback.costume}$partSuffix"
                    } else {
                        if (isEn) "${target.fileId} (Fated Guest$partSuffix)"
                        else "${target.fileId}（心契之约$partSuffix）"
                    }
                }
            }
            PcExclusiveCategory.STANDING,
            PcExclusiveCategory.CUTSCENE,
            PcExclusiveCategory.BATTLE -> {
                val meta = characterMetaRepository.forFileId(target.fileId)
                val baseName = if (meta != null) {
                    val charLabel = if (isEn) meta.character.ifBlank { meta.characterCn } else meta.characterCn.ifBlank { meta.character }
                    val cosLabel = if (isEn) meta.costume.ifBlank { meta.costumeCn } else meta.costumeCn.ifBlank { meta.costume }
                    "$charLabel · $cosLabel"
                } else {
                    val fallback = characterRepository.findBestMatch(
                        target.fileId,
                        listOf(target.assetHint),
                    )
                    if (fallback != null && !isUnknownCharacter(fallback.character)) {
                        "${fallback.character} · ${fallback.costume}"
                    } else {
                        target.fileId
                    }
                }
                if (isEn) "$baseName (${target.category.localizedLabel(true)})"
                else "$baseName（${target.category.label}）"
            }
        }
    }

    // ------------------------------------------------ 一键卸载

    private val _uninstallPlan = MutableStateFlow<UninstallPlan?>(null)
    val uninstallPlan: StateFlow<UninstallPlan?> = _uninstallPlan.asStateFlow()

    /**
     * 算一遍"要卸载什么、代价多大"，不动任何文件。
     *
     * 关键：判断依据是干净检测（游戏目录里 __data 的实际大小 ≠ catalog 记录的原版大小），
     * **不依赖装入记账**。所以用户手动拷进游戏目录的 mod 同样能被发现并卸掉 —— 这正是
     * "一键恢复原状"该有的语义。
     */
    fun prepareUninstallAll() {
        if (_isUninstallScanning.value || rejectActiveInstall(appContext)) return
        viewModelScope.launch {
            _isUninstallScanning.value = true
            try {
                withContext(Dispatchers.IO) { refreshBundleCleanStates() }
                // 检测本身没跑成功就别给计划：0 个 bundle 的计划看起来跟「已经很干净」
                // 一模一样，而这两件事的后果完全相反。
                cleanScanError?.let { err ->
                    // 分类与文案分开：文案给人看，类别给用例/UI 判「要不要让人重试」。
                    // 这条路上的两种成因（Shizuku 拿不到游戏目录 / 取不到官方清单）
                    // 都是「连接层面拿不到判定依据」，可重试；细分成具体信号要等
                    // adapter 返回分类结果（见 T19/T23）。
                    _uninstallPlan.value = UninstallPlan(
                        emptyList(), 0, 0, 0L,
                        failure = OperationError(
                            kind = OperationErrorKind.NOT_CONNECTED,
                            message = err,
                            detail = cleanScanDetail
                        )
                    )
                    return@launch
                }
                _uninstallPlan.value = withContext(Dispatchers.IO) {
                    val modified = bundleCleanStates.filterValues { it == BundleCleanState.MODIFIED }.keys.toList()
                    val needsDownload = modified.filterNot { canReuseOriginalLocally(it, forRestore = true) }
                    UninstallPlan(
                        modified, modified.size - needsDownload.size, needsDownload.size,
                        needsDownload.sumOf { catalogBundleMeta?.get(it)?.first ?: 0L }
                    )
                }
            } finally {
                _isUninstallScanning.value = false
            }
        }
    }

    private val _isUninstallScanning = MutableStateFlow(false)
    val isUninstallScanning: StateFlow<Boolean> = _isUninstallScanning.asStateFlow()

    fun dismissUninstallPlan() {
        _uninstallPlan.value = null
    }

    /**
     * 执行一键卸载：把所有被改过的 bundle 还原成官方原版。
     *
     * 复用装入那套流程 —— 每个 bundle 一个"空 mod 列表"的 RepackJob，[processSingleJob]
     * 见到空列表就跳过重打包、直接把原版落盘。于是并发调度、进度对话框、「装入游戏」按钮
     * 全部照用，不必另写一套。有备份的走本地拷贝（瞬间），没备份的才下载。
     *
     * 装入完成后清空装入记账 —— 卸载后 app 不该再声称任何 mod 生效中。
     */
    fun uninstallAll(context: Context) {
        if (rejectActiveInstall(context)) return
        val plan = _uninstallPlan.value ?: return
        _uninstallPlan.value = null
        if (plan.bundles.isEmpty()) return
        processInstallJobs(context, plan.bundles.map { InstallJob(RepackJob(it, emptyList())) })
    }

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
    private val scanProgress = MutableStateFlow(ScanRunProgress(0, 0, "", ""))

    fun confirmBundleScan() {
        val context = appContext ?: return
        val checkResult = pendingCheckResult ?: return
        // 立刻取走并进入扫描态：双击确认 / 界面重建后的重复确认都不该启动第二次
        // 扫描 —— python 侧 _scan_state 是全局单例，两个扫描会互相搅状态。
        pendingCheckResult = null
        if (ShizukuManager.scanRunning) return
        markBundleCleanStatesDirty()
        ShizukuManager.markScanRunning(true)
        _bundleScanState.value = BundleScanState.Scanning(
            currentIndex = 0,
            totalCount = checkResult.needsScanCount,
            currentBundle = "",
            progressMessage = ""
        )

        // ScanRunHost owns the foreground request; no separate START/STOP handoff is needed.
        installScope.launch {
            try {
                // Shizuku 服务跑在 shell UID，写不了 app 的内部 cacheDir（/data/data/…），
                // 扫描临时文件得放 externalCacheDir
                val shizukuCacheDir = (context.externalCacheDir ?: context.cacheDir).absolutePath
                val request = ScanRunRequest(
                    outputDir = context.filesDir.absolutePath,
                    cacheDir = shizukuCacheDir,
                    checkResult = checkResult
                )
                // 进度：服务通过通知栏自己推，这里只把同一份进度映射到界面状态。
                // VM 已销毁时 launch 静默不生效，可接受（通知栏才是主通道）。
                scanProgress.value = ScanRunProgress(0, checkResult.needsScanCount, "", "")
                val progressJob = viewModelScope.launch(Dispatchers.Main) {
                    scanProgress.collect { p ->
                        _bundleScanState.value = BundleScanState.Scanning(
                            currentIndex = p.currentIndex,
                            totalCount = if (p.total > 0) p.total else checkResult.needsScanCount,
                            currentBundle = p.bundleName,
                            progressMessage = p.message
                        )
                    }
                }
                val outcome = try {
                    withContext(Dispatchers.IO) { scanRunHost.run(request) { scanProgress.value = it } }
                } finally {
                    progressJob.cancel()
                }

                when (outcome) {
                    null -> {
                        // 宿主没能开始跑（前台服务被拒）：回到确认态，让用户回前台再点
                        pendingCheckResult = checkResult
                        _bundleScanState.value = BundleScanState.Confirmation(checkResult.needsScanCount)
                        withContext(Dispatchers.Main) { toast(context, FGS_REFUSED_MESSAGE) }
                    }
                    is ScanRun.Finished -> {
                        _bundleScanState.value = BundleScanState.Finished(
                            scannedCount = outcome.scanned,
                            failedCount = outcome.failed,
                            message = "扫描完成：成功 ${outcome.scanned} 个，失败 ${outcome.failed} 个。"
                        )
                    }
                    is ScanRun.Failed -> {
                        _bundleScanState.value = BundleScanState.Failed(outcome.message)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _bundleScanState.value = BundleScanState.Failed(e.message ?: "Unknown error")
            } finally {
                markBundleCleanStatesDirty()
                ShizukuManager.markScanRunning(false)
                // 扫描产出新索引，收尾初始化并触发一轮 mod 重扫。回 viewModelScope：
                // 里面的刷新本来就挂在界面上，界面没了就不必跑（下次冷启动会重来）
                viewModelScope.launch { finishInitialization() }
            }
        }
    }

    /** 用户跳过/关闭扫描：清掉待扫结果。跳过确认框时初始化收尾要在这里补上。 */
    fun dismissBundleScan() {
        if (_bundleScanState.value is BundleScanState.Scanning) return
        val wasPending = pendingCheckResult != null
        pendingCheckResult = null
        _bundleScanState.value = BundleScanState.Idle
        if (wasPending) finishInitialization()
    }

    private fun finishInitialization() {
        _isUpdatingCharacters.value = false
        refreshPcExclusiveActiveCount()
        if (modSourceDirs.value.isNotEmpty()) rescanAllModSources()
        else prewarmPcExclusiveCatalog()
        // 头像预取排在扫描后面触发，但不等它 —— 扫描（Python + 文件遍历）与下几十张
        // 小图谁也不该等谁。此时角色表已经读完，URL 拼得出来。
        prefetchAvatars()
        // 启动自动检查更新：静默、24h 一次、有新版弹框
        _initializationCompleted.value = true
        // 清上次更新残留的安装包（装完即弃）
        cleanupUpdateApk()
    }

    fun dismissVersionMismatchWarning() {
        _showVersionMismatchWarning.value = false
    }

    /**
     * 手动触发建立文件索引（左上角目录菜单 → 建立文件索引）。
     *
     * 自动检查只在冷启动时跑一次，且要求 Shizuku 当时已就绪 —— 用户先开 app 后
     * 启动 Shizuku、或 Shizuku 中途挂掉，就永远等不到扫描提示，表现为「装了
     * 新版 mod 还是大量未识别」。这里走与启动检查完全相同的链路（check →
     * 确认框 → confirmBundleScan），入口常驻。
     */
    /**
     * 导出诊断日志（设置 → 诊断 → 导出日志）。
     *
     * 真机排查的主通道：收集本进程 logcat（Kotlin 的 Log + Python 的
     * stdout/stderr 都在里面）存到 Download 并拉分享面板。比如「预解包
     * 哪些目标没缓存」——PrepackService 每个目标一行日志，导出即定位。
     */
    fun exportLogs() {
        val context = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var temp: java.io.File? = null
            try {
                temp = com.bd2toolsbox.data.repository.LogExporter.collect(context)
                val uri = com.bd2toolsbox.data.repository.LogExporter
                    .exportToDownloads(context, temp)
                viewModelScope.launch(Dispatchers.Main) {
                    if (uri != null) {
                        toast(context, "日志已保存到 Download，可直接分享")
                        com.bd2toolsbox.data.repository.LogExporter.share(context, uri)
                    } else {
                        toast(context, "日志保存失败，请重试")
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "导出日志失败", e)
                viewModelScope.launch(Dispatchers.Main) {
                    toast(context, "导出日志失败：${e.message ?: "未知错误"}")
                }
            } finally {
                temp?.delete()
            }
        }
    }

    fun requestGameScan() {
        val context = appContext ?: return
        if (ShizukuManager.scanRunning || initializationJob?.isActive == true ||
            shizukuCheckJob?.isActive == true || pendingCheckResult != null) return
        shizukuCheckJob = viewModelScope.launch {
            try {
                if (PrepackService.progress.value != null) {
                    // 预解包占着 Python（Chaquopy 单解释器，长解包期间其它 python
                    // 调用都在排队）—— 现在启动扫描只会两头互相拖，且 check 阶段
                    // 就可能超时误报「读取游戏目录失败」。等它跑完再点。
                    toast(context, "预解包尚未完成，请等待其结束后再建立文件索引")
                    return@launch
                }
                // T23：检查编排收进 ScanExecutor；这里只把四种结果映射成用户可见反馈。
                // 失败原因不再笼统地归为「游戏没装」：未连接/读取失败/已最新在用户眼里
                // 完全不同，笼统提示会让人白跑一趟重装游戏（真机实测：预解包期间误报）。
                markBundleCleanStatesDirty()
                val check = withContext(Dispatchers.IO) {
                    scanExecutor.check(context.filesDir.absolutePath)
                }
                when (check) {
                    is ScanCheck.NotConnected ->
                        toast(context, "Shizuku 未运行，请先在 Shizuku 中启动服务")
                    is ScanCheck.Failed ->
                        toast(context, "读取游戏资源目录失败：请确认游戏已安装、Shizuku 正在运行且已授权")
                    is ScanCheck.UpToDate -> {
                        shizukuInitializationChecked = true
                        toast(context, "游戏资源索引已是最新，无需重扫")
                    }
                    is ScanCheck.NeedsScan -> {
                        shizukuInitializationChecked = true
                        pendingCheckResult = check.checkResult
                        _bundleScanState.value =
                            BundleScanState.Confirmation(check.checkResult.needsScanCount)
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "手动扫描检查失败", e)
                toast(context, "扫描检查失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun setSearchActive(isActive: Boolean) {
        _isSearchActive.value = isActive
        if (!isActive) {
            _searchQuery.value = ""
            persistFilterState()
        }
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        persistFilterState()
    }

    fun toggleModSelection(modUri: Uri) {
        _selectedMods.value = if (modUri in _selectedMods.value) _selectedMods.value - modUri else _selectedMods.value + modUri
    }

    /** 列表内（筛选后）可装条目的全选/取消全选。以「筛选结果是否已全选」为切换依据，
     *  不看整体选中数 —— 否则筛出 2 项时永远判不全选，点一下变成「再加一遍」。 */
    fun toggleSelectAll() {
        toggleSelection(filteredModsList.value
            .filter {
                it.resolutionState == ResolutionState.KNOWN && it.defect == null &&
                        // 未识别产物（查不到角色名但 bundle 有效）也是 KNOWN，但 UI 里
                        // 渲染在只读区选不到，不排除会让全选数目和可见的勾选框对不上
                        !isUnknownCharacter(it.character) &&
                        // 「待更新」条目同理：它们渲染在只读的待更新区（更新即治愈），
                        // 不参与勾选，排除掉全选态才准
                        it.outdatedCurrentHash == null
            }
            .map { it.uri }
            .toSet())
    }

    /**
     * 对一组指定的条目做全选/取消全选。
     *
     * 比按 targetHash 全选更准：同一个 bundle 可能被多个角色的 mod 竞争（实测心契之约的
     * 立绘全都打包进同一个 bundle，19 个不同角色共用一个 hash），列表按角色拆开显示后，
     * 若仍按 hash 全选，用户在某个角色下看到 1 项、一点却选中了 19 项。
     */
    fun toggleSelectAllForUris(uris: Set<Uri>) {
        if (uris.isEmpty()) return
        val current = _selectedMods.value
        val inGroup = current.intersect(uris)
        _selectedMods.value = if (inGroup.size == uris.size) current - uris else current + uris
    }

    /** 同一 bundle 分组的全选/取消全选（只认该组内可装条目）。 */
    fun toggleSelectAllForGroup(groupHash: String) {
        toggleSelection(filteredModsList.value
            .filter {
                it.targetHash == groupHash && it.resolutionState == ResolutionState.KNOWN &&
                        it.defect == null && !isUnknownCharacter(it.character) &&
                        it.outdatedCurrentHash == null
            }
            .map { it.uri }
            .toSet())
    }

    /** 全选切换的公共实现：集合已全选则移除，否则并入。空集合不动。 */
    private fun toggleSelection(uris: Set<Uri>) {
        if (uris.isEmpty()) return
        val current = _selectedMods.value
        _selectedMods.value =
            if (current.intersect(uris).size == uris.size) current - uris
            else current + uris
    }

    /**
     * 把一批要装的 mod 变成装入 job：按目标 bundle 分组，并**并入该包上已装的 mod**。
     *
     * 「同 bundle 的多个 MOD 要并成一个 job，并把已装入的一起带上」这条判定已经迁到
     * [RepackPlanBuilder]（纯函数，可 JVM 直测）。这里只负责喂输入、记日志，并用
     * [toRepackJob] 做一次显式 adapter —— 计划模型刻意不带 `android.net.Uri`。
     */
    private fun buildRepackJobs(selected: List<ModInfo>): List<RepackJob> {
        if (selected.isEmpty()) return emptyList()

        val byUri = (_modsList.value + selected).associateBy { it.uri.toString() }
        val installed = if (true) {
            // 按**本次涉及的** bundle 取记账：计划不会去动本次没装的包。
            selected.mapNotNull { it.targetHash }.distinct().flatMap { hash ->
                installedModRepository.listByTargetHash(hash)
                    .map { InstalledModRef(it.modUri, hash, it.modName) }
            }
        } else {
            emptyList()
        }

        val availableByUri = byUri.values
            .filter { !it.targetHash.isNullOrBlank() }
            .associate { it.uri.toString() to it.toPlannedMod() }

        val plan = RepackPlanBuilder.build(
            selected = selected.map { it.toPlannedMod() },
            installed = installed,
            availableByUri = availableByUri
        )

        for (dropped in plan.droppedInstalled) {
            // 被丢弃有两种原因，**必须分开说**：`availableByUri` 的口径是
            // 「源文件仍在且解析得出 targetHash」，所以查不到不等于源文件没了。
            // 旧写法一律归因「源文件不在」，重扫后 targetHash 变空的条目会被冤枉 ——
            // 用户照着这条日志去外面找一个好端端躺着的文件。
            val reason = if (byUri.containsKey(dropped.modUri)) {
                "当前解析不出目标 hash（重扫后未解析或有缺陷）"
            } else {
                "源文件不在"
            }
            Log.w(
                "MainViewModel",
                "包 ${dropped.targetHash} 上已装的 ${dropped.modUri} $reason，本次重打包将不含它"
            )
        }

        val pickedPerHash = selected.groupingBy { it.targetHash }.eachCount()
        for (job in plan.jobs) {
            val picked = pickedPerHash[job.targetHash] ?: 0
            if (job.mods.size > picked) {
                Log.d(
                    "MainViewModel",
                    "包 ${job.targetHash} 并入已装 ${job.mods.size - picked} 个，本次选中 $picked 个"
                )
            }
        }

        // 计划只带领域标识：按 uri 反查回 ModInfo（计划模型不带 android.net.Uri）。
        return plan.jobs.map { it.toRepackJob(byUri) }
    }

    /** `ModInfo` → 计划里的领域引用。计划模型刻意不依赖 `android.net.Uri`。 */
    private fun ModInfo.toPlannedMod(): PlannedMod = PlannedMod(
        modUri = uri.toString(),
        name = name,
        targetHash = targetHash.orEmpty(),
        familyKey = resolvedFamilyKey,
        variantGroupKey = variantGroupKey ?: ModVariantUri.extractVariantId(uri)?.let {
            ModVariantUri.baseUriString(uri.toString())
        },
        assetKeys = resolvedTargets.mapNotNull { t ->
            t.resolvedAssetKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        }.toSet()
    )

    fun initiateBatchRepack(context: Context) {
        val allMods = _modsList.value
        startRepackFor(
            context,
            _selectedMods.value.mapNotNull { uri -> allMods.find { it.uri == uri } }
        )
    }

    private fun isInstallableSelection(mod: ModInfo): Boolean =
        !mod.targetHash.isNullOrBlank() && mod.resolutionState == ResolutionState.KNOWN &&
            mod.defect == null && mod.outdatedCurrentHash == null

    private fun buildInstallJobsForSelection(
        mods: List<ModInfo>,
        existingSessionJobs: List<InstallJob> = emptyList(),
    ): List<InstallJob> {
        val valid = mods.filter(::isInstallableSelection)
        val converted = valid.filter { it.kind == ModKind.CONVERTED_BUNDLE }
        if (converted.distinctBy { it.targetHash }.size != converted.size) return emptyList()
        return valid.groupBy { requireNotNull(it.targetHash) }.flatMap { (hash, selected) ->
            val newPcMods = selected.filter { it.kind == ModKind.PC_SOURCE }
            val existingPcMods = existingSessionJobs.filter { it.job.hashedName == hash }
                .flatMap { it.job.modsToInstall }.filter { it.kind == ModKind.PC_SOURCE }
            if (newPcMods.isNotEmpty() || existingPcMods.isNotEmpty()) {
                // Re-selecting a source moves it last, so the most recent choice wins conflicts.
                val newUris = newPcMods.map { it.uri.toString() }.toSet()
                buildRepackJobs(existingPcMods.filterNot { it.uri.toString() in newUris } + newPcMods)
                    .map { InstallJob(it) }
            } else {
                selected.lastOrNull { it.kind == ModKind.CONVERTED_BUNDLE }
                    ?.let { listOf(InstallJob(RepackJob(hash, listOf(it)))) }.orEmpty()
            }
        }
    }

    /**
     * 按给定的一批 mod 启动「转换 + 装入」。
     *
     * 两个入口汇到这里：列表页用它自己的选中集，角色卡片用卡片内的多选。
     * 分组与合并（同一 bundle 的多个 mod 要并成一个 job，并把已装入的一起带上）
     * 只写一遍 —— 这段逻辑错一次就会出「装第二个把第一个顶掉」那类问题。
     */
    fun startRepackFor(context: Context, mods: List<ModInfo>) {
        startRepackFor(context, mods, replaceConvertedTargets = false)
    }

    private fun startRepackFor(context: Context, mods: List<ModInfo>, replaceConvertedTargets: Boolean) {
        val valid = mods.filter(::isInstallableSelection)
        if (valid.isEmpty() || rejectDuplicateConvertedTargets(
                context, valid.filter { it.kind == ModKind.CONVERTED_BUNDLE }
            )) return
        val pickedUris = valid.map { it.uri }.toSet()
        _selectedMods.update { it - pickedUris }

        val updatedTotal = synchronized(repackQueueLock) {
            val session = activeRepackSession?.takeIf { it.phase == RepackQueuePhase.OPEN }
                ?: return@synchronized null
            // Only an explicitly confirmed whole-bundle overwrite may discard queued PC sources.
            val convertedOnlyHashes = valid.groupBy { it.targetHash }.filterValues { selected ->
                selected.all { it.kind == ModKind.CONVERTED_BUNDLE }
            }.keys
            val existing = if (replaceConvertedTargets) {
                _installJobs.value.filterNot { it.job.hashedName in convertedOnlyHashes }
            } else _installJobs.value
            val nextJobs = buildInstallJobsForSelection(
                valid, existing
            )
            for (newJob in nextJobs) {
                val oldJob = _installJobs.value.firstOrNull { it.job.hashedName == newJob.job.hashedName }
                if (oldJob == null) {
                    _installJobs.update { it + newJob }
                    session.pendingQueue.addLast(newJob)
                } else {
                    if (session.pendingQueue.any { it.jobId == oldJob.jobId }) {
                        val pending = session.pendingQueue.map { if (it.jobId == oldJob.jobId) newJob else it }
                        session.pendingQueue.clear()
                        session.pendingQueue.addAll(pending)
                    } else {
                        session.supersededJobIds.add(oldJob.jobId)
                        session.pendingQueue.addLast(newJob)
                    }
                    _installJobs.update { jobs -> jobs.map { if (it.jobId == oldJob.jobId) newJob else it } }
                }
            }
            ensureRepackWorkersLocked(session)
            pushRepackQueueNotificationLocked()
        }
        if (updatedTotal != null) {
            toast(context, "已实时加入后台转换队列（共 ${updatedTotal} 项）")
            return
        }
        if (rejectActiveInstall(context)) return
        val initialJobs = buildInstallJobsForSelection(valid)
        if (initialJobs.isEmpty()) return
        processInstallJobs(context, initialJobs, showModal = false, allowLiveAppend = true)
        toast(context, "已加入后台转换队列（共 ${initialJobs.size} 项），可继续添加")
    }

    private fun showInstallBatch(jobs: List<InstallJob>, showModal: Boolean = false) {
        resetUnfinishedBackups()
        _moveState.value = MoveState.Idle
        batchStartTimeMs = System.currentTimeMillis()
        _installJobs.value = jobs
        _finalInstallResult.value = null
        _showInstallDialog.value = showModal
    }

    // Kept for the platform test of denied foreground starts.
    private fun processInstallJobs(context: Context) = processInstallJobs(context, _installJobs.value)

    private fun processInstallJobs(context: Context, jobs: List<InstallJob>) =
        processInstallJobs(context, jobs, showModal = false, allowLiveAppend = false)

    private fun processInstallJobs(
        context: Context,
        jobs: List<InstallJob>,
        showModal: Boolean = false,
        allowLiveAppend: Boolean = false,
    ) {
        if (jobs.isEmpty()) return
        if (jobs.distinctBy { it.job.hashedName }.size != jobs.size) {
            toast(context, "同一个资源包只可选择一个变体，请取消重复选择后再装入")
            return
        }
        if (!tryAcquireBundleWrite(context)) return
        userCancelledInstallBatch.set(false)
        val session = synchronized(repackQueueLock) {
            val live = if (allowLiveAppend) LiveRepackSession(jobs) else null
            showInstallBatch(jobs, showModal)
            activeRepackSession = live
            _isConversionQueueOpen.value = live != null
            live
        }
        _canCancelInstallBatch.value = true
        val batchJob = installScope.launch(Dispatchers.Main.immediate) {
            val svcCtx = appContext
            var foreground = false
            var installConnectionToken: Any? = null
            try {
                if (!InstallService.start(svcCtx, _installJobs.value.size)) {
                    _canCancelInstallBatch.value = false
                    closeRepackSession(session)
                    failAllJobsForRefusedForegroundService()
                    summarizeResults()
                    return@launch
                }
                foreground = true
                installConnectionToken = ShizukuManager.acquireConnection()
                withContext(Dispatchers.IO) {
                    PythonRuntime.ensureStarted(svcCtx)
                    refreshBundleCleanStates()
                }

                val batchCacheKey = jobs.first().jobId
                val baseFetch = Semaphore(6)
                val pythonRepack = Semaphore(2)
                val nextJob = AtomicInteger()
                coroutineScope {
                    if (session != null) {
                        synchronized(repackQueueLock) {
                            session.workerScope = this
                            closeDrainedRepackQueueLocked(session)
                            ensureRepackWorkersLocked(session)
                        }
                    } else {
                        // Bound the number of downloaded bundles waiting to be repacked.
                        repeat(minOf(jobs.size, 8)) {
                            launch(Dispatchers.IO) {
                                while (isActive) {
                                    val installJob = jobs.getOrNull(nextJob.getAndIncrement()) ?: break
                                    processSingleJob(svcCtx, installJob, batchCacheKey, baseFetch, pythonRepack)
                                }
                            }
                        }
                    }
                }
                // Conversion phase finished; disable cancellation before entering atomic game commit.
                _canCancelInstallBatch.value = false
                summarizeResults()
                // Keep the original FGS alive through SHA calculation and the service commit.
                if (_finalInstallResult.value?.successfulJobs?.let { it > 0 } == true &&
                    ShizukuManager.isAvailable()) {
                    submitMoveToGame()
                }
            } catch (cancelled: CancellationException) {
                _canCancelInstallBatch.value = false
                closeRepackSession(session)
                failUnfinishedJobs("转换已取消", cancelled = true)
                if (userCancelledInstallBatch.get()) {
                    summarizeResults()
                    return@launch
                }
                throw cancelled
            } catch (failure: Exception) {
                _canCancelInstallBatch.value = false
                closeRepackSession(session)
                Log.e("MainViewModel", "转换失败", failure)
                failUnfinishedJobs(failure.message ?: "转换失败")
                summarizeResults()
            } finally {
                _canCancelInstallBatch.value = false
                closeRepackSession(session)
                if (foreground) InstallService.stop(svcCtx)
                installConnectionToken?.let(ShizukuManager::releaseConnection)
                notifyBackgroundRepackResult(svcCtx)
            }
        }
        activeInstallBatchJob = batchJob
        batchJob.invokeOnCompletion {
            // A scope cancelled before launch starts never enters the coroutine's finally.
            _canCancelInstallBatch.value = false
            if (activeInstallBatchJob === batchJob) activeInstallBatchJob = null
            closeRepackSession(session)
            bundleWriteActive.set(false)
        }
    }

    /**
     * 安全终止当前正在进行的转换/下载批次（仅在写入游戏目录前生效，绝不产生半截游戏文件）。
     */
    fun cancelInstallBatch() {
        if (!_canCancelInstallBatch.value) return
        userCancelledInstallBatch.set(true)
        _canCancelInstallBatch.value = false
        closeRepackSession(activeRepackSession)
        failUnfinishedJobs("转换已取消", cancelled = true)
        summarizeResults()
        activeInstallBatchJob?.cancel(CancellationException("转换已取消"))
    }

    private fun ensureRepackWorkersLocked(session: LiveRepackSession) {
        val scope = session.workerScope ?: return
        if (session.phase != RepackQueuePhase.OPEN || !scope.isActive) return
        val runnableCount = session.pendingQueue.count { it.job.hashedName !in session.inFlightBundles }
        repeat(minOf(8 - session.activeWorkers, runnableCount)) {
            session.activeWorkers++
            scope.launch(Dispatchers.IO) {
                var countedWorker = true
                try {
                    while (isActive) {
                        val current = synchronized(repackQueueLock) {
                            val next = session.pendingQueue.firstOrNull {
                                it.job.hashedName !in session.inFlightBundles
                            }
                            if (next != null) {
                                session.pendingQueue.remove(next)
                                session.inFlightBundles.add(next.job.hashedName)
                            } else {
                                session.activeWorkers--
                                countedWorker = false
                                closeDrainedRepackQueueLocked(session)
                            }
                            next
                        } ?: break
                        try {
                            processSingleJob(appContext, current, session.cacheKey, session.baseFetch, session.pythonRepack)
                        } finally {
                            synchronized(repackQueueLock) {
                                session.inFlightBundles.remove(current.job.hashedName)
                                ensureRepackWorkersLocked(session)
                            }
                        }
                    }
                } finally {
                    synchronized(repackQueueLock) {
                        if (countedWorker) session.activeWorkers--
                        closeDrainedRepackQueueLocked(session)
                    }
                }
            }
        }
    }

    private fun closeDrainedRepackQueueLocked(session: LiveRepackSession) {
        if (session.pendingQueue.isEmpty() && session.activeWorkers == 0) {
            // Closing and the last worker retiring must be atomic with every append.
            session.phase = RepackQueuePhase.CLOSING
            _isConversionQueueOpen.value = false
        }
    }

    private fun closeRepackSession(session: LiveRepackSession?) {
        if (session == null) return
        synchronized(repackQueueLock) {
            session.phase = RepackQueuePhase.CLOSING
            session.workerScope = null
            if (activeRepackSession === session) {
                activeRepackSession = null
                _isConversionQueueOpen.value = false
            }
        }
    }

    private fun pushRepackQueueNotificationLocked(): Int {
        val jobs = _installJobs.value
        val done = jobs.count { it.status is JobStatus.Finished || it.status is JobStatus.Failed }
        InstallService.update(appContext, done, jobs.size, "队列已更新 ($done/${jobs.size})")
        return jobs.size
    }

    fun removePendingInstallJob(jobId: String): Boolean = synchronized(repackQueueLock) {
        val session = activeRepackSession ?: return@synchronized false
        val pending = session.pendingQueue.firstOrNull { it.jobId == jobId && it.status is JobStatus.Pending }
            ?: return@synchronized false
        session.pendingQueue.remove(pending)
        _installJobs.update { jobs -> jobs.filterNot { it.jobId == jobId } }
        if (session.workerScope != null) closeDrainedRepackQueueLocked(session)
        pushRepackQueueNotificationLocked()
        true
    }

    private fun notifyBackgroundRepackResult(context: Context) {
        if (_showInstallDialog.value || _showTaskCenter.value) return
        when (val move = _moveState.value) {
            is MoveState.Success -> toast(context, move.message)
            is MoveState.Failed -> toast(context, move.error)
            else -> {
                val result = _finalInstallResult.value ?: return
                if (result.successfulJobs > 0 && !ShizukuManager.isAvailable()) {
                    toast(context, "转换已完成，请点顶栏后台任务完成装入")
                } else if (result.failedJobs > 0) {
                    toast(context, "后台转换结束：有 ${result.failedJobs} 项失败，可在顶栏任务中心查看")
                }
            }
        }
    }

    private fun tryAcquireBundleWrite(context: Context): Boolean {
        if (bundleWriteActive.compareAndSet(false, true)) return true
        toast(context, "当前有装入、还原或备份清理任务正在进行，请稍候")
        return false
    }

    /**
     * 一个转换任务的完整流水：取基底（备份/游戏目录/CDN）→ 解包 mod 文件 →
     * 重打包（或纯还原）→ 应用暂存（无 Shizuku 时同时导出 Download/Shared）。任何一步失败即整任务失败，
     * 临时文件在 finally 里全部清掉。
     *
     * 空 modsToInstall = 纯还原任务（一键卸载走这条），不替换任何资源。
     */
    private suspend fun processSingleJob(
        context: Context,
        installJob: InstallJob,
        cacheKey: String,
        baseFetch: Semaphore,
        pythonRepack: Semaphore,
    ) {
        val jobContext = currentCoroutineContext()
        val hashedName = installJob.job.hashedName
        val trace = "b#${cacheKey.takeLast(5)}|j#${installJob.jobId}|$hashedName"
        val jobStartMs = System.currentTimeMillis()
        val modSummary = installJob.job.modsToInstall.joinToString("|") {
            "${it.name}(var=${it.variantId ?: "-"},dir=${it.isDirectory},dll=${it.hasPcPluginDll})"
        }.ifEmpty { if (installJob.pcExclusive) "PC_EXCLUSIVE" else "RESTORE_ORIGINAL" }
        AppLog.i(
            "ModJob",
            "Job started",
            traceId = trace,
            fields = mapOf(
                "mods" to modSummary,
                "astc" to useAstc.value,
                "quality" to selectedQuality.value,
            ),
        )
        var originalDataCache: File? = null
        var repackedDataCache: File? = null

        try {
            require(JournalMoveFacts.isSafeSegment(hashedName)) { "无效的资源包名称：$hashedName" }
            val singleConverted = installJob.job.modsToInstall.singleOrNull()
                ?.takeIf { !installJob.pcExclusive && it.kind == ModKind.CONVERTED_BUNDLE }
            if (singleConverted != null) {
                val hash = singleConverted.convertedHashDir?.takeIf(JournalMoveFacts::isSafeSegment)
                    ?: throw IOException("缺少有效的 convertedHashDir：$hashedName")
                if (backupOriginals.value) {
                    baseFetch.withPermit {
                        val attempt = backupPristineOriginal(hashedName)
                        if (attempt is BackupAttempt.Failed) reportBackupFailure(hashedName, attempt.reason)
                    }
                }
                val relativePath = "$hashedName/$hash/__data"
                val repacked = File(context.cacheDir, "repacked/$relativePath")
                repackedDataCache = repacked
                repacked.parentFile?.mkdirs()
                jobContext.ensureActive()
                updateJobStatus(installJob.jobId, JobStatus.Installing("正在准备已转换产物..."))
                (openConvertedSource(context, singleConverted)
                    ?: throw IOException("无法读取已转换产物：${singleConverted.name}")).use { input ->
                    repacked.outputStream().use { output -> input.copyTo(output, FILE_COPY_BUFFER_BYTES) }
                }
                if (repacked.length() <= 0L) throw IOException("已转换产物为空：${singleConverted.name}")
                jobContext.ensureActive()
                stageConversionOutput(context, repacked, relativePath)
                updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
                return
            }
            val forRestore = installJob.job.modsToInstall.isEmpty() && !installJob.pcExclusive
            if (!forRestore && !installJob.pcExclusive) {
                val fastHashDir = originalHashDir(hashedName)
                val fastCacheInput = fastHashDir?.let {
                    buildVariantCacheInput(hashedName, it, installJob.job.modsToInstall)
                }
                val fastCachedFile = fastCacheInput?.let { variantArtifactCache.getVerified(it) }
                if (fastHashDir != null && fastCachedFile != null) {
                    if (backupOriginals.value &&
                        !backupRepository.hasVerifiedBackup(hashedName, fastHashDir, forRestore = true)
                    ) {
                        baseFetch.withPermit {
                            val attempt = backupPristineOriginal(hashedName)
                            if (attempt is BackupAttempt.Failed) reportBackupFailure(hashedName, attempt.reason)
                        }
                    }
                    val relativePath = "$hashedName/$fastHashDir/__data"
                    val repacked = File(context.cacheDir, "repacked/$relativePath")
                    repackedDataCache = repacked
                    repacked.parentFile?.mkdirs()
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Installing("⚡ 已命中形态缓存，免重打包秒切中..."))
                    fastCachedFile.inputStream().use { input ->
                        repacked.outputStream().use { output -> input.copyTo(output, FILE_COPY_BUFFER_BYTES) }
                    }
                    if (repacked.length() <= 0L) throw IOException("形态缓存读取为空：$hashedName")
                    jobContext.ensureActive()
                    stageConversionOutput(context, repacked, relativePath)
                    AppLog.i(
                        "ModJob",
                        "Job finished via LRU variant cache",
                        traceId = trace,
                        fields = mapOf(
                            "hashDir" to fastHashDir,
                            "bytes" to repacked.length(),
                            "costMs" to (System.currentTimeMillis() - jobStartMs),
                        ),
                    )
                    updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
                    return
                }
            }
            val (basePath, reusedLocal, reusedBackup) = baseFetch.withPermit {
                val fromBackup = if (forRestore) tryUseBackup(context, hashedName, forRestore = true)
                    else tryUseBackup(context, hashedName)
                val fromLocal = fromBackup ?: tryUseLocalBundle(context, hashedName)
                val path = if (fromLocal != null) {
                    updateJobStatus(installJob.jobId, JobStatus.Downloading("已复用本地原版资源，跳过下载"))
                    fromLocal
                } else {
                    updateJobStatus(installJob.jobId, JobStatus.Downloading("开始下载..."))
                    val (ok, result) = modEngine.downloadBundle(
                        hashedName, selectedQuality.value, context.cacheDir.absolutePath, cacheKey
                    ) { progress ->
                        jobContext.ensureActive()
                        updateJobStatus(installJob.jobId, JobStatus.Downloading(progress))
                    }
                    if (!ok) throw IOException("官方原版基底下载失败：$result")
                    result
                }
                Triple(path, fromLocal != null, fromBackup != null)
            }

            val base = File(basePath)
            originalDataCache = base
            jobContext.ensureActive()
            val hashDir = base.parentFile?.name
            require(JournalMoveFacts.isSafeSegment(hashDir) &&
                base.parentFile?.parentFile?.name == hashedName && base.name == "__data" &&
                base.isFile && base.length() > 0) { "无效的原版资源路径：$basePath" }
            val hash = requireNotNull(hashDir)
            val baseOrigin = when {
                reusedBackup -> "VERIFIED_BACKUP"
                reusedLocal -> "GAME_CLEAN_LOCAL"
                else -> "OFFICIAL_CDN"
            }
            AppLog.i(
                "ModJob",
                "Baseline acquired",
                traceId = trace,
                fields = mapOf("source" to baseOrigin, "hashDir" to hash, "baseBytes" to base.length()),
            )
            // The local copy may live on external storage. Preserve only the bundle layout,
            // not its absolute cache location, in the exported target path.
            val relativePath = "$hashedName/$hash/__data"
            val repacked = File(context.cacheDir, "repacked/$relativePath")
            repackedDataCache = repacked
            repacked.parentFile?.mkdirs()

            if (forRestore) {
                if (reusedLocal) {
                    base.copyTo(repacked, overwrite = true, bufferSize = FILE_COPY_BUFFER_BYTES)
                } else {
                    pythonRepack.withPermit {
                        jobContext.ensureActive()
                        restoreBaseBundle(installJob, base, repacked)
                    }
                }
            }
            // A GAME_DIR backup may be ineligible for repacking but still protects restoration.
            if (backupOriginals.value && !reusedBackup &&
                !backupRepository.hasVerifiedBackup(hashedName, hash, forRestore = true)
            ) {
                val provenance = if (reusedLocal) {
                    provenanceFor(BaselineSource.GAME_DIR, hashedName, hash)
                } else {
                    provenanceFor(BaselineSource.RESTORE_PRODUCT, hashedName, hash, base.length())
                }
                when {
                    reusedLocal -> backupRestoredBundle(hashedName, hash, base, provenance)
                    forRestore -> backupRestoredBundle(hashedName, hash, repacked, provenance)
                    else -> {
                        val clean = File(context.cacheDir, "original_restore_stage/$relativePath")
                        try {
                            pythonRepack.withPermit {
                                jobContext.ensureActive()
                                restoreBaseBundle(installJob, base, clean)
                            }
                            backupRestoredBundle(hashedName, hash, clean, provenance)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Log.w("MainViewModel", "原版备份转换失败：$hashedName", failure)
                            reportBackupFailure(hashedName, "原版备份失败：${failure.message.orEmpty()}")
                        } finally {
                            runCatching { clean.delete() }
                        }
                    }
                }
            }

            if (installJob.pcExclusive) {
                val (ok, message) = pythonRepack.withPermit {
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Installing("正在应用官方 PC 独占资源..."))
                    modEngine.applyPcExclusiveBundle(
                        base.absolutePath,
                        repacked.absolutePath,
                    ) { progress ->
                        jobContext.ensureActive()
                        updateJobStatus(installJob.jobId, JobStatus.Installing(progress))
                    }
                }
                if (!ok) throw Exception("PC 独占资源转换失败: $message")
                if (message == "NOOP") {
                    updateJobStatus(installJob.jobId, JobStatus.Finished(""))
                    return
                }
            } else if (!forRestore) {
                val (ok, message) = pythonRepack.withPermit {
                    jobContext.ensureActive()
                    updateJobStatus(installJob.jobId, JobStatus.Installing("正在解压 Mod 素材..."))
                    val assets = Files.createTempDirectory(context.cacheDir.toPath(), "mod_assets_").toFile()
                    try {
                        val modsToExtract = installJob.job.modsToInstall
                        for ((modIdx, mod) in modsToExtract.withIndex()) {
                            jobContext.ensureActive()
                            val targetDir = if (modsToExtract.size > 1) File(assets, "mod_$modIdx") else assets
                            extractModInto(mod, context, targetDir)
                        }
                        jobContext.ensureActive()
                        updateJobStatus(installJob.jobId, JobStatus.Installing("正在重打包资源..."))
                        val repackStartMs = System.currentTimeMillis()
                        val res = AppLog.withTrace(trace) {
                            modEngine.repackBundle(
                                base.absolutePath, assets.absolutePath,
                                repacked.absolutePath, useAstc.value
                            ) { progress ->
                                jobContext.ensureActive()
                                updateJobStatus(installJob.jobId, JobStatus.Installing(progress))
                            }
                        }
                        AppLog.i(
                            "ModJob",
                            "Python repack returned",
                            traceId = trace,
                            fields = mapOf(
                                "ok" to res.first,
                                "repackMs" to (System.currentTimeMillis() - repackStartMs),
                                "outBytes" to (if (repacked.isFile) repacked.length() else -1L),
                            ),
                        )
                        res
                    } finally {
                        runCatching { assets.deleteRecursively() }
                    }
                }
                if (!ok) throw IOException("重打包失败：$message")
                buildVariantCacheInput(hashedName, hash, installJob.job.modsToInstall)?.let { cacheInput ->
                    if (variantArtifactCache.put(cacheInput, repacked)) {
                        _variantCacheEpoch.update { it + 1 }
                    }
                }
            }

            jobContext.ensureActive()
            stageConversionOutput(context, repacked, relativePath)
            AppLog.i(
                "ModJob",
                "Job staged & completed",
                traceId = trace,
                fields = mapOf(
                    "relativePath" to relativePath,
                    "outBytes" to repacked.length(),
                    "totalMs" to (System.currentTimeMillis() - jobStartMs),
                ),
            )
            updateJobStatus(installJob.jobId, JobStatus.Finished(relativePath))
        } catch (cancelled: CancellationException) {
            AppLog.i("ModJob", "Job cancelled by user", traceId = trace, fields = mapOf("elapsedMs" to (System.currentTimeMillis() - jobStartMs)))
            throw cancelled
        } catch (e: Exception) {
            AppLog.e("ModJob", "转换任务失败：$hashedName", e, traceId = trace, fields = mapOf("elapsedMs" to (System.currentTimeMillis() - jobStartMs)))
            val fullError = e.message?.takeIf { it.isNotBlank() } ?: "发生未知错误"
            val displayError = summarizeJobErrorHeadline(fullError)
            updateJobStatus(installJob.jobId, JobStatus.Failed(displayMessage = displayError, detailedLog = fullError))
        } finally {
            // 逐一清理临时包，单项失败不掩盖其余清理
            originalDataCache?.takeIf { it.exists() }?.let { runCatching { it.delete() } }
            repackedDataCache?.takeIf { it.exists() }?.let { runCatching { it.delete() } }
        }
    }

    private fun summarizeJobErrorHeadline(fullError: String): String {
        val prefix = listOf("重打包失败：", "官方原版基底下载失败：", "PC 独占资源转换失败: ", "官方原版还原失败：")
            .firstOrNull { fullError.startsWith(it) }.orEmpty()
        val reason = fullError.lineSequence().lastOrNull { it.isNotBlank() }?.trim() ?: "发生未知错误"
        val headline = prefix + reason.removePrefix(prefix)
        return if (headline.length > 120) headline.take(119).trimEnd() + "…" else headline
    }

    // ---------------------------------------------------------------- T09：备份来源元数据

    /**
     * 当前档位的 catalog 版本号，仅用于 sidecar 的 `catalogVersion` 追溯字段。
     *
     * **不参与任何判定**，所以拿不到就返回 null。取法是从磁盘缓存文件名反推
     * （`catalog_{画质}_{版本}.json`，见 `catalog_indexer.cache_file_name`）——
     * 这样不必给 `modEngine.getBundleMeta` 加返回值（那会把 T09 的范围
     * 扩到 `service/` 去，超出计划列的文件清单）。
     */
    private fun currentCatalogVersion(quality: String): String? {
        val normalized = if (quality == "SD") "SD" else "HD"
        return BundleNameResolver.catalogFile(appContext.filesDir, normalized)?.name
            ?.removePrefix("catalog_${normalized}_")?.removeSuffix(".json")
    }

    private fun bundleCatalogEntry(bundleName: String): Pair<Long, String>? = synchronized(bundleCleanLock) {
        catalogBundleMeta?.get(bundleName) ?: pcExclusiveCatalogFor(_selectedQuality.value)?.targets
            ?.firstOrNull { it.bundleName == bundleName }
            ?.let { it.sizeBytes to it.bundleHash }
    }

    /** 采集一份备份的来源声明。三个调用点共用，保证 sidecar 字段形状一致。 */
    private fun provenanceFor(
        source: BaselineSource,
        bundleName: String,
        hashDir: String,
        anchoredInputSize: Long? = null,
    ): BackupProvenance = BackupProvenance(
        source = source,
        catalogSize = bundleCatalogEntry(bundleName)?.takeIf { it.second == hashDir }?.first,
        anchoredInputSize = anchoredInputSize,
        catalogVersion = currentCatalogVersion(selectedQuality.value),
        quality = selectedQuality.value,
    )

    private fun normalizeVariantPathKey(path: String): String =
        path.replace('\\', '/').trim().trimStart('/').replace(Regex("/+"), "/")

    private fun variantTargetRelativePath(normalizedEntryPath: String): String {
        val parent = normalizedEntryPath.substringBeforeLast('/', "")
        val leaf = normalizedEntryPath.substringAfterLast('/')
        return if (parent.substringAfterLast('/').equals("textures", ignoreCase = true)) {
            "textures/$leaf"
        } else {
            leaf
        }
    }

    /**
     * 当 `mod.variantEntryPaths` 非空时，计算「源归档归一化路径 -> 输出相对路径」的最终胜出表：
     * 同一输出相对路径若同时出现在 Base 与差分补丁中，保留在 `variantEntryPaths` 里排在最后的那一个（差分覆盖基底），
     * 从而只需单次流式扫描 ZIP 即可精确提取，不受 ZIP 内部物理条目顺序影响。
     */
    private fun buildWinningVariantEntryMap(entryPaths: List<String>): Map<String, String> {
        val winnerByOutRel = LinkedHashMap<String, String>()
        for (raw in entryPaths) {
            val norm = normalizeVariantPathKey(raw)
            if (norm.isEmpty()) continue
            val outRel = variantTargetRelativePath(norm)
            winnerByOutRel[outRel.lowercase(java.util.Locale.ROOT)] = norm
        }
        val out = HashMap<String, String>(winnerByOutRel.size)
        for (norm in entryPaths.map(::normalizeVariantPathKey)) {
            if (norm.isEmpty()) continue
            val outRel = variantTargetRelativePath(norm)
            if (winnerByOutRel[outRel.lowercase(java.util.Locale.ROOT)] == norm) {
                out[norm] = outRel
            }
        }
        return out
    }

    private fun findNestedDocumentFile(root: DocumentFile, normalizedRelPath: String): DocumentFile? {
        var current: DocumentFile = root
        val parts = normalizedRelPath.split('/').filter { it.isNotEmpty() }
        for (part in parts) {
            current = current.listFiles().firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
        }
        return current.takeIf { it.isFile }
    }

    /** 一个 mod 的源文件解到收集目录：目录 mod 整树拷入，zip mod 逐条解压（多形态按所选形态切片精确合成）。 */
    private fun extractModInto(mod: ModInfo, context: Context, dest: File) {
        val rawUri = ModVariantUri.baseUri(mod.uri)
        val winningEntries = if (mod.variantEntryPaths.isNotEmpty()) {
            buildWinningVariantEntryMap(mod.variantEntryPaths)
        } else emptyMap()

        if (mod.isDirectory) {
            val source = DocumentFile.fromTreeUri(context, rawUri)
                ?: throw IOException("无法读取 Mod 目录：${mod.name}")
            if (winningEntries.isEmpty()) {
                copyDirectoryToCache(context, source, dest)
            } else {
                dest.mkdirs()
                for ((normSrc, outRel) in winningEntries) {
                    val fileDoc = findNestedDocumentFile(source, normSrc) ?: continue
                    val outFile = SafeArchivePaths.resolveInside(dest, outRel)
                    outFile.parentFile?.mkdirs()
                    val input = context.contentResolver.openInputStream(fileDoc.uri)
                        ?: throw IOException("无法读取 Mod 文件：$normSrc")
                    input.use { stream -> outFile.outputStream().use { stream.copyTo(it, FILE_COPY_BUFFER_BYTES) } }
                }
            }
        } else {
            val input = context.contentResolver.openInputStream(rawUri)
                ?: throw IOException("无法读取 Mod 文件：${mod.name}")
            ZipInputStream(input).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        if (winningEntries.isNotEmpty()) {
                            val norm = normalizeVariantPathKey(entry.name)
                            val outRel = winningEntries[norm]
                            if (outRel != null) {
                                val outFile = SafeArchivePaths.resolveInside(dest, outRel)
                                outFile.parentFile?.mkdirs()
                                outFile.outputStream().use { fos -> zis.copyTo(fos, FILE_COPY_BUFFER_BYTES) }
                            }
                        } else {
                            val leaf = entry.name.substringAfterLast('/').trim().lowercase()
                            val isNamedModfile = leaf.endsWith(".modfile") && leaf != ".modfile"
                            if (!shouldIgnoreModEntry(entry.name) || isNamedModfile) {
                                val outFile = SafeArchivePaths.resolveInside(dest, entry.name)
                                outFile.parentFile?.mkdirs()
                                outFile.outputStream().use { fos -> zis.copyTo(fos, FILE_COPY_BUFFER_BYTES) }
                            }
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }
        val skinToBake = mod.bakedSpineSkin?.trim()?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
        if (skinToBake != null) {
            dest.mkdirs()
            File(dest, ".bd2_bake_skin.txt").writeText(skinToBake, Charsets.UTF_8)
        }
        if (dest.walkTopDown().none { it.isFile && it.name != ".bd2_bake_skin.txt" }) {
            throw IOException("Mod 未提供可用的文件：${mod.name}")
        }
    }

    /** Convert CDN bytes without applying any mod. This is also the input to a pristine backup. */
    private fun restoreBaseBundle(job: InstallJob, base: File, output: File) {
        output.parentFile?.mkdirs()
        val (ok, message) = modEngine.restoreBundle(base.absolutePath, output.absolutePath) { progress ->
            updateJobStatus(job.jobId, JobStatus.Installing(progress))
        }
        if (!ok || !output.isFile || output.length() <= 0L) throw IOException("官方原版还原失败：$message")
    }

    private fun backupRestoredBundle(
        hashedName: String,
        hashDir: String,
        output: File,
        provenance: BackupProvenance,
    ) {
        if (!backupOriginals.value) {
            Log.d("MainViewModel", "自动备份已关闭，跳过还原产物的备份：$hashedName")
            return
        }
        val saved = backupRepository.saveBackup(hashedName, hashDir, output, provenance, replaceExisting = true)
        // T07：与 processSingleJob 里那处同一条规则 —— 不在提交路径上，
        // 失败不中止还原（产物照样落到 Download/Shared），但要让用户看见。
        val gate = decideBackupGate(
            backupEnabled = true,
            backupSucceeded = saved,
            onCommitPath = false
        )
        if (gate.mustReport) {
            Log.w("MainViewModel", "备份还原产物失败，本次仍继续：$hashedName($hashDir)")
            reportBackupFailure(hashedName, "还原产物的备份失败：还原本身不受影响，但卸载后无法本地秒还原。")
        }
    }

    private fun originalHashDir(bundleName: String): String? =
        (bundleCatalogEntry(bundleName)?.second ?: gameBundleHashes[bundleName])
            ?.takeIf(JournalMoveFacts::isSafeSegment)

    private fun localReuseBaseline(bundleName: String, hashDir: String) =
        if (bundleCleanStates[bundleName] == BundleCleanState.PRISTINE && gameBundleHashes[bundleName] == hashDir) {
            backupRepository.byteAnchoredBaseline(bundleName, hashDir)
        } else null

    private fun canReuseOriginalLocally(
        bundleName: String,
        forRestore: Boolean,
        snapshot: BundleCleanSnapshot = bundleCleanSnapshot(),
    ): Boolean {
        val hashDir = (snapshot.meta?.get(bundleName)?.second ?: snapshot.hashes[bundleName])
            ?.takeIf(JournalMoveFacts::isSafeSegment) ?: return false
        // A live candidate still needs a digest comparison after the copy; do not count
        // a listing-only PRISTINE as a reusable original.
        return backupRepository.hasVerifiedBackup(bundleName, hashDir, forRestore) ||
            (snapshot.states[bundleName] == BundleCleanState.PRISTINE &&
                snapshot.hashes[bundleName] == hashDir &&
                backupRepository.byteAnchoredBaseline(bundleName, hashDir) != null)
    }

    private fun tryUseBackup(context: Context, bundleName: String): String? =
        tryUseBackup(context, bundleName, forRestore = false)

    private fun tryUseBackup(context: Context, bundleName: String, forRestore: Boolean): String? {
        val hashDir = originalHashDir(bundleName) ?: return null
        val baseline = backupRepository.reuseBaseline(bundleName, hashDir, forRestore) ?: return null
        val dest = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(context.cacheDir, bundleName, hashDir)
        var verified = false
        try {
            backupRepository.backupFile(bundleName, hashDir)
                .copyTo(dest, overwrite = true, bufferSize = FILE_COPY_BUFFER_BYTES)
            verified = verifier.classifyBackup(dest, baseline) == Verdict.PRISTINE
            return dest.absolutePath.takeIf { verified }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("MainViewModel", "无法复用原版备份：$bundleName/$hashDir", failure)
            return null
        } finally {
            if (!verified) runCatching { dest.delete() }
        }
    }

    private suspend fun tryUseLocalBundle(context: Context, bundleName: String): String? {
        val hashDir = originalHashDir(bundleName) ?: return null
        val baseline = localReuseBaseline(bundleName, hashDir) ?: return null
        val cache = context.externalCacheDir ?: context.cacheDir
        val dest = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(
            File(cache, "local_original_stage"), bundleName, hashDir
        )
        var verified = false
        try {
            dest.parentFile?.mkdirs()
            if (!ShizukuManager.copyLocalBundleToCache(bundleName, hashDir, dest.absolutePath)) return null
            verified = verifier.classify(dest, baseline) == Verdict.PRISTINE
            return dest.absolutePath.takeIf { verified }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("MainViewModel", "无法复用游戏目录中的原版：$bundleName/$hashDir", failure)
            return null
        } finally {
            if (!verified) runCatching { dest.delete() }
        }
    }

    // ------------------------------------------------ 已转换产物：直接装入（不跑转换）

    /**
     * 把 SAF 的 documentId 还原成 Shizuku（shell UID）能读的真实路径。
     *
     * SAF 权限是系统授予 app 的，没法传递给独立进程的 shell 服务，所以 Shizuku 只认真实路径。
     * 好在用户的产物本来就躺在 /sdcard 下，shell 直接可读 —— 推导成功就能少拷一整趟。
     *
     * 只对 ExternalStorageProvider 的 `primary:` 前缀有把握；SD 卡、Downloads provider 或
     * 第三方文件管理器的 provider 一律返回 null，交给中转路径兜底。
     */
    private fun resolveRealPath(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        val parts = docId.split(':', limit = 2)
        if (parts.size != 2 || parts[0] != "primary") return null
        val rel = parts[1].trim('/')
        return if (rel.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$rel"
    }

    /**
     * 装入一批已转换好的产物。
     *
     * 这类条目本身就是打包完成的 bundle，只需放到游戏 Shared/ 下的正确位置，完全不经过
     * 下载与重打包 —— 所以比 PC mod 快一个数量级。
     */
    /**
     * 把游戏目录里那份原版 bundle 备份下来，供日后卸载时本地还原。
     *
     * 只在干净检测判定 PRISTINE 时才做 —— 已经装着 mod 的那份不是原版，存下来会让
     * 「还原」把 mod 又盖回去。已有备份则跳过，不重复占空间。
     *
     * 用于「直接装入产物」这条路径：它覆盖式写游戏目录，写完原版就找不回来了，
     * 而它既不下载也不重打包，没有别的地方能顺手拿到原版。
     *
     * **T07 的改动：返回值从 `Unit` 变成 [BackupAttempt]。** 旧实现在备份失败时
     * 照样打印「已备份原版」（那是一条虚假记录），异常还被 `printStackTrace()` 吞掉。
     * 现在把结果带回调用方，由 `decideBackupGate` 判定 —— 这条**在提交路径上**，
     * 备份失败即中止本目标的写入（写完原版就没了，没有第二次机会）。
     *
     * 「不需要备份」与「备份成功」都返回 [BackupAttempt.NotNeeded]：
     * 两者对调用方的含义相同（可以继续写入），区分它们只会制造一个没人用的分支。
     */
    private suspend fun backupPristineOriginal(bundleName: String): BackupAttempt {
        if (bundleCleanStates[bundleName] != BundleCleanState.PRISTINE) return BackupAttempt.NotNeeded
        val hashDir = gameBundleHashes[bundleName] ?: return BackupAttempt.NotNeeded
        if (backupRepository.hasVerifiedBackup(bundleName, hashDir, forRestore = true)) return BackupAttempt.NotNeeded

        val cache = appContext.externalCacheDir ?: appContext.cacheDir
        val tmp = com.bd2toolsbox.core.storage.GameBundleLayout.dataFile(File(cache, "backup_stage"), bundleName, hashDir)
        val provenance = provenanceFor(BaselineSource.GAME_DIR, bundleName, hashDir)
        val baseline = backupRepository.byteAnchoredBaseline(bundleName, hashDir)
        return try {
            tmp.parentFile?.mkdirs()
            val ok = ShizukuManager.copyLocalBundleToCache(bundleName, hashDir, tmp.absolutePath)
            val originalMatches = if (baseline == null) tmp.length() == provenance.catalogSize
                else verifier.classify(tmp, baseline) == Verdict.PRISTINE
            if (!ok || !tmp.isFile || tmp.length() <= 0L ||
                !originalMatches) {
                Log.w("MainViewModel", "取原版失败，未备份：$bundleName($hashDir) copied=$ok")
                BackupAttempt.Failed("无法确认游戏目录中的原版内容")
            } else if (backupRepository.saveBackup(
                    bundleName, hashDir, tmp, provenance, replaceExisting = true
                )
            ) {
                // 这条日志只许在备份**真的**成功时打印（旧实现在失败时也打）
                Log.d("MainViewModel", "已备份原版 $bundleName (${tmp.length()} 字节)")
                BackupAttempt.Saved
            } else {
                Log.w("MainViewModel", "写备份失败：$bundleName($hashDir)")
                BackupAttempt.Failed("写入备份文件失败")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // 旧写法在这里 printStackTrace() 吞掉 —— 失败必须传播，不许吞
            Log.e("MainViewModel", "备份原版出错：$bundleName($hashDir)", e)
            BackupAttempt.Failed(e.message ?: "备份原版出错")
        } finally {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }

    /**
     * 原版备份的尝试结果。
     *
     * 三态而不是布尔：[NotNeeded]（备份关着 / 不是原版 / 已经备份过）与 [Saved]
     * 对调用方是同一个含义，但与 [Failed] **不同** —— 用布尔会把「跳过」和
     * 「做了且成功」压成同一个 `true`，那样 `decideBackupGate` 的输入就失真了。
     */
    private sealed class BackupAttempt {
        /** 这次不需要备份（或已经备份过）。 */
        object NotNeeded : BackupAttempt()

        /** 备份已落盘。 */
        object Saved : BackupAttempt()

        /** 备份失败，[reason] 是给用户看的原因。 */
        data class Failed(val reason: String) : BackupAttempt()
    }

    /**
     * 把一次备份失败挂到该任务的状态上，让用户**看得见**（T07）。
     *
     * 用 `JobStatus.Installing` 而不是 `Failed`：失败的是「顺手备份」这一步，
     * 不是这次转换/还原本身 —— 用 `Failed` 会把一个仍在正常进行的任务显示成失败，
     * 而那正是这一整项要消灭的「报虚假状态」的另一面。
     * [AtomicFileWriter] 那一侧同理：宁可多一条可见的警告，也不要一条不可见的丢失。
     *
     * **同时收进批次汇总**（T07 二轮整改，裁定 3 附加）：toast 一闪而过，任务随后被置成
     * [JobStatus.Finished]，用户在结果对话框里看不到这件事 —— 而「卸载时能不能本地还原」
     * 恰恰是他事后才会发现的事。所以除了即时提示，还要在收尾时单列一节。
     *
     * ## toast 必须自己切回主线程（二轮整改时由设备用例抓出来的真缺陷）
     *
     * 这个方法被 `processSingleJob`（跑在 `Dispatchers.IO`）与 `restoreBaseBundle` 调用，
     * 而 `Toast.makeText(...).show()` 在**没调过 `Looper.prepare()` 的线程**上直接抛
     * `NullPointerException: Can't toast on a thread that has not called Looper.prepare()`。
     * 那个异常会被 `processSingleJob` 的 `catch (e: Exception)` 接住 → 该 job 被标成
     * [JobStatus.Failed]，**整个转换连同已下载的基底一起中止**，用户看到的还是一条
     * 与真实原因无关的报错。
     *
     * 这与裁定 1（「非提交路径备份失败只警告、不中止」）**方向相反** —— 也就是说
     * 不修这一处，那条裁定在真机上根本不成立。统一由 [toast] 切回主线程，
     * 并兼容 JVM 测试中不存在 Looper 或 Toast 的情况。
     */
    private fun reportBackupFailure(hashedName: String, message: String) {
        _installJobs.value.filter { it.job.hashedName == hashedName }
            .forEach { updateJobStatus(it.jobId, JobStatus.Installing(message)) }
        // 累加是纯内存操作，留在当前线程 —— 汇总不能因为切线程而被漏掉。
        recordUnfinishedBackup(hashedName, message)
        toast(appContext, message)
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
    private val unfinishedBackups: MutableList<FailedJobInfo> =
        Collections.synchronizedList(mutableListOf())

    /** 记下一条「没做成的备份」。同一个 [hashedName] 只留第一条（原因以首次为准）。 */
    private fun recordUnfinishedBackup(hashedName: String, message: String) {
        synchronized(unfinishedBackups) {
            if (unfinishedBackups.none { it.hashedName == hashedName }) {
                val displayLabel = _installJobs.value.firstOrNull { it.job.hashedName == hashedName }?.readableTitle()
                unfinishedBackups.add(FailedJobInfo(hashedName, message, displayLabel = displayLabel))
            }
        }
    }

    /** 开新批次前清空上一批的备份失败记录。 */
    private fun resetUnfinishedBackups() {
        synchronized(unfinishedBackups) { unfinishedBackups.clear() }
    }

    /** 收尾时取一份快照，交给 [FinalInstallResult]。 */
    private fun unfinishedBackupsSnapshot(): List<FailedJobInfo> =
        synchronized(unfinishedBackups) { unfinishedBackups.toList() }

    /**
     * 「装产物会覆盖同包已装 mod」的预警。
     *
     * 类型本身在 `core.model`（[ConvertedOverwritePlan]）：它只描述业务参数，
     * 存的是产物 uri 字符串而不是 `ModInfo`，所以不依赖 Android 对象。
     */
    private val _convertedOverwritePlan = MutableStateFlow<ConvertedOverwritePlan?>(null)
    val convertedOverwritePlan: StateFlow<ConvertedOverwritePlan?> = _convertedOverwritePlan.asStateFlow()

    fun dismissConvertedOverwritePlan() {
        _convertedOverwritePlan.value = null
    }

    /**
     * 计划里的领域标识（uri 字符串）→ 当前列表里的 [ModInfo]。
     *
     * 这是「迁移完成前仅允许的显式 adapter」：计划模型不带 Android 对象，装入流程要
     * `ModInfo`，就在这一步按 uri 反查。查不到（用户在这期间重扫过、条目已不在）直接丢弃 ——
     * 它本来也装不了了。
     *
     * **这与迁出前不是同一件事**：旧实现把 `List<ModInfo>` 实例捕获在计划里，
     * 确认时直接搬运，**不可能丢**；改成按 uri 反查之后才出现这条丢弃路径。
     * 因此丢了多少要**说出来** —— 本函数只负责反查，报告由
     * [confirmConvertedOverwrite] 统一做（日志 + 可见提示），避免两处各说一套。
     */
    private fun resolveModInfos(modUris: List<String>): List<ModInfo> {
        val byUri = _modsList.value.associateBy { it.uri.toString() }
        return modUris.mapNotNull { byUri[it] }
    }

    /** 用户在预警框里点了「仍要装入」。 */
    fun confirmConvertedOverwrite(context: Context) {
        if (!isConversionQueueOpen.value && rejectActiveInstall(context)) return
        val plan = _convertedOverwritePlan.value ?: return
        _convertedOverwritePlan.value = null
        val targets = resolveModInfos(plan.modUris)
        val lost = plan.modUris.size - targets.size
        if (targets.isEmpty()) {
            // 旧实现不可能走到这里（计划里存的是捕获好的 ModInfo 实例）。现在
            // 「弹窗到确认之间全部条目消失」会让这里空手而归 —— 不点出来就是
            // 「用户点了『仍要装入』，什么都没发生，也没有任何提示」。
            Log.w(
                "MainViewModel",
                "转换预警确认：计划里的 ${plan.modUris.size} 个条目都已不在当前列表，本次装入被跳过"
            )
            toast(context, "这些 mod 已不在当前列表（可能刚重扫过），本次装入已取消")
            return
        }
        if (lost > 0) {
            // 部分丢：还是装，但用户确认的是 N 个、实际装进去的是 N-lost 个，
            // 差额必须当面说，否则他会以为全装上了。
            Log.w(
                "MainViewModel",
                "转换预警确认：${plan.modUris.size} 个条目里有 $lost 个已不在当前列表，本次装入不含它们"
            )
            toast(context, "有 $lost 个 mod 已不在当前列表，本次装入不含它们")
        }
        if (isConversionQueueOpen.value) startRepackFor(context, targets, replaceConvertedTargets = true)
        else doInstallConvertedBundles(context, targets)
    }

    fun installConvertedBundles(context: Context, mods: List<ModInfo>) {
        if (!isConversionQueueOpen.value && rejectActiveInstall(context)) return
        // defect 拦截与 startRepackFor 同款语义：UI 分区后本就选不到异常条目，
        // 这里兜一层，防选中集里混入校验前的旧 uri 直拷进游戏
        // 「待更新」同样拦：它的 hash 目录名落后于当前 catalog，直拷进游戏也是白拷，
        // 先更新（改名）再装。UI 也选不到它们（只读区）。
        val targets = mods.filter(::isInstallableConverted)
        if (targets.isEmpty() || rejectDuplicateConvertedTargets(context, targets)) return

        // 先看会不会覆盖掉同包里已装的别的 mod
        if (true) {
            val selectedUris = targets.map { it.uri.toString() }.toSet()
            val byUri = _modsList.value.associateBy { it.uri.toString() }
            val casualties = LinkedHashMap<String, List<String>>()
            val recoverable = HashSet<String>()
            for (hash in targets.mapNotNull { it.targetHash }.distinct()) {
                val victims = installedModRepository.listByTargetHash(hash)
                    .filterNot { it.modUri in selectedUris || isPcExclusiveModUri(it.modUri) }
                    .associate { it.modUri to it.modName }.toMutableMap()
                if (isConversionQueueOpen.value) {
                    _installJobs.value.filter { it.job.hashedName == hash }
                        .flatMap { it.job.modsToInstall }
                        .filter { it.kind == ModKind.PC_SOURCE && it.uri.toString() !in selectedUris }
                        .forEach { victims[it.uri.toString()] = it.name }
                }
                if (victims.isEmpty()) continue
                casualties[hash] = victims.values.toList()
                // 源文件都还在的话，改走「转换所选」就能靠重打包保住它们
                if (victims.keys.all { byUri.containsKey(it) }) recoverable.add(hash)
            }
            if (casualties.isNotEmpty()) {
                _convertedOverwritePlan.value =
                    ConvertedOverwritePlan(targets.map { it.uri.toString() }, casualties, recoverable)
                return
            }
        }
        if (isConversionQueueOpen.value) startRepackFor(context, targets)
        else doInstallConvertedBundles(context, targets)
    }

    private fun rejectDuplicateConvertedTargets(context: Context, targets: List<ModInfo>): Boolean {
        if (targets.distinctBy { it.targetHash }.size == targets.size) return false
        toast(context, "同一个资源包只可选择一个变体，请取消重复选择后再装入")
        return true
    }

    private fun isInstallableConverted(mod: ModInfo): Boolean =
        mod.kind == ModKind.CONVERTED_BUNDLE && !mod.targetHash.isNullOrBlank() &&
            mod.defect == null && mod.outdatedCurrentHash == null

    private fun doInstallConvertedBundles(context: Context, targets: List<ModInfo>) {
        if (targets.isEmpty() || rejectActiveInstall(context) || rejectDuplicateConvertedTargets(context, targets)) return
        if (!targets.all(::isInstallableConverted)) {
            toast(context, "所选产物已变更或不能装入，请重新选择")
            return
        }
        val jobs = targets.map { InstallJob(RepackJob(requireNotNull(it.targetHash), listOf(it)), producesDownload = false) }
        if (!tryAcquireBundleWrite(context)) return
        showInstallBatch(jobs, showModal = false)
        val targetUris = targets.map { it.uri }.toSet()
        _selectedMods.update { it - targetUris }
        _moveState.value = MoveState.Moving

        installScope.launch(Dispatchers.Main.immediate) {
            var foreground = false
            var connection: Any? = null
            var ok = 0
            var reconcile = 0
            try {
                reconcileBeforeInstall()
                if (!InstallService.start(appContext, jobs.size)) {
                    failAllJobsForRefusedForegroundService()
                    return@launch
                }
                foreground = true
                connection = ShizukuManager.acquireConnection()
                withContext(Dispatchers.IO) {
                    PythonRuntime.ensureStarted(appContext)
                    refreshBundleCleanStates()
                }
                forEachPreparedConverted(jobs) { job, preparation ->
                    val bundleName = job.job.hashedName
                    val result = when (preparation) {
                        is ConvertedInstallPreparation.Failed ->
                            ConvertedSubmitResult(false, preparation.error, preparation.error.message, false)
                        is ConvertedInstallPreparation.Ready -> {
                            if (backupOriginals.value) {
                                val attempt = withContext(Dispatchers.IO) { backupPristineOriginal(bundleName) }
                                if (attempt is BackupAttempt.Failed) {
                                    val message = "已跳过装入（未能备份原版）：${attempt.reason}"
                                    recordUnfinishedBackup(bundleName, message)
                                    updateJobStatus(job.jobId, JobStatus.Failed(message, "$message；目标未改动"))
                                    return@forEachPreparedConverted
                                }
                            }
                            withContext(Dispatchers.IO) { submitOneConverted(preparation.prepared) }
                        }
                    }
                    if (result.completedSuccessfully) {
                        ok++
                        updateJobStatus(job.jobId, JobStatus.Finished(bundleName))
                    } else {
                        if (result.requiresReconciliation) {
                            reconcile++
                            withContext(Dispatchers.IO) { refreshRecoveryStateAfterResolution() }
                            notifyLedgerNotice(result.message)
                        }
                        updateJobStatus(job.jobId, JobStatus.Failed(result.message, result.message))
                    }
                }
                if (ok > 0) {
                    try {
                        withContext(Dispatchers.IO) { refreshBundleCleanStates() }
                        refreshInstallStates()
                        refreshBackupUsage()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w("MainViewModel", "直装已提交，状态刷新失败", failure)
                    }
                }
            } catch (cancelled: CancellationException) {
                failUnfinishedJobs("直装已取消，请先核对装入记录", targetUnchanged = false)
                throw cancelled
            } catch (failure: Exception) {
                Log.e("MainViewModel", "直接装入失败", failure)
                val pending = withContext(Dispatchers.IO) {
                    refreshRecoveryStateAfterResolution()
                    _recoveryVerdict.value
                }
                val message = failure.message ?: "直接装入失败"
                if (pending !is OperationJournalStore.RecoveryVerdict.Consistent) {
                    reconcile++
                    notifyLedgerNotice("$message；请先核对游戏文件和装入记录")
                }
                failUnfinishedJobs(message, targetUnchanged = false)
            } finally {
                val failed = _installJobs.value.mapNotNull { job ->
                    (job.status as? JobStatus.Failed)?.let {
                        FailedJobInfo(job.job.hashedName, it.detailedLog, displayLabel = job.readableTitle())
                    }
                }
                // Publish the move outcome before the dialog can offer a second submission.
                _moveState.value = directInstallOutcome(ok, failed.size, reconcile.coerceAtMost(failed.size))
                _finalInstallResult.value = FinalInstallResult(
                    successfulJobs = ok,
                    failedJobs = failed.size,
                    command = null,
                    elapsedTimeMs = System.currentTimeMillis() - batchStartTimeMs,
                    failedJobDetails = failed,
                    unfinishedBackups = unfinishedBackupsSnapshot(),
                    shizukuAvailable = ShizukuManager.isRunning(),
                    alreadyInGame = true
                )
                if (foreground) InstallService.stop(appContext)
                connection?.let(ShizukuManager::releaseConnection)
                if (!_showInstallDialog.value && !_showTaskCenter.value) {
                    val message = when (val outcome = _moveState.value) {
                        is MoveState.Success -> outcome.message
                        is MoveState.Failed -> outcome.error
                        else -> "后台装入结束：成功 $ok 项，失败 ${failed.size} 项"
                    }
                    toast(appContext, message)
                }
            }
        }.invokeOnCompletion {
            bundleWriteActive.set(false)
        }
    }

    /** Prepare at most one target ahead. The consumer still backs up and commits in request order. */
    private suspend fun forEachPreparedConverted(
        jobs: List<InstallJob>,
        consume: suspend (InstallJob, ConvertedInstallPreparation) -> Unit,
    ) {
        val quality = _selectedQuality.value
        val astc = _useAstc.value
        val owned = Collections.synchronizedList(mutableListOf<PreparedConvertedInstall>())
        try {
            coroutineScope {
                fun stage(job: InstallJob) = async(Dispatchers.IO) {
                    try {
                        val mod = job.job.modsToInstall.single()
                        updateJobStatus(job.jobId, JobStatus.Installing("准备装入 ${mod.name}"))
                        val preparation = prepareOneConverted(mod, job.job.hashedName, quality, astc)
                        if (preparation is ConvertedInstallPreparation.Ready) {
                            val prepared = preparation.prepared
                            // A cancelled await must not strand a receipt returned by an IO worker.
                            owned.add(prepared)
                            currentCoroutineContext().ensureActive()
                            val (valid, message) = modEngine.validateBundle(prepared.dataFile.absolutePath)
                            if (!valid) {
                                closeConvertedStaging(prepared)
                                owned.remove(prepared)
                                return@async Result.success(convertedPreparationFailure("校验未通过，已跳过：$message"))
                            }
                        }
                        Result.success(preparation)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // Surface an unexpected preflight exception at this target's turn,
                        // not while an earlier target is replacing its game files.
                        Result.failure(failure)
                    }
                }

                var next = stage(jobs.first())
                for ((index, job) in jobs.withIndex()) {
                    val current = next
                    if (index < jobs.lastIndex) next = stage(jobs[index + 1])
                    val preparation = current.await().getOrThrow()
                    try {
                        consume(job, preparation)
                    } finally {
                        if (preparation is ConvertedInstallPreparation.Ready) {
                            withContext(NonCancellable + Dispatchers.IO) {
                                closeConvertedStaging(preparation.prepared)
                                owned.remove(preparation.prepared)
                            }
                        }
                    }
                }
            }
        } finally {
            // coroutineScope has joined its workers; only unconsumed staging remains here.
            if (owned.isNotEmpty()) {
                withContext(NonCancellable + Dispatchers.IO) {
                    owned.forEach(::closeConvertedStaging)
                }
            }
        }
    }

    private fun convertedPreparationFailure(message: String) = ConvertedInstallPreparation.Failed(
        OperationError(OperationErrorKind.INVALID_INPUT, message)
    )

    private fun prepareOneConverted(
        mod: ModInfo,
        bundleName: String,
        quality: String,
        astc: Boolean,
    ): ConvertedInstallPreparation {
        val hashDir = mod.convertedHashDir
        if (hashDir.isNullOrBlank()) {
            return convertedPreparationFailure("缺少 convertedHashDir，拒绝覆盖：$bundleName")
        }
        val cache = appContext.externalCacheDir
            ?: return convertedPreparationFailure("没有 externalCacheDir，Shizuku 读不到暂存")
        val stagingRoot = File(cache, "converted_staging_owned")
        val now = System.currentTimeMillis()
        val frozen = listOf(
            LedgerRecord(
                modUri = mod.uri.toString(),
                modName = mod.name,
                familyKey = mod.resolvedFamilyKey ?: bundleName,
                snapshotTargetHash = bundleName,
                quality = quality,
                usedAstc = astc,
                installedAt = now
            )
        )
        return ConvertedInstallStaging(stagingRoot).prepareSingleFileFromStream(bundleName, hashDir, frozen) {
            openConvertedSource(appContext, mod)
        }
    }

    private suspend fun submitOneConverted(prepared: PreparedConvertedInstall): ConvertedSubmitResult {
        val bundleName = prepared.target.bundleName
        val frozen = requireNotNull(prepared.target.recoveryFacts).ledgerUpserts
        return ConvertedInstallSubmitter(installedModRepository).submit(
            operationId = "converted-${java.util.UUID.randomUUID()}",
            target = prepared.target,
            validateBeforeReplace = prepared::verifyUnchanged,
            replaceTarget = replace@{
                markBundleCleanStatesDirty()
                val result = try {
                    ShizukuManager.installConvertedBundle(prepared.sourceDir.absolutePath, bundleName)
                } finally {
                    markBundleCleanStatesDirty()
                }
                if (result.first) prepared.verifyUnchanged()?.let { return@replace false to it.message }
                result
            },
            commitLedger = {
                val write = installedModRepository.recordTargetOverwrites(mapOf(bundleName to frozen))
                reportLedgerWrite(write, "装入记账")
                (write as? LedgerWrite.Failed)?.error
            }
        )
    }

    private fun closeConvertedStaging(prepared: PreparedConvertedInstall) {
        try {
            prepared.close()
        } catch (e: Exception) {
            Log.w("MainViewModel", "关闭 converted 暂存失败：${prepared.target.bundleName}", e)
        }
    }

    private fun openConvertedSource(context: Context, mod: ModInfo): InputStream? {
        val hashDir = requireNotNull(mod.convertedHashDir)
        val readable = resolveRealPath(mod.uri)?.let { real ->
            SafeArchivePaths.resolveInside(File(real), "$hashDir/__data").takeIf { it.isFile && it.canRead() }
        }
        if (readable != null) return readable.inputStream()

        val source = DocumentFileCopySource(context, mod.uri)
        val selected = source.listChildren(source.rootId).singleOrNull { it.isDirectory && it.name == hashDir }
            ?: return null
        val data = source.listChildren(selected.id).singleOrNull { !it.isDirectory && it.name == "__data" }
            ?: return null
        return source.openFile(data.id)
    }

    /** Keep the original tree grant when querying the selected hash directory and `__data`. */
    private class DocumentFileCopySource(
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

    // ------------------------------------------------ mod 目录管理 / 隐藏 / 删除

    /**
     * 换一个 mod 文件夹。
     *
     * 之前只有欢迎页有选目录的入口，而目录一旦持久化就再也回不到欢迎页 —— 等于没法换目录，
     * 也没法从选错的目录里退出来。这里把入口独立出来，随时可用。
     */
    fun clearModSourceDirectory() {
        _modSourceDirs.value.forEach { uri ->
            val modes = if (uri == _wallpaperUri.value) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else SafManager.ACCESS_FLAGS
            releasePersistedPermission(uri, modes)
        }
        _modSourceDirs.value = emptyList()
        persistModSourceDirs()
        _modsList.value = emptyList()
        _selectedMods.value = emptySet()
        _stateFilter.value = null
        // 源目录没了，快照也该没了（否则下次冷启动会显出一批再也扫不到的条目）
        clearModListSnapshot()
    }

    private val _hiddenMods = MutableStateFlow<Set<String>>(emptySet())

    /** 已隐藏的条目数，供工作台显示「恢复已隐藏的项」是否有内容可恢复。 */
    val hiddenCount: StateFlow<Int> = _hiddenMods
        .map { it.size }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 0)

    private fun hiddenFile(): File? =
        appContext?.let { File(it.filesDir, "hidden_mods.json") }

    private fun loadHidden(): Set<String> {
        val f = hiddenFile() ?: return emptySet()
        if (!f.exists()) return emptySet()
        return try {
            val arr = org.json.JSONArray(f.readText())
            buildSet { for (i in 0 until arr.length()) add(arr.optString(i)) }
        } catch (e: Exception) {
            emptySet()
        }
    }

    private fun saveHidden(set: Set<String>) {
        val f = hiddenFile() ?: return
        try {
            f.writeText(org.json.JSONArray(set.toList()).toString())
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** 把一个条目从列表里藏起来。只记一个 uri，不动手机上的文件。 */
    fun hideMod(mod: ModInfo) {
        val next = loadHidden() + mod.uri.toString()
        saveHidden(next)
        _hiddenMods.value = next
        _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
    }

    fun clearHidden() {
        saveHidden(emptySet())
        _hiddenMods.value = emptySet()
        if (modSourceDirs.value.isNotEmpty()) rescanAllModSources()
    }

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
    private val deletingModUris: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * 这个 uri 是不是某个 mod 源文件夹的**根本身**。
     *
     * 源文件夹根级直接摆着 skel/png 时，扫出来的条目就是树根（见 ModRepository.discoverMods），
     * 删它等于把整个源文件夹连同里面别的 mod 一起删掉，所以这种条目到哪都不给删。
     */
    fun isModSourceRoot(uri: Uri): Boolean {
        val rawUri = ModVariantUri.baseUri(uri)
        val tree = SafManager.treeIdentity(rawUri)
        val document = SafManager.documentIdentity(rawUri) ?: tree ?: return false
        return document == tree || containsModSourceRoot(document)
    }

    private fun containsModSourceRoot(document: SafManager.DocumentIdentity): Boolean =
        _modSourceDirs.value.any { tree -> SafManager.treeIdentity(tree)?.let(document::contains) == true }

    /**
     * 从手机上真正删除这个 mod 的源文件。
     *
     * **乐观更新**：SAF 删一个目录要几秒（provider 在递归删子项），原先等删完才动列表，
     * 这几秒里界面毫无反应、看着像没点上。现在确认后立刻把条目摘掉、账本同步销账，
     * 真删在后台跑；失败再把条目放回原位并报错（[restoreDeletedMods]）。
     *
     * 删除前向 provider 复核实际的 documentId，只删除与预期一致的非根文档。
     *
     * 这是整个 app 里唯一会动用户文件的操作，不可恢复，调用方必须先做二次确认。
     * 源文件夹根本身（`_modSourceDirs` 里某个树的根 document）一律不删，见 [isModSourceRoot]。
     */
    fun deleteModFolder(context: Context, mod: ModInfo, onDone: (Boolean, String) -> Unit) {
        // 源文件夹根条目不能删：删它等于把整个源目录（可能还有别的 mod）一起删掉。
        // 界面上有一道同样的守卫（异常区的确认框），但卡片菜单那条入口没有 —— 收在这里，
        // 任何调用方都绕不过去。
        if (isModSourceRoot(mod.uri)) {
            onDone(false, "「${mod.name}」就是 mod 源文件夹本身，删不得；要处理请到文件管理器里操作")
            return
        }
        val key = mod.uri.toString()
        // 同一条正在删（删除期间重扫又把它扫了回来，用户再点一次）→ 不并发删第二遍
        if (!deletingModUris.add(key)) {
            onDone(false, "「${mod.name}」正在删除，请稍候")
            return
        }
        val index = _modsList.value.indexOfFirst { it.uri == mod.uri }
        // —— 乐观：条目立刻消失，不等 SAF ——
        _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
        _selectedMods.value = _selectedMods.value - mod.uri

        viewModelScope.launch {
            var ok = false
            var take: LedgerTake = LedgerTake.Absent
            try {
                // 账本先销账。源文件都没了，这条记录留着只会让状态推导继续把它算成「生效中」，
                // 而重打包时又找不到文件。注意这里只销账，不动游戏里的实际内容 ——
                // 那需要重打包，属于「移除 mod」的动作，不是「删源文件」该做的事。
                // 失败要把它放回去，所以让 removeAndReturn 把记录交回来。
                take = withContext(Dispatchers.IO) { takeLedgerRecord(key) }
                // 销账本身出的事（写失败 / 账本损坏被重建）必须让用户看见 ——
                // 这条路径跑在后台，不处置就等于静默（复核真缺陷 1）。
                withContext(Dispatchers.IO) { reportLedgerWrite(take.write, "删除时销账") }
                ok = withContext(Dispatchers.IO) { deleteModSourceFile(context, mod) }
            } catch (t: Throwable) {
                // 兜底（含协程被取消）：任何意外都要把列表、账本、防重入状态收拾干净，
                // 不能留下一个「条目不在了、文件还在、也没人管」的中间态
                Log.w("MainViewModel", "删除中断: $key", t)
            } finally {
                if (ok) {
                    // 删除期间若用户重扫过，条目会被扫回来 —— 结果落定时再摘一次。
                    // 墓碑留在 deletingModUris 里（见那里的说明），由下一次扫描收尾统一清。
                    _modsList.value = _modsList.value.filterNot { it.uri == mod.uri }
                    val snapshot = captureModListSnapshot(_modsList.value)
                    withContext(NonCancellable + Dispatchers.IO) { saveModListSnapshot(snapshot) }
                    onDone(true, "已从手机删除「${mod.name}」")
                } else {
                    // 失败/中断：墓碑必须摘掉，否则以后每次扫描都会把它挡在外面，
                    // 这个其实还在的 mod 就再也扫不回来了
                    deletingModUris.remove(key)
                    restoreDeletedMods(listOf(mod to index))
                    withContext(NonCancellable + Dispatchers.IO) { putLedgerRecord(take.record) }
                    onDone(false, "删除失败，可能没有该目录的写入权限")
                }
            }
        }
    }

    private val _isDeletingAbnormal = MutableStateFlow(false)

    /** 一键删除异常 mod 是否在进行中：区头按钮据此置灰防重入。 */
    val isDeletingAbnormal: StateFlow<Boolean> = _isDeletingAbnormal.asStateFlow()

    /** 与 [isDeletingAbnormal] 配套的布尔（与 outdatedUpdateBusy 同款）：按钮点击都在主线程上。 */
    private var abnormalDeleteBusy = false

    /**
     * 一键删除异常 mod 的源文件（「异常mod」区头的按钮）。
     *
     * 目标是**当前区里看得见的那几条**（[targets]）：搜索/状态筛选会把区头计数收窄，
     * 按「全部异常」删会和用户看到的数字对不上。
     *
     * 整批一次性从列表消失，而不是逐条消失：逐条的话剩下的会不断往上跳，用户还得盯着
     * 它一条条走完；整批清空后只有一句结果 toast。真删在后台**串行**跑（每个目录都要
     * 几秒，并发反而容易被 provider 限流），失败的条目在结束时放回列表。
     */
    fun deleteAbnormalMods(context: Context, targets: List<ModInfo>) {
        if (abnormalDeleteBusy) return          // 防重入
        abnormalDeleteBusy = true
        _isDeletingAbnormal.value = true

        // 源文件夹根条目不能删（删它等于删整个源目录），指给用户去文件管理器处理
        val (roots, deletable) = targets.partition { isModSourceRoot(it.uri) }
        val pending = deletable.filter { deletingModUris.add(it.uri.toString()) }
        if (pending.isEmpty()) {
            abnormalDeleteBusy = false
            _isDeletingAbnormal.value = false
            toast(
                context,
                if (roots.isNotEmpty()) "这些条目就是 mod 源文件夹本身，请到文件管理器里处理"
                else "当前没有可删除的条目"
            )
            return
        }

        val before = _modsList.value
        val positions = pending.associate { it.uri.toString() to before.indexOfFirst { m -> m.uri == it.uri } }
        val removedUris = pending.map { it.uri }.toSet()
        // —— 乐观：整批立刻消失 ——
        _modsList.value = before.filterNot { it.uri in removedUris }
        _selectedMods.value = _selectedMods.value - removedUris

        viewModelScope.launch(Dispatchers.IO) {
            var removed = 0
            val failed = ArrayList<ModInfo>()
            val deleted = ArrayList<String>()
            var i = 0
            try {
                while (i < pending.size) {
                    val mod = pending[i]
                    val key = mod.uri.toString()
                    val take = takeLedgerRecord(key)
                    // 销账出的事同样要上报（写失败 / 账本损坏被重建）——
                    // 批量删除跑在 IO 上，不处置就是静默（复核真缺陷 1）。
                    reportLedgerWrite(take.write, "批量删除销账")
                    val ok = deleteModSourceFile(context, mod)
                    if (ok) {
                        removed++
                        // 墓碑留着（见 deletingModUris 的说明），下一次扫描收尾统一清
                        deleted += key
                    } else {
                        failed += mod
                        deletingModUris.remove(key)     // 没删成 → 别再挡着以后的重扫
                        putLedgerRecord(take.record)    // 账本同理，原样放回
                    }
                    i++
                }
            } catch (t: Throwable) {
                // 兜底（含协程被取消）：一条出意外不该让整批无声中断、busy 卡死
                Log.w("MainViewModel", "批量删除中断", t)
            } finally {
                // 中断时还没轮到的条目：它们只是被乐观地摘掉了，文件还在 —— 一并算失败放回，
                // 不能让它们就这么从列表里消失
                while (i < pending.size) {
                    deletingModUris.remove(pending[i].uri.toString())
                    failed += pending[i]
                    i++
                }
                // 收尾一律跑在 NonCancellable 上：取消（清后台、VM 销毁）也不能把这些
                // 「防重入」状态留在原地，否则这个界面就再也删不动了
                val snapshot = withContext(NonCancellable + Dispatchers.Main) {
                    abnormalDeleteBusy = false
                    _isDeletingAbnormal.value = false
                    // 删成功的再摘一次：这期间若正好有一次扫描把条目扫了回来（墓碑被清），
                    // 结果落定时仍要保证它们不在列表里
                    if (deleted.isNotEmpty()) {
                        _modsList.value = _modsList.value.filterNot { it.uri.toString() in deleted }
                    }
                    if (failed.isNotEmpty()) {
                        restoreDeletedMods(failed.map { it to (positions[it.uri.toString()] ?: -1) })
                    }
                    val parts = mutableListOf("已删除 $removed 个")
                    if (failed.isNotEmpty()) parts += "失败 ${failed.size} 个"
                    if (roots.isNotEmpty()) parts += "${roots.size} 个是源文件夹，未删"
                    toast(context, parts.joinToString("，"))
                    captureModListSnapshot(_modsList.value)
                }
                // 列表变了，快照跟着刷新，免得下次冷启动又把这些条目显出来
                withContext(NonCancellable + Dispatchers.IO) { saveModListSnapshot(snapshot) }
            }
        }
    }

    /** 真删一个条目的源文件。跑在 IO 上；任何异常都算失败（delete 本身返回 false）。 */
    private fun deleteModSourceFile(context: Context, mod: ModInfo): Boolean {
        val rawUri = ModVariantUri.baseUri(mod.uri)
        val expected = SafManager.documentIdentity(rawUri) ?: return false
        if (isModSourceRoot(rawUri)) return false
        return try {
            val resolver = context.contentResolver
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val actualId = resolver.query(rawUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && cursor.count == 1) cursor.getString(0) else null
            } ?: return false
            val actual = expected.copy(documentId = actualId)
            if (actual != expected || actual == SafManager.treeIdentity(rawUri) || containsModSourceRoot(actual)) {
                return false
            }
            DocumentsContract.deleteDocument(resolver, rawUri)
        } catch (e: Exception) {
            Log.w("MainViewModel", "删除源文件失败: $rawUri", e)
            false
        }
    }

    /**
     * 从账本里销掉一条并把它交回来（删除失败要原样放回）。跑在 IO 上。
     * 读改写是仓库里一次上锁的 [InstalledModRepository.removeAndReturn] —— 分开调
     * load()+remove() 会让并发的另一次写入从中间插进来。
     *
     * **返回结局而不是裸记录**（T08 二轮整改，复核真缺陷 1）：裸 `null` 会把
     * 「本来就没这条」「账本写失败、记录还在」「账本损坏、原件被搬走」三件事混成一个值，
     * 后两种在这条路径上完全静默。现在把 [LedgerTake] 交回调用方，
     * 由它经 [reportLedgerWrite] 处置 —— **与其它写入口同一个处置点**。
     */
    private fun takeLedgerRecord(modUri: String): LedgerTake {
        if (!true) return LedgerTake.Absent
        return try {
            installedModRepository.removeAndReturn(modUri)
        } catch (e: Exception) {
            Log.w("MainViewModel", "销账失败: $modUri", e)
            LedgerTake.Blocked(
                OperationError(
                    kind = OperationErrorKind.UNKNOWN,
                    message = "装入记录销账异常：" + e.message.orEmpty(),
                    detail = e.toString(),
                    target = modUri
                )
            )
        }
    }

    /** 把销掉的账放回去（删除失败时）。跑在 IO 上。 */
    private fun putLedgerRecord(record: InstalledModRecord?) {
        if (record == null || !true) return
        try {
            reportLedgerWrite(installedModRepository.put(record), "账本复原")
        } catch (e: Exception) {
            Log.w("MainViewModel", "账本复原失败: ${record.modUri}", e)
        }
    }

    /**
     * 账本写入结果的**唯一**处置点（T08）。
     *
     * 改动前 `InstalledModRepository` 的写方法返回 `Unit`、失败只 `printStackTrace()` ——
     * 调用方无从知道写失败了，账本可以静默地与游戏目录脱节。现在写方法回传
     * `LedgerWrite`（Written / Repaired / Failed），本函数把它落成**用户能看见的东西**：
     *
     * | 结局 | 处置 |
     * |---|---|
     * | `Written` | 什么都不做（正常路径零噪音） |
     * | `Repaired` | 记日志 + 走 [notifyLedgerNotice] 提示（**不是错误**：账本已可用，只是重建过） |
     * | `Failed` | 记日志 + 提示（账本没写成功，旧账本仍在） |
     *
     * **切主线程**这件事由 [notifyLedgerNotice] 负责 —— 这些调用点大多跑在
     * `Dispatchers.IO` 上，直接 `Toast` 会抛「Can't toast on a thread that has not
     * called Looper.prepare()」，那正是 T07 真缺陷 #3 的形态（见 `T07.md` §8.11）。
     *
     * @param what 这次写的是什么（「装入记账」「账本复原」…），拼进提示文案里让用户知道
     *   是哪一步出的问题。
     */
    private fun reportLedgerWrite(result: LedgerWrite, what: String) {
        when (result) {
            is LedgerWrite.Written -> Unit
            is LedgerWrite.Repaired -> {
                Log.w("MainViewModel", "${what}：账本损坏已重建（原件保留为 ${result.preservedAs}）")
                notifyLedgerNotice("${what}时发现装入记录无法读取，已将原文件保留为 " +
                    "${result.preservedAs}，并重建了一份新记录。游戏里的文件没有动。")
            }
            is LedgerWrite.Failed -> {
                Log.w("MainViewModel", "${what}失败：${result.error.message}")
                notifyLedgerNotice("${what}失败：${result.error.message}")
            }
        }
    }

    /**
     * 把一条需要用户知道的账本事实送到 UI。
     *
     * 复用既有的 [ledgerResetNotice] 通道（`MainActivity` 已有 `LedgerResetDialog` 渲染它），
     * 不新开一条 StateFlow —— 两者都是「账本出了一件你必须知道的事」，
     * 分成两个通道只会让 UI 需要同时看两处。
     *
     * 后台线程调用是**现实情况**：本函数的调用点跑在 `Dispatchers.IO` 上，
     * 而 `MutableStateFlow` 本身线程安全、UI 侧 `collectAsState` 会切回主线程，
     * 所以这里不需要额外的调度 —— 真正需要切线程的是 `Toast`，
     * 而本函数不 `Toast`。
     */
    private fun notifyLedgerNotice(message: String) {
        // 旧的提示还没被用户消掉时不覆盖：先发生的那条更重要（它更接近根因）。
        if (_ledgerResetNotice.value == null) _ledgerResetNotice.value = message
    }

    /**
     * 把乐观删掉的条目放回列表原来的位置（[index] 为 -1 表示放在末尾）。
     *
     * 按 uri 去重：删除失败前若正好有一次扫描结束，那条会被扫回来，别再插一份。
     */
    private fun restoreDeletedMods(entries: List<Pair<ModInfo, Int>>) {
        if (entries.isEmpty()) return
        val current = _modsList.value.toMutableList()
        entries.sortedBy { it.second }.forEach { (mod, index) ->
            if (current.any { it.uri == mod.uri }) return@forEach
            val at = if (index < 0) current.size else index.coerceIn(0, current.size)
            current.add(at, mod)
        }
        _modsList.value = current
    }

    /** 读某个 bundle 当前的自定义名（没设过则为空串）。 */
    fun aliasOf(bundleName: String): String =
        appContext?.let { BundleNameResolver(it).aliasOf(bundleName) } ?: ""

    /** 设置/清除自定义名，并就地刷新列表里该条目的显示。 */
    fun setModAlias(mod: ModInfo, alias: String) {
        val context = appContext ?: return
        val bundleName = mod.targetHash ?: return
        // 全程走 IO：这里每次都是**新建** BundleNameResolver 实例，实例级的
        // 「拉过就不重试」保护跨实例无效 —— 别名没设成时 displayName 会落到
        // catalog 兜底命名路，冷缓存就是一次 60MB 下载 + 数秒解析，放主线程
        // 必定 ANR。
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = BundleNameResolver(context)
            resolver.setAlias(bundleName, alias)
            val shown = resolver.displayName(bundleName)
            withContext(Dispatchers.Main) {
                _modsList.value = _modsList.value.map {
                    if (it.uri == mod.uri) it.copy(name = shown) else it
                }
            }
        }
    }

    /**
     * 全部 job 收尾后的汇总：成功/失败计数、失败明细、总耗时，组装成
     * [FinalInstallResult] 给结果对话框。
     *
     * 转换成功且 Shizuku 在线就直接移进游戏，不等用户点「一键装入游戏」——
     * 那一步没有任何决策，用户点它只是因为程序要求点；转换完走开的人
     * 回来常忘了还有一下要点，mod 明明转好了却没生效。Shizuku 不可用时
     * 保持原样：那种情况确实需要用户处理（启动 Shizuku 或 root 手动拷），
     * 对话框里的引导和命令照给。
     */
    private fun summarizeResults() {
        val jobs = _installJobs.value
        val successful = jobs.filter { it.status is JobStatus.Finished }
        val allFailed = jobs.filter { it.status is JobStatus.Failed }
        val cancelled = allFailed.filter { (it.status as JobStatus.Failed).cancelled }
        val realFailed = allFailed.filterNot { (it.status as JobStatus.Failed).cancelled }

        _finalInstallResult.value = FinalInstallResult(
            successfulJobs = successful.size,
            failedJobs = realFailed.size,
            command = if (successful.isNotEmpty()) MANUAL_INSTALL_COMMAND else null,
            elapsedTimeMs = System.currentTimeMillis() - batchStartTimeMs,
            failedJobDetails = realFailed.map {
                FailedJobInfo(
                    hashedName = it.job.hashedName,
                    error = (it.status as JobStatus.Failed).detailedLog,
                    displayLabel = it.readableTitle()
                )
            },
            cancelledJobs = cancelled.size,
            // 备份失败的单独一节（T07 整改裁定 3 附加）：不改变 success/failed 计数，
            // 只告诉用户「这些 bundle 没做成备份，卸载时要重新下载」。
            unfinishedBackups = unfinishedBackupsSnapshot(),
            shizukuAvailable = ShizukuManager.isRunning()
        )

    }

    /** 前台服务被拒时本批未动任何目标。 */
    private fun failAllJobsForRefusedForegroundService() =
        failUnfinishedJobs(FGS_REFUSED_MESSAGE, notifyService = false)

    private fun failUnfinishedJobs(
        message: String,
        targetUnchanged: Boolean = true,
        notifyService: Boolean = true,
        cancelled: Boolean = false
    ) {
        val detail = if (targetUnchanged) "$message；目标未改动" else message
        _installJobs.value.forEach {
            updateJobStatus(it.jobId, JobStatus.Failed(message, detail, cancelled = cancelled), notifyService)
        }
    }

    private fun updateJobStatus(jobId: String, newStatus: JobStatus, notifyService: Boolean = true) {
        synchronized(repackQueueLock) {
            if (activeRepackSession?.supersededJobIds?.contains(jobId) == true) return
            _installJobs.update { jobs ->
                jobs.map { job ->
                    if (job.jobId == jobId && job.status !is JobStatus.Finished && job.status !is JobStatus.Failed) {
                        job.copy(status = newStatus)
                    } else job
                }
            }
            val jobs = _installJobs.value
            if (notifyService && jobs.any { it.jobId == jobId && it.status === newStatus }) {
                // The service marshals its own Intent; no detached notification coroutine is needed.
                pushInstallNotification(jobs, newStatus)
            }
        }
    }

    /** 通知节流用。下载进度回调一秒来几十次，每次都发 Intent 既没必要也会被系统丢弃。 */
    private var lastInstallNotifyMs = 0L

    /**
     * 把当前进度推给前台服务的通知栏。
     *
     * 这里是所有 job 状态的唯一汇聚点，所以通知也从这里更新 —— 不必在每个环节
     * （下载 / 重打包 / 装入）各插一次。
     */
    private fun pushInstallNotification(jobs: List<InstallJob>, latest: JobStatus) {
        val ctx = appContext ?: return
        val done = jobs.count { it.status is JobStatus.Finished || it.status is JobStatus.Failed }
        val terminal = latest is JobStatus.Finished || latest is JobStatus.Failed
        val now = System.currentTimeMillis()
        // 有 job 收尾时不节流：进度条往前跳一格是用户最想看到的那一帧
        if (!terminal && now - lastInstallNotifyMs < 700L) return
        lastInstallNotifyMs = now

        val text = when (latest) {
            is JobStatus.Downloading -> latest.progressMessage
            is JobStatus.Installing -> latest.progressMessage
            is JobStatus.Finished -> "已完成 $done/${jobs.size}"
            is JobStatus.Failed -> latest.displayMessage
            JobStatus.Pending -> "等待中…"
        }
        InstallService.update(ctx, done, jobs.size, text)
    }

    fun closeInstallDialog() {
        if (bundleWriteActive.get() && _finalInstallResult.value == null &&
            (_moveState.value !is MoveState.Moving || _installJobs.value.any { !it.producesDownload })) return
        _showInstallDialog.value = false
        _installJobs.value = emptyList()
        _finalInstallResult.value = null
        _selectedMods.value = emptySet()
        resetMoveState()
    }

    fun openTaskCenter() { _showTaskCenter.value = true }

    fun closeTaskCenter() { _showTaskCenter.value = false }

    fun hideInstallDialog() { _showInstallDialog.value = false }

    fun clearCompletedInstallHistory() {
        synchronized(repackQueueLock) {
            if (hasActiveInstallTask()) return
            _showInstallDialog.value = false
            _installJobs.value = emptyList()
            _finalInstallResult.value = null
            _selectedMods.value = emptySet()
            resetMoveState()
        }
    }

    fun moveFilesToGame(silent: Boolean = false) {
        installScope.launch(Dispatchers.Main.immediate) {
            if (if (silent) hasActiveInstallTask() else rejectActiveInstall(appContext)) return@launch
            if (!bundleWriteActive.compareAndSet(false, true)) return@launch
            try {
                submitMoveToGame()
            } finally {
                bundleWriteActive.set(false)
            }
        }
    }

    private suspend fun submitMoveToGame() {
        _moveState.value = MoveState.Moving
        // Capture on Main, before the first suspension. Closing the dialog or
        // changing settings must not change either the write set or its ledger.
        val displayedJobs = _installJobs.value
        if (displayedJobs.any { !it.producesDownload }) {
            _moveState.value = MoveState.Failed("这批产物已走直接装入流程，不能再次搬运；如有失败请先核对。")
            return
        }
        val jobs = displayedJobs
            .filter { it.status is JobStatus.Finished && (it.status as JobStatus.Finished).relativePath.isNotBlank() }
            .map {
                it.copy(job = it.job.copy(modsToInstall = it.job.modsToInstall.toList()))
            }
        val quality = _selectedQuality.value
        val astc = _useAstc.value
        val installedAt = System.currentTimeMillis()
        val backupEnabled = _backupOriginals.value
        val selectedBundles = jobs.map { it.job.hashedName }.toSet()
        val failedBackups = unfinishedBackupsSnapshot().filter { it.hashedName in selectedBundles }
        val cache = appContext.externalCacheDir
        if (jobs.isEmpty() && displayedJobs.isNotEmpty() && displayedJobs.none { it.status is JobStatus.Failed }) {
            _moveState.value = MoveState.Success("当前资源已是目标状态，无需覆盖游戏文件")
            return
        }
        if (jobs.isEmpty() || cache == null) {
            _moveState.value = MoveState.Failed("没有可提交的转换产物或无法访问外部暂存目录")
            return
        }
        if (!decideBackupGate(backupEnabled, failedBackups.isEmpty(), onCommitPath = true).allowsWrite) {
            _moveState.value = MoveState.Failed("原版备份未完成，未覆盖游戏文件：" +
                failedBackups.joinToString("、") { it.hashedName })
            return
        }

        val moveConnectionToken = ShizukuManager.acquireConnection()
        var commitRequested = false
        var usingLegacyShared = false
        try {
            reconcileBeforeInstall()
            // T22：**提交执行搬进 InstallService**。以前这里直接调 executor，
            // 协程挂在 viewModelScope 上 —— 用户退出界面时 onCleared 会取消它，
            // 在游戏目录留下半个 __data。现在服务持有自己的 scope，
            // 界面销毁不影响提交；ViewModel 只等结果、做 UI 收尾。
            val request = withContext(Dispatchers.IO) {
                val privateShared = privateConversionSharedDir()
                usingLegacyShared = !jobs.all { File(privateShared, (it.status as JobStatus.Finished).relativePath).isFile }
                val shared = if (usingLegacyShared) {
                    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Shared")
                } else privateShared
                val targets = journalTargetsForJobs(shared, jobs, quality, astc, installedAt)
                if (usingLegacyShared) {
                    // File.isFile can hide an access denial as a missing file.
                    for (target in targets.filter { it.dataBytes == 0L }) {
                        try {
                            Files.size(File(shared, "${target.bundleName}/${target.hashDir}/__data").toPath())
                        } catch (_: NoSuchFileException) {
                            // Keep the usual missing-output error from staging.
                        }
                    }
                }
                val removals = targets.filter { it.recoveryFacts?.clearTargetLedger == true }
                    .map { it.bundleName }.toSet()
                MoveCommitRequest(
                    id = "move-" + java.util.UUID.randomUUID(),
                    sharedPath = shared.absolutePath,
                    stagingPath = File(cache, "move_staging_owned").absolutePath,
                    targets = targets,
                    removals = removals
                )
            }
            commitRequested = true
            markBundleCleanStatesDirty()
            val runResult = try {
                withContext(Dispatchers.IO) { commitHost.execute(request) }
            } finally {
                markBundleCleanStatesDirty()
            }
            if (runResult == null) {
                // 宿主没能开始跑（例如系统拒绝启动前台服务）：不能照常当成功
                _moveState.value = MoveState.Failed("系统拒绝启动前台服务，装入未开始；请保持应用在前台后重试")
                return
            }
            runResult.ledgerNotices.forEach { reportLedgerWrite(it.result, it.action) }
            if (runResult.failure != null || runResult.submission == null) {
                reportMoveExecutionFailure(runResult.failure ?: "提交未返回结果")
                return
            }
            val result = runResult.submission
            if (result.requiresReconciliation) {
                withContext(Dispatchers.IO) { refreshRecoveryStateAfterResolution() }
                notifyLedgerNotice(result.message)
            }
            if (result.filesReplaced) {
                _finalInstallResult.value = _finalInstallResult.value?.copy(command = null)
                (_uninstallState.value as? UninstallState.Finished)?.let {
                    _uninstallState.value = it.copy(command = null)
                }
            }
            if (result.completedSuccessfully) {
                _moveState.value = MoveState.Success(result.message)
            } else {
                _moveState.value = MoveState.Failed(result.message)
            }
            if (result.filesReplaced) {
                try {
                    withContext(Dispatchers.IO) { refreshBundleCleanStates() }
                    refreshInstallStates()
                    refreshBackupUsage()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (refreshFailure: Exception) {
                    // The durable submission result is already known. A metadata
                    // refresh failure is not a failed install or a reason to retry.
                    Log.w("MainViewModel", "装入后状态刷新失败，保留实际提交结果", refreshFailure)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (_moveState.value is MoveState.Moving) {
                val message = if (commitRequested) "装入已取消，请先核对游戏文件和安装记录"
                    else "装入已取消，未改动游戏文件"
                _moveState.value = MoveState.Failed(message)
            }
            throw cancelled
        } catch (failure: Exception) {
            if (commitRequested) {
                reportMoveExecutionFailure(failure.message.orEmpty())
            } else {
                val permissionDenied = usingLegacyShared && generateSequence<Throwable>(failure) { it.cause }.any {
                    val detail = it.message.orEmpty()
                    it is AccessDeniedException || detail.contains("EACCES", ignoreCase = true) ||
                        detail.contains("Permission denied", ignoreCase = true)
                }
                _moveState.value = if (permissionDenied) {
                    MoveState.Failed("读取旧暂存文件被系统拦截（卸载重装残留权限冲突），请重新点击应用/转换即可自动修复")
                } else {
                    MoveState.Failed("装入预检失败，未改动游戏文件：${failure.message.orEmpty()}")
                }
            }
        } finally {
            ShizukuManager.releaseConnection(moveConnectionToken)
        }
    }

    private suspend fun reportMoveExecutionFailure(detail: String) {
        val needsRecovery = withContext(Dispatchers.IO) {
            // The host also reports staging failures here. Only durable evidence warrants recovery.
            refreshRecoveryStateAfterResolution()
            _recoveryVerdict.value !is OperationJournalStore.RecoveryVerdict.Consistent
        }
        val message = if (needsRecovery) "装入未完成，请先核对游戏文件和安装记录：$detail"
            else "装入未完成：$detail"
        _moveState.value = MoveState.Failed(message)
        if (needsRecovery) notifyLedgerNotice(message)
    }

    /** Runs on IO with a frozen Main-thread snapshot, never reads live UI state. */
    private fun journalTargetsForJobs(
        downloadShared: File,
        jobs: List<InstallJob>,
        quality: String,
        astc: Boolean,
        installedAt: Long
    ): List<JournalTarget> = jobs.map { installJob ->
        val hashedName = installJob.job.hashedName
        val relative = (installJob.status as JobStatus.Finished).relativePath
        val upserts = if (installJob.pcExclusive) {
            val modUri = pcExclusiveUriFor(hashedName)
            val label = installJob.pcExclusiveLabel?.takeIf { it.isNotBlank() } ?: "[PC独占] $hashedName"
            listOf(
                LedgerRecord(
                    modUri = modUri,
                    modName = label,
                    familyKey = "$PC_EXCLUSIVE_URI_PREFIX$hashedName",
                    snapshotTargetHash = hashedName,
                    quality = quality,
                    usedAstc = astc,
                    installedAt = installedAt,
                )
            )
        } else {
            installJob.job.modsToInstall.map { mod ->
                LedgerRecord(
                    modUri = mod.uri.toString(),
                    modName = mod.name,
                    familyKey = mod.resolvedFamilyKey ?: hashedName,
                    snapshotTargetHash = hashedName,
                    quality = quality,
                    usedAstc = astc,
                    installedAt = installedAt
                )
            }
        }
        JournalMoveFacts.target(downloadShared, hashedName, relative, upserts.map { it.modUri }, upserts)
    }

    /** 不重新扫描 mod 目录，只按最新的检测结果刷新状态徽章。 */
    private fun refreshInstallStates() {
        _modsList.value = applyInstallState(_modsList.value)
        refreshPcExclusiveActiveCount()
    }

    private fun refreshShizukuReadiness(): Boolean {
        val available = ShizukuManager.isAvailable()
        synchronized(bundleCleanLock) {
            if (_shizukuReady.value != available) markBundleCleanStatesDirty()
            _shizukuReady.value = available
        }
        return available
    }

    private fun reconcileOnShizukuConnect() {
        if (refreshShizukuReadiness() &&
            _recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation
        ) {
            launchAutomaticReconciliation()
        }
    }

    /**
     * 重新检测 Shizuku 是否已启动，并就地更新完成/还原对话框的状态。
     *
     * 用户常见处境：手机重启后 Shizuku 失效（真机每次重启都要重新激活），
     * 但 bundle 索引仍在缓存里，所以转换照样能跑完 —— 只是装不进游戏。
     * 有了这个方法，用户去启动 Shizuku 后回来点一下即可继续装入，
     * 不必重跑一遍耗时的转换。
     *
     * @return 检测后 Shizuku 是否可用，供 UI 层给出即时反馈
     */
    fun recheckShizuku(): Boolean {
        markBundleCleanStatesDirty()
        val available = refreshShizukuReadiness()
        if (!hasActiveInstallTask()) resetMoveState()
        if (available) supplementShizukuInitialization()
        _finalInstallResult.value = _finalInstallResult.value?.copy(shizukuAvailable = available)
        (_uninstallState.value as? UninstallState.Finished)?.let { finished ->
            _uninstallState.value = finished.copy(shizukuAvailable = available)
        }
        return available
    }

    fun resetMoveState() {
        if (!bundleWriteActive.get()) _moveState.value = MoveState.Idle
    }

    fun removeSingleMod(context: Context, mod: ModInfo) {
        if (rejectActiveInstall(context)) return
        val targetHash = mod.targetHash ?: return
        removeModUrisFromBundle(context, targetHash, setOf(mod.uri.toString()))
    }

    fun removeModUrisFromBundle(context: Context, targetHash: String, urisToRemove: Set<String>) {
        if (urisToRemove.isEmpty() || rejectActiveInstall(context)) return
        val remaining = uninstallExecutor.planRemoval(targetHash, urisToRemove) ?: return
        val ordinary = remaining.filterNot { isPcExclusiveModUri(it.modUri) }
        val pcExclusive = remaining.firstOrNull { it.modUri == pcExclusiveUriFor(targetHash) }
        if (ordinary.isEmpty() && pcExclusive == null) {
            initiateUninstall(context, targetHash)
            return
        }
        val byUri = _modsList.value.associateBy { it.uri.toString() }
        val keep = ordinary.mapNotNull { record ->
            byUri[record.modUri]?.takeIf {
                it.kind == ModKind.PC_SOURCE && it.targetHash == targetHash &&
                    it.resolutionState == ResolutionState.KNOWN && it.defect == null && it.outdatedCurrentHash == null
            }
        }
        if (keep.size != ordinary.size) {
            toast(context, "无法读取部分需要保留的 Mod，未修改游戏文件或装入记录")
            return
        }
        // Only the commit for this replacement may remove the old ledger rows.
        val keepPcExclusive = keep.isEmpty() && pcExclusive != null
        processInstallJobs(context, listOf(InstallJob(
            RepackJob(targetHash, keep), pcExclusive = keepPcExclusive,
            pcExclusiveLabel = pcExclusive?.modName?.takeIf { keepPcExclusive }
        )))
    }

    /** Restore one bundle using the same backup and journal path as batch uninstall. */
    fun initiateUninstall(context: Context, hashedName: String) {
        if (rejectActiveInstall(context)) return
        processInstallJobs(context, listOf(InstallJob(RepackJob(hashedName, emptyList()))))
    }

    fun resetUninstallState() {
        _uninstallState.value = UninstallState.Idle
    }

    fun setUnpackInputFile(uri: Uri?) {
        _unpackInputFile.value = uri
    }

    fun initiateUnpack(context: Context) {
        val inputUri = _unpackInputFile.value ?: return
        if (_unpackState.value is UnpackState.Unpacking) return
        _unpackState.value = UnpackState.Unpacking("正在准备解包...")
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val jobContext = currentCoroutineContext()
                    val tempDir = Files.createTempDirectory(context.cacheDir.toPath(), "unpack_").toFile()
                    try {
                        val inputFile = File(tempDir, "input.bundle")
                        val input = context.contentResolver.openInputStream(inputUri)
                            ?: throw IOException("无法读取所选文件")
                        input.use { stream -> inputFile.outputStream().use { stream.copyTo(it) } }
                        val outputDir = File(tempDir, "outputs")
                        if (!outputDir.mkdir()) throw IOException("无法创建解包目录")
                        PythonRuntime.ensureStarted(context)
                        val (ok, message) = modEngine.unpackBundle(inputFile.absolutePath, outputDir.absolutePath) { progress ->
                            jobContext.ensureActive()
                            _unpackState.value = UnpackState.Unpacking(progress)
                            false
                        }
                        if (!ok) throw IOException(message)
                        val files = outputDir.walkTopDown().onFail { _, error -> throw error }.filter { it.isFile }.toList()
                        if (files.isEmpty()) throw IOException("解包未生成任何文件")
                        for (file in files) {
                            jobContext.ensureActive()
                            val relative = file.relativeTo(outputDir).invariantSeparatorsPath
                            if (saveFileToDownloads(context, file, relative, "outputs") == null) {
                                throw IOException("导出失败：$relative")
                            }
                        }
                    } finally {
                        runCatching { tempDir.deleteRecursively() }
                    }
                }
                _unpackState.value = UnpackState.Finished("解包完成，文件已保存到 Download/outputs。")
            } catch (cancelled: CancellationException) {
                _unpackState.value = UnpackState.Idle
                throw cancelled
            } catch (failure: Exception) {
                Log.w("MainViewModel", "解包失败", failure)
                _unpackState.value = UnpackState.Failed(failure.message ?: "解包失败")
            }
        }
    }

    fun resetUnpackState() {
        _unpackState.value = UnpackState.Idle
        _unpackInputFile.value = null
    }

    /**
     * 图集合并入口：把选中的单个 mod 的文件拷到临时目录、跑 python 合并，
     * 然后把合并产物（png/atlas 与 .old 备份）写回 mod 源目录。
     * UI 入口当前未挂（转换时自动合并），保留供高级菜单复用。
     */
    fun initiateMerge(context: Context) {
        if (selectedMods.value.size != 1) return
        val modUri = selectedMods.value.first()
        val modInfo = _modsList.value.find { it.uri == modUri } ?: return

        _showMergeDialog.value = true
        _mergeState.value = MergeState.Merging("Preparing files...")

        viewModelScope.launch {
            val tempDir = File(context.cacheDir, "temp_merge_${System.currentTimeMillis()}")
            try {
                withContext(Dispatchers.IO) {
                    tempDir.apply { if (exists()) deleteRecursively(); mkdirs() }
                    if (modInfo.isDirectory) {
                        DocumentFile.fromTreeUri(context, modInfo.uri)?.let {
                            copyDirectoryToCacheNonRecursive(context, it, tempDir)
                        }
                    } else {
                        extractZipToFlatDir(context, modInfo.uri, tempDir)
                    }
                }

                val (success, message) = withContext(Dispatchers.IO) {
                    modEngine.mergeSpineAssets(tempDir.absolutePath) { progress ->
                        viewModelScope.launch(Dispatchers.Main) {
                            _mergeState.value = MergeState.Merging(progress)
                        }
                    }
                }

                _mergeState.value = if (success) {
                    writeMergeResultBack(context, modInfo, tempDir)
                } else {
                    MergeState.Failed(message)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _mergeState.value = MergeState.Failed(e.message ?: "An unknown error occurred.")
            } finally {
                withContext(Dispatchers.IO) {
                    if (tempDir.exists()) tempDir.deleteRecursively()
                }
            }
        }
    }

    /** zip mod 解到目录（拍平：只取文件名段，忽略目录层级）。 */
    private fun extractZipToFlatDir(context: Context, zipUri: Uri, destDir: File) {
        context.contentResolver.openInputStream(zipUri)?.use { fis ->
            ZipInputStream(fis).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val fileName = entry.name.substringAfterLast('/')
                    if (!entry.isDirectory && !shouldIgnoreModEntry(fileName)) {
                        File(destDir, fileName).outputStream().use { zis.copyTo(it) }
                    }
                    entry = zis.nextEntry
                }
            }
        }
    }

    /** 合并产物写回 mod 源目录：先删旧的 png/atlas，再写入合并后的（含 .old 备份目录）。 */
    private fun writeMergeResultBack(
        context: Context,
        modInfo: ModInfo,
        tempDir: File
    ): MergeState {
        val modDoc = DocumentFile.fromTreeUri(context, modInfo.uri)
        if (modDoc == null || !modDoc.isDirectory) {
            return MergeState.Failed("Failed to access original mod directory.")
        }
        modDoc.listFiles()
            .filter { it.isFile && (it.name?.endsWith(".png") == true || it.name?.endsWith(".atlas") == true) }
            .forEach { it.delete() }

        tempDir.listFiles()?.forEach { file ->
            when {
                file.isFile && (file.name.endsWith(".png") || file.name.endsWith(".atlas")) -> {
                    modDoc.createFile("application/octet-stream", file.name)?.let { doc ->
                        context.contentResolver.openOutputStream(doc.uri)?.use { output ->
                            file.inputStream().use { it.copyTo(output) }
                        }
                    }
                }
                file.isDirectory && file.name == ".old" -> {
                    modDoc.createDirectory(".old")?.let { oldDoc ->
                        copyDirectoryToSaf(context, file, oldDoc)
                    }
                }
            }
        }
        return MergeState.Finished("Successfully merged mod in-place!")
    }

    fun resetMergeState() {
        _mergeState.value = MergeState.Idle
        _showMergeDialog.value = false
    }

    /** SAF 目录的直接子文件拷进 cache 目录（不递归、跳过 .modfile 等噪音）。 */
    private fun copyDirectoryToCacheNonRecursive(context: Context, sourceDir: DocumentFile, destinationDir: File) {
        if (!destinationDir.exists()) destinationDir.mkdirs()
        sourceDir.listFiles().forEach { file ->
            val fileName = file.name ?: return@forEach
            if (!file.isFile || shouldIgnoreModEntry(fileName)) return@forEach
            try {
                context.contentResolver.openInputStream(file.uri)?.use { input ->
                    File(destinationDir, fileName).outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /** 真实目录树整个拷进 SAF 目录（递归；合并产物回 mod 源目录时用）。 */
    private fun copyDirectoryToSaf(context: Context, sourceDir: File, destinationDoc: DocumentFile) {
        sourceDir.listFiles()?.forEach { file ->
            when {
                file.isFile -> {
                    if (shouldIgnoreModEntry(file.name)) return@forEach
                    destinationDoc.createFile("application/octet-stream", file.name)?.let { doc ->
                        context.contentResolver.openOutputStream(doc.uri)?.use { output ->
                            file.inputStream().use { it.copyTo(output) }
                        }
                    }
                }
                file.isDirectory ->
                    destinationDoc.createDirectory(file.name)?.let { dirDoc ->
                        copyDirectoryToSaf(context, file, dirDoc)
                    }
            }
        }
    }



    /**
     * 重扫**全部** mod 源目录并合并成一个列表。
     *
     * 原先是「扫哪个目录就只显示哪个」，签名也带着一个 dirUri。现在目录是一组，
     * 所以这里不再收参数 —— 想扫某个目录就先 [addModSourceDir] 把它加进来。
     *
     * `pendingScan` 那套防抖保留：扫描期间又被触发（加了新目录、下拉刷新）时
     * 不并发跑第二遍，而是记一个标记、当前这轮结束后再扫一次。
     */
    /** 从文件管理器返回时重扫；正在装入、更新或预解包时不插入额外任务。 */
    fun refreshModSourcesOnReturn() {
        if (!initialized || _modSourceDirs.value.isEmpty() || _isUpdatingCharacters.value ||
            _showInstallDialog.value || hasActiveInstallTask() || _isUpdatingOutdated.value ||
            _isDeletingAbnormal.value || prepackProgress.value != null
        ) return
        rescanAllModSources(preserveSelection = true)
    }

    private val clearSelectionForNextScan = java.util.concurrent.atomic.AtomicBoolean(false)

    fun rescanAllModSources(preserveSelection: Boolean = false) {
        if (!preserveSelection) clearSelectionForNextScan.set(true)
        markBundleCleanStatesDirty()
        pendingScan = true
        if (scanJob?.isActive == true) return

        scanJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                if (!pendingScan) break
                pendingScan = false

                val clearSelection = clearSelectionForNextScan.getAndSet(false)
                val sources = _modSourceDirs.value
                val dirs = sources.distinctBy { SafManager.treeIdentity(it) ?: it }
                if (dirs.isEmpty()) break

                withContext(Dispatchers.Main) {
                    _isLoading.value = true
                    _modScanProgress.value = ModScanProgress(0, dirs.size, "准备扫描")
                }

                try {
                    isUpdatingCharacters.first { !it }
                    refreshBundleCleanStates()
                    withContext(Dispatchers.Main) { prewarmPcExclusiveCatalog() }
                    val scanQuality = _selectedQuality.value
                    val catalogHashes = catalogBundleMeta.orEmpty().mapValues { it.value.second }
                    val hidden = loadHidden()
                    val seen = HashSet<Pair<SafManager.DocumentIdentity, String?>>()
                    val seenWithoutId = HashSet<String>()
                    val mods = ArrayList<ModInfo>()
                    for ((dirIndex, dir) in dirs.withIndex()) {
                        withContext(Dispatchers.Main) {
                            _modScanProgress.value = ModScanProgress(
                                doneDirs = dirIndex,
                                totalDirs = dirs.size,
                                stage = "扫描目录 ${dirIndex + 1}/${dirs.size}"
                            )
                        }
                        val found = try {
                            modRepository.scanMods(dir, scanQuality, catalogHashes)
                        } catch (e: ModRepository.IncompleteScanException) {
                            throw e
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // 单个目录出问题（权限被撤、被删）不该让整次扫描失败，
                            // 否则用户会以为所有 mod 都不见了。
                            Log.w("MainViewModel", "扫描目录失败，跳过: $dir", e)
                            emptyList()
                        }
                        for (m in found) {
                            val key = m.uri.toString()
                            if (key in hidden || ModVariantUri.baseUriString(key) in hidden) continue
                            val document = SafManager.documentIdentity(ModVariantUri.baseUri(m.uri))
                            val variantTag = m.variantId ?: ModVariantUri.extractVariantId(m.uri)
                            if (document?.let { seen.add(it to variantTag) } ?: seenWithoutId.add(key)) {
                                mods.add(m)
                            }
                        }
                        withContext(Dispatchers.Main) {
                            _modScanProgress.value = ModScanProgress(
                                doneDirs = dirIndex + 1,
                                totalDirs = dirs.size,
                                stage = "已发现 ${mods.size} 个 mod"
                            )
                        }
                    }
                    // 用户在扫描期间移除/重选目录，旧任务不再覆盖当前列表。
                    if (sources != _modSourceDirs.value || scanQuality != _selectedQuality.value) {
                        pendingScan = true
                        continue
                    }
                    Log.d("MainViewModel", "扫描 ${dirs.size} 个目录，合计 ${mods.size} 个 mod")
                    withContext(Dispatchers.Main) {
                        _modScanProgress.value = ModScanProgress(
                            doneDirs = dirs.size, totalDirs = dirs.size, stage = "校验 mod 状态"
                        )
                    }
                    // 四道检查在扫描链尾全量跑一遍（缓存命中的条目也重判）—— 每次扫描
                    // 即复查：游戏更新/画质切换后 catalog 变了，这遍重新分四类 ——
                    // 判出缺陷的进异常区、hash 目录名落后的进待更新区、看清画质后
                    // 依然有效的摘回正常分组（判定表见 validateMods）。
                    val validated = appContext?.let { validateMods(it, mods) } ?: mods
                    val withState = applyInstallState(validated)
                    // 正在删的条目不要被这轮扫描「复活」：一个目录 SAF 删要几秒，
                    // 这期间的重扫读到的还是删除前的状态，扫回来会让刚消失的行又跳出来
                    // 校验会联网；在主线程提交时再次核对来源，不能把已移除目录扫回来。
                    val published = withContext(Dispatchers.Main) {
                        if (sources != _modSourceDirs.value || scanQuality != _selectedQuality.value) {
                            pendingScan = true
                            return@withContext null
                        }
                        val visible = withState.filterNot { deletingModUris.contains(it.uri.toString()) }
                        _modsList.value = visible
                        if (clearSelection) {
                            _selectedMods.value = emptySet()
                        } else {
                            val selectableUris = visible.filter {
                                it.resolutionState == ResolutionState.KNOWN && it.defect == null &&
                                        it.outdatedCurrentHash == null && !isUnknownCharacter(it.character)
                            }.map { it.uri }.toSet()
                            _selectedMods.value = _selectedMods.value intersect selectableUris
                        }
                        scanSettled = true
                        // 墓碑只挡「本轮扫描」这一个时间窗：结果已经落定，之后还能出现的
                        // 条目就是真的还在（比如删除失败又扫了回来）。不清的话，那些删不掉的
                        // 条目会被永久挡在扫描结果之外，用户再也看不到它们。
                        deletingModUris.clear()
                        captureModListSnapshot(visible)
                    }
                    // 只给实际提交的列表写快照，失效扫描不覆盖快照。
                    if (published != null) saveModListSnapshot(published)
                } catch (e: ModRepository.IncompleteScanException) {
                    Log.w("MainViewModel", "扫描未完成，保留上次列表", e)
                    withContext(Dispatchers.Main) {
                        appContext?.let { toast(it, "扫描未完成：${e.message}") }
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        _isLoading.value = false
                        _modScanProgress.value = null
                    }
                }

                if (!pendingScan) break
            }
        }
    }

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
    private var snapshotStoreDir: File? = null
    private var snapshotStoreInstance: ModSnapshotStore? = null

    /**
     * 快照的磁盘访问点。
     *
     * **必须是「每个 filesDir 一个实例」的缓存，不能是每次现算**：`capture` 分配的
     * `revision` 是 [ModSnapshotStore] 的**实例状态**，`commit` 拿它做闸门。若 `capture`
     * 与 `commit` 落在两个不同的实例上，后者的计数器还是 0，**每一次提交都会被判成过期**、
     * 快照永远写不出去 —— 而且 debug 下完全看不出来（没有异常、只有一条 `Log.i`）。
     *
     * 缓存的是「上一次给的 filesDir → 那个 Store」，不是 `Context`：测试会换 `filesDir`
     * （`ModSnapshotTest` 用 `ContextWrapper`），换了就得换实例，按目录判等正好覆盖这个
     * 场景，同时不会把一个已经作废的 Context 留在这里。
     */
    private fun snapshotStore(): ModSnapshotStore? {
        val filesDir = appContext?.filesDir ?: return null
        if (snapshotStoreDir != filesDir) {
            snapshotStoreInstance = ModSnapshotStore(File(filesDir, ModSnapshotStore.SNAPSHOT_FILENAME))
            snapshotStoreDir = filesDir
        }
        return snapshotStoreInstance
    }

    /** 在列表提交时编号，旧 IO 任务即使较晚完成也不能盖掉较新的结果。 */
    private fun captureModListSnapshot(mods: List<ModInfo>): PendingWrite? =
        snapshotStore()?.capture(
            entries = mods.map(::toSnapshotEntry),
            sourceDirs = _modSourceDirs.value.map { it.toString() }
        )

    /**
     * `ModInfo` → 磁盘条目。
     *
     * 落盘时刻意**不写** `resolvedTargets` / `unresolvedFiles` / `convertedDataUri`
     * —— 它们是转换路径的数据，整个 Kotlin 侧没有消费者，却是体积大头。
     *
     * 改动前靠一个只作用于序列化的 `ExclusionStrategy` 按字段名排除它们。T10 首版把这段
     * 注释写成「那条策略在 release 包里**是坏的**（`FieldAttributes.getName()` 拿到 R8
     * 改名后的名字）」—— **二轮复核用本任务自己的夹具反证了它，这句是错的**：`ModInfo` 有
     * `data.model.**` 的包级 keep（自 0.1 就在），历史 release 的字段名原样未改，那条策略
     * **当年确实在生效**；夹具里这三个键本来就不存在，就是它生效的产物（详见
     * `ModSnapshotStore` 的类注释与 `T10.md` §11.1）。
     *
     * 现在改成 DTO 里根本没有这三个字段，**收益不是「修一个失效的策略」，而是判据不再依赖
     * 反射字段名** —— 与 0.2.16 里 `ModListSnapshot` 字段被改成 `a`/`b`/`c` 是同一类契约
     * 脆弱性（"持久化格式不许依赖会被改的东西"，T09 二轮那条教训的同型）。
     *
     * 代价（读侧）与旧行为**完全相同**：三个字段读回来分别是空表 / 空表 / null，
     * 见 [fromSnapshotEntry]。
     */
    private fun toSnapshotEntry(mod: ModInfo) = SnapshotEntry(
        name = mod.name,
        character = mod.character,
        costume = mod.costume,
        type = mod.type,
        isEnabled = mod.isEnabled,
        uri = mod.uri.toString(),
        targetHashedName = mod.targetHashedName,
        isDirectory = mod.isDirectory,
        resolutionState = mod.resolutionState.name,
        targetHash = mod.targetHash,
        resolvedFamilyKey = mod.resolvedFamilyKey,
        errorReason = mod.errorReason,
        installState = mod.installState.name,
        kind = mod.kind.name,
        convertedHashDir = mod.convertedHashDir,
        convertedDataSize = mod.convertedDataSize,
        defect = mod.defect?.name,
        outdatedCurrentHash = mod.outdatedCurrentHash
    )

    /**
     * 磁盘条目 → `ModInfo`。结构完整性已由 [ModSnapshotStore] 在读侧判过
     * （8 个非空字段逐个相同），这里剩下的只有「字符串 → 枚举」的解析：
     * 枚举名对不上说明文件来自别的 schema，**整条丢掉**（[mapNotNull]），
     * 不猜一个默认值 —— 猜出来的状态会在 UI 上显示成一条像真的假信息。
     */
    private fun fromSnapshotEntry(entry: SnapshotEntry): ModInfo? {
        val uri = entry.uri ?: return null
        val name = entry.name ?: return null
        val character = entry.character ?: return null
        val costume = entry.costume ?: return null
        val type = entry.type ?: return null
        val resolutionState = enumOrNull<ResolutionState>(entry.resolutionState) ?: return null
        val installState = enumOrNull<ModInstallState>(entry.installState) ?: return null
        val kind = enumOrNull<ModKind>(entry.kind) ?: return null
        val parsedDefect = enumOrNull<ModDefect>(entry.defect)
        val parsedUri = Uri.parse(uri)
        val snapVariantId = ModVariantUri.extractVariantId(parsedUri)
        val snapVariantLabel = if (snapVariantId != null && name.contains(" · ")) {
            name.substringAfterLast(" · ").trim().ifEmpty { null }
        } else null
        val snapGroupKey = if (snapVariantId != null) ModVariantUri.baseUriString(uri) else null
        return ModInfo(
            name = name,
            character = character,
            costume = costume,
            type = type,
            isEnabled = entry.isEnabled,
            uri = parsedUri,
            targetHashedName = entry.targetHashedName,
            isDirectory = entry.isDirectory,
            resolutionState = resolutionState,
            targetHash = entry.targetHash,
            resolvedFamilyKey = entry.resolvedFamilyKey,
            // 落盘时被丢掉的三个字段，读回来与旧实现给的值一致：空表 / 空表 / null。
            // 这不是「丢了数据」，而是「本来就没存」（旧实现靠 Gson 的 Unsafe 造实例，
            // 读回来同样是这三个值）。
            resolvedTargets = emptyList(),
            unresolvedFiles = emptyList(),
            errorReason = entry.errorReason,
            installState = installState,
            kind = kind,
            convertedHashDir = entry.convertedHashDir,
            convertedDataSize = entry.convertedDataSize,
            convertedDataUri = null,
            defect = parsedDefect,
            outdatedCurrentHash = entry.outdatedCurrentHash,
            sourceDefect = parsedDefect?.takeIf { it.isSourceContentDefect },
            variantId = snapVariantId,
            variantLabel = snapVariantLabel,
            variantGroupKey = snapGroupKey
        )
    }

    /** 按名字取枚举；不认识的名字（或 null）返回 null。 */
    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } }

    /**
     * 本轮进程里扫描是否已经落定过一次。
     *
     * 快照只许在这次扫描**之前**进场：扫描一旦出过结果，列表就是事实，
     * 迟到的快照不许再把它盖回去 —— 尤其扫出空表（用户把目录清空了）那种情况，
     * 被旧快照覆盖就是「删掉的 mod 又回来了」，而且不会再有下一次扫描来纠正。
     */
    @Volatile
    private var scanSettled = false

    /** 源目录被清空时把快照一并抹掉（**只删快照文件本身**，绝不碰账本/配置）。 */
    private fun clearModListSnapshot() {
        val store = snapshotStore() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (!store.discard()) {
                Log.w("MainViewModel", "快照失效失败（不影响功能）：${store.file.path}")
            }
        }
    }

    /**
     * 落快照。写在 IO 上、失败只记日志：宁可下次启动回到「没有快照」的老路径，
     * 也不能因为一个缓存文件写不进去影响扫描收尾。
     *
     * 原子提交与失败回退都在 [ModSnapshotStore.commit]（走 T07 的 `AtomicFileWriter`）。
     * 调用方**不需要**再判 revision/源目录 —— 那两道闸在 Store 里，且能如实回报
     * 「为什么这次没落盘」（[SnapshotCommit.Skipped]）；改动前这里是静默 `return`，
     * 「这份快照为什么没写进去」在测试里只能靠间接推断。
     */
    private fun saveModListSnapshot(write: PendingWrite?) {
        // null = 这次没有可写的快照（`appContext` 还没挂上，或扫描在提交前就被源目录变化
        // 判废）。与「写了但被闸门拒绝」不是一回事，所以在这里就返回，不进 Store。
        val store = snapshotStore() ?: return
        if (write == null) return
        when (val result = store.commit(write, _modSourceDirs.value.map { it.toString() })) {
            is SnapshotCommit.Written -> Unit
            is SnapshotCommit.Skipped -> Log.i("MainViewModel", "本次不落快照：${result.reason}")
            is SnapshotCommit.Failed ->
                Log.w("MainViewModel", "写入冷启动快照失败（不影响功能）", null)
        }
    }

    /**
     * 冷启动把快照灌进列表。跑在 IO 上，读完才回主线程。
     *
     * installState 用账本重算一遍（[applyInstallState]）：快照里那份是上次扫描时的判断，
     * 账本才是「装过什么」的事实。此刻干净检测还没跑过（bundleCleanStates 还是空的），
     * 算出来的是「账本里有 → 未校验 / 没有 → 未装」——这是诚实的：游戏目录还没看过，
     * 扫描跑完自然会落回生效中/需重新应用那些真实状态。
     *
     * defect/outdated 按快照原样显示（它们依赖 catalog，冷启动时还没有更新的依据）。
     *
     * ## 分态处置（T10）
     *
     * - [SnapshotLoad.Loaded]：按旧口径灌列表（下面那套闸不变）。
     * - [SnapshotLoad.StaleVersion] / [SnapshotLoad.Corrupt]：**显式失效** —— 只删快照
     *   文件本身，重建即可。这是计划第 2 条要的「明确重新加载」，而不是让一份读不回来的
     *   文件永远躺在那里、每次冷启动都空转一次。
     * - [SnapshotLoad.SourceDirsChanged]：**不删**。表是好的，只是属于另一组源目录；
     *   用户可能只是临时切走再切回来，下一次扫描收尾会正常覆盖它。
     * - [SnapshotLoad.Absent] / [SnapshotLoad.IoError]：什么都不做。
     */
    private fun restoreModListSnapshot() {
        viewModelScope.launch {
            val store = snapshotStore()
            val sources = _modSourceDirs.value
            val restored = withContext(Dispatchers.IO) {
                if (store == null) return@withContext emptyList()
                when (val loaded = store.loadAndMigrate(sources.map { it.toString() })) {
                    is SnapshotLoad.Loaded -> {
                        if (loaded.droppedEntries > 0) {
                            // 「表读出来了」与「表读出来了但少了几条」是两件事，必须分开可见。
                            // 旧实现的 mapNotNull 把后者静默吞了。
                            Log.w(
                                "MainViewModel",
                                "快照有 ${loaded.droppedEntries} 条结构不完整，已跳过"
                            )
                        }
                        val hidden = loadHidden()
                        val mods = loaded.entries.mapNotNull(::fromSnapshotEntry)
                        if (mods.isEmpty()) emptyList()
                        else applyInstallState(mods.filterNot { it.uri.toString() in hidden })
                    }
                    is SnapshotLoad.StaleVersion -> {
                        Log.i(
                            "MainViewModel",
                            "快照版本 ${loaded.version} 不是 ${ModSnapshotStore.SCHEMA_VERSION}，丢弃重建"
                        )
                        store.discard()
                        emptyList()
                    }
                    is SnapshotLoad.Corrupt -> {
                        Log.w("MainViewModel", "冷启动快照损坏（${loaded.reason}），丢弃重建", null)
                        store.discard()
                        emptyList()
                    }
                    is SnapshotLoad.SourceDirsChanged -> {
                        Log.i("MainViewModel", "快照属于另一组源目录，本次不用（不删）")
                        emptyList()
                    }
                    is SnapshotLoad.Absent -> emptyList()
                    is SnapshotLoad.IoError -> {
                        Log.w("MainViewModel", "冷启动快照读取失败，按没有快照处理", null)
                        emptyList()
                    }
                }
            }
            // 扫描已经出过结果时不许覆盖：那份才是真的（见 scanSettled）。
            // 没有源目录时也不灌：那种情况下列表本就该是空的（欢迎页 / 授权被撤销），
            // 快照只会显出一批再也扫不到、也点不动的幽灵条目
            if (restored.isNotEmpty() && !scanSettled && _modsList.value.isEmpty() &&
                sources.isNotEmpty() && sources == _modSourceDirs.value
            ) {
                _modsList.value = restored
            }
        }
    }

    // ---------------------------------------------------------------- 干净检测

    private data class BundleCleanVersion(val quality: String, val qualityGeneration: Long, val localGeneration: Long)

    private data class BundleCleanSnapshot(
        val states: Map<String, BundleCleanState>,
        val hashes: Map<String, String>,
        val meta: Map<String, Pair<Long, String>>?,
        val sizes: Map<String, Long> = emptyMap(),
    )

    private data class PcExclusiveCleanCache(
        val version: BundleCleanVersion,
        val targets: List<PcExclusiveTarget>,
        val snapshot: BundleCleanSnapshot,
    )

    private val bundleCleanLock = Any()
    private val bundleCleanScan = Mutex()
    private var bundleQualityGeneration = 0L
    private var bundleCleanGeneration = 0L
    // Only the full snapshot uses this flag; the targeted cache is keyed by local generation.
    private var pcExclusiveCleanStatesDirty = true
    private var cachedPcExclusiveCleanStates: PcExclusiveCleanCache? = null

    private fun bundleCleanVersion() = synchronized(bundleCleanLock) {
        BundleCleanVersion(_selectedQuality.value, bundleQualityGeneration, bundleCleanGeneration)
    }

    private fun markBundleCleanStatesDirty() {
        synchronized(bundleCleanLock) {
            bundleCleanGeneration++
            pcExclusiveCleanStatesDirty = true
        }
    }

    private fun bundleCleanSnapshot() = synchronized(bundleCleanLock) {
        BundleCleanSnapshot(bundleCleanStates, gameBundleHashes, catalogBundleMeta, sizes = gameBundleSizes)
    }

    /** 上次干净检测的结果：bundle 名 -> 干净程度。装 mod 时用它决定基底从哪来。 */
    private var bundleCleanStates: Map<String, BundleCleanState> = emptyMap()

    /** 同一次检测里记下的 bundle 名 -> hash 目录名，避免每个 job 都重新遍历游戏目录。 */
    private var gameBundleHashes: Map<String, String> = emptyMap()
    private var gameBundleSizes: Map<String, Long> = emptyMap()

    /**
     * 上次干净检测失败的原因，null 表示上次检测跑完了（结果可能是空表，那是「确实都干净」）。
     *
     * 有这个字段才能把「都是原版」和「压根没测出来」分开。缺了它，Shizuku 断开或者
     * 连不上 CDN 时，一键卸载会显示「游戏目录里所有资源都是官方原版」—— 用户据此
     * 以为 mod 已经卸干净，实际一个都没动。
     */
    private var cleanScanError: String? = null

    /**
     * 上面那句的技术细节（哪个域名、底层抛的原文），收进对话框的折叠区。
     *
     * 分开是因为这两段的读者不同：主文案要让玩家一眼知道该干什么，
     * 技术原文只在排查时有用 —— 摊在正文里只会把那句「检查网络后重试」淹掉。
     */
    private var cleanScanDetail: String? = null

    /** 当前画质 catalog 的 bundle 元数据（bundle 名 -> (原版大小, 内容哈希)）。
     *  null = 这次没拿到（离线且无缓存），查表类的检查只能跳过。 */
    private var catalogBundleMeta: Map<String, Pair<Long, String>>? = null
    private var catalogBundleMetaQuality: String? = null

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
    private var otherTierBundleMeta: Map<String, Pair<Long, String>>? = null

    /** 元数据是否来自离线降级（磁盘缓存的旧表）：true 时查表判定仍做，但结果
     *  可能基于旧版 catalog，[unverifiedModCount] 照亮「未校验」标识提醒用户。 */
    private var catalogMetaDegraded = false

    /** 因拿不到 catalog 而没做过期检查的 mod 数，>0 时 Mods 顶栏亮「无信号」标识。
     *  离线降级表查出的异常照常显示 —— 但基于降级表的判定可能误报（游戏刚更新、
     *  缓存表还是旧版时会把新 mod 也判过期），所以降级时全部查表条目都计为未验证。 */
    private val _unverifiedModCount = MutableStateFlow(0)
    val unverifiedModCount: StateFlow<Int> = _unverifiedModCount.asStateFlow()

    /** 正在还原的 bundle 名。装入游戏成功后据它清掉对应记账。 */

    /**
     * 刷新干净检测。
     *
     * 把 catalog 的权威值（每个 bundle 的原版字节数 + 内容哈希）与游戏目录的实际值
     * （hash 目录名 + __data 大小）比对。这是客观判定，不依赖 app 自己的记账，因此
     * 也能发现旧版工具或手动装入造成的改动。
     *
     * 重打包产物沿用原版的路径结构，所以目录名对 mod 版和原版是一样的 —— 只有大小
     * 能区分两者，这也是当初给 listBundleDirectory 加 size 字段的原因。
     */
    private suspend fun refreshBundleCleanStates(): Map<String, BundleCleanState> = withContext(Dispatchers.IO) {
        CatalogSeedInstaller.ensureSeeded(appContext)
        bundleCleanScan.withLock {
            var version: BundleCleanVersion
            var snapshot: BundleCleanSnapshot
            do {
                version = bundleCleanVersion()
                val local = ShizukuManager.listGameBundles()

                // 画质自检 + 取元数据：先按当前档位取，对不上时换另一档比对比对。
                // Shizuku 没开也要取 —— 扫描期校验（异常 mod 判定）依赖这张表。
                var metaHint: String? = null
                val progress: (String) -> Unit = { msg ->
                    Log.d("MainViewModel", "bundleMeta: $msg")
                    if (msg.contains("失败")) metaHint = msg
                }
                val meta = if (local != null) {
                    detectQualityAndFetchMeta(appContext, local, version.quality, onProgress = progress) { other ->
                        synchronized(bundleCleanLock) {
                            if (version == bundleCleanVersion()) {
                                setSelectedQuality(other)
                                version = bundleCleanVersion()
                            }
                        }
                    }
                } else {
                    modEngine.getBundleMeta(appContext.filesDir.absolutePath, version.quality, progress)
                }
                val otherMeta = fetchOtherTierMeta(appContext, version.quality, meta)
                snapshot = populateBundleCleanStates(version, local, meta, metaHint, updateOtherTier = true, otherMeta = otherMeta)
            } while (version != bundleCleanVersion())
            snapshot.states
        }
    }

    private suspend fun statPcExclusiveBundles(
        targets: List<PcExclusiveTarget>,
        version: BundleCleanVersion,
        force: Boolean = false,
    ): BundleCleanSnapshot {
        if (!force) synchronized(bundleCleanLock) {
            if (version == bundleCleanVersion()) {
                val cached = cachedPcExclusiveCleanStates
                if (cached?.version == version && cached.targets == targets &&
                    (cached.snapshot.states.isNotEmpty() || !ShizukuManager.isRunning())
                ) {
                    return cached.snapshot
                }
                if (!pcExclusiveCleanStatesDirty && (bundleCleanStates.isNotEmpty() || !ShizukuManager.isRunning()) &&
                    targets.all { catalogBundleMeta?.get(it.bundleName) == (it.sizeBytes to it.bundleHash) }
                ) {
                    return bundleCleanSnapshot()
                }
            }
        }

        // Keep the targeted result separate from the full scan used by install/uninstall.
        val anchors = targets.associate { it.bundleName to (it.sizeBytes to it.bundleHash) }
        val local = try {
            when {
                GameFileAccess.get().isAvailable() -> ShizukuManager.statGameBundles(targets.map { it.bundleName })
                ShizukuManager.isRunning() -> ShizukuManager.listGameBundles()
                else -> null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("MainViewModel", "无法读取 PC 独占资源的本地状态", e)
            null
        }
        val snapshot = BundleCleanSnapshot(
            states = if (local != null) {
                val activeInstalledTargets = installedModRepository.load().values.map { it.snapshotTargetHash }.toSet()
                classifyBundleListings(local, anchors, activeInstalledTargets)
            } else emptyMap(),
            hashes = local?.mapValues { it.value.first }.orEmpty(),
            meta = anchors,
            sizes = local?.mapValues { it.value.second }.orEmpty(),
        )
        currentCoroutineContext().ensureActive()
        synchronized(bundleCleanLock) {
            if (version == bundleCleanVersion()) {
                cachedPcExclusiveCleanStates = PcExclusiveCleanCache(version, targets, snapshot)
            }
        }
        return snapshot
    }

    private suspend fun populateBundleCleanStates(
        version: BundleCleanVersion,
        local: Map<String, Pair<String, Long>>?,
        metaResult: Pair<Map<String, Pair<Long, String>>, Boolean>?,
        metaHint: String?,
        updateOtherTier: Boolean = false,
        otherMeta: Map<String, Pair<Long, String>>? = null,
    ): BundleCleanSnapshot {
        val meta = metaResult?.first
        val degraded = metaResult?.second == true
        if (degraded) {
            Log.i("MainViewModel", "bundle 元数据来自磁盘缓存（离线降级），判定结果可能基于旧版 catalog")
        }

        // 空表和「检测失败」必须分开：拿不到实际值就不做判断，而非假定干净。
        val states = if (local != null && meta != null) {
            val activeInstalledTargets = installedModRepository.load().values.map { it.snapshotTargetHash }.toSet()
            classifyBundleListings(local, meta, activeInstalledTargets)
        } else emptyMap()
        val error = when {
            local == null -> "无法读取游戏目录。请确认 Shizuku 正在运行，然后在设置里点「重新检测 Shizuku」。"
            meta == null -> "无法获取官方资源清单，请检查网络后重试。"
            else -> null
        }
        val snapshot = BundleCleanSnapshot(
            states = states,
            hashes = local?.mapValues { it.value.first }.orEmpty(),
            meta = meta,
            sizes = local?.mapValues { it.value.second }.orEmpty(),
        )
        currentCoroutineContext().ensureActive()
        synchronized(bundleCleanLock) {
            if (version != bundleCleanVersion()) return snapshot
            if (updateOtherTier || catalogBundleMetaQuality != version.quality || catalogBundleMeta !== meta) {
                otherTierBundleMeta = otherMeta
            }
            catalogBundleMeta = meta
            catalogBundleMetaQuality = version.quality
            catalogMetaDegraded = degraded
            bundleCleanStates = states
            gameBundleHashes = snapshot.hashes
            gameBundleSizes = snapshot.sizes
            cleanScanError = error
            cleanScanDetail = if (local != null && meta == null) {
                "判断哪些资源被改过，要先从官方 CDN（cdn.bd2.pmang.cloud）" +
                    "取到一份资源清单（catalog），这一步没成功。" + (metaHint?.let { "\n\n$it" } ?: "")
            } else null
            // An unavailable game directory can settle to ledger-only while Shizuku is offline.
            pcExclusiveCleanStatesDirty = local != null && meta == null
            if (local != null && meta != null) cachedPcExclusiveCleanStates = null
        }
        return snapshot
    }

    private fun classifyBundleListings(
        local: Map<String, Pair<String, Long>>,
        meta: Map<String, Pair<Long, String>>,
        activeInstalledTargets: Set<String> = emptySet(),
    ): Map<String, BundleCleanState> {
        val states = HashMap<String, BundleCleanState>(meta.size)
        for ((name, expected) in meta) {
            val (expectedSize, expectedHash) = expected
            val actual = local[name]
            if (actual == null) {
                states[name] = BundleCleanState.ABSENT
                continue
            }
            // T09：判定收进 PristineVerifier.classifyListing —— 纯函数、可单测。
            //
            // 它**不再**拿「游戏目录里那份的大小 == 我们自己备份的大小」当原版判据
            // （旧实现在这里有一分支正是如此）。那条判据是循环自证：备份是我们自己
            // 存下来的，来源无从查证。现在备份要能当基准，必须带 sidecar 且其来源
            // 属于 BYTE_ANCHORED（从官方 CDN 下载、或由它确定性派生）——
            // 旧备份没有 sidecar，一律落 UNKNOWN，不会被当成原版。
            //
            // 注意这一层**只看得到 (目录名, 尺寸)** —— 游戏目录的字节这个 app 读不到
            // （在别的应用的 data 下，要 Shizuku 才读得了），所以扫描层能做到的上限
            // 就是「锚点一致」级。真正的字节级判定在使用点（tryUseLocalBundle /
            // tryUseBackup），那里读得到字节，走的是 classify() 的摘要比对。
            val catalogAnchor = CatalogAnchor(expectedHashDir = expectedHash, size = expectedSize)
            val hashDir = actual.first
            // A modded bundle can be the same size as a recompressed restore product.
            val backupBaseline = if (name in activeInstalledTargets) null
                else backupRepository.byteAnchoredBaseline(name, hashDir)
            states[name] = verifier.classifyListing(
                hashDir = hashDir,
                size = actual.second,
                catalog = catalogAnchor,
                backup = backupBaseline,
            ).toBundleCleanState()
        }
        Log.d("MainViewModel", "干净检测: ${states.size} 个 bundle，" +
                "其中被修改 ${states.count { it.value == BundleCleanState.MODIFIED }} 个")
        return states
    }

    /**
     * `PristineVerifier` 的 [Verdict] → UI 用的 [BundleCleanState]。
     *
     * 两个枚举**逐字对齐**（见 `PristineVerifier.kt` 的 Verdict 注释），所以这里是
     * 一次没做任何转换的直接映射 —— 保留成显式函数而不是 `valueOf`，是为了让
     * 「将来某一边加了取值」在编译期就红，而不是运行期抛。
     */
    private fun Verdict.toBundleCleanState(): BundleCleanState = when (this) {
        Verdict.PRISTINE -> BundleCleanState.PRISTINE
        Verdict.MODIFIED -> BundleCleanState.MODIFIED
        Verdict.VERSION_MISMATCH -> BundleCleanState.VERSION_MISMATCH
        Verdict.ABSENT -> BundleCleanState.ABSENT
        Verdict.UNKNOWN -> BundleCleanState.UNKNOWN
    }

    /**
     * 按游戏目录里实际存在的内容哈希推断资源档位，返回该用的 bundle 元数据。
     *
     * 游戏 Shared/<bundle>/<hash>/ 的 hash 来自游戏自己下载时用的那份 catalog
     * （HD / SD 各一份）。优先比对两档哈希不同的资源：先比原版大小和哈希均匹配
     * 的数量，再比仅哈希匹配的数量。推断出与设置不同的档位就顺手切换，避免
     * 干净检测和原版下载使用错误的资源清单。
     *
     * 游戏比 catalog 旧（更新后没进过游戏）时两档都对不上，保持现状 ——
     * 那种情况有「游戏资源需要更新」的提醒兜底。另一档的 catalog 只在真的
     * 需要判别时才下载（约 60MB，之后磁盘缓存复用）。
     */
    private suspend fun detectQualityAndFetchMeta(
        context: Context,
        local: Map<String, Pair<String, Long>>,
        selected: String,
        onProgress: (String) -> Unit,
        onQualityDetected: (String) -> Unit,
    ): Pair<Map<String, Pair<Long, String>>, Boolean>? {
        val selectedResult = modEngine.getBundleMeta(context.filesDir.absolutePath, selected, onProgress)
            ?: return null
        if (local.isEmpty()) return selectedResult
        val selectedMeta = selectedResult.first
        val commonWithSelected = local.keys intersect selectedMeta.keys
        if (commonWithSelected.isNotEmpty() &&
            commonWithSelected.all { name -> local[name]?.first == selectedMeta[name]?.second }
        ) {
            return selectedResult
        }

        val other = if (selected == "HD") "SD" else "HD"
        val otherResult = runCatching { modEngine.getBundleMeta(context.filesDir.absolutePath, other) { } }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull() ?: return selectedResult
        if (selectedResult.second || otherResult.second) return selectedResult

        val otherMeta = otherResult.first
        val discriminating = local.keys.filter { name ->
            val s = selectedMeta[name]
            val o = otherMeta[name]
            s != null && o != null && s.second != o.second
        }
        val pool = discriminating.ifEmpty { local.keys.filter { it in selectedMeta || it in otherMeta } }
        fun pristineCount(meta: Map<String, Pair<Long, String>>) = pool.count { name ->
            val expected = meta[name]
            val actual = local[name]
            expected != null && actual != null && actual.first == expected.second && actual.second == expected.first
        }
        fun hashCount(meta: Map<String, Pair<Long, String>>) = pool.count { name ->
            val expected = meta[name]
            expected != null && local[name]?.first == expected.second
        }
        val selectedPristine = pristineCount(selectedMeta)
        val otherPristine = pristineCount(otherMeta)
        if (otherPristine > selectedPristine ||
            (otherPristine == selectedPristine && hashCount(otherMeta) > hashCount(selectedMeta))
        ) {
            Log.i("MainViewModel", "画质自检：游戏资源是 $other（原设置 $selected），已自动切换")
            onQualityDetected(other)
            return otherResult
        }
        return selectedResult
    }

    /**
     * 取另一档画质（HD ↔ SD）的 bundle 元数据，只用于分辨「版本轮换」与「画质错配」。
     *
     * 只在当前档拿到**新鲜**表时才取：当前档是降级表（离线磁盘缓存）或压根没取到时，
     * 判断依据本身就不可信，没必要再花一次请求；另一档同样要求非降级 —— 两张旧表
     * 互相印证出的还是旧结论，反而可能把版本轮换的产物误判成画质错配。
     *
     * 取不到（离线 / 请求失败 / 只有降级缓存）就返回 null，由 validateMods 走保守分支：
     * hash 不符的一律按 STALE 拦住，不让「改到当前档哈希」发生在看不清画质的时候。
     * 不重试、不抛 —— 扫描链不能因为它挂掉。
     *
     * **阻塞调用（会走 python 取表），调用方必须已经在 IO 线程上。**
     */
    private fun fetchOtherTierMeta(
        context: Context,
        quality: String,
        currentResult: Pair<Map<String, Pair<Long, String>>, Boolean>?
    ): Map<String, Pair<Long, String>>? {
        if (currentResult == null || currentResult.second) return null
        val other = if (quality == "HD") "SD" else "HD"
        return try {
            val result = modEngine.getBundleMeta(context.filesDir.absolutePath, other) { }
            if (result == null || result.second) {
                Log.i("MainViewModel",
                    "另一档（$other）catalog 本次不可用：hash 不符的产物分不出画质错配，一律保守拦住")
                null
            } else {
                result.first
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "取另一档（$other）catalog 失败", e)
            null
        }
    }

    /**
     * 对整份 mod 列表跑四道检查（截断名 / 文件头 / catalog 查表 / 结构非法），
     * 给确定无效的条目标上 [ModDefect]。
     *
     * 每次扫描都全量重算，缓存命中的条目也不例外 —— 游戏更新、画质切换后 catalog
     * 变了，这一遍就是「复查」：判出缺陷的进异常区，切回有效画质/版本的自动回正常区。
     * 顺带把「角色表刷新失败、游戏却已更新」时缓存里存活的过期 targetHash 也
     * 查了出来 —— 以前这种要拖到转换下载那一步才报错。
     *
     * **「hash 对不上」分三种，别混在一起**（实测：游戏更新后所有 bundle 的内容哈希
     * 都轮换，但 hex 目录名与内容逐字节不变；而同代 HD/SD 两档有 1412 个 hex 同名
     * 不同哈希）：
     *  · hex 名还在当前档、内层 hash 只是落后于版本 → 填
     *    [ModInfo.outdatedCurrentHash]，**不算缺陷**，进「待更新」区，改名即治愈；
     *  · hash 目录名对得上**另一档**画质 → [ModDefect.QUALITY_MISMATCH]，进异常区
     *    （改了等于把另一档画质的内容装进本档，游戏照读不误）；
     *  · hex 名压根不在 catalog（非标打包 / 已下架）→ STALE，真死，留在异常区。
     *
     * 判定优先级：当前档命中（正常）→ 降级表（只报不改）→ 另一档命中（画质错配）
     * → 另一档表缺失（分不清，保守拦住）→ hex 不在本档表（真死）→ 待更新。
     * 画质判定**必须排在「hex 不在表」之前**：另一档独有的 bundle 在本档表里查不到，
     * 顺序反了会被误判成「已从当前游戏移除」。
     *
     * 离线（[catalogBundleMeta] 为 null）只跳过查表那一道，其余三道是纯本地检查
     * 照跑；本该查表却没查成的条目数进 [unverifiedModCount]（顶栏无信号标识）。
     * 降级表（离线磁盘缓存）与「另一档没取到」这两种看不清的情形都不填「待更新」，
     * 且都计入未校验 —— 顶栏「无信号」点按的重试会把两张表一起重取，正是这两条
     * 的正解（见 [otherTierBundleMeta]）。
     */
    private fun validateMods(context: Context, mods: List<ModInfo>): List<ModInfo> {
        val meta = catalogBundleMeta
        // 降级表（离线磁盘缓存）：查表判定照做 —— 截断/损坏/需拆分与网络无关，
        // STALE 判定也比不判强。但降级表的「过期」可能是假阳性（缓存表是旧版、
        // 游戏刚更新），所以查过降级表的条目全部计入未验证，亮标识提醒。
        val degraded = catalogMetaDegraded
        val nameResolver = BundleNameResolver(context)
        var unverified = 0
        val out = mods.map { mod ->
            // 非空 = 「待更新」：hex 目标还在 catalog 里，只是内层 hash 目录名落后了。
            // 不是缺陷，进 Mods 列表的「待更新」区，改名即可治愈（见 updateOutdatedMod）。
            var outdated: String? = null
            val defect = when (mod.kind) {
                ModKind.CONVERTED_BUNDLE -> {
                    val bundleName = mod.targetHash.orEmpty()
                    when {
                        // ① 目录名残缺：路径对不上，装了也不生效
                        nameResolver.looksTruncated(bundleName) -> ModDefect.TRUNCATED
                        // ④ 文件头：半截/损坏的 __data 游戏照常加载 → 特定界面崩
                        checkUnityFsHeader(context, mod) == false -> ModDefect.CORRUPT
                        // ②③ 查表：先看 hex 名还在不在当前画质 catalog，再看内层 hash
                        meta != null -> {
                            val expected = meta[bundleName]
                            // 另一档画质下同一个 hex 的哈希：用来分辨版本轮换与画质错配
                            val otherHash = otherTierBundleMeta?.get(bundleName)?.second
                            when {
                                // 当前档命中 = 正常。这一条必须排在降级判断之前：降级表
                                // 也可能「通过」，那种情况按老规矩算正常但计未校验，
                                // 不能因为表旧就把好 mod 判成缺陷。
                                expected != null && expected.second == mod.convertedHashDir -> {
                                    if (degraded) unverified++
                                    null
                                }
                                // 降级表（离线磁盘缓存）：哈希可能整个是旧版的，拿它当
                                // 改名目标可能把好 mod 改坏 —— 只报不改，计未校验提醒
                                degraded -> {
                                    unverified++
                                    ModDefect.STALE
                                }
                                // 画质错配：本档哈希对不上，但对得上**另一档** —— 这个产物
                                // 本来就是按另一档转的。绝不能按待更新去改名：那是把另一档
                                // 画质（贴图尺寸都不对）的内容塞进本档哈希位，游戏照读不误，
                                // 静默装错画质比装不上更糟。**排在死目标判定之前**：
                                // 另一档独有的 bundle 在本档表里查不到，不先看另一档就会被
                                // 误判成「已从当前游戏移除」。
                                mod.convertedHashDir != null && otherHash == mod.convertedHashDir ->
                                    ModDefect.QUALITY_MISMATCH
                                // 另一档的表没取到 → 分不清是版本轮换还是画质错配，
                                // 宁可不改。计未校验：顶栏「无信号」亮起来，点它重试正好
                                // 会把另一档也重取一遍，这条就能落到确定答案上。
                                otherTierBundleMeta == null -> {
                                    unverified++
                                    ModDefect.STALE
                                }
                                // hex 名不在本档表里、也不在另一档 = 这一档清单里确实
                                // 没有它（下架/移除）—— 无从更新，是死目标，留在异常区
                                expected == null -> ModDefect.STALE
                                // hash 目录名落后：内容与 hex 名都没变，改名即治愈。
                                // 不算缺陷 —— 它没有装不进去的问题，只是名字旧了。
                                else -> {
                                    outdated = expected.second
                                    null
                                }
                            }
                        }
                        // 本地两道过了，但离线没表可查
                        else -> { unverified++; null }
                    }
                }
                ModKind.PC_SOURCE -> when {
                    mod.sourceDefect != null -> mod.sourceDefect
                    mod.defect?.isSourceContentDefect == true -> mod.defect
                    // ⑤ 结构非法：一个文件夹混入了多个 bundle 的文件
                    mod.resolutionState == ResolutionState.INVALID -> ModDefect.INVALID
                    // ②③ 查表：已解析出目标 bundle 的，确认它还在当前 catalog 里
                    mod.targetHash != null && (mod.resolutionState == ResolutionState.KNOWN ||
                            mod.resolutionState == ResolutionState.MISC) -> {
                        if (meta == null) { unverified++; null }
                        else {
                            if (degraded) unverified++         // 降级表的判定同样不算真验证
                            if (!meta.containsKey(mod.targetHash)) ModDefect.STALE
                            else null
                        }
                    }
                    // 没解析出目标（UNKNOWN）→ 「未识别」区，不判异常
                    else -> null
                }
            }
            // 「待更新」只属于已转换产物：PC 源没有 hash 目录可改
            if (mod.kind != ModKind.CONVERTED_BUNDLE) outdated = null
            if (defect == mod.defect && outdated == mod.outdatedCurrentHash) mod
            else mod.copy(defect = defect, outdatedCurrentHash = outdated)
        }
        _unverifiedModCount.value = unverified
        val defective = out.count { it.defect != null }
        if (defective > 0 || unverified > 0) {
            Log.i("MainViewModel", "扫描期校验：异常 $defective 个，未校验 $unverified 个")
        }
        return out
    }

    /**
     * 读产物 __data 的文件头判损坏：魔数必须是 UnityFS，且头部声明的 bundle 总长度
     * 不得超过实际字节数（写了一半的文件：声明长度 > 实际长度）。
     *
     * 返回 true=完好 / false=损坏 / **null=读不出来不判**（SAF 开流失败、大小缺失、
     * 头部声明区没读全）。只把「确定坏」的判成 false —— 把好 mod 误标成损坏，
     * 用户会照着提示去删好文件。
     */
    private fun checkUnityFsHeader(context: Context, mod: ModInfo): Boolean? {
        val dataUri = mod.convertedDataUri ?: return null
        val actualSize = mod.convertedDataSize
        return try {
            context.contentResolver.openInputStream(Uri.parse(dataUri))?.use { ins ->
                val head = ByteArray(128)
                var len = 0
                while (len < head.size) {
                    val r = ins.read(head, len, head.size - len)
                    if (r < 0) break
                    len += r
                }
                if (len < 16 || !head.copyOfRange(0, 8).contentEquals(UNITYFS_MAGIC)) {
                    return@use false
                }
                // 头部布局：魔数(8) + 格式版本 int32 大端 + 两条 null 结尾字符串
                // + bundle 总长度 int64 大端
                var p = 12
                repeat(2) {
                    while (p < len && head[p].toInt() != 0) p++
                    p++
                }
                if (p + 8 > len) return@use null
                var declared = 0L
                for (i in 0 until 8) declared = (declared shl 8) or (head[p + i].toLong() and 0xFF)
                when {
                    actualSize <= 0L -> null            // SAF 没报大小，比不了，不判
                    // 只拒「声明长度超过实际字节数」= 确定的截断。反方向（声明 < 实际）
                    // 实测存在于外部 repacker 的产物里、且游戏照常加载 —— 那种不判坏，
                    // 否则用户会照着提示删掉能用的好 mod
                    declared > actualSize -> false
                    else -> true
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * 顶栏「无信号」标识的点按动作：重新联网取一次 catalog 元数据，对当前列表重跑校验。
     *
     * 不重扫源目录 —— 文件没变，变的只是「这次有没有表可查」：把离线时跳过的
     * 过期检查补上。取到表后未验证数归零，标识自然消失；仍然取不到就维持现状。
     */
    fun retryCatalogValidation() {
        val context = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                bundleCleanScan.withLock {
                    val version = bundleCleanVersion()
                    val result = modEngine.getBundleMeta(context.filesDir.absolutePath, version.quality) { }
                        ?: return@launch
                    // 与这张表成对更新：判画质错配要看另一档（见 otherTierBundleMeta）。
                    val other = fetchOtherTierMeta(context, version.quality, result)
                    synchronized(bundleCleanLock) {
                        if (version.qualityGeneration != bundleQualityGeneration) return@launch
                        markBundleCleanStatesDirty()
                        catalogBundleMeta = result.first
                        catalogBundleMetaQuality = version.quality
                        catalogMetaDegraded = result.second
                        otherTierBundleMeta = other
                    }
                }
                val revalidated = applyInstallState(validateMods(context, _modsList.value))
                // 与扫描同一条回写路径，墓碑也要一起套用：不然「重试」这几秒里被乐观删掉的
                // 条目会被这一遍整表回写复活（它的文件同样还在磁盘上）
                val visible = revalidated.filterNot { deletingModUris.contains(it.uri.toString()) }
                // 这一遍可能把原本正常的条目判成异常/待更新（离线时表是旧的、看不出来），
                // 而选中集是上一轮的 —— 不清掉的话，批量转换会把已经失效的产物照单收下。
                val invalid = visible
                    .filter { it.defect != null || it.outdatedCurrentHash != null }
                    .map { it.uri }
                    .toSet()
                withContext(Dispatchers.Main) {
                    _modsList.value = visible
                    if (invalid.isNotEmpty()) {
                        _selectedMods.value = _selectedMods.value - invalid
                    }
                }
            } catch (e: Exception) {
                Log.w("MainViewModel", "重新校验失败", e)
            }
        }
    }

    // ---------------------------------------------------------------- 待更新（hash 目录改名）

    // 改名结果类型在 core.model（[HashRenameResult]）：它只描述结果，
    // 「跳过（目标名已存在）不是失败」这条语义由类型本身表达，不依赖 ViewModel。

    /** 「待更新」区在更新期间置 true：按钮置灰防重复点。 */
    private val _isUpdatingOutdated = MutableStateFlow(false)
    val isUpdatingOutdated: StateFlow<Boolean> = _isUpdatingOutdated.asStateFlow()

    /** 改名任务的防并发标志：单点与一键共用，同一时刻只允许一个跑。只在主线程读写。 */
    private var outdatedUpdateBusy = false

    /**
     * 单点更新：把一条「待更新」产物的内层 hash 目录改名成当前 catalog 的哈希。
     *
     * 成功后就地更新这一条（改成新 hash 名、清掉待更新标记），它会自动从「待更新」区
     * 回到正常分组 —— 不必为一条重扫整个源目录（重扫会让列表闪一下、还白跑一遍 python）。
     */
    fun updateOutdatedMod(context: Context, mod: ModInfo) {
        val newHash = mod.outdatedCurrentHash?.takeIf { it.isNotBlank() } ?: return
        if (outdatedUpdateBusy) return
        outdatedUpdateBusy = true
        _isUpdatingOutdated.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                renameOutdatedHashDir(context, mod, newHash)
            } catch (e: Exception) {
                // 兜底：改名本身已逐段 try，但别让任何意外把 busy 卡住
                Log.w("MainViewModel", "更新意外失败: ${mod.uri}", e)
                HashRenameResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            val snapshot = withContext(Dispatchers.Main) {
                outdatedUpdateBusy = false
                _isUpdatingOutdated.value = false
                when (result) {
                    HashRenameResult.Renamed -> {
                        _modsList.value = _modsList.value.map { m ->
                            if (m.uri == mod.uri) {
                                m.copy(
                                    convertedHashDir = newHash,
                                    outdatedCurrentHash = null,
                                    // 旧的 __data document uri 指向改名前的路径，
                                    // 已经作废；置空等下次扫描重新发现（文件头校验
                                    // 拿到 null 只会跳过，不会误判成损坏）
                                    convertedDataUri = null
                                )
                            } else m
                        }
                        toast(context, "已更新「${mod.name}」，现在可以正常装入了")
                        return@withContext captureModListSnapshot(_modsList.value)
                    }
                    HashRenameResult.TargetExists ->
                        toast(context, "「${mod.name}」已有同版本目录，未改动")
                    HashRenameResult.GameBehindCatalog ->
                        toast(context, "「${mod.name}」暂不能更新：游戏资源还是旧版本，请先打开游戏更新资源")
                    is HashRenameResult.Failed ->
                        toast(context, "更新「${mod.name}」失败：${result.reason}")
                }
                null
            }
            if (snapshot != null) withContext(NonCancellable) { saveModListSnapshot(snapshot) }
        }
    }

    /**
     * 一键更新：把所有「待更新」条目逐个改名。
     *
     * 跑完统一重扫一次 —— 批量改名动的是磁盘上的目录名，列表得从源目录重新读一遍
     * （复用已有的扫描刷新机制，成功的条目自动回归正常分组）。
     */
    fun updateAllOutdatedMods(context: Context) {
        if (outdatedUpdateBusy) return
        val targets = _modsList.value.filter {
            it.kind == ModKind.CONVERTED_BUNDLE && it.defect == null &&
                    it.outdatedCurrentHash != null
        }
        if (targets.isEmpty()) return
        outdatedUpdateBusy = true
        _isUpdatingOutdated.value = true
        viewModelScope.launch(Dispatchers.IO) {
            var updated = 0
            var skipped = 0
            var gameBehind = 0
            val failures = ArrayList<String>()
            try {
                for (mod in targets) {
                    val newHash = mod.outdatedCurrentHash?.takeIf { it.isNotBlank() } ?: continue
                    when (val r = renameOutdatedHashDir(context, mod, newHash)) {
                        HashRenameResult.Renamed -> updated++
                        HashRenameResult.TargetExists -> skipped++
                        HashRenameResult.GameBehindCatalog -> gameBehind++
                        is HashRenameResult.Failed -> {
                            failures += "${mod.name}：${r.reason}"
                            Log.w("MainViewModel", "更新失败：${mod.name} —— ${r.reason}")
                        }
                    }
                }
            } catch (e: Exception) {
                // 兜底同上：一条出意外不该让整批无声中断、busy 卡死
                Log.w("MainViewModel", "一键更新中断", e)
                failures += "意外中断：${e.message ?: e.javaClass.simpleName}"
            }
            withContext(Dispatchers.Main) {
                outdatedUpdateBusy = false
                _isUpdatingOutdated.value = false
                toast(context, buildUpdateSummary(updated, skipped, gameBehind, failures))
                if (updated > 0) rescanAllModSources()
            }
        }
    }

    /** 一键更新的结果文案。失败逐条进日志，Toast 里只带一条时的具体原因（多了放不下）。 */
    private fun buildUpdateSummary(
        updated: Int,
        skipped: Int,
        gameBehind: Int,
        failures: List<String>
    ): String {
        val parts = ArrayList<String>(4)
        if (updated > 0) parts += "已更新 $updated 个"
        if (skipped > 0) parts += "跳过 $skipped 个（已有同版本目录）"
        if (gameBehind > 0) {
            // 游戏目录还停在旧哈希上：现在改名游戏不会读，必须先把游戏资源更新到
            // catalog 这一版（打开游戏让它下载）再来更新，所以这里要说清先后顺序
            parts += "$gameBehind 个暂不能更新：先打开游戏更新资源后再更新 mod"
        }
        if (failures.isNotEmpty()) {
            parts += if (failures.size == 1) "1 个失败：${failures[0]}" else "${failures.size} 个失败"
        }
        return if (parts.isEmpty()) "没有需要更新的 mod" else parts.joinToString("，")
    }

    /**
     * 把一个产物的内层 hash 目录改名成 [newHash]。返回结果而不是抛异常，调用方按结果
     * 分别计数/提示。
     *
     * 为什么改名就够：游戏更新时 bundle 的内容与 hex 目录名都没变，变的只是 catalog 里
     * 的内容哈希（Unity 按哈希命名缓存目录），实测内容逐字节相同 —— 所以把旧哈希目录
     * 原地改名即可，零下载、零拷贝。
     *
     * SAF 层级（见 ModRepository.discoverMods）：条目 uri 指向 **bundle 那一层**
     * （hex 名目录），hash 目录是它的直接子目录，结构是 `<bundle>/<hash>/__data`。
     * 导航刻意不用 DocumentFile：条目 uri 是 document uri（buildDocumentUriUsingTree），
     * `fromSingleUri` 拿到的 SingleDocumentFile 的 listFiles/renameTo 都会抛
     * UnsupportedOperationException（拿不到子项、改不了名）。所以直接走 DocumentsContract ——
     * 与 ModRepository 遍历目录用的是同一套 API，深浅层级都正确。
     *（注：`fromTreeUri` 传 document uri 时其实解析到的是该条目本身，不是树根 ——
     * 1.0.1 的字节码里有一条 isDocumentUri 分支会改用 getDocumentId；但那条路要先反查
     * provider，不如直接用 DocumentsContract 明确。）
     *
     * 动手前还有一道**游戏目录校验**（[gameBundleHashes]）：游戏资源还停在旧哈希上时
     * 直接返回 [HashRenameResult.GameBehindCatalog] 不碰文件 —— 那种状态改名等于让 mod
     * 静默失效。详见函数内注释。
     */
    private fun renameOutdatedHashDir(
        context: Context,
        mod: ModInfo,
        newHash: String
    ): HashRenameResult {
        val oldHash = mod.convertedHashDir?.takeIf { it.isNotBlank() }
            ?: return HashRenameResult.Failed("读不到产物的 hash 目录名")
        if (oldHash == newHash) return HashRenameResult.Renamed   // 已经是对的了

        val bundleName = mod.targetHash?.takeIf { it.isNotBlank() }
            ?: return HashRenameResult.Failed("读不到产物的目标 bundle 名")

        // —— 游戏目录校验：游戏资源还落后于 catalog 时不许改 ——
        // gameBundleHashes 是干净检测（refreshBundleCleanStates）从游戏目录读到的
        // 「bundle 名 -> 实际 hash 目录名」，只在 Shizuku 可用时有内容。
        // 表里没有这个 bundle → 放行。两种情形都安全：游戏还没下载过它（预放在当前
        // 哈希位，游戏下次下载正好命中），或整表为空（Shizuku 没开、无从校验）。
        // 表里有、但不是 catalog 这一版 → 用户还没进游戏更新资源，此刻改名游戏根本
        // 不会读，mod 静默失效 —— 宁可不改，让用户先把游戏资源更新到这一版。
        val gameHash = gameBundleHashes[bundleName]
        if (gameHash != null && gameHash != newHash) return HashRenameResult.GameBehindCatalog

        val resolver = context.contentResolver
        val bundleDocId = try {
            DocumentsContract.getDocumentId(mod.uri)
        } catch (e: Exception) {
            Log.w("MainViewModel", "读不到产物目录的 document id: ${mod.uri}", e)
            null
        } ?: return HashRenameResult.Failed("读不到产物目录的标识")

        // bundle 目录的直接子项：找旧 hash 目录，并顺带看新名字是否已被占用
        var oldDirDocId: String? = null
        var targetNameTaken = false
        try {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(mod.uri, bundleDocId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null, null, null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idCol) ?: continue
                    val name = cursor.getString(nameCol) ?: continue
                    val isDir = mimeCol >= 0 &&
                            cursor.getString(mimeCol) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (!isDir) continue
                    if (name == oldHash) oldDirDocId = docId
                    if (name == newHash) targetNameTaken = true
                }
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "列出产物目录失败: ${mod.uri}", e)
            return HashRenameResult.Failed("读不到产物目录的内容")
        }
        val oldDirUri = oldDirDocId
            ?: return HashRenameResult.Failed("找不到 hash 目录 $oldHash")
        // 目标名已存在：同一个 bundle 目录里已经躺着一份对齐到新哈希的产物（更新前后
        // 两份堆在一起，或上次改名只成功了一半）。撞名硬改会失败，也可能留下半截状态 ——
        // 跳过，让用户去文件管理器自己收拾。
        if (targetNameTaken) return HashRenameResult.TargetExists

        val renamedUri = try {
            DocumentsContract.renameDocument(
                resolver,
                DocumentsContract.buildDocumentUriUsingTree(mod.uri, oldDirUri),
                newHash
            )
        } catch (e: Exception) {
            Log.w("MainViewModel", "hash 目录改名失败: ${mod.uri}", e)
            null
        }
        if (renamedUri == null) return HashRenameResult.Failed("改名失败，可能没有该目录的写入权限")

        // 预览缓存的键就是 hash 目录名，旧名下那份再也对不上（内容没变，但键变了），
        // 留着只会白占空间，直到用户手动清缓存。size 段拿产物的（改名不动内容，
        // size 不变）；拿不到就退无后缀槽（size<=0 的兼容路径）。
        if (true) {
            try {
                previewCacheRepository.delete(bundleName, oldHash, mod.convertedDataSize)
            } catch (e: Exception) {
                Log.w("MainViewModel", "清理旧哈希的预览缓存失败", e)
            }
        }
        Log.d("MainViewModel", "待更新治愈：$oldHash -> $newHash（${mod.name}）")
        return HashRenameResult.Renamed
    }

    /** Toast 统一走 application context：更新可能跑过界面销毁那一刻。 */
    private fun toast(context: Context, text: String) {
        val appCtx = context.applicationContext ?: context
        val localized = I18n.localizeRuntimeNonNull(text)
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            Handler(mainLooper).post {
                runCatching { Toast.makeText(appCtx, localized, Toast.LENGTH_LONG)?.show() }
            }
        } else {
            runCatching { Toast.makeText(appCtx, localized, Toast.LENGTH_LONG)?.show() }
        }
    }

    /**
     * 给每个 mod 标上装入状态：干净检测的客观结果 × 装入记账。
     *
     * 用当前已有的 [bundleCleanStates]，不自己触发检测 —— 刷新时机由调用方掌握
     * （扫描后、装入后各刷一次，避免同一次操作里重复遍历游戏目录）。
     *
     * 记账里有 + bundle 已被修改 → 生效中
     * 记账里有 + bundle 是干净原版/版本不符 → 需重新应用（被还原过，或游戏更新了）
     * 记账里没有 + bundle 已被修改 → 被其他工具改过（装入前会先取回官方原版做基底）
     */
    private fun applyInstallState(mods: List<ModInfo>): List<ModInfo> {
        val states = bundleCleanStates
        val records = if (true) {
            installedModRepository.load()
        } else {
            emptyMap()
        }

        if (states.isEmpty()) {
            // 无法校验：记账里有的标 UNVERIFIED，其余保持未装
            return mods.map { mod ->
                val recorded = records.containsKey(mod.uri.toString())
                mod.copy(installState = if (recorded) ModInstallState.UNVERIFIED
                                        else ModInstallState.NOT_INSTALLED)
            }
        }

        return mods.map { mod ->
            val targetHash = mod.targetHash
            // 账本按 mod uri 索引，直接命中即可。以前是拿 mod 自己的 familyKey 去查
            // 「一包一条」的记录，同包第二个 mod 必然查不到，于是被误判成
            // MODIFIED_BY_OTHER（界面上显示「被其他工具改过」）。
            val recorded = records.containsKey(mod.uri.toString())
            val clean = targetHash?.let { states[it] } ?: BundleCleanState.UNKNOWN
            val modifiedByPcExclusiveOnly = targetHash != null &&
                records.containsKey(pcExclusiveUriFor(targetHash)) &&
                records.values.none { it.snapshotTargetHash == targetHash && !isPcExclusiveModUri(it.modUri) }

            val state = when {
                recorded && clean == BundleCleanState.MODIFIED -> ModInstallState.INSTALLED
                recorded -> ModInstallState.STALE
                clean == BundleCleanState.MODIFIED && modifiedByPcExclusiveOnly -> ModInstallState.NOT_INSTALLED
                clean == BundleCleanState.MODIFIED -> ModInstallState.MODIFIED_BY_OTHER
                clean == BundleCleanState.UNKNOWN -> ModInstallState.UNVERIFIED
                else -> ModInstallState.NOT_INSTALLED
            }
            mod.copy(installState = state)
        }
    }

    private fun privateConversionSharedDir(context: Context = appContext): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "staged_shared")

    private fun saveFileToPrivateShared(context: Context, source: File, relativeDestPath: String): Boolean = try {
        val destination = File(privateConversionSharedDir(context), relativeDestPath)
        AtomicFileWriter(canOverwriteInPlace = { false }).write(destination) { output ->
            source.inputStream().use { it.copyTo(output, FILE_COPY_BUFFER_BYTES) }
        }
        true
    } catch (e: Exception) {
        Log.w("MainViewModel", "无法写入应用暂存文件：$relativeDestPath", e)
        false
    }

    private fun stageConversionOutput(context: Context, source: File, relativePath: String) {
        if (!saveFileToPrivateShared(context, source, relativePath)) {
            throw IOException("无法写入应用暂存目录，请检查手机剩余存储空间")
        }
        if (!ShizukuManager.isAvailable() && saveFileToDownloads(context, source, relativePath, "Shared") == null) {
            throw IOException("无法写入系统 Download/Shared 目录，请检查存储空间或权限")
        }
    }

    /**
     * 把一个产物文件写进公共 Download 目录（MediaStore）。
     *
     * 同名覆盖的完整策略：先查已有条目直接覆写 → 写失败则删掉重建 →
     * 插入新条目 → 并发插入撞 UNIQUE 约束时退回复查（另一个写入者已建好）。
     * 全失败返回 null，由调用方按「保存失败」处理。
     */
    private fun saveFileToDownloads(context: Context, file: File, relativeDestPath: String, rootDir: String): Uri? {
        val resolver = context.contentResolver
        val finalRelativePath = File(rootDir, relativeDestPath)
        val relativeDir = File(Environment.DIRECTORY_DOWNLOADS, finalRelativePath.parent).path + File.separator

        val queryUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(relativeDir, finalRelativePath.name)

        fun findExistingUri(): Uri? {
            resolver.query(queryUri, projection, selection, selectionArgs, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idColumn = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    if (idColumn != -1) {
                        return ContentUris.withAppendedId(queryUri, cursor.getLong(idColumn))
                    }
                }
            }
            return null
        }

        fun writeToUri(targetUri: Uri): Boolean = try {
            val stream = resolver.openOutputStream(targetUri, "wt")
            if (stream == null) false else {
                stream.use { output ->
                    file.inputStream().use { it.copyTo(output, FILE_COPY_BUFFER_BYTES) }
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("MainViewModel", "无法写入导出文件：$relativeDestPath", e)
            false
        }

        // 覆写已有条目；写坏了就删掉走重建
        findExistingUri()?.let { existing ->
            if (writeToUri(existing)) return existing
            runCatching { resolver.delete(existing, null, null) }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, finalRelativePath.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
        }
        try {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                if (writeToUri(uri)) return uri
                runCatching { resolver.delete(uri, null, null) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // 并发插入的 UNIQUE 冲突 —— 对方多半已建好条目，退回复查覆写
            Log.w("MainViewModel", "MediaStore insert conflict, falling back to overwrite: ${e.message}")
            findExistingUri()?.let { existing ->
                if (writeToUri(existing)) return existing
            }
        }
        return null
    }

    private fun copyDirectoryToCache(context: Context, sourceDir: DocumentFile, destinationDir: File) {
        if (!destinationDir.isDirectory && !destinationDir.mkdirs()) {
            throw IOException("无法创建 Mod 暂存目录：$destinationDir")
        }
        sourceDir.listFiles().forEach { file ->
            val fileName = file.name ?: return@forEach
            if (file.isDirectory && fileName.equals("textures", ignoreCase = true)) {
                copyDirectoryToCache(context, file, File(destinationDir, fileName))
            } else if (file.isFile && (!shouldIgnoreModEntry(fileName) || fileName.endsWith(".modfile", ignoreCase = true))) {
                val destFile = SafeArchivePaths.resolveInside(destinationDir, fileName)
                val input = context.contentResolver.openInputStream(file.uri)
                    ?: throw IOException("无法读取 Mod 文件：$fileName")
                input.use { stream -> destFile.outputStream().use { stream.copyTo(it) } }
            }
        }
    }

    private val _previewState = MutableStateFlow<PreviewState>(PreviewState.Idle)
    val previewState: StateFlow<PreviewState> = _previewState.asStateFlow()

    fun dismissPreviewState() {
        _previewState.value = PreviewState.Idle
    }

    /**
     * 把已转换产物解包成可预览的 Spine 素材。
     *
     * 产物里只有二进制 `__data`，得先解包才能拿到 skel/atlas/png。流程：
     * 1. 从 SAF 把 `<bundle>/<hash>/__data` 拷进 cache（Shizuku 不参与，产物在用户目录下）
     * 2. 交给 Python 的 unpack_bundle 解包（贴图走 libastcenc 解码，x86_64 也有）
     * 3. 在解包结果里找 skel + atlas
     *
     * 解包器只在**同名冲突**时才会给文件加 ` #<path_id>` 后缀，而单个 bundle 内不会有同名
     * 资源，所以导出的贴图名与 atlas 里的引用天然对得上，不需要额外改名。
     *
     * @return skel 与 atlas 的路径；任一缺失则返回 null
     */
    private suspend fun unpackConvertedForPreview(
        context: Context,
        modInfo: ModInfo,
        tempDir: File
    ): PreviewAssets? {
        val hashDir = modInfo.convertedHashDir ?: return null
        val srcSize = modInfo.convertedDataSize ?: -1L
        val bundleName = modInfo.targetHash ?: return null

        // 命中缓存就整段跳过解包 —— 这正是「批量预解包」的收益所在：
        // 预热过的 mod 再看只是读文件，不用再等那几秒。
        if (srcSize > 0 && previewCacheRepository.isValid(bundleName, hashDir, srcSize)) {
            previewCacheRepository.resolvePair(bundleName, hashDir, srcSize)?.let { cached ->
                Log.d("MainViewModel", "预览命中缓存: $bundleName")
                // 不能把缓存目录直接交给 SpinePreviewActivity —— 它 onDestroy 里会
                // deleteRecursively 传入的目录，那样看一次就把缓存删了。拷副本给它删。
                previewCacheRepository.entryDir(bundleName, hashDir, srcSize).listFiles()
                    ?.filter { it.isFile && !it.name.startsWith(".") }
                    ?.forEach { it.copyTo(File(tempDir, it.name), overwrite = true) }
                return PreviewAssets(
                    File(tempDir, File(cached.first).name).absolutePath,
                    File(tempDir, File(cached.second).name).absolutePath,
                    tempDir.listFiles()?.filter { it.name.endsWith(".png", true) }
                        ?.map { it.absolutePath }.orEmpty()
                )
            }
        }

        val dataDoc = DocumentFile.fromTreeUri(context, modInfo.uri)
            ?.findFile(hashDir)?.findFile("__data")
            ?: return null

        _previewState.value = PreviewState.Preparing("正在读取产物…")
        val bundleFile = File(tempDir, "__data")
        context.contentResolver.openInputStream(dataDoc.uri)?.use { input ->
            bundleFile.outputStream().use { input.copyTo(it) }
        } ?: return null

        PythonRuntime.ensureStarted(context)
        // 直接解到缓存位置，省掉「解到临时目录再整体拷进缓存」那一趟
        val outDir = previewCacheRepository.prepareDir(bundleName, hashDir, srcSize)
        val (ok, msg) = modEngine.unpackBundle(
            bundleFile.absolutePath, outDir.absolutePath, fast = true
        ) { p ->
            _previewState.value = PreviewState.Preparing(p)
            false   // 预览路径不提供中途取消
        }
        bundleFile.delete()
        if (!ok) {
            previewCacheRepository.delete(bundleName, hashDir, srcSize)   // 不留半成品当缓存
            _previewState.value = PreviewState.Failed("解包失败：$msg")
            return null
        }

        val files = outDir.listFiles()?.toList().orEmpty()
        val pair = PreviewCacheRepository.findPair(outDir)
        val pngs = files.filter { it.isFile && it.name.endsWith(".png", true) }
        if (pair == null) {
            // 有图没骨架：不算失败——静态查看兜底（预解包侧同样只认骨架，
            // 这里至少让用户当场看到贴图）
            if (pngs.isNotEmpty()) {
                return PreviewAssets(null, null, pngs.map { it.absolutePath })
            }
            previewCacheRepository.delete(bundleName, hashDir, srcSize)
            _previewState.value = PreviewState.Failed(
                "这个 bundle 里没有可预览的素材（解出 ${files.size} 个文件）"
            )
            return null
        }
        if (srcSize > 0) previewCacheRepository.commit(bundleName, hashDir, srcSize)

        files.filter { it.isFile && !it.name.startsWith(".") }
            .forEach { it.copyTo(File(tempDir, it.name), overwrite = true) }
        val (skel, atlas) = pair
        return PreviewAssets(
            File(tempDir, skel.name).absolutePath,
            File(tempDir, atlas.name).absolutePath,
            pngs.map { File(tempDir, it.name).absolutePath }
        )
    }

    /**
     * 装入单个 mod —— 按角色浏览的界面用这个入口。
     *
     * 内部自动判断走哪条路：已有产物就直接放进游戏目录（不必重打包），
     * 否则走转换流程。用户不该为了装一个 mod 先自己跨过「转换」这道门。
     *
     * 两条路都会把同包已装的其他 mod 一并处理：转换那条靠 [buildRepackJobs]，
     * 产物那条没法合并，所以 [installConvertedBundles] 会先弹预警。
     */
    fun installSingle(context: Context, converted: ModInfo?, source: ModInfo?) {
        if (isConversionQueueOpen.value) {
            val hash = (converted ?: source)?.targetHash
            if (converted != null && isInstallableConverted(converted)) {
                val hasOtherMods = hash != null && (
                    installedModRepository.listByTargetHash(hash).any {
                        it.modUri != converted.uri.toString() && !isPcExclusiveModUri(it.modUri)
                    } || _installJobs.value.any {
                        it.job.hashedName == hash && it.job.modsToInstall.any { mod -> mod.kind == ModKind.PC_SOURCE }
                    }
                )
                if (hasOtherMods && source != null) startRepackFor(context, listOf(source))
                else if (hasOtherMods) installConvertedBundles(context, listOf(converted))
                else startRepackFor(context, listOf(converted))
            } else if (source != null) {
                startRepackFor(context, listOf(source))
            }
            return
        }
        if (rejectActiveInstall(context)) return
        if (converted != null) installConvertedBundles(context, listOf(converted))
        else if (source != null) startRepackFor(context, listOf(source))
    }

    /**
     * 从预览页底部点击「装入此形态 / 秒切此形态」回传的直装入口（支持附带要烘焙进 default 的 Spine Skin）。
     */
    fun installFromPreviewRequest(context: Context, uriString: String, bakedSpineSkin: String?) {
        val matched = _modsList.value.firstOrNull { it.uri.toString() == uriString } ?: return
        val cleanSkin = bakedSpineSkin?.trim()?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
        if (matched.kind == ModKind.CONVERTED_BUNDLE && cleanSkin == null) {
            installSingle(context, converted = matched, source = null)
        } else if (matched.kind == ModKind.PC_SOURCE) {
            installSingle(
                context,
                converted = null,
                source = if (cleanSkin != null) matched.copy(bakedSpineSkin = cleanSkin) else matched
            )
        } else {
            installSingle(context, converted = matched, source = null)
        }
    }

    /**
     * 长按预览入口：把 mod 的素材收集到临时目录，找到 skel+atlas 后拉起
     * SpinePreviewActivity。三类来源（产物 / 目录 mod / zip mod）统一收进
     * [collectPreviewFiles]，完成后走同一套启动逻辑。
     *
     * 当 [siblingVariants] 含有多形态（或单形态自身也注册为单条目会话）时，
     * 预览页底部可免退出瞬切不同形态实时对比，并支持选定 Spine Skin 后一键直装。
     */
    fun prepareAndShowPreview(
        context: Context,
        modInfo: ModInfo,
        siblingVariants: List<ModInfo> = emptyList()
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val sessionRoot = File(context.cacheDir, "spine_preview_${System.currentTimeMillis()}")
            val initialSlot = File(sessionRoot, "slot_0")
            if (!initialSlot.mkdirs()) return@launch

            try {
                val preview = collectPreviewFiles(context, modInfo, initialSlot)
                if (preview.skelPath != null && preview.atlasPath != null) {
                    val candidates = if (siblingVariants.isNotEmpty()) siblingVariants else listOf(modInfo)
                    val fastSet = cachedFastSwitchUrisFor(candidates)
                    val sessionId = java.util.UUID.randomUUID().toString()
                    val byUri = candidates.associateBy { it.uri.toString() }
                    val slotCounter = AtomicInteger(1)
                    val title = listOf(modInfo.character.trim(), modInfo.costume.trim())
                        .filter { it.isNotEmpty() && !isUnknownCharacter(it) && it != "Unknown" }
                        .joinToString(" · ")
                        .ifEmpty { modInfo.name }

                    PreviewVariantBridge.publishSession(
                        PreviewVariantSession(
                            sessionId = sessionId,
                            title = title,
                            activeUriString = modInfo.uri.toString(),
                            options = candidates.mapIndexed { idx, candidate ->
                                val customAlias = resolveVariantAlias(candidate)
                                val rawLabel = candidate.variantLabel?.takeIf { it.isNotBlank() }
                                    ?: candidate.name.substringAfterLast('/').trim()
                                val label = when {
                                    !customAlias.isNullOrBlank() -> customAlias
                                    rawLabel.isBlank() || com.bd2toolsbox.data.repository.ModVariantScanner.isMeaninglessRawLabel(rawLabel) ->
                                        "形态 ${idx + 1}"
                                    else -> rawLabel
                                }
                                PreviewVariantOption(
                                    uriString = candidate.uri.toString(),
                                    label = label,
                                    isInstalled = candidate.installState == ModInstallState.INSTALLED,
                                    isFastCached = candidate.uri.toString() in fastSet
                                )
                            },
                            loader = { targetUri ->
                                if (targetUri == modInfo.uri.toString() &&
                                    File(preview.skelPath).isFile && File(preview.atlasPath).isFile
                                ) {
                                    PreparedPreviewPaths(preview.skelPath, preview.atlasPath)
                                } else {
                                    val targetMod = byUri[targetUri]
                                    if (targetMod == null) {
                                        PreparedPreviewPaths(null, null, "找不到对应的形态条目")
                                    } else {
                                        val slotDir = File(sessionRoot, "slot_${slotCounter.getAndIncrement()}")
                                        slotDir.mkdirs()
                                        runCatching {
                                            val assets = collectPreviewFiles(appContext, targetMod, slotDir)
                                            if (assets.skelPath != null && assets.atlasPath != null) {
                                                PreparedPreviewPaths(assets.skelPath, assets.atlasPath)
                                            } else {
                                                PreparedPreviewPaths(null, null, "该形态未包含可实时渲染的 Spine 骨骼与图集")
                                            }
                                        }.getOrElse { err ->
                                            PreparedPreviewPaths(null, null, err.message ?: "切换形态加载失败")
                                        }
                                    }
                                }
                            }
                        )
                    )

                    withContext(Dispatchers.Main) {
                        val dark = when (themeMode.value) {
                            ThemeMode.DARK -> true
                            ThemeMode.LIGHT -> false
                            ThemeMode.SYSTEM ->
                                (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                                    Configuration.UI_MODE_NIGHT_YES
                        }
                        context.startActivity(Intent(context, SpinePreviewActivity::class.java).apply {
                            putExtra("skelPath", preview.skelPath)
                            putExtra("atlasPath", preview.atlasPath)
                            putExtra("tempDirPath", sessionRoot.absolutePath)
                            putExtra("previewSessionId", sessionId)
                            putExtra("dark_theme", dark)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        })
                    }
                    _previewState.value = PreviewState.Idle
                } else if (preview.pngPaths.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        _staticPreviewImages.value = preview.pngPaths
                        _staticPreviewTempDir.value = sessionRoot.absolutePath
                    }
                    _previewState.value = PreviewState.Idle
                } else {
                    _previewState.value = PreviewState.Failed(
                        "没找到可预览的素材（动画需要 .skel/.json + .atlas；静态至少要有一张 .png）"
                    )
                    sessionRoot.deleteRecursively()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _previewState.value = PreviewState.Failed(
                    "预览准备失败：${e.message ?: e::class.java.simpleName}"
                )
                sessionRoot.deleteRecursively()
            }
        }
    }

    /**
     * 把 mod 素材收进临时目录，返回 (skel 路径, atlas 路径)。三类来源：
     * 产物（先解包）、目录 mod（逐文件拷）、zip mod（逐条解压）。
     */
    private suspend fun collectPreviewFiles(
        context: Context,
        modInfo: ModInfo,
        tempDir: File
    ): PreviewAssets {
        if (modInfo.kind == ModKind.CONVERTED_BUNDLE) {
            return unpackConvertedForPreview(context, modInfo, tempDir)
                ?: run {
                    if (_previewState.value is PreviewState.Preparing) {
                        _previewState.value = PreviewState.Failed("无法从产物中取出可预览的素材")
                    }
                    tempDir.deleteRecursively()
                    PreviewAssets(null, null, emptyList())
                }
        }

        var skel: File? = null
        var atlas: File? = null
        val jsonCandidates = mutableListOf<File>()
        val pngs = mutableListOf<String>()
        fun onExtracted(dest: File) {
            val fileName = dest.name
            when {
                fileName.endsWith(".json", ignoreCase = true) -> jsonCandidates.add(dest)
                PreviewCacheRepository.hasSkeleton(fileName) -> skel = dest
                PreviewCacheRepository.hasAtlas(fileName) -> {
                    runCatching {
                        val normalized = dest.readLines().joinToString("\n") { line ->
                            val trimmed = line.trim()
                            if (trimmed.endsWith(".png", ignoreCase = true) &&
                                !trimmed.contains(':') &&
                                !line.startsWith(' ') &&
                                !line.startsWith('\t')
                            ) {
                                trimmed.lowercase(java.util.Locale.ROOT)
                            } else {
                                line
                            }
                        }
                        dest.writeText(normalized)
                    }
                    atlas = dest
                }
                fileName.endsWith(".png", ignoreCase = true) -> pngs.add(dest.absolutePath)
            }
        }

        fun isPreviewFile(name: String) = !shouldIgnoreModEntry(name) &&
            (PreviewCacheRepository.hasSkeleton(name) || PreviewCacheRepository.hasAtlas(name) ||
                name.endsWith(".png", ignoreCase = true))

        val rawUri = ModVariantUri.baseUri(modInfo.uri)
        val winningEntries = if (modInfo.variantEntryPaths.isNotEmpty()) {
            buildWinningVariantEntryMap(modInfo.variantEntryPaths)
        } else emptyMap()

        if (modInfo.isDirectory) {
            val rootDoc = DocumentFile.fromTreeUri(context, rawUri)
            if (rootDoc != null && winningEntries.isNotEmpty()) {
                for ((normSrc, outRel) in winningEntries) {
                    val fileName = outRel.substringAfterLast('/')
                    if (!isPreviewFile(fileName)) continue
                    val fileDoc = findNestedDocumentFile(rootDoc, normSrc) ?: continue
                    val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                    context.contentResolver.openInputStream(fileDoc.uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                        onExtracted(dest)
                    }
                }
            } else if (rootDoc != null) {
                fun extractDirectory(dir: DocumentFile, depth: Int) {
                    for (file in dir.listFiles()) {
                        val fileName = file.name ?: continue
                        if (!JournalMoveFacts.isSafeSegment(fileName)) continue
                        if (file.isDirectory) {
                            if (depth < 3 && !shouldIgnoreModEntry(fileName)) extractDirectory(file, depth + 1)
                        } else if (file.isFile && isPreviewFile(fileName)) {
                            val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                            context.contentResolver.openInputStream(file.uri)?.use { input ->
                                dest.outputStream().use { input.copyTo(it) }
                                onExtracted(dest)
                            }
                        }
                    }
                }
                extractDirectory(rootDoc, 0)
            }
        } else {
            context.contentResolver.openInputStream(rawUri)?.use { fis ->
                ZipInputStream(fis).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            if (winningEntries.isNotEmpty()) {
                                val norm = normalizeVariantPathKey(entry.name)
                                val outRel = winningEntries[norm]
                                val fileName = outRel?.substringAfterLast('/')
                                if (fileName != null && isPreviewFile(fileName)) {
                                    val dest = File(tempDir, fileName.lowercase(java.util.Locale.ROOT))
                                    dest.outputStream().use { zis.copyTo(it) }
                                    onExtracted(dest)
                                }
                            } else {
                                val fileName = entry.name.replace('\\', '/').substringAfterLast('/')
                                if (isPreviewFile(fileName)) {
                                    val normalizedName = fileName.lowercase(java.util.Locale.ROOT)
                                    val dest = File(tempDir, normalizedName)
                                    dest.outputStream().use { zis.copyTo(it) }
                                    onExtracted(dest)
                                }
                            }
                        }
                        entry = zis.nextEntry
                    }
                }
            }
        }
        val pair = PreviewCacheRepository.findPair(tempDir)
        val skeleton = pair?.first ?: skel ?: jsonCandidates.firstOrNull {
            PreviewCacheRepository.spineJsonVersion(it) != null
        }
        return PreviewAssets(skeleton?.absolutePath, (pair?.second ?: atlas)?.absolutePath, pngs)
    }

    // ------------------------------------------------ 检查更新

    /**
     * 发现的新版本。非 null = 有新版本可用，界面上挂更新弹窗。
     *
     * 只在手动点「检查更新」且确实有新版本时才有值 —— 没有启动时自动检查，
     * App 不会自己在后台打 GitHub。
     */
    private val _staticPreviewImages = MutableStateFlow<List<String>>(emptyList())
    val staticPreviewImages: StateFlow<List<String>> = _staticPreviewImages.asStateFlow()
    private val _staticPreviewTempDir = MutableStateFlow<String?>(null)


    /** 启动时清掉上次更新留下的安装包（装完就没用了，白占几十 MB）。 */
    fun cleanupUpdateApk() {
        viewModelScope.launch(Dispatchers.IO) {
            // Serialize with UpdateRepository.startApkDownload, which also locks this instance.
            synchronized(updateRepository) {
                if (!updateRepository.hasActiveDownload() && updateRepository.downloadedApkFile() == null) {
                    updateRepository.updateDir().listFiles()?.forEach { it.delete() }
                }
            }
        }
    }

    /** 关掉静态预览查看器，顺带清掉它的临时目录。 */
    fun dismissStaticPreview() {
        _staticPreviewImages.value = emptyList()
        _staticPreviewTempDir.value?.let { path ->
            viewModelScope.launch(Dispatchers.IO) {
                File(path).deleteRecursively()
            }
        }
        _staticPreviewTempDir.value = null
    }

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
    override fun onCleared() {
        if (initialized) {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceived)
            Shizuku.removeBinderDeadListener(shizukuBinderDead)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionResult)
        }
        val running = _installJobs.value.count {
            it.status !is JobStatus.Finished && it.status !is JobStatus.Failed
        }
        if (running > 0) {
            Log.i("MainViewModel", "界面已销毁，但还有 $running 个装入任务在跑，不取消")
        }
        super.onCleared()
    }

    /**
     * 核对并修复安装记录：只读拷出游戏 __data、按冻结 SHA 补账，不重新安装。
     */
    fun reconcilePendingInstalls() {
        installScope.launch { performReconciliation(silentWhenSettled = false) }
    }

    private fun launchAutomaticReconciliation() {
        installScope.launch { performReconciliation(silentWhenSettled = true) }
    }

    private suspend fun reconcileBeforeInstall() {
        if (hasPendingReconciliation() && ShizukuManager.isAvailable()) {
            performReconciliation(silentWhenSettled = true)
        }
    }

    private suspend fun hasPendingReconciliation(): Boolean = withContext(Dispatchers.IO) {
        installedModRepository.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation
    }

    private suspend fun performReconciliation(silentWhenSettled: Boolean) {
        // An install must wait for an automatic recovery already triggered by Shizuku.
        // A duplicate manual request can return without starting another observation.
        if (silentWhenSettled) reconciliationMutex.lock()
        else if (!reconciliationMutex.tryLock()) return
        try {
            if (silentWhenSettled && !hasPendingReconciliation()) return
            markBundleCleanStatesDirty()
            val connection = ShizukuManager.acquireConnection()
            val unreadableTargets = AtomicInteger(0)
            val confirmedUntouchedTargets = AtomicInteger(0)
            var settledMessage: String? = null
            try {
                val result = withContext(Dispatchers.IO) {
                    try {
                        val recovered = installedModRepository.recoverContent { targets ->
                            val cache = appContext.externalCacheDir ?: appContext.cacheDir
                            val root = Files.createTempDirectory(cache.toPath(), "recovery-obs-").toFile()
                            try {
                                targets.map { observeRecoveryTarget(root, it, unreadableTargets, confirmedUntouchedTargets) }
                            } finally {
                                runCatching { root.deleteRecursively() }
                            }
                        }
                        if (recovered is RecoveryApplyResult.NotApplied && unreadableTargets.get() == 0 &&
                            confirmedUntouchedTargets.get() > 0 &&
                            installedModRepository.checkRecovery() is OperationJournalStore.RecoveryVerdict.PendingReconciliation
                        ) {
                            // Matching targets have already been saved by recoverContent.
                            val clearErr = installedModRepository.discardPendingJournal()
                            if (clearErr != null) return@withContext RecoveryApplyResult.NotApplied(clearErr)
                            settledMessage = "核对完成：已按游戏目录实际内容同步记录（其中 ${confirmedUntouchedTargets.get()} 个目标未写入游戏目录，已自动清理中断记录）。"
                        }
                        recovered
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        RecoveryApplyResult.NotApplied(OperationError(
                            OperationErrorKind.IO, "核对失败：${failure.message.orEmpty()}"
                        ))
                    }
                }
                withContext(Dispatchers.Main) {
                    refreshRecoveryStateAfterResolution()
                    runCatching { refreshInstallStates() }
                    val settled = settledMessage != null || result is RecoveryApplyResult.Applied
                    _ledgerResetNotice.value = if (silentWhenSettled && settled &&
                        _recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.Consistent
                    ) null else settledMessage ?: when (result) {
                        is RecoveryApplyResult.Applied -> "核对完成：已按游戏文件内容同步装入记录。"
                        is RecoveryApplyResult.NotApplied -> result.error.message +
                            "\n\n请确认 Shizuku 已启动并授权后重试。若决定放弃核对，可手动选择「忽略并清除记录」。"
                    }
                }
            } finally {
                markBundleCleanStatesDirty()
                ShizukuManager.releaseConnection(connection)
            }
        } finally {
            reconciliationMutex.unlock()
        }
    }

    private suspend fun observeRecoveryTarget(
        root: File,
        ref: com.bd2toolsbox.data.repository.RecoveryTargetRef,
        unreadableTargets: AtomicInteger,
        confirmedUntouchedTargets: AtomicInteger,
    ): TargetObservation {
        val target = ref.target
        fun failed(reason: String) = TargetObservation.ReadFailed(ref.operationId, target.bundleName, target.hashDir, reason)
        return try {
            val copy = RecoveryObservationLayout.destFile(root, ref.operationId, target.bundleName, target.hashDir)
            copy.parentFile?.mkdirs()
            if (ShizukuManager.copyGameDataForRecovery(target.bundleName, target.hashDir, copy.absolutePath)) {
                val obs = TargetObservations.observeFile(ref.operationId, target.bundleName, target.hashDir, copy)
                when (obs) {
                    is TargetObservation.Observed -> {
                        val expectedSha = target.recoveryFacts?.expectedContentSha256
                        if (expectedSha != null && obs.actualSha256 != expectedSha) confirmedUntouchedTargets.incrementAndGet()
                    }
                    is TargetObservation.ReadFailed -> unreadableTargets.incrementAndGet()
                }
                obs
            } else {
                val stats = if (ShizukuManager.isAvailable()) ShizukuManager.statGameBundles(listOf(target.bundleName)) else null
                if (stats != null) {
                    val actualHash = stats[target.bundleName]?.first
                    if (actualHash == null || (!target.hashDir.isNullOrBlank() && actualHash != target.hashDir)) {
                        confirmedUntouchedTargets.incrementAndGet()
                        return failed("目标资源包在游戏目录中不存在")
                    }
                }
                unreadableTargets.incrementAndGet()
                failed("无法读取游戏文件")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            unreadableTargets.incrementAndGet()
            failed(failure.message ?: "读取游戏文件失败")
        }
    }

    /** 用户显式选择忽略上次未收尾的中断日志并解除装入限制。 */
    fun discardPendingRecovery() {
        viewModelScope.launch(Dispatchers.IO) {
            val err = installedModRepository.discardPendingJournal()
            withContext(Dispatchers.Main) {
                if (err == null) {
                    markBundleCleanStatesDirty()
                    refreshRecoveryStateAfterResolution()
                    runCatching { refreshInstallStates() }
                    _ledgerResetNotice.value = "已清除上次未完成的中断记录，现在可以正常装入。"
                } else {
                    _ledgerResetNotice.value = err.message
                }
            }
        }
    }

    private fun refreshRecoveryStateAfterResolution() {
        _recoveryVerdict.value = runCatching { installedModRepository.checkRecovery() }
            .getOrElse {
                OperationJournalStore.RecoveryVerdict.Unknown(
                    OperationError(OperationErrorKind.IO, "无法读取装入恢复状态：${it.message.orEmpty()}")
                )
            }
        _recoveryDispositions.value = runCatching { OperationRecovery(installedModRepository).classify() }
            .getOrDefault(emptyList())
    }
}
