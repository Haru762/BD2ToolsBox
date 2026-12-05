package com.bd2toolsbox.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.PreviewState
import com.bd2toolsbox.feature.cdk.CdkViewModel
import com.bd2toolsbox.feature.update.UpdateViewModel
import com.bd2toolsbox.ui.components.RecoveryBanner
import com.bd2toolsbox.ui.components.TaskProgressPanel
import com.bd2toolsbox.ui.components.WallpaperBackdrop
import com.bd2toolsbox.ui.dialogs.*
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
 * 从 `MainActivity` 搬出来的那一大块：主题、壁纸背景层、Scaffold、三个顶层页面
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
    val startupRedeemNotice by cdkViewModel.startupRedeemNotice.collectAsStateWithLifecycle()
    LaunchedEffect(startupRedeemNotice) {
        startupRedeemNotice?.let { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
            cdkViewModel.consumeStartupRedeemNotice()
        }
    }

            // 取色开关、配色预设、壁纸都会让整个主题重组，所以在这一层收集
            val dynamicColor by viewModel.dynamicColor.collectAsStateWithLifecycle()
            val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            val wallpaperUri by viewModel.wallpaperUri.collectAsStateWithLifecycle()
            val wallpaperScrim by viewModel.wallpaperScrim.collectAsStateWithLifecycle()

            BD2ModManagerTheme(
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                theme = appTheme
                // T40：不再把 background/surface 抽透明。全局 ColorScheme 恒不透明，
                // 壁纸由下面的独立背景层展示，内容区用不透明底色。
            ) {
                // 壁纸铺在所有内容之下。放在 Theme 之内是为了拿到 colorScheme
                // 算遮罩色 —— 遮罩必须跟着配色走，否则换了主题色壁纸上会压着一层
                // 不搭的灰。
                WallpaperBackdrop(uri = wallpaperUri, scrim = wallpaperScrim)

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
                                    "这个目录已经在列表里（或已被上层目录覆盖）",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            // T62：媒体隔离标记没建成时如实告知（混合用途根被拒、
                            // 只读授权、provider 改写文件名等）。成功与「已存在」不出声。
                            viewModel.mediaExclusionNotice.value?.let { notice ->
                                Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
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
                var characterFilter by rememberSaveable { mutableStateOf(CharacterFilter.ALL) }

                val modSourceUri by viewModel.modSourceDirectoryUri.collectAsStateWithLifecycle()
                val modSourceDirs by viewModel.modSourceDirs.collectAsStateWithLifecycle()
                val pcExclusiveActiveCount by viewModel.pcExclusiveActiveCount.collectAsStateWithLifecycle()

                // T43：进行中任务的「收起」开关与进度源。声明在 Scaffold **之前** ——
                // 内容区顶部的重开横幅（Scaffold 的 content lambda 里）要看得见它们。
                val prepackProgress by viewModel.prepackProgress.collectAsStateWithLifecycle()
                val previewState by viewModel.previewState.collectAsStateWithLifecycle()
                var prepackHidden by rememberSaveable { mutableStateOf(false) }
                var previewHidden by rememberSaveable { mutableStateOf(false) }

                Scaffold(
                    // T40：有壁纸时根容器透明，让底下的 WallpaperBackdrop 在页头露出来；
                    // 无壁纸时直接用主题 background，确保顶栏与状态栏底色始终与当前明暗主题一致。
                    containerColor = if (wallpaperUri != null) Color.Transparent
                        else MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    // T46：内容区自己避让系统栏与刘海。以前只有 topBar 里的
                    // statusBarsPadding()，内容区靠 Scaffold 的默认 padding 兜 ——
                    // 刘海（displayCutout）与横屏时的侧边系统栏没被算进去。
                    contentWindowInsets = WindowInsets.safeDrawing,
                    topBar = {
                        AppTopBar(hasWallpaper = wallpaperUri != null) {
                            when (nav.tab) {
                                TopLevelTab.GUIDES -> PageTopBar(
                                    title = "Wiki",
                                    subtitle = "来自 GameKee 棕色尘埃2分区",
                                    onSettings = openSettings
                                )
                                TopLevelTab.CDK -> PageTopBar(
                                    title = "兑换码",
                                    subtitle = "来自 GameKee · 兑换奖励直发游戏邮箱",
                                    onSettings = openSettings
                                )
                                TopLevelTab.MODS -> ModsTopBar(
                                    viewModel = viewModel,
                                    byCharacter = byCharacter,
                                    onViewChange = { byCharacter = it },
                                    characterFilter = characterFilter,
                                    onFilterChange = { characterFilter = it },
                                    onSettings = openSettings
                                ) {
                                    var folderMenu by remember { mutableStateOf(false) }
                                    Box {
                                        ToolbarButton(
                                            icon = Icons.Default.FolderOpen,
                                            label = "mod 文件夹",
                                            active = folderMenu,
                                            onClick = { folderMenu = true }
                                        )
                                        DropdownMenu(
                                            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.extraSmall),
                                            expanded = folderMenu,
                                            onDismissRequest = { folderMenu = false }
                                        ) {
                                            DropdownMenuItem(
                                                // 不再叫「更换」：现在是往已记住的目录里再添一个，
                                                // 旧的不会被顶掉。
                                                text = { Text(if (modSourceUri == null) "打开 mod 文件夹" else "添加 mod 文件夹") },
                                                leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                                                onClick = { folderMenu = false; modSourceDirLauncher.launch(Unit) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("管理文件夹（${modSourceDirs.size}）") },
                                                leadingIcon = { Icon(Icons.Default.Tune, null) },
                                                enabled = modSourceDirs.isNotEmpty(),
                                                onClick = { folderMenu = false; showDirsManage = true }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("重新扫描") },
                                                leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                                enabled = modSourceUri != null,
                                                onClick = {
                                                    folderMenu = false
                                                    viewModel.rescanAllModSources()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        if (pcExclusiveActiveCount > 0) {
                                                            "官方 PC 独占（已生效 $pcExclusiveActiveCount）"
                                                        } else {
                                                            "官方 PC 独占与反和谐"
                                                        }
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Default.AutoAwesome,
                                                        null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                    )
                                                },
                                                onClick = {
                                                    folderMenu = false
                                                    ensureNotificationPermission()
                                                    viewModel.openPcExclusiveDialog()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("建立文件索引") },
                                                leadingIcon = { Icon(Icons.Default.FindInPage, null) },
                                                onClick = {
                                                    folderMenu = false
                                                    ensureNotificationPermission()
                                                    viewModel.requestGameScan()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("导出日志") },
                                                leadingIcon = { Icon(Icons.Default.BugReport, null) },
                                                onClick = {
                                                    folderMenu = false
                                                    viewModel.exportLogs()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("回到首页重选") },
                                                leadingIcon = { Icon(Icons.Default.Close, null) },
                                                enabled = modSourceUri != null,
                                                onClick = { folderMenu = false; viewModel.clearModSourceDirectory() }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    bottomBar = {
                        AppBottomBar(nav, hasWallpaper = wallpaperUri != null)
                    }
                    ) { padding ->
                        // 有壁纸时内容区保持透明，由底层 WallpaperBackdrop + 可调 scrim 遮罩负责背景与可读性；
                        // 无壁纸时底层 WallpaperBackdrop 与 Scaffold 已提供不透明的 MaterialTheme.colorScheme.background。
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding)
                                // T46：软键盘弹出时把内容顶上去，否则底部的
                                // 「添加账号」「提交」这类输入与按钮会被键盘盖住。
                                // 用 imePadding 而不是 adjustResize：本 Activity 是
                                // edge-to-edge，窗口不会自己缩，得由 insets 驱动。
                                .imePadding()
                        ) {
                            // T43：进行中的任务被收起后，这里给出**统一的重开入口**。
                            // 它只改展示，绝不取消任务或释放仍使用的 Binder。
                            val prepackRunning by viewModel.prepackProgress.collectAsStateWithLifecycle()
                            val previewRunning by viewModel.previewState.collectAsStateWithLifecycle()
                            val activeTitle = when {
                                prepackRunning != null -> "预解包进行中"
                                previewRunning is PreviewState.Preparing -> "预览准备中"
                                else -> null
                            }
                            val collapsed = when {
                                prepackRunning != null -> prepackHidden
                                previewRunning is PreviewState.Preparing -> previewHidden
                                else -> false
                            }
                            // T25：启动恢复处置的可见结论。此前 recoveryDispositions
                            // 只被算出来、没有任何界面消费 —— 用户永远看不到
                            // 「上次操作被打断 / 待核对 / 记录读不出来」。
                            // T32：初始化完成后把「自动检查更新」转交给 UpdateViewModel
                // （ViewModel 之间不互相注入）。
                val initDone by viewModel.initializationCompleted.collectAsStateWithLifecycle()
                LaunchedEffect(initDone) {
                    if (initDone) updateViewModel.checkForUpdates(auto = true)
                }

                val recovery by viewModel.recoveryDispositions.collectAsStateWithLifecycle()
                            var recoveryDismissed by rememberSaveable { mutableStateOf(false) }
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
                            if (activeTitle != null && collapsed) {
                                TaskProgressPanel(
                                    title = activeTitle,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    collapsed = true,
                                    onToggleCollapse = {
                                        prepackHidden = false
                                        previewHidden = false
                                    }
                                )
                            }
                            when (nav.tab) {
                                TopLevelTab.GUIDES -> GuideScreen(guideViewModel)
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
                                        Column(Modifier.fillMaxSize()) {
                                            if (avatarSyncFailed && entries.isNotEmpty()) {
                                                AvatarRetryNotice { viewModel.retryAvatarSync() }
                                            }
                                            Box(Modifier.weight(1f)) {
                                                CharacterScreen(
                                                    entries = entries,
                                                    filter = characterFilter,
                                                    onPickCharacter = { openedCharacter = it },
                                                    pcExclusiveActiveCount = pcExclusiveActiveCount,
                                                    onOpenPcExclusive = {
                                                        ensureNotificationPermission()
                                                        viewModel.openPcExclusiveDialog()
                                                    }
                                                )
                                            }
                                        }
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
                    }

                // 角色卡片
                openedCharacter?.let { name ->
                    val allMods by viewModel.modsList.collectAsStateWithLifecycle()
                    val skins = remember(name, allMods) { buildSkinEntries(name, allMods) }
                    CharacterSheet(
                        characterName = name,
                        entries = skins,
                        onPreview = { mod -> viewModel.prepareAndShowPreview(context, mod) },
                        onInstall = { e ->
                            openedCharacter = null
                            ensureNotificationPermission()
                            viewModel.installSingle(context, e.converted, e.source)
                        },
                        onInstallBatch = { picked ->
                            openedCharacter = null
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
                        }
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
                UpdateDialog(
                    release = latestRelease,
                    onDownload = { release ->
                        // 应用内下载：架构按本机自动选，进度看通知栏，
                        // 完成后由下载广播接回并弹「安装」框
                        updateViewModel.downloadUpdate(release)
                        updateViewModel.dismissUpdate()
                    },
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
                    onDismiss = { updateViewModel.dismissUpdateReady() }
                )

                // 任务结束（progress 变 null）时复位，否则收起来一次之后，
                // 下次点「批量预解包」就再也看不到进度框了。
                LaunchedEffect(prepackProgress == null) {
                    if (prepackProgress == null) prepackHidden = false
                }
                PrepackProgressDialog(
                    progress = if (prepackHidden) null else prepackProgress,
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
                    onRetry = { viewModel.openPcExclusiveDialog() },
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
                                    "备份内容刚刚发生变化，请重新确认清空",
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
                    state = if (previewHidden) PreviewState.Idle else previewState,
                    onDismiss = { viewModel.dismissPreviewState() },
                    onHide = { previewHidden = true }
                )

                val showInstallDialog by viewModel.showInstallDialog.collectAsStateWithLifecycle()
                val moveState by viewModel.moveState.collectAsStateWithLifecycle()

                if (showInstallDialog) {
                    val installJobs by viewModel.installJobs.collectAsStateWithLifecycle()
                    val finalResult by viewModel.finalInstallResult.collectAsStateWithLifecycle()
                    ParallelInstallDialog(
                        installJobs = installJobs,
                        finalResult = finalResult,
                        moveState = moveState,
                        onMoveToGame = { viewModel.moveFilesToGame() },
                        onRecheckShizuku = { handoffs.recheckShizuku() },
                        onDismiss = { viewModel.closeInstallDialog() }
                    )
                }

                val uninstallState by viewModel.uninstallState.collectAsStateWithLifecycle()
                UninstallDialog(
                    state = uninstallState,
                    moveState = moveState,
                    onMoveToGame = { viewModel.moveFilesToGame() },
                    onRecheckShizuku = { handoffs.recheckShizuku() },
                    onDismiss = { viewModel.resetUninstallState() }
                )

                // 首次使用的引导。放在最后 = 盖在所有内容（含各种对话框）之上：
                // 新用户第一眼该看到的是「怎么用」，而不是背后那些空列表和提示框。
                val onboardingDone by viewModel.onboardingDone.collectAsStateWithLifecycle()
                if (!onboardingDone) {
                    OnboardingScreen(
                        // 引导里那个「现在就选一个文件夹」直接复用主界面的选择器，
                        // 选完就真的记住了，不是走个过场
                        onPickFolder = { modSourceDirLauncher.launch(Unit) },
                        onFinish = { viewModel.completeOnboarding() }
                    )
                }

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
                            val uris = setOfNotNull(
                                skin.source?.uri?.toString(),
                                skin.converted?.uri?.toString()
                            )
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
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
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

                val bundleScanState by viewModel.bundleScanState.collectAsStateWithLifecycle()
                BundleScanDialog(
                    state = bundleScanState,
                    onConfirm = { viewModel.confirmBundleScan() },
                    onDismiss = { viewModel.dismissBundleScan() }
                )
            }
}

@Composable
private fun AppTopBar(hasWallpaper: Boolean, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.background.copy(alpha = if (hasWallpaper) 0.94f else 1f),
        contentColor = colors.onBackground
    ) {
        Box(
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 8.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun TopBarRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun PageTopBar(
    title: String,
    subtitle: String,
    onSettings: () -> Unit
) {
    TopBarRow {
        Column(
            modifier = Modifier.weight(1f).padding(
                start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp
            )
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        SettingsGear(onSettings)
    }
}

@Composable
private fun ModsTopBar(
    viewModel: MainViewModel,
    byCharacter: Boolean,
    onViewChange: (Boolean) -> Unit,
    characterFilter: CharacterFilter,
    onFilterChange: (CharacterFilter) -> Unit,
    onSettings: () -> Unit,
    folderMenu: @Composable () -> Unit
) {
    val searchActive by viewModel.isSearchActive.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val unverifiedCount by viewModel.unverifiedModCount.collectAsStateWithLifecycle()
    val offlineLabel = if (unverifiedCount > 999) "999+" else unverifiedCount.toString()

    BoxWithConstraints {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val offlineWidth = if (unverifiedCount > 0) {
            maxOf(48.dp, 36.dp + 8.dp * (offlineLabel.length * fontScale))
        } else 0.dp
        val switchWidth = 44.dp + 68.dp * fontScale
        // Reserve room for the character filter even in the all-Mods view, so switching
        // views does not change the toolbar height at the responsive breakpoint.
        val buttonsWidth = 48.dp * 4
        val inlineOffline = maxWidth >= buttonsWidth + offlineWidth
        val inlineSwitch = maxWidth >= buttonsWidth + offlineWidth + switchWidth
        val searchBesideSwitch = !inlineSwitch && inlineOffline && maxWidth >= switchWidth + 112.dp

        Column(Modifier.fillMaxWidth()) {
            TopBarRow {
                folderMenu()
                if (byCharacter) {
                    CharacterFilterMenu(characterFilter, onFilterChange)
                }
                if (unverifiedCount > 0 && inlineOffline) {
                    OfflineValidationPill(unverifiedCount, offlineLabel) {
                        viewModel.retryCatalogValidation()
                    }
                }
                ToolbarButton(
                    icon = if (searchActive) Icons.Default.Close else Icons.Default.Search,
                    label = if (searchActive) "收起搜索" else "搜索",
                    active = searchActive,
                    onClick = {
                        // Only the flat list consumes the search query.
                        if (byCharacter) onViewChange(false)
                        viewModel.setSearchActive(!searchActive)
                    }
                )
                Spacer(Modifier.weight(1f))
                if (inlineSwitch) {
                    ModsViewSwitch(byCharacter, onViewChange)
                }
                SettingsGear(onSettings)
            }
            if (!inlineSwitch) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (unverifiedCount > 0 && !inlineOffline) {
                        OfflineValidationPill(unverifiedCount, offlineLabel) {
                            viewModel.retryCatalogValidation()
                        }
                    }
                    if (searchActive && searchBesideSwitch) {
                        ModSearchField(
                            query = searchQuery,
                            onQueryChange = viewModel::onSearchQueryChanged,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    ModsViewSwitch(byCharacter, onViewChange)
                }
            }
            if (searchActive && !searchBesideSwitch) {
                ModSearchField(
                    query = searchQuery,
                    onQueryChange = viewModel::onSearchQueryChanged,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun CharacterFilterMenu(
    selected: CharacterFilter,
    onSelect: (CharacterFilter) -> Unit
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        ToolbarButton(
            icon = Icons.Default.FilterList,
            label = "筛选",
            active = expanded || selected != CharacterFilter.ALL,
            onClick = { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            CharacterFilter.entries.forEach { filter ->
                DropdownMenuItem(
                    text = {
                        Text(
                            filter.label,
                            color = if (filter.ready) Color.Unspecified
                                else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        if (filter == selected && filter.ready) {
                            Icon(Icons.Default.Check, null)
                        } else {
                            Spacer(Modifier.width(24.dp))
                        }
                    },
                    onClick = {
                        if (filter.ready) {
                            onSelect(filter)
                            expanded = false
                        } else {
                            Toast.makeText(
                                context,
                                "这个筛选还需要一份角色名单（性别 / 联动），暂未启用",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun OfflineValidationPill(count: Int, label: String, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onRetry),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .background(colors.tertiaryContainer, CircleShape)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.WifiOff,
                contentDescription = "$count 个 mod 未联网校验，点按重试",
                modifier = Modifier.size(14.dp),
                tint = colors.onTertiaryContainer
            )
            Spacer(Modifier.width(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onTertiaryContainer,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AvatarRetryNotice(onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "头像加载失败，请检查网络",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun ModSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth().clip(CircleShape).background(colors.surfaceContainerHigh),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        singleLine = true,
        decorationBox = { field ->
            Box(
                modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        "按名称搜索...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                field()
            }
        }
    )
}

@Composable
private fun ModsViewSwitch(byCharacter: Boolean, onViewChange: (Boolean) -> Unit) {
    Box {
        Box(
            Modifier.matchParentSize()
                .padding(vertical = 5.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
        )
        Row(
            modifier = Modifier.selectableGroup().padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ModsViewOption("按角色", selected = byCharacter, onClick = { onViewChange(true) })
            ModsViewOption("全部", selected = !byCharacter, onClick = { onViewChange(false) })
        }
    }
}

@Composable
private fun ModsViewOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        if (selected) colors.primaryContainer else Color.Transparent,
        label = "modsViewSelection"
    )
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            modifier = Modifier.background(fill, CircleShape)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
    val colors = MaterialTheme.colorScheme
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Box(
            modifier = Modifier.size(40.dp).background(
                color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
                shape = RoundedCornerShape(13.dp)
            ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                modifier = Modifier.size(20.dp),
                tint = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SettingsGear(onClick: () -> Unit = {}) {
    ToolbarButton(Icons.Default.Settings, label = "设置", onClick = onClick)
}

@Composable
private fun AppBottomBar(nav: TopLevelNavState, hasWallpaper: Boolean) {
    val colors = MaterialTheme.colorScheme
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = colors.onPrimaryContainer,
        selectedTextColor = colors.primary,
        indicatorColor = colors.primaryContainer,
        unselectedIconColor = colors.onSurfaceVariant,
        unselectedTextColor = colors.onSurfaceVariant
    )
    Column {
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
        NavigationBar(
            containerColor = colors.surfaceContainerLowest.copy(alpha = if (hasWallpaper) 0.94f else 1f),
            tonalElevation = 0.dp
        ) {
            TopLevelTab.entries.forEach { tab ->
                val (label, icon) = when (tab) {
                    TopLevelTab.MODS -> "Mods" to Icons.Default.GridView
                    TopLevelTab.GUIDES -> "Wiki" to Icons.AutoMirrored.Filled.MenuBook
                    TopLevelTab.CDK -> "兑换码" to Icons.Default.CardGiftcard
                }
                NavigationBarItem(
                    selected = nav.tab == tab,
                    onClick = { nav.select(tab) },
                    colors = itemColors,
                    icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
                    label = { Text(label, maxLines = 1) }
                )
            }
        }
    }
}
