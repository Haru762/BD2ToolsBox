package com.bd2toolsbox.ui.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.python.PythonRuntime
import com.bd2toolsbox.SpinePreviewActivity
import com.bd2toolsbox.core.model.PcExclusivePlanState
import com.bd2toolsbox.core.storage.CatalogSeedInstaller
import com.bd2toolsbox.core.i18n.AppLanguage
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.LocalCatalogCacheReader
import com.bd2toolsbox.core.storage.OperationJournalStore
import com.bd2toolsbox.core.storage.SettingsRepository
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.data.repository.AvatarRepository
import com.bd2toolsbox.data.repository.BundleNameResolver
import com.bd2toolsbox.feature.mods.ScanCheck
import com.bd2toolsbox.feature.mods.ScanExecutor
import com.bd2toolsbox.feature.mods.ScanRunHost
import com.bd2toolsbox.feature.mods.ScanRunProgress
import com.bd2toolsbox.feature.mods.ScanRunRequest
import com.bd2toolsbox.feature.mods.ScanRun
import com.bd2toolsbox.data.repository.UpdateRepository
import com.bd2toolsbox.service.LocalAdbManager
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.service.ScanService
import com.bd2toolsbox.service.ShizukuManager
import com.bd2toolsbox.ui.theme.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import com.bd2toolsbox.ui.viewmodel.MainViewModel.*
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.FGS_REFUSED_MESSAGE
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.KEY_SEARCH_QUERY
import com.bd2toolsbox.ui.viewmodel.MainViewModel.Companion.KEY_STATE_FILTER

internal fun MainViewModel.shouldIgnoreModEntry(entryName: String?) : Boolean {
    val name = entryName?.substringAfterLast('/')?.trim()?.lowercase() ?: return true
    // T62：`.nomedia` 媒体扫描隔离标记同样不参与 MOD 枚举/签名/重打包输入。
    return name.isEmpty() || name == ".modfile" || name.endsWith(".modfile") ||
        com.bd2toolsbox.core.storage.MediaExclusionManager.shouldSkipInModScan(name)
}

internal fun MainViewModel.setThemeModeImpl(mode: ThemeMode) {
    _themeMode.value = mode
    settingsStore.put(mapOf(SettingsRepository.KEY_THEME_MODE to mode.name))
}

internal fun MainViewModel.setAppLanguageImpl(language: AppLanguage) {
    I18n.setUserLanguage(language)
    _appLanguage.value = language
    settingsRepository.setAppLanguage(language)
}

internal fun MainViewModel.setAppThemeImpl(theme: AppTheme) {
    _appTheme.value = theme
    settingsStore.put(mapOf(SettingsRepository.KEY_APP_THEME to theme.name))
}

internal fun MainViewModel.previewWallpaperScrimImpl(alpha: Float) {
    if (alpha.isFinite()) _wallpaperScrim.value = alpha.coerceIn(0f, 1f)
}

internal fun MainViewModel.commitWallpaperScrimImpl() {
    val alpha = _wallpaperScrim.value
    viewModelScope.launch {
        wallpaperScrimWrites.withLock {
            withContext(Dispatchers.IO) {
                settingsStore.put(mapOf(SettingsRepository.KEY_WALLPAPER_SCRIM to alpha))
            }
        }
    }
}

internal fun MainViewModel.setWallpaperScrimImpl(alpha: Float) {
    previewWallpaperScrim(alpha)
    commitWallpaperScrim()
}

/** 选好壁纸后调用。会尝试拿持久化读权限，拿不到也照存 —— 本次运行仍能显示。 */
internal fun MainViewModel.setWallpaperImpl(uri: Uri?) {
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

internal fun MainViewModel.setStateFilterImpl(state: ModInstallState?) {
    _stateFilter.value = if (_stateFilter.value == state) null else state
    persistFilterState()
}

internal fun MainViewModel.persistFilterState() {
    savedStateHandle[KEY_SEARCH_QUERY] = _searchQuery.value
    savedStateHandle[KEY_STATE_FILTER] = _stateFilter.value?.name
}

internal fun MainViewModel.modMatchesSearchKeywordImpl(modInfo: ModInfo, keyword: String) : Boolean {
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

/**
 * 清掉上次遗留的预览临时目录。
 *
 * SpinePreviewActivity.onDestroy 会删自己那份，但预览界面被强杀、或 app 整体被系统
 * 回收时不会走到，残留就永久留在 cache 里。一次预览解出的素材有好几 MB（实测约 5 MB），
 * 攒多了不小。启动时统一收一遍，比在各处补 try/finally 可靠。
 */
internal fun MainViewModel.cleanStalePreviewDirs(context: Context) {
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
internal fun MainViewModel.initializeImpl() {
    if (initialized) return
    initialized = true
    val context = appContext
    registerShizukuListeners()
    LocalAdbManager.addAvailabilityListener(localAdbAvailabilityListener)
    refreshShizukuReadiness()

    // 界面重建恢复：转换/装入与文件索引在进程级前台服务与脱离 UI 的作用域上运行，
    // 长时间切后台后 ROM 可能销毁并重建 Activity/ViewModel。此处第一时间接回进程内
    // 活跃或未清空的任务快照与实时进度，避免切回后任务中心丢失队列或停在扫描态。
    attachProcessTaskObservers()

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
internal fun MainViewModel.restoreSettings(prefs: android.content.SharedPreferences) {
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
internal fun MainViewModel.restoreWallpaper(prefs: android.content.SharedPreferences) {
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
internal fun MainViewModel.restoreModSourceDirs(prefs: android.content.SharedPreferences) {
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

internal fun MainViewModel.bridged_restoreModSourceDirs(prefs: android.content.SharedPreferences) = restoreModSourceDirs(prefs)

internal fun MainViewModel.hasActivePythonOrInstallTask(): Boolean =
    hasActiveInstallTask() || ShizukuManager.scanRunning || PrepackService.progress.value != null

internal fun MainViewModel.applyProcessInstallSnapshot(snapshot: ProcessInstallRegistry.Snapshot) {
    _installJobs.value = snapshot.jobs
    _finalInstallResult.value = snapshot.finalResult
    _moveState.value = snapshot.moveState
    _isConversionQueueOpen.value = snapshot.isConversionQueueOpen
    _canCancelInstallBatch.value = snapshot.canCancelInstallBatch
    batchStartTimeMs = snapshot.batchStartTimeMs
    synchronized(unfinishedBackups) {
        unfinishedBackups.clear()
        unfinishedBackups.addAll(snapshot.unfinishedBackups)
    }
}

internal fun MainViewModel.runDeferredRescanIfReady() {
    if (!deferredRescanAfterActiveTask) return
    if (hasActivePythonOrInstallTask()) return
    deferredRescanAfterActiveTask = false
    if (modSourceDirs.value.isNotEmpty()) {
        rescanAllModSources(preserveSelection = true)
    } else {
        prewarmPcExclusiveCatalog()
    }
}

internal fun MainViewModel.attachProcessTaskObservers() {
    ProcessInstallRegistry.registerAttachedUi(this)
    val initial = ProcessInstallRegistry.snapshot.value
    var mirroredForeignOwnerId = 0L
    if (initial.hasDisplayState && initial.ownerId != vmInstanceId) {
        applyProcessInstallSnapshot(initial)
        mirroredForeignOwnerId = initial.ownerId
    }
    var lastSeenCompletedEpoch = initial.completedEpoch
    viewModelScope.launch {
        ProcessInstallRegistry.snapshot.collect { snap ->
            if (snap.ownerId != vmInstanceId) {
                when {
                    snap.ownerId != 0L -> {
                        applyProcessInstallSnapshot(snap)
                        mirroredForeignOwnerId = snap.ownerId
                    }
                    mirroredForeignOwnerId != 0L -> {
                        applyProcessInstallSnapshot(snap)
                        mirroredForeignOwnerId = 0L
                    }
                }
            }
            if (snap.completedEpoch > lastSeenCompletedEpoch) {
                lastSeenCompletedEpoch = snap.completedEpoch
                if (snap.ownerId != vmInstanceId) {
                    markBundleCleanStatesDirty()
                    if (snap.lastCommitReplacedFiles) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { refreshBundleCleanStates() }
                            withContext(Dispatchers.Main) {
                                refreshInstallStates()
                                refreshBackupUsage()
                            }
                        }
                    } else {
                        refreshPcExclusiveActiveCount()
                    }
                    runDeferredRescanIfReady()
                }
            }
        }
    }

    if (ShizukuManager.scanRunning && _bundleScanState.value is BundleScanState.Idle) {
        val live = ScanService.scanProgress.value
        _bundleScanState.value = if (live != null) {
            BundleScanState.Scanning(
                currentIndex = live.currentIndex,
                totalCount = live.total,
                currentBundle = live.bundleName,
                progressMessage = live.message
            )
        } else {
            BundleScanState.Scanning(
                currentIndex = -1, totalCount = -1, currentBundle = "", progressMessage = "正在建立文件索引"
            )
        }
    }
    viewModelScope.launch {
        ScanService.scanProgress.collect { p ->
            if (p != null && (ShizukuManager.scanRunning || _bundleScanState.value is BundleScanState.Scanning)) {
                _bundleScanState.value = BundleScanState.Scanning(
                    currentIndex = p.currentIndex,
                    totalCount = p.total,
                    currentBundle = p.bundleName,
                    progressMessage = p.message
                )
            }
        }
    }
    viewModelScope.launch {
        ScanService.scanRunResult.collect { outcome ->
            if (outcome == null || _bundleScanState.value !is BundleScanState.Scanning) return@collect
            when (outcome) {
                is ScanRun.Finished -> {
                    ShizukuManager.markScanRunning(false)
                    _bundleScanState.value = BundleScanState.Finished(
                        scannedCount = outcome.scanned,
                        failedCount = outcome.failed,
                        message = "扫描完成：成功 ${outcome.scanned} 个，失败 ${outcome.failed} 个。"
                    )
                    markBundleCleanStatesDirty()
                    finishInitialization()
                }
                is ScanRun.Failed -> {
                    ShizukuManager.markScanRunning(false)
                    _bundleScanState.value = BundleScanState.Failed(outcome.message)
                    runDeferredRescanIfReady()
                }
            }
        }
    }
}

/** 预解包结束（进度由非空变回 null）后刷新缓存用量。
 *  解包循环在前台服务里，服务够不到 ViewModel，只能由这边观察它的进度收尾。 */
internal fun MainViewModel.watchPrepackCompletion() {
    viewModelScope.launch {
        var wasRunning = false
        PrepackService.progress.collect { p ->
            val running = p != null
            if (wasRunning && !running) {
                refreshPreviewCacheUsage()
                runDeferredRescanIfReady()
            }
            wasRunning = running
        }
    }
}

/** 旧版账本一条记录含多个 modUris 却只有一个 familyKey，还原不出 uri 与 familyKey
 *  的对应关系，没法安全迁移，只能丢弃重建。账本仅是记账：清空不动游戏里的实际
 *  文件；装过的 mod 会暂时显示成「被其他工具改过」，重装一次即恢复。 */
internal fun MainViewModel.migrateLegacyLedgerIfNeeded() {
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
internal fun MainViewModel.startAsyncInitialization(context: Context) {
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

            if (hadLocalCharacters && hasActivePythonOrInstallTask()) {
                Log.i("MainViewModel", "后台任务进行中，暂缓联网刷新角色表，优先恢复任务状态")
                deferredRescanAfterActiveTask = true
            } else {
                val updateStatus = characterRepository.updateCharacterData(_selectedQuality.value)
                val charactersWereRefreshed = (updateStatus == "SUCCESS" && hadLocalCharacters)
                if (!hadLocalCharacters || updateStatus == "SUCCESS") {
                    // 首次启动（空模板，必须等下载完才有得读）或刚换新版本（重读）
                    refreshCharacterNames()
                }

                requiresDeferredInitialization = checkShizukuInitialization(context, charactersWereRefreshed)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e("MainViewModel", "Error during initialization", e)
        }
        if (!requiresDeferredInitialization) finishInitialization()
    }
}

internal suspend fun MainViewModel.checkShizukuInitialization(context: Context, charactersWereRefreshed: Boolean = false) : Boolean {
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

internal fun MainViewModel.supplementShizukuInitialization() {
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

internal fun MainViewModel.setUseAstcImpl(useAstc: Boolean) {
    _useAstc.value = useAstc
    settingsRepository.setUseAstc(useAstc)
    settingsRepository.setAstcPromptDecided(true)
}

internal fun MainViewModel.setBackupOriginalsImpl(enabled: Boolean) {
    _backupOriginals.value = enabled
    settingsRepository.setBackupOriginals(enabled)
}

internal fun MainViewModel.setDynamicColorImpl(enabled: Boolean) {
    _dynamicColor.value = enabled
    settingsStore.put(mapOf(SettingsRepository.KEY_DYNAMIC_COLOR to enabled))
}

internal fun MainViewModel.refreshCharacterNames() {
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
 * 启动后把全部角色头像补进本地缓存。**不阻塞扫描**：自己在后台协程里跑，
 * 初始化那两步该怎么走还怎么走。
 *
 * 只认「走过一趟没」：重复调用（初始化收尾、用户点重试）不会叠起来跑，
 * [AvatarRepository.syncAll] 自己也上了锁。
 */
internal fun MainViewModel.prefetchAvatarsImpl() {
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
internal fun MainViewModel.retryAvatarSyncImpl() = prefetchAvatars()

internal fun MainViewModel.dismissLedgerResetNoticeImpl() {
    _ledgerResetNotice.value = null
}

internal fun MainViewModel.dismissLostSourceDirsNoticeImpl() {
    _lostSourceDirsNotice.value = null
}

internal fun MainViewModel.completeOnboardingImpl() {
    _onboardingDone.value = true
    settingsRepository.setOnboardingDone(true)
}

/** 设置里「重看使用引导」。只改内存状态，不动 prefs —— 看完照样算看过。 */
internal fun MainViewModel.replayOnboardingImpl() {
    _onboardingDone.value = false
}

internal fun MainViewModel.setSelectedQualityImpl(quality: String) {
    updateSelectedQuality(quality)
    settingsRepository.setQuality(quality)
}

internal fun MainViewModel.updateSelectedQuality(quality: String) = synchronized(bundleCleanLock) {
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

internal fun MainViewModel.confirmBundleScanImpl() {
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
internal fun MainViewModel.dismissBundleScanImpl() {
    if (_bundleScanState.value is BundleScanState.Scanning) return
    val wasPending = pendingCheckResult != null
    pendingCheckResult = null
    _bundleScanState.value = BundleScanState.Idle
    ScanService.clearRunResult()
    if (wasPending) finishInitialization()
}

internal fun MainViewModel.finishInitialization() {
    _isUpdatingCharacters.value = false
    refreshPcExclusiveActiveCount()
    if (hasActivePythonOrInstallTask()) {
        if (modSourceDirs.value.isNotEmpty()) deferredRescanAfterActiveTask = true
    } else if (modSourceDirs.value.isNotEmpty()) {
        rescanAllModSources()
    } else {
        prewarmPcExclusiveCatalog()
    }
    // 头像预取排在扫描后面触发，但不等它 —— 扫描（Python + 文件遍历）与下几十张
    // 小图谁也不该等谁。此时角色表已经读完，URL 拼得出来。
    prefetchAvatars()
    // 启动自动检查更新：静默、24h 一次、有新版弹框
    _initializationCompleted.value = true
    // 清上次更新残留的安装包（装完即弃）
    cleanupUpdateApk()
}

internal fun MainViewModel.dismissVersionMismatchWarningImpl() {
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
internal fun MainViewModel.exportLogsImpl() {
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

internal fun MainViewModel.requestGameScanImpl() {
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
                    toast(context, "尚未连接游戏目录访问服务，请先连接内置无线调试或启动 Shizuku")
                is ScanCheck.Failed ->
                    toast(context, "读取游戏资源目录失败：请确认游戏已安装且无线调试或 Shizuku 已连接就绪")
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

internal fun MainViewModel.setSearchActiveImpl(isActive: Boolean) {
    _isSearchActive.value = isActive
    if (!isActive) {
        _searchQuery.value = ""
        persistFilterState()
    }
}

internal fun MainViewModel.onSearchQueryChangedImpl(query: String) {
    _searchQuery.value = query
    persistFilterState()
}

internal fun MainViewModel.toggleModSelectionImpl(modUri: Uri) {
    _selectedMods.value = if (modUri in _selectedMods.value) _selectedMods.value - modUri else _selectedMods.value + modUri
}

/** 列表内（筛选后）可装条目的全选/取消全选。以「筛选结果是否已全选」为切换依据，
 *  不看整体选中数 —— 否则筛出 2 项时永远判不全选，点一下变成「再加一遍」。 */
internal fun MainViewModel.toggleSelectAllImpl() {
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
internal fun MainViewModel.toggleSelectAllForUrisImpl(uris: Set<Uri>) {
    if (uris.isEmpty()) return
    val current = _selectedMods.value
    val inGroup = current.intersect(uris)
    _selectedMods.value = if (inGroup.size == uris.size) current - uris else current + uris
}

/** 同一 bundle 分组的全选/取消全选（只认该组内可装条目）。 */
internal fun MainViewModel.toggleSelectAllForGroupImpl(groupHash: String) {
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
internal fun MainViewModel.toggleSelection(uris: Set<Uri>) {
    if (uris.isEmpty()) return
    val current = _selectedMods.value
    _selectedMods.value =
        if (current.intersect(uris).size == uris.size) current - uris
        else current + uris
}

internal fun MainViewModel.refreshShizukuReadiness() : Boolean {
    val available = ShizukuManager.isAvailable()
    synchronized(bundleCleanLock) {
        if (_shizukuReady.value != available) markBundleCleanStatesDirty()
        _shizukuReady.value = available
    }
    return available
}

internal fun MainViewModel.reconcileOnShizukuConnect() {
    val available = refreshShizukuReadiness()
    if (available) {
        if (_recoveryVerdict.value is OperationJournalStore.RecoveryVerdict.PendingReconciliation) {
            launchAutomaticReconciliation()
        }
        supplementShizukuInitialization()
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
internal fun MainViewModel.recheckShizukuImpl() : Boolean {
    markBundleCleanStatesDirty()
    val available = refreshShizukuReadiness()
    if (!hasActiveInstallTask() && _moveState.value is MoveState.Failed) resetMoveState()
    if (available) supplementShizukuInitialization()
    val updatedResult = _finalInstallResult.value?.copy(shizukuAvailable = available)
    _finalInstallResult.value = updatedResult
    if (_installJobs.value.isNotEmpty() || updatedResult != null || _moveState.value !is MoveState.Idle) {
        publishInstallSnapshot()
    }
    (_uninstallState.value as? UninstallState.Finished)?.let { finished ->
        _uninstallState.value = finished.copy(shizukuAvailable = available)
    }
    return available
}

/** Toast 统一走 application context：更新可能跑过界面销毁那一刻。 */
internal fun MainViewModel.toast(context: Context, text: String) {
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

/** 启动时清掉上次更新留下的安装包（装完就没用了，白占几十 MB）。 */
internal fun MainViewModel.cleanupUpdateApkImpl() {
    viewModelScope.launch(Dispatchers.IO) {
        // Serialize with UpdateRepository.startApkDownload, which also locks this instance.
        synchronized(updateRepository) {
            if (!updateRepository.hasActiveDownload() && updateRepository.downloadedApkFile() == null) {
                updateRepository.updateDir().listFiles()?.forEach { it.delete() }
            }
        }
    }
}
