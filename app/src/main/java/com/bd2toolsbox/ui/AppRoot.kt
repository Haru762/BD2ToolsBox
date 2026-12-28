package com.bd2toolsbox.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.BundleScanState
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.PreviewState
import com.bd2toolsbox.data.model.UninstallState
import com.bd2toolsbox.di.rememberUiRepositories
import com.bd2toolsbox.feature.cdk.CdkViewModel
import com.bd2toolsbox.feature.update.UpdateViewModel
import com.bd2toolsbox.ui.components.GlassBackdropHost
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassDropdownMenu
import com.bd2toolsbox.ui.components.LiquidGlassIconButton
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LiquidSegmentedSwitch
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import com.bd2toolsbox.ui.components.LocalModalBlurState
import com.bd2toolsbox.ui.components.ModalBlurState
import com.bd2toolsbox.ui.components.RecoveryBanner
import com.bd2toolsbox.ui.components.TaskProgressPanel
import com.bd2toolsbox.ui.components.WallpaperBackdrop
import com.bd2toolsbox.ui.components.liquidGlass
import com.bd2toolsbox.ui.dialogs.*
import com.bd2toolsbox.ui.i18n.LocalEffectiveLanguage
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.screens.CdkScreen
import com.bd2toolsbox.ui.screens.CharacterFilter
import com.bd2toolsbox.ui.screens.CharacterScreen
import com.bd2toolsbox.ui.screens.CharacterSheet
import com.bd2toolsbox.ui.screens.GuideScreen
import com.bd2toolsbox.ui.screens.ModRoute
import com.bd2toolsbox.ui.screens.OnboardingScreen
import com.bd2toolsbox.ui.screens.SkinEntry
import com.bd2toolsbox.ui.screens.WorkbenchSheet
import com.bd2toolsbox.ui.screens.buildCharacterEntries
import com.bd2toolsbox.ui.screens.buildSkinEntries
import com.bd2toolsbox.ui.theme.BD2ModManagerTheme
import com.bd2toolsbox.ui.viewmodel.GuideViewModel
import com.bd2toolsbox.ui.viewmodel.MainViewModel
import com.bd2toolsbox.utils.SafManager

/**
 * 根 UI 装配（T33）。
 *
 * 从 `MainActivity` 搬出来的那一大块：主题、壁纸背景层、三个顶层页面
 * 与全部弹层。**它只做装配** —— 业务状态都在 ViewModel，路由状态在
 * [TopLevelNavState]，需要 Android 系统的动作通过 [AppSystemHandoffs] 回调出去。
 *
 * 这样 `MainActivity` 回到「Android 入口 + 系统交接」：注册广播、边到边、
 * 启动 ViewModel、Shizuku 授权，然后把这一棵 UI 挂上去。
 */
@Stable
class AppSystemHandoffs(
    /** 拉起系统安装器装已下载的更新包（要 Activity 的 startActivity 与授权页）。 */
    val installUpdateApk: () -> Unit,
    /** 将已校验的更新包另存到系统公共 Download 目录（OEM 安装器受限时的兜底）。 */
    val exportUpdateApk: () -> Unit = {},
    /** 重查 Shizuku 并给即时反馈（要 Toast 与 Shizuku 静态门面）。 */
    val recheckShizuku: () -> Unit,
)

@Composable
fun AppRoot(
    viewModel: MainViewModel,
    guideViewModel: GuideViewModel,
    cdkViewModel: CdkViewModel,
    updateViewModel: UpdateViewModel,
    handoffs: AppSystemHandoffs,
) {
    val context = LocalContext.current
    val characterMetaRepository = rememberUiRepositories().characterMetaRepository()
    val startupRedeemNotice by cdkViewModel.startupRedeemNotice.collectAsStateWithLifecycle()
    LaunchedEffect(startupRedeemNotice) {
        startupRedeemNotice?.let { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
            cdkViewModel.consumeStartupRedeemNotice()
        }
    }

    // 取色开关、配色预设、壁纸与界面语言都会让整个树重组，所以在这一层收集
    val dynamicColor by viewModel.dynamicColor.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
    val sysConfig = LocalConfiguration.current
    val effectiveLanguage = remember(appLanguage, sysConfig) {
        I18n.updateSystemLocale(sysConfig.locales[0])
        I18n.setUserLanguage(appLanguage)
        I18n.effective()
    }
    val wallpaperUri by viewModel.wallpaperUri.collectAsStateWithLifecycle()
    val wallpaperScrim by viewModel.wallpaperScrim.collectAsStateWithLifecycle()

    BD2ModManagerTheme(
        themeMode = themeMode,
        dynamicColor = dynamicColor,
        theme = appTheme
        // 主题语义色仍然不透明，透明度由壁纸与玻璃组件各自管理。
    ) {
        val modalBlurState = remember { ModalBlurState() }
        CompositionLocalProvider(
            LocalModalBlurState provides modalBlurState,
            LocalEffectiveLanguage provides effectiveLanguage,
            content = {
                var uninstallConfirmationTarget by remember { mutableStateOf<String?>(null) }
                var removeModTarget by remember { mutableStateOf<ModInfo?>(null) }
                var removeSkinTarget by remember { mutableStateOf<SkinEntry?>(null) }
                var renameTarget by remember { mutableStateOf<ModInfo?>(null) }
                var deleteFolderTarget by remember { mutableStateOf<ModInfo?>(null) }
                var showUnpackDialog by remember { mutableStateOf(false) }
                var showBackupManage by remember { mutableStateOf(false) }
                var showDirsManage by remember { mutableStateOf(false) }

                val modSourceDirLauncher = rememberLauncherForActivityResult(
                    contract = SafManager.PickDirectoryWithSpecialAccess(),
                    onResult = { uri ->
                        if (uri != null) {
                            viewModel.addModSourceDir(context, uri).let { added ->
                                // 选了个已记住目录的下级时列表不会变。不说一句的话，
                                // 用户只看到「点了没反应」，会以为选目录失败了。
                                if (!added) Toast.makeText(
                                    context,
                                    I18n.tr(
                                        "这个目录已经在列表里（或已被上层目录覆盖）",
                                        "This folder is already added (or covered by a parent folder)"
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            // T62：媒体隔离标记没建成时如实告知（混合用途根被拒、
                            // 只读授权、provider 改写文件名等）。成功与「已存在」不出声。
                            viewModel.mediaExclusionNotice.value?.let { notice ->
                                Toast.makeText(context, I18n.localizeRuntimeNonNull(notice), Toast.LENGTH_LONG).show()
                                viewModel.clearMediaExclusionNotice()
                            }
                        }
                    }
                )

                // 壁纸选图。用 OpenDocument 而不是 GetContent —— 只有前者拿得到
                // 可持久化的 URI，后者给的是一次性权限，重启后就读不到图了。
                val wallpaperLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument(),
                    onResult = { uri -> if (uri != null) viewModel.setWallpaper(uri) }
                )

                // 通知权限（Android 13+）。批量预解包靠前台服务保活，而前台服务要有通知
                // 才看得见进度。刻意不在启动时就要 —— 放在点「批量预解包」时请求，
                // 用户才能把弹窗和它的用途对上。拒绝也不拦：任务照跑，只是没有进度条。
                val notificationPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                    onResult = { /* 允许与否都继续 */ }
                )
                fun ensureNotificationPermission() {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
                    val granted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                            PackageManager.PERMISSION_GRANTED
                    if (!granted) notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }

                // T33：当前页和全局设置面板在配置变更后保留。
                val nav = rememberTopLevelNavState()
                val settingsOpen = nav.settingsOpen
                val guideDetail by guideViewModel.detail.collectAsStateWithLifecycle()
                val hidePrimaryChrome =
                    nav.tab == TopLevelTab.GUIDES && guideDetail !is GuideViewModel.DetailState.Closed

                // 返回键只关「盖在最上面那一层」（设置面板）。三个 tab 是平级的，
                // 在别的 tab 上按返回直接退出 App 才符合直觉。
                BackHandler(enabled = nav.settingsOpen) { nav.closeSettings() }

                // 三个 tab 共用的「打开设置」动作：先刷一遍各缓存的占用数，
                // 弹层里的数值才是当下的
                val openSettings = {
                    viewModel.refreshBackupUsage()
                    viewModel.refreshPreviewCacheUsage()
                    viewModel.refreshSpineRuntimeUsage()
                    nav.openSettings()
                    Unit
                }

                // 「按角色」是新的默认视图：用户关心的是某个角色有没有 mod，
                // 而不是它处在哪个加工阶段。「全部」保留原来的平铺列表 ——
                // 批量多选转换要用它，认不出角色的 mod 也只能在那里看到。
                var byCharacter by rememberSaveable { mutableStateOf(true) }
                var openedCharacter by rememberSaveable { mutableStateOf<String?>(null) }
                val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()

                val modSourceDirs by viewModel.modSourceDirs.collectAsStateWithLifecycle()
                val pcExclusiveActiveCount by viewModel.pcExclusiveActiveCount.collectAsStateWithLifecycle()

                // 顶栏、角色页和任务中心共用同一份实时进度。
                val showTaskCenter by viewModel.showTaskCenter.collectAsStateWithLifecycle()
                val installJobs by viewModel.installJobs.collectAsStateWithLifecycle()
                val finalResult by viewModel.finalInstallResult.collectAsStateWithLifecycle()
                val moveState by viewModel.moveState.collectAsStateWithLifecycle()
                val isConversionQueueOpen by viewModel.isConversionQueueOpen.collectAsStateWithLifecycle()
                val uninstallState by viewModel.uninstallState.collectAsStateWithLifecycle()
                val modScanProgress by viewModel.modScanProgress.collectAsStateWithLifecycle()
                val prepackProgress by viewModel.prepackProgress.collectAsStateWithLifecycle()
                val previewState by viewModel.previewState.collectAsStateWithLifecycle()
                val bundleScanState by viewModel.bundleScanState.collectAsStateWithLifecycle()
                val taskSummary = rememberTaskCenterSummary(
                    installJobs = installJobs,
                    finalResult = finalResult,
                    moveState = moveState,
                    uninstallState = uninstallState,
                    bundleScanState = bundleScanState,
                    prepackProgress = prepackProgress,
                    modScanProgress = modScanProgress,
                    previewState = previewState
                )
                val queuedModUris = remember(installJobs) {
                    installJobs.asSequence()
                        .filter { it.status is JobStatus.Pending || it.status is JobStatus.Downloading || it.status is JobStatus.Installing }
                        .flatMap { it.job.modsToInstall.asSequence() }
                        .map { it.uri.toString() }
                        .toSet()
                }
                val queuedTargetHashes = remember(installJobs) {
                    installJobs.asSequence()
                        .filter { it.status is JobStatus.Pending || it.status is JobStatus.Downloading || it.status is JobStatus.Installing }
                        .filter { it.job.modsToInstall.isEmpty() }
                        .map { it.job.hashedName }
                        .toSet()
                }
                var prepackHidden by rememberSaveable { mutableStateOf(false) }
                var previewHidden by rememberSaveable { mutableStateOf(false) }
                var bundleScanHidden by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(bundleScanState) {
                    if (bundleScanState !is BundleScanState.Scanning) bundleScanHidden = false
                }

                val initDone by viewModel.initializationCompleted.collectAsStateWithLifecycle()
                LaunchedEffect(initDone) {
                    if (initDone) updateViewModel.checkForUpdates(auto = true)
                }
                val hotfixAppliedSeq by updateViewModel.hotfixAppliedSeq.collectAsStateWithLifecycle()
                LaunchedEffect(hotfixAppliedSeq) {
                    if (hotfixAppliedSeq > 0) viewModel.rescanAllModSources()
                }
                LaunchedEffect(Unit) {
                    com.bd2toolsbox.feature.preview.PreviewVariantBridge.installRequests.collect { req ->
                        ensureNotificationPermission()
                        viewModel.installFromPreviewRequest(context, req.uriString, req.bakedSpineSkin)
                    }
                }
                val recovery by viewModel.recoveryDispositions.collectAsStateWithLifecycle()
                var recoveryDismissed by rememberSaveable { mutableStateOf(false) }

                var topChromeHeightPx by remember { mutableIntStateOf(0) }
                var bottomChromeHeightPx by remember { mutableIntStateOf(0) }
                val safeDrawing = WindowInsets.safeDrawing
                val safePadding = safeDrawing.asPaddingValues()
                val ime = WindowInsets.ime
                val density = LocalDensity.current
                val chromePadding = if (hidePrimaryChrome) safePadding else remember(safePadding, density, ime) {
                    object : PaddingValues by PaddingValues(0.dp) {
                        override fun calculateTopPadding() =
                            maxOf(safePadding.calculateTopPadding(), with(density) { topChromeHeightPx.toDp() })

                        // The scene already ends above the keyboard when it is open.
                        override fun calculateBottomPadding() = with(density) {
                            val bottom = maxOf(safePadding.calculateBottomPadding(), bottomChromeHeightPx.toDp())
                            (bottom - ime.getBottom(this).toDp()).coerceAtLeast(0.dp)
                        }
                    }
                }

                val onboardingDone by viewModel.onboardingDone.collectAsStateWithLifecycle()
                val modalBackdropBlur = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val modalBlurRadius by animateDpAsState(
                        targetValue = if (modalBlurState.isBlurred) 22.dp else 0.dp,
                        label = "modalBackdropBlur",
                    )
                    Modifier.graphicsLayer {
                        val radius = modalBlurRadius
                        renderEffect = if (radius > 0.5.dp) {
                            val px = radius.toPx()
                            RenderEffect.createBlurEffect(px, px, Shader.TileMode.CLAMP).asComposeRenderEffect()
                        } else null
                    }
                } else Modifier

                CompositionLocalProvider(
                    LocalGlassChromePadding provides chromePadding,
                    LocalContentColor provides MaterialTheme.colorScheme.onBackground
                ) {
                    GlassBackdropHost(
                        modifier = Modifier.fillMaxSize().then(modalBackdropBlur),
                        wallpaper = { WallpaperBackdrop(uri = wallpaperUri, scrim = wallpaperScrim) },
                        scene = {
                            val sceneInsets = if (hidePrimaryChrome) Modifier else Modifier
                                .windowInsetsPadding(safeDrawing.only(WindowInsetsSides.Horizontal))
                                .imePadding()
                            Box(Modifier.fillMaxSize().then(sceneInsets).consumeWindowInsets(chromePadding)) {
                                when (nav.tab) {
                                    TopLevelTab.GUIDES -> GuideScreen(
                                        guideViewModel,
                                        onOpenSettings = openSettings,
                                        taskCenterAction = {
                                            TaskCenterTopButton(
                                                summary = taskSummary,
                                                showLabel = false,
                                                onClick = viewModel::openTaskCenter
                                            )
                                        }
                                    )
                                    TopLevelTab.CDK -> CdkScreen(cdkViewModel)
                                    TopLevelTab.MODS -> Column(modifier = Modifier.fillMaxSize()) {
                                        val allMods by viewModel.modsList.collectAsStateWithLifecycle()

                                        // 左右滑切换 按角色 ↔ 全部：HorizontalPager 自带平滑翻页
                                        // 动画 + 手势，跟引导页同一套组件。0=按角色 1=全部。
                                        val pagerState = rememberPagerState(
                                            initialPage = if (byCharacter) 0 else 1,
                                            pageCount = { 2 }
                                        )
                                        // 页面滑完同步 byCharacter（分段控件的高亮跟着走）
                                        LaunchedEffect(pagerState.currentPage) {
                                            byCharacter = pagerState.currentPage == 0
                                        }
                                        // 点分段控件时驱动 pager 滑过去（动画）
                                        LaunchedEffect(byCharacter) {
                                            val target = if (byCharacter) 0 else 1
                                            if (pagerState.currentPage != target) {
                                                pagerState.animateScrollToPage(target)
                                            }
                                        }
                                        HorizontalPager(
                                            state = pagerState,
                                            modifier = Modifier.fillMaxSize()
                                        ) { page ->
                                            if (page == 0) {
                                                val characters by viewModel.allCharacterNames.collectAsStateWithLifecycle()
                                                val npcCharacters by viewModel.npcCharacterNames.collectAsStateWithLifecycle()
                                                val avatarSyncFailed by viewModel.avatarSyncFailed.collectAsStateWithLifecycle()
                                                val entries = remember(characters, npcCharacters, allMods) {
                                                    buildCharacterEntries(characters, npcCharacters, allMods)
                                                }
                                                val costumeNames = remember(allMods, characterMetaRepository) {
                                                    buildMap<String, MutableSet<String>> {
                                                        allMods.forEach { mod ->
                                                            val name = mod.character.trim()
                                                            if (mod.costume.isNotBlank()) {
                                                                getOrPut(name) { mutableSetOf() }.add(mod.costume)
                                                            }
                                                            val costumeCn = (
                                                                characterMetaRepository.forFileId(mod.resolvedFamilyKey)
                                                                    ?: characterMetaRepository.forDatingId(mod.resolvedFamilyKey)
                                                                    ?: characterMetaRepository.forCharacterAndCostume(
                                                                        mod.character,
                                                                        mod.costume
                                                                    )
                                                                )?.costumeCn
                                                            if (!costumeCn.isNullOrBlank()) {
                                                                getOrPut(name) { mutableSetOf() }.add(costumeCn)
                                                            }
                                                        }
                                                    }
                                                }
                                                CharacterScreen(
                                                    entries = entries,
                                                    filter = CharacterFilter.ALL,
                                                    onPickCharacter = { openedCharacter = it },
                                                    searchQuery = searchQuery,
                                                    costumeNamesByCharacter = costumeNames,
                                                    avatarSyncFailed = avatarSyncFailed,
                                                    onRetryAvatarSync = { viewModel.retryAvatarSync() },
                                                    onOpenPcExclusive = null
                                                )
                                            } else {  // page == 1，全部视图
                                                // T28：Route 负责采集与装配，Screen 只读 state + 发 events。
                                                ModRoute(
                                                    viewModel = viewModel,
                                                    // 不按加工阶段过滤：两类混排，与「按角色」视图口径一致
                                                    kindFilter = null,
                                                    onSelectModSource = { modSourceDirLauncher.launch(Unit) },
                                                    onUninstallRequest = { hash -> uninstallConfirmationTarget = hash },
                                                    onRemoveModRequest = { mod ->
                                                        removeSkinTarget = null
                                                        removeModTarget = mod
                                                    },
                                                    onRenameRequest = { mod -> renameTarget = mod },
                                                    onDeleteFolderRequest = { mod -> deleteFolderTarget = mod },
                                                    onInstallConverted = { mods ->
                                                        // 转换/装入现在挂在前台服务上（防止放着不管被系统回收），
                                                        // 前台服务要有通知才看得见进度，所以这里顺手请求一次。
                                                        // 拒绝也不拦：任务照跑，只是通知栏里看不到。
                                                        ensureNotificationPermission()
                                                        viewModel.installConvertedBundles(context, mods)
                                                    },
                                                    onRequestNotification = { ensureNotificationPermission() },
                                                    onBackupManageRequest = {
                                                        viewModel.refreshBackupUsage()
                                                        showBackupManage = true
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        overlays = {
                            if (!hidePrimaryChrome) {
                                Column(
                                    Modifier.align(Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .onSizeChanged { topChromeHeightPx = it.height }
                                        .windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(
                                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                                            )
                                        )
                                ) {
                                    when (nav.tab) {
                                        TopLevelTab.GUIDES -> Unit // GuideScreen owns its browse header.
                                        TopLevelTab.CDK -> AppTopBar {
                                            PageTopBar(
                                                onSettings = openSettings,
                                                taskSummary = taskSummary,
                                                onOpenTaskCenter = viewModel::openTaskCenter
                                            )
                                        }
                                        TopLevelTab.MODS -> AppTopBar {
                                            ModsTopBar(
                                                viewModel = viewModel,
                                                searchQuery = searchQuery,
                                                byCharacter = byCharacter,
                                                onViewChange = { byCharacter = it },
                                                onSettings = openSettings,
                                                directoryCount = modSourceDirs.size,
                                                onAddFolder = { modSourceDirLauncher.launch(Unit) },
                                                onManageFolders = { showDirsManage = true },
                                                onRescan = { viewModel.rescanAllModSources() },
                                                taskSummary = taskSummary,
                                                pcExclusiveActiveCount = pcExclusiveActiveCount,
                                                onOpenPcExclusive = {
                                                    ensureNotificationPermission()
                                                    viewModel.openPcExclusiveDialog()
                                                }
                                            )
                                        }
                                    }

                                    if (!recoveryDismissed) {
                                        RecoveryBanner(
                                            dispositions = recovery,
                                            onDismiss = { recoveryDismissed = true },
                                            // T25：正文一直让用户去用「核对并修复记录」，此前却没有入口。
                                            // 不在点击瞬间把 recoveryDismissed 置 true：修复成功后
                                            // recoveryDispositions 清空横幅会自然消失；若因未启动 Shizuku
                                            // 等原因失败，保留横幅以便用户启动 Shizuku 后再次点击。
                                            onReconcile = {
                                                viewModel.reconcilePendingInstalls()
                                            }
                                        )
                                    }
                                    val scan = bundleScanState as? BundleScanState.Scanning
                                    val hiddenTaskTitle = when {
                                        bundleScanHidden && scan != null ->
                                            if (scan.totalCount > 0 && scan.currentIndex >= 0) {
                                                tr(
                                                    "正在建立文件索引 (${scan.currentIndex + 1}/${scan.totalCount})",
                                                    "Indexing game bundles (${scan.currentIndex + 1}/${scan.totalCount})"
                                                )
                                            } else tr("正在建立文件索引", "Indexing game bundles")
                                        prepackHidden && prepackProgress != null -> tr("预解包进行中", "Pre-unpacking in progress")
                                        previewHidden && previewState is PreviewState.Preparing -> tr("预览准备中", "Preparing preview")
                                        else -> null
                                    }
                                    if (hiddenTaskTitle != null) {
                                        TaskProgressPanel(
                                            title = hiddenTaskTitle,
                                            modifier = Modifier
                                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                                .clickable(
                                                    onClickLabel = tr("后台任务中心", "Background Task Center"),
                                                    onClick = viewModel::openTaskCenter
                                                ),
                                            collapsed = true,
                                            onToggleCollapse = viewModel::openTaskCenter
                                        )
                                    }
                                }
                                AppBottomBar(
                                    nav = nav,
                                    modifier = Modifier.align(Alignment.BottomCenter)
                                        .onSizeChanged { bottomChromeHeightPx = it.height }
                                )
                            }
                            if (!onboardingDone) {
                                OnboardingScreen(
                                    // 复用主界面的选择器；选完就真的记住了。
                                    onPickFolder = { modSourceDirLauncher.launch(Unit) },
                                    onRecheckShizuku = handoffs.recheckShizuku,
                                    onFinish = { viewModel.completeOnboarding() }
                                )
                            }
                        }
                    )
                }

                // 角色卡片
                openedCharacter?.let { name ->
                    val allMods by viewModel.modsList.collectAsStateWithLifecycle()
                    val cacheEpoch by viewModel.variantCacheEpoch.collectAsStateWithLifecycle()
                    val variantAliases by viewModel.variantAliases.collectAsStateWithLifecycle()
                    val customVariantTags by viewModel.customVariantTags.collectAsStateWithLifecycle()
                    val skins = remember(name, allMods, variantAliases, effectiveLanguage) {
                        buildSkinEntries(name, allMods, variantAliases)
                    }
                    val fastCachedUris = remember(name, skins, cacheEpoch) {
                        viewModel.cachedFastSwitchUrisFor(skins.flatMap { it.allVariantPrimaryMods() })
                    }
                    CharacterSheet(
                        characterName = name,
                        entries = skins,
                        onPreview = { mod -> viewModel.prepareAndShowPreview(context, mod) },
                        onPreviewWithVariants = { mod, siblings ->
                            viewModel.prepareAndShowPreview(context, mod, siblings)
                        },
                        onRenameVariant = { mod, newAlias ->
                            viewModel.updateVariantAlias(mod, newAlias)
                        },
                        customVariantTags = customVariantTags,
                        onAddCustomTag = { tag -> viewModel.addCustomVariantTag(tag) },
                        onRemoveCustomTag = { tag -> viewModel.removeCustomVariantTag(tag) },
                        fastCachedUris = fastCachedUris,
                        onInstall = { e ->
                            ensureNotificationPermission()
                            viewModel.installSingle(context, e.converted, e.source)
                        },
                        onInstallBatch = { picked ->
                            ensureNotificationPermission()
                            // 和列表页的 FAB 同一套判断：全是已转换产物就直拷进游戏目录，
                            // 只要掺了 PC 源就整批走转换 —— 那条路本来就会复用已有产物。
                            val allConverted = picked.all { it.onlyConverted || it.hasConverted }
                            if (allConverted) {
                                viewModel.installConvertedBundles(context, picked.map { it.converted!! })
                            } else {
                                viewModel.startRepackFor(context, picked.map { it.primary })
                            }
                        },
                        onRemove = { mod ->
                            openedCharacter = null
                            removeSkinTarget = null
                            removeModTarget = mod
                        },
                        onDismiss = { openedCharacter = null },
                        onRemoveEntry = { entry ->
                            openedCharacter = null
                            removeSkinTarget = entry
                            removeModTarget = entry.primary
                        },
                        queuedModUris = queuedModUris,
                        queuedTargetHashes = queuedTargetHashes,
                        activeTaskLabel = taskSummary.shortStatus.takeIf { taskSummary.isRunning || taskSummary.needsAttention },
                        onOpenTaskCenter = { viewModel.openTaskCenter() }
                    )
                }

                if (settingsOpen) {
                    WorkbenchSheet(
                        viewModel = viewModel,
                        updateViewModel = updateViewModel,
                        onOpenPcExclusive = {
                            nav.closeSettings()
                            ensureNotificationPermission()
                            viewModel.openPcExclusiveDialog()
                        },
                        onUninstallAll = { nav.closeSettings(); viewModel.prepareUninstallAll() },
                        onUnpackTool = { nav.closeSettings(); showUnpackDialog = true },
                        onRecheckShizuku = { handoffs.recheckShizuku() },
                        onPrepack = {
                            nav.closeSettings()
                            ensureNotificationPermission()
                            viewModel.preparePrepack()
                        },
                        onPickWallpaper = {
                            // 弹层不关：选完图回来能立刻看到效果、还能接着拖滑块
                            wallpaperLauncher.launch(arrayOf("image/*"))
                        },
                        onReplayOnboarding = {
                            nav.closeSettings()
                            viewModel.replayOnboarding()
                        },
                        onDismiss = { nav.closeSettings() },
                        onManageBackups = {
                            nav.closeSettings()
                            viewModel.refreshBackupUsage()
                            showBackupManage = true
                        },
                        onClearWikiCache = { guideViewModel.clearGuideCache() },
                    )
                }

                val lostDirs by viewModel.lostSourceDirsNotice.collectAsStateWithLifecycle()
                LostSourceDirsDialog(
                    dirs = lostDirs,
                    onDismiss = { viewModel.dismissLostSourceDirsNotice() },
                    onReselect = { modSourceDirLauncher.launch(Unit) }
                )

                val ledgerNotice by viewModel.ledgerResetNotice.collectAsStateWithLifecycle()
                val recoveryVerdict by viewModel.recoveryVerdict.collectAsStateWithLifecycle()
                val hasPendingRecovery =
                    recoveryVerdict is com.bd2toolsbox.core.storage.OperationJournalStore.RecoveryVerdict.PendingReconciliation
                LedgerResetDialog(
                    notice = ledgerNotice,
                    onDismiss = { viewModel.dismissLedgerResetNotice() },
                    onReconcile = if (hasPendingRecovery) {
                        { viewModel.reconcilePendingInstalls() }
                    } else null,
                    onDiscard = if (hasPendingRecovery) {
                        { viewModel.discardPendingRecovery() }
                    } else null
                )

                val overwritePlan by viewModel.convertedOverwritePlan.collectAsStateWithLifecycle()
                ConvertedOverwriteDialog(
                    plan = overwritePlan,
                    onConfirm = { viewModel.confirmConvertedOverwrite(context) },
                    onDismiss = { viewModel.dismissConvertedOverwritePlan() }
                )

                val prepackPlan by viewModel.prepackPlan.collectAsStateWithLifecycle()
                PrepackPlanDialog(
                    plan = prepackPlan,
                    onConfirm = { viewModel.startPrepack() },
                    onDismiss = { viewModel.dismissPrepackPlan() }
                )

                // 检查更新：只在「设置 → 高级」里手动点，结果落在这一个弹窗上。
                // 「去下载」跳系统浏览器到 release 页，App 自己不下载不安装。
                val latestRelease by updateViewModel.latestRelease.collectAsStateWithLifecycle()
                val updateDownloadProgress by updateViewModel.downloadProgress.collectAsStateWithLifecycle()
                UpdateDialog(
                    release = latestRelease,
                    downloadProgress = updateDownloadProgress,
                    onDownload = { release ->
                        // 应用进程内流式直下：实时展示进度条，完成后自动切到「安装」框
                        updateViewModel.downloadUpdate(release)
                    },
                    onCancelDownload = { updateViewModel.cancelUpdateDownload() },
                    onIgnore = { version -> updateViewModel.ignoreUpdateVersion(version) },
                    onDismiss = { updateViewModel.dismissUpdate() }
                )

                // 无骨架 mod 的静态贴图查看（预览的兜底路径）
                val staticImages by viewModel.staticPreviewImages.collectAsStateWithLifecycle()
                ImageViewerDialog(
                    imagePaths = staticImages,
                    onDismiss = { viewModel.dismissStaticPreview() }
                )

                // 下载完成后的安装确认。安装要拉系统安装器与未知来源授权，
                // 都需要 Activity 上下文，动作在 Activity 层做。
                val updateApkReady by updateViewModel.updateApkReady.collectAsStateWithLifecycle()
                UpdateReadyDialog(
                    apkName = updateApkReady,
                    onInstall = { handoffs.installUpdateApk() },
                    onExportToDownloads = { handoffs.exportUpdateApk() },
                    onDismiss = { updateViewModel.dismissUpdateReady() }
                )

                // 任务结束（progress 变 null）时复位，否则收起来一次之后，
                // 下次点「批量预解包」就再也看不到进度框了。
                LaunchedEffect(prepackProgress == null) {
                    if (prepackProgress == null) prepackHidden = false
                }
                PrepackProgressDialog(
                    progress = if (prepackHidden || showTaskCenter) null else prepackProgress,
                    onCancel = { viewModel.cancelPrepack() },
                    onHide = { prepackHidden = true }
                )

                val pcExclusiveState by viewModel.pcExclusiveState.collectAsStateWithLifecycle()
                PcExclusiveDialog(
                    state = pcExclusiveState,
                    onToggleCensorCloud = { viewModel.setPcExclusiveIncludeCensorCloud(it) },
                    onToggleSkipModded = { viewModel.setPcExclusiveSkipModdedBundles(it) },
                    onInstall = {
                        ensureNotificationPermission()
                        viewModel.startInstallPcExclusive(context)
                    },
                    onRestore = {
                        ensureNotificationPermission()
                        viewModel.startRestorePcExclusive(context)
                    },
                    onRetry = { viewModel.refreshPcExclusiveDialog() },
                    onDismiss = { viewModel.dismissPcExclusiveDialog() },
                )

                val uninstallPlan by viewModel.uninstallPlan.collectAsStateWithLifecycle()
                UninstallAllDialog(
                    plan = uninstallPlan,
                    onConfirm = { viewModel.uninstallAll(context) },
                    onDismiss = { viewModel.dismissUninstallPlan() }
                )

                if (showBackupManage) {
                    val backupOn by viewModel.backupOriginals.collectAsStateWithLifecycle()
                    val backupUsage by viewModel.backupUsage.collectAsStateWithLifecycle()
                    val purgeResult by viewModel.backupPurgeResult.collectAsStateWithLifecycle()
                    BackupManageDialog(
                        enabled = backupOn,
                        usage = backupUsage,
                        onToggle = { viewModel.setBackupOriginals(it) },
                        onConfirmClear = { confirmedFingerprint ->
                            // T44：确认后**复核目标集合** —— 确认期间新产生的备份不删，
                            // 指纹变了就把这次确认作废（界面会退回确认步骤重新问一次）。
                            val current = viewModel.backupFingerprint()
                            if (confirmedFingerprint != current) {
                                android.util.Log.i(
                                    "BackupPurge",
                                    "目标集合在确认后发生变化，已作废本次确认"
                                )
                                Toast.makeText(
                                    context,
                                    I18n.tr(
                                        "备份内容刚刚发生变化，请重新确认清空",
                                        "Backups changed just now. Please confirm clearing again."
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                viewModel.clearBackups()
                            }
                        },
                        blocker = viewModel.backupPurgeBlocker(),
                        result = purgeResult,
                        onAcknowledgeResult = { viewModel.clearBackupPurgeResult() },
                        onDismiss = { showBackupManage = false },
                        currentFingerprint = { viewModel.backupFingerprint() }
                    )
                }

                if (showDirsManage) {
                    val allModsForDirs by viewModel.modsList.collectAsStateWithLifecycle()
                    ModSourceDirsDialog(
                        dirs = modSourceDirs,
                        mods = allModsForDirs,
                        // 框不关：加完一个还能接着加下一个，也能立刻看到它带进来几个 mod
                        onAdd = { modSourceDirLauncher.launch(Unit) },
                        onRemove = { viewModel.removeModSourceDir(it) },
                        onDismiss = { showDirsManage = false }
                    )
                }

                // T43：收起只改展示 —— 准备任务照跑，横幅里有重开入口。
                LaunchedEffect(previewState) {
                    if (previewState !is PreviewState.Preparing) previewHidden = false
                }
                PreviewProgressDialog(
                    state = if (previewHidden || showTaskCenter) PreviewState.Idle else previewState,
                    onDismiss = { viewModel.dismissPreviewState() },
                    onHide = { previewHidden = true }
                )

                val showInstallDialog by viewModel.showInstallDialog.collectAsStateWithLifecycle()
                val canCancelInstallBatch by viewModel.canCancelInstallBatch.collectAsStateWithLifecycle()

                if (showInstallDialog && !showTaskCenter) {
                    ParallelInstallDialog(
                        installJobs = installJobs,
                        finalResult = finalResult,
                        moveState = moveState,
                        onMoveToGame = { viewModel.moveFilesToGame() },
                        onRecheckShizuku = { handoffs.recheckShizuku() },
                        onDismiss = { viewModel.closeInstallDialog() },
                        onHideToBackground = { viewModel.hideInstallDialog() },
                        canCancel = canCancelInstallBatch,
                        onCancel = { viewModel.cancelInstallBatch() }
                    )
                }

                UninstallDialog(
                    state = if (showTaskCenter) UninstallState.Idle else uninstallState,
                    moveState = moveState,
                    onMoveToGame = { viewModel.moveFilesToGame() },
                    onRecheckShizuku = { handoffs.recheckShizuku() },
                    onDismiss = { viewModel.resetUninstallState() }
                )

                UninstallConfirmationDialog(
                    targetHash = uninstallConfirmationTarget,
                    onConfirm = { hash ->
                        viewModel.initiateUninstall(context, hash)
                        uninstallConfirmationTarget = null
                    },
                    onDismiss = {
                        uninstallConfirmationTarget = null
                    }
                )

                RemoveModConfirmationDialog(
                    mod = removeModTarget,
                    onConfirm = { mod ->
                        val skin = removeSkinTarget
                        val hash = skin?.targetHash
                        if (skin != null && hash != null) {
                            val uris = skin.allMemberUris()
                            viewModel.removeModUrisFromBundle(context, hash, uris)
                        } else {
                            viewModel.removeSingleMod(context, mod)
                        }
                        removeSkinTarget = null
                        removeModTarget = null
                    },
                    onDismiss = {
                        removeSkinTarget = null
                        removeModTarget = null
                    }
                )

                RenameModDialog(
                    mod = renameTarget,
                    currentAlias = renameTarget?.targetHash?.let { viewModel.aliasOf(it) } ?: "",
                    onConfirm = { mod, alias ->
                        viewModel.setModAlias(mod, alias)
                        renameTarget = null
                    },
                    onDismiss = { renameTarget = null }
                )

                DeleteFolderConfirmationDialog(
                    mod = deleteFolderTarget,
                    onConfirm = { mod ->
                        viewModel.deleteModFolder(context, mod) { _, msg ->
                            Toast.makeText(context, I18n.localizeRuntimeNonNull(msg), Toast.LENGTH_SHORT).show()
                        }
                        deleteFolderTarget = null
                    },
                    onDismiss = { deleteFolderTarget = null }
                )

                if (showUnpackDialog) {
                    val unpackState by viewModel.unpackState.collectAsStateWithLifecycle()
                    val unpackInputFile by viewModel.unpackInputFile.collectAsStateWithLifecycle()
                    UnpackDialog(
                        unpackState = unpackState,
                        inputFile = unpackInputFile,
                        onSetInputFile = { viewModel.setUnpackInputFile(it) },
                        onInitiateUnpack = { viewModel.initiateUnpack(context) },
                        onResetState = { viewModel.resetUnpackState() },
                        onDismiss = { showUnpackDialog = false }
                    )
                }

                // 「合并 Spine」的 UI 入口已移除（转换时 repacker 本就会自动合并超出的贴图页），
                // 所以这里不再挂 MergeSpineDialog。ViewModel 侧的 initiateMerge/mergeState 保留着，
                // 将来若要放进高级菜单可直接复用。

                val showVersionMismatch by viewModel.showVersionMismatchWarning.collectAsStateWithLifecycle()
                if (showVersionMismatch) {
                    VersionMismatchWarningDialog(
                        onDismiss = { viewModel.dismissVersionMismatchWarning() }
                    )
                }

                val gameRunningWarning by viewModel.gameRunningWarning.collectAsStateWithLifecycle()
                GameRunningWarningDialog(
                    warning = gameRunningWarning,
                    onForceStopAndProceed = { viewModel.forceStopGameAndProceed(context) },
                    onProceedAnyway = { viewModel.proceedDespiteGameRunning() },
                    onDismiss = { viewModel.dismissGameRunningWarning() }
                )

                val astcRecommendationWarning by viewModel.astcRecommendationWarning.collectAsStateWithLifecycle()
                AstcRecommendationDialog(
                    warning = astcRecommendationWarning,
                    onEnableAndProceed = { viewModel.enableAstcAndProceed() },
                    onKeepOffAndProceed = { viewModel.keepAstcOffAndProceed() },
                    onDismiss = { viewModel.dismissAstcRecommendation() }
                )

                BundleScanDialog(
                    state = if (showTaskCenter || (bundleScanHidden && bundleScanState is BundleScanState.Scanning)) {
                        BundleScanState.Idle
                    } else bundleScanState,
                    onConfirm = { viewModel.confirmBundleScan() },
                    onDismiss = { viewModel.dismissBundleScan() },
                    onHide = { bundleScanHidden = true }
                )

                if (showTaskCenter) {
                    TaskCenterSheet(
                        summary = taskSummary,
                        installJobs = installJobs,
                        finalResult = finalResult,
                        moveState = moveState,
                        isConversionQueueOpen = isConversionQueueOpen,
                        uninstallState = uninstallState,
                        bundleScanState = bundleScanState,
                        prepackProgress = prepackProgress,
                        modScanProgress = modScanProgress,
                        previewState = previewState,
                        onDismiss = {
                            viewModel.hideInstallDialog()
                            if (prepackProgress != null) prepackHidden = true
                            if (previewState is PreviewState.Preparing) previewHidden = true
                            if (bundleScanState is BundleScanState.Scanning) bundleScanHidden = true
                            viewModel.closeTaskCenter()
                        },
                        onClearCompleted = {
                            viewModel.clearCompletedInstallHistory()
                            if (uninstallState is UninstallState.Finished || uninstallState is UninstallState.Failed) {
                                viewModel.resetUninstallState()
                            }
                            if (bundleScanState is BundleScanState.Finished || bundleScanState is BundleScanState.Failed) {
                                viewModel.dismissBundleScan()
                            }
                        },
                        onRemovePendingJob = { viewModel.removePendingInstallJob(it) },
                        onMoveToGame = { viewModel.moveFilesToGame() },
                        onRecheckShizuku = handoffs.recheckShizuku,
                        onResetUninstall = viewModel::resetUninstallState,
                        onConfirmBundleScan = viewModel::confirmBundleScan,
                        onDismissBundleScan = viewModel::dismissBundleScan,
                        onCancelPrepack = viewModel::cancelPrepack,
                        onDismissPreview = viewModel::dismissPreviewState,
                        canCancelInstall = canCancelInstallBatch,
                        onCancelInstall = viewModel::cancelInstallBatch
                    )
                }
            }
        )
    }
}

@Composable
private fun AppTopBar(content: @Composable () -> Unit) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(22.dp),
        elevation = GlassElevation.Floating
    ) {
        Box(Modifier.padding(horizontal = 6.dp)) {
            content()
        }
    }
}

@Composable
private fun TopBarRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(50.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun PageTopBar(
    onSettings: () -> Unit,
    taskSummary: TaskCenterSummary,
    onOpenTaskCenter: () -> Unit
) {
    BoxWithConstraints {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val showAutoLabel = !(taskSummary.isRunning || taskSummary.needsAttention) ||
            maxWidth >= 340.dp * fontScale
        TopBarRow {
            Text(
                tr("兑换码", "Redeem Codes"),
                modifier = Modifier.padding(start = 8.dp, end = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            if (showAutoLabel) {
                LiquidGlassPill(contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                    Text(tr("自动兑换", "Auto Redeem"), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                TaskCenterTopButton(summary = taskSummary, showLabel = true, onClick = onOpenTaskCenter)
            }
            SettingsGear(onSettings)
        }
    }
}

@Composable
private fun ModFolderMenu(
    directoryCount: Int,
    unverifiedCount: Int,
    onAdd: () -> Unit,
    onManage: () -> Unit,
    onRescan: () -> Unit,
    onRetryValidation: () -> Unit
) {
    val hasDirectories = directoryCount > 0
    val hasUnverified = unverifiedCount > 0
    var expanded by remember(hasDirectories, hasUnverified) { mutableStateOf(false) }
    Box {
        ToolbarButton(
            icon = Icons.Default.FolderOpen,
            label = tr("mod 文件夹", "Mod Folders"),
            active = expanded,
            onClick = { if (hasDirectories || hasUnverified) expanded = true else onAdd() }
        )
        if (hasUnverified) {
            Badge(
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp),
                containerColor = MaterialTheme.colorScheme.tertiary
            )
        }
        LiquidGlassDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(tr("添加 Mod 文件夹", "Add Mod Folder")) },
                leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                onClick = { expanded = false; onAdd() }
            )
            if (hasDirectories) {
                DropdownMenuItem(
                    text = { Text(tr("管理文件夹（$directoryCount）", "Manage Folders ($directoryCount)")) },
                    leadingIcon = { Icon(Icons.Default.Tune, null) },
                    onClick = { expanded = false; onManage() }
                )
                DropdownMenuItem(
                    text = { Text(tr("重新扫描目录", "Rescan Folders")) },
                    leadingIcon = { Icon(Icons.Default.Refresh, null) },
                    onClick = { expanded = false; onRescan() }
                )
            }
            if (hasUnverified) {
                DropdownMenuItem(
                    text = { Text(tr("重试联网校验（$unverifiedCount）", "Retry Online Validation ($unverifiedCount)")) },
                    leadingIcon = { Icon(Icons.Default.WifiOff, null) },
                    onClick = { expanded = false; onRetryValidation() }
                )
            }
        }
    }
}

@Composable
private fun ModsTopBar(
    viewModel: MainViewModel,
    searchQuery: String,
    byCharacter: Boolean,
    onViewChange: (Boolean) -> Unit,
    onSettings: () -> Unit,
    directoryCount: Int,
    onAddFolder: () -> Unit,
    onManageFolders: () -> Unit,
    onRescan: () -> Unit,
    taskSummary: TaskCenterSummary,
    pcExclusiveActiveCount: Int,
    onOpenPcExclusive: () -> Unit
) {
    val searchActive by viewModel.isSearchActive.collectAsStateWithLifecycle()
    val unverifiedCount by viewModel.unverifiedModCount.collectAsStateWithLifecycle()

    BoxWithConstraints {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val showPcLabel = maxWidth >= 244.dp + 120.dp * fontScale
        val separateViewSwitch = maxWidth < 210.dp + 104.dp * fontScale

        Column(Modifier.fillMaxWidth()) {
            TopBarRow {
                ModFolderMenu(
                    directoryCount = directoryCount,
                    unverifiedCount = unverifiedCount,
                    onAdd = onAddFolder,
                    onManage = onManageFolders,
                    onRescan = onRescan,
                    onRetryValidation = viewModel::retryCatalogValidation
                )
                ToolbarButton(
                    icon = if (searchActive) Icons.Default.Close else Icons.Default.Search,
                    label = if (searchActive) tr("收起搜索", "Close Search") else tr("搜索", "Search"),
                    active = searchActive,
                    onClick = { viewModel.setSearchActive(!searchActive) }
                )
                if (separateViewSwitch) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        ModsViewSwitch(byCharacter, onViewChange)
                    }
                }
                PcExclusiveAction(pcExclusiveActiveCount, showPcLabel, onOpenPcExclusive)
                TaskCenterTopButton(summary = taskSummary, showLabel = false, onClick = viewModel::openTaskCenter)
                SettingsGear(onSettings)
            }
            if (separateViewSwitch) {
                Box(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ModsViewSwitch(byCharacter, onViewChange)
                }
            }
            if (searchActive) {
                ModSearchField(
                    query = searchQuery,
                    placeholder = if (byCharacter) {
                        tr("搜索角色名或皮肤", "Search character or costume")
                    } else {
                        tr("搜索 Mod 名称、角色或皮肤", "Search mod name, character, or costume")
                    },
                    onQueryChange = viewModel::onSearchQueryChanged,
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun PcExclusiveAction(activeCount: Int, showLabel: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (showLabel && activeCount == 0) {
        LiquidGlassPill(active = true, contentColor = colors.primary, onClick = onClick) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(tr("PC独占", "PC Excl."), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    } else {
        Box {
            LiquidGlassIconButton(
                onClick = onClick,
                modifier = Modifier.size(42.dp),
                shape = CircleShape,
                active = true,
                contentColor = colors.primary
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = if (activeCount > 0) {
                        tr("PC独占，已生效 $activeCount", "PC Exclusive ($activeCount active)")
                    } else {
                        tr("PC独占", "PC Exclusive")
                    },
                    modifier = Modifier.size(20.dp)
                )
            }
            if (activeCount > 0) {
                Badge(
                    modifier = Modifier.align(Alignment.TopEnd).clearAndSetSemantics {},
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                ) {
                    Text(if (activeCount > 99) "99+" else activeCount.toString())
                }
            }
        }
    }
}

@Composable
private fun ModSearchField(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth()
            .liquidGlass(CircleShape, GlassElevation.Subtle, colors.surfaceContainerHigh.copy(alpha = 0.7f))
            .focusRequester(focusRequester),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        singleLine = true,
        decorationBox = { field ->
            Row(
                modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Search, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    field()
                }
            }
        }
    )
}

@Composable
private fun ModsViewSwitch(byCharacter: Boolean, onViewChange: (Boolean) -> Unit) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val switchWidth = if (isEnUi()) 114.dp * fontScale else 104.dp * fontScale
    LiquidSegmentedSwitch(
        items = listOf(true, false),
        selected = byCharacter,
        onSelect = onViewChange,
        modifier = Modifier.width(switchWidth),
        elevation = GlassElevation.Subtle,
        height = 42.dp,
    ) { characterView, _ ->
        Text(
            if (characterView) tr("按角色", "Chars") else tr("全部", "All"),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToolbarButton(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    LiquidGlassIconButton(
        onClick = onClick,
        modifier = Modifier.size(42.dp),
        shape = CircleShape,
        active = active
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun SettingsGear(onClick: () -> Unit = {}) {
    ToolbarButton(Icons.Default.Settings, label = tr("设置", "Settings"), onClick = onClick)
}

@Composable
private fun AppBottomBar(nav: TopLevelNavState, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
            )
            .padding(horizontal = 32.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        LiquidSegmentedSwitch(
            items = TopLevelTab.entries,
            selected = nav.tab,
            onSelect = nav::select,
            modifier = Modifier.widthIn(max = 316.dp).fillMaxWidth(),
            height = 52.dp,
        ) { tab, selected ->
            val (label, icon) = when (tab) {
                TopLevelTab.MODS -> "Mods" to Icons.Default.GridView
                TopLevelTab.GUIDES -> "Wiki" to Icons.AutoMirrored.Filled.MenuBook
                TopLevelTab.CDK -> tr("兑换码", "Redeem") to Icons.Default.CardGiftcard
            }
            val iconScale by animateFloatAsState(
                targetValue = if (selected) 1.08f else 1f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
                label = "bottomBarIconScale",
            )
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp).graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
