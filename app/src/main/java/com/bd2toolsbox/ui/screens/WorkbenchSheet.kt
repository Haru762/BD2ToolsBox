package com.bd2toolsbox.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.core.i18n.AppLanguage
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ActiveAccessBackend
import com.bd2toolsbox.core.model.CachePurge
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.feature.settings.LicensesScreen
import com.bd2toolsbox.feature.update.UpdateViewModel
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LiquidSegmentedSwitch
import com.bd2toolsbox.ui.components.ShizukuStepState
import com.bd2toolsbox.ui.components.ShizukuWizardSheet
import com.bd2toolsbox.ui.components.WorkbenchIconBadge
import com.bd2toolsbox.ui.components.WorkbenchIconSize
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.components.glassSheetRim
import com.bd2toolsbox.ui.components.rememberAccessReadyState
import com.bd2toolsbox.ui.components.rememberShizukuStepState
import com.bd2toolsbox.ui.dialogs.GlassAlertDialog
import com.bd2toolsbox.ui.dialogs.GlassPrimaryButton
import com.bd2toolsbox.ui.dialogs.GlassSecondaryButton
import com.bd2toolsbox.ui.dialogs.GlassSheetDragHandle
import com.bd2toolsbox.ui.dialogs.formatBytes
import com.bd2toolsbox.ui.theme.AppTheme
import com.bd2toolsbox.ui.viewmodel.MainViewModel
import kotlin.math.roundToInt

/** 设置弹层覆盖当前页面，不改变顶层导航。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkbenchSheet(
    viewModel: MainViewModel,
    updateViewModel: UpdateViewModel,
    @Suppress("UNUSED_PARAMETER")
    onOpenPcExclusive: () -> Unit = { viewModel.openPcExclusiveDialog() },
    onUninstallAll: () -> Unit,
    onUnpackTool: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onPrepack: () -> Unit,
    onPickWallpaper: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onDismiss: () -> Unit,
    onManageBackups: () -> Unit = { viewModel.clearBackups() },
    onClearWikiCache: (() -> Unit)? = null,
) {
    val selectedQuality by viewModel.selectedQuality.collectAsStateWithLifecycle()
    val useAstc by viewModel.useAstc.collectAsStateWithLifecycle()
    val backupOn by viewModel.backupOriginals.collectAsStateWithLifecycle()
    val backupUsage by viewModel.backupUsage.collectAsStateWithLifecycle()
    val dynamicColor by viewModel.dynamicColor.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val appLanguage by viewModel.appLanguage.collectAsStateWithLifecycle()
    val wallpaperUri by viewModel.wallpaperUri.collectAsStateWithLifecycle()
    val wallpaperScrim by viewModel.wallpaperScrim.collectAsStateWithLifecycle()
    val hiddenCount by viewModel.hiddenCount.collectAsStateWithLifecycle()
    val previewCache by viewModel.previewCacheUsage.collectAsStateWithLifecycle()
    val previewPurge by viewModel.previewPurgeResult.collectAsStateWithLifecycle()
    val prepackProgress by viewModel.prepackProgress.collectAsStateWithLifecycle()

    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val context = LocalContext.current
    val updateChecking by updateViewModel.updateChecking.collectAsStateWithLifecycle()
    val betaChannel by updateViewModel.betaChannel.collectAsStateWithLifecycle()
    val accessState by rememberAccessReadyState()
    var showShizukuWizard by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var isPreviewingClarity by remember { mutableStateOf(false) }
    var draggingClarity by remember { mutableStateOf(false) }
    val sliderInteraction = remember { MutableInteractionSource() }
    val isDragged by sliderInteraction.collectIsDraggedAsState()
    val isPressed by sliderInteraction.collectIsPressedAsState()
    val activePreview = wallpaperUri != null && (isDragged || isPressed || draggingClarity)
    LaunchedEffect(activePreview) {
        isPreviewingClarity = activePreview
    }
    LaunchedEffect(wallpaperUri) {
        if (wallpaperUri == null) {
            isPreviewingClarity = false
            draggingClarity = false
        }
    }
    val chromeAlpha by animateFloatAsState(
        targetValue = if (isPreviewingClarity) 0f else 1f,
        animationSpec = tween(180),
        label = "clarityPeekAlpha",
    )
    val unknownLabel = tr("未知", "Unknown")
    val (versionName, versionText) = remember(context, unknownLabel) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val name = info.versionName?.takeIf { it.isNotBlank() }
            name to "${name ?: unknownLabel} (${info.longVersionCode})"
        } catch (_: Exception) {
            null to unknownLabel
        }
    }
    val baseContainer = glassPopupContainerColor()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = Dp.Unspecified,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = baseContainer.copy(alpha = baseContainer.alpha * chromeAlpha),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.16f * chromeAlpha),
        dragHandle = {
            Box(
                Modifier.fillMaxWidth().graphicsLayer { alpha = chromeAlpha }.glassSheetRim(),
                contentAlignment = Alignment.Center,
            ) {
                GlassSheetDragHandle()
            }
        },
    ) {
        ConfigureGlassPopupWindow(dimAmount = 0f, active = !isPreviewingClarity)
        WorkbenchSettingsLayout(
            versionName = versionName,
            onOpenAbout = { showAbout = true },
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .weight(1f, fill = false),
            headerAlpha = chromeAlpha,
        ) {
            SettingsSection(tr("外观与壁纸", "Appearance & Language"), surfaceAlpha = chromeAlpha) {
                Column(Modifier.graphicsLayer { alpha = chromeAlpha }) {
                    SettingsIconRow(
                        title = tr("界面语言", "Language"),
                        icon = Icons.Default.Language,
                        accent = SettingsAccent.BLUE,
                        trailing = { AppLanguagePill(appLanguage, viewModel::setAppLanguage) },
                    )
                    SettingsDivider()
                    SettingsIconRow(
                        title = tr("明暗模式", "Theme Mode"),
                        icon = Icons.Default.Brightness6,
                        accent = SettingsAccent.VIOLET,
                        trailing = { ThemeModePill(themeMode, viewModel::setThemeMode) },
                    )
                    if (dynamicSupported) {
                        SettingsDivider()
                        SettingsSwitchRow(
                            title = tr("跟随系统取色", "Dynamic Color"),
                            icon = Icons.Default.Colorize,
                            accent = SettingsAccent.TEAL,
                            checked = dynamicColor,
                            onCheckedChange = viewModel::setDynamicColor,
                        )
                    }
                    if (!(dynamicColor && dynamicSupported)) {
                        SettingsDivider()
                        val themeLabel = if (isEnUi()) appTheme.labelEn else appTheme.label
                        Text(
                            tr("主题配色 · $themeLabel", "Accent Color · $themeLabel"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = SettingsRowPadding).padding(top = 6.dp),
                        )
                        ThemeSwatches(appTheme, viewModel::setAppTheme)
                    }
                    SettingsDivider()
                    SettingsIconRow(
                        title = tr("背景壁纸", "Wallpaper"),
                        icon = Icons.Default.Wallpaper,
                        accent = SettingsAccent.ROSE,
                        trailing = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SettingsActionPill(
                                    label = if (wallpaperUri == null) tr("选择", "Pick") else tr("更换", "Change"),
                                    onClick = onPickWallpaper,
                                    onClickLabel = tr("选择背景壁纸", "Select wallpaper"),
                                )
                                if (wallpaperUri != null) {
                                    SettingsActionPill(
                                        label = tr("移除", "Remove"),
                                        onClick = { viewModel.setWallpaper(null) },
                                        onClickLabel = tr("移除背景壁纸", "Remove wallpaper"),
                                    )
                                }
                            }
                        },
                    )
                }
                if (wallpaperUri != null) {
                    var sliderClarity by remember(wallpaperScrim) {
                        mutableFloatStateOf((1f - wallpaperScrim).coerceIn(WallpaperClarityRange))
                    }
                    val clarityDesc = tr("壁纸清晰度", "Wallpaper clarity")
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .background(
                                baseContainer.copy(alpha = 0.82f * (1f - chromeAlpha)),
                                RoundedCornerShape(18.dp),
                            )
                            .padding(start = SettingsTextInset, end = SettingsRowPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            tr("清晰度 ${(sliderClarity * 100).roundToInt()}%", "Clarity ${(sliderClarity * 100).roundToInt()}%"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Slider(
                            value = sliderClarity,
                            onValueChange = {
                                draggingClarity = true
                                sliderClarity = it
                                viewModel.previewWallpaperScrim(1f - it)
                            },
                            onValueChangeFinished = {
                                draggingClarity = false
                                viewModel.commitWallpaperScrim()
                            },
                            interactionSource = sliderInteraction,
                            valueRange = WallpaperClarityRange,
                            modifier = Modifier.weight(1f)
                                .height(40.dp)
                                .semantics { contentDescription = clarityDesc },
                        )
                    }
                }
            }

            SettingsSection(tr("Mod 与存储", "Mods & Storage"), modifier = Modifier.graphicsLayer { alpha = chromeAlpha }) {
                SettingsIconRow(
                    title = tr("游戏资源画质", "Game Asset Quality"),
                    icon = Icons.Default.HighQuality,
                    accent = SettingsAccent.BLUE,
                    subtitle = if (selectedQuality == "SD") {
                        tr("当前：标清 SD（自动识别）", "Current: SD (Auto-detected)")
                    } else {
                        tr("当前：高清 HD / FHD（自动识别）", "Current: HD / FHD (Auto-detected)")
                    },
                    trailing = {
                        LiquidSegmentedSwitch(
                            items = listOf("HD", "SD"),
                            selected = selectedQuality,
                            onSelect = viewModel::setSelectedQuality,
                            modifier = Modifier.width(104.dp),
                            elevation = GlassElevation.Subtle,
                        ) { quality, selected ->
                            Text(
                                text = quality,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                )
                SettingsDivider()
                SettingsSwitchRow(
                    title = tr("ASTC 贴图压缩", "ASTC Texture Compression"),
                    icon = Icons.Default.GridOn,
                    accent = SettingsAccent.TEAL,
                    subtitle = tr("减小显存与体积，低内存防闪退", "Reduces VRAM & size on low-RAM devices"),
                    checked = useAstc,
                    onCheckedChange = viewModel::setUseAstc,
                )
                SettingsDivider()
                val autoBackupDesc = tr("原版自动备份", "Auto-backup Pristine Bundles")
                SettingsIconRow(
                    title = autoBackupDesc,
                    icon = Icons.Default.Backup,
                    accent = SettingsAccent.BLUE,
                    subtitle = tr(
                        "已备份 ${backupUsage.second} 项 · ${formatBytes(backupUsage.first)}",
                        "${backupUsage.second} backed up · ${formatBytes(backupUsage.first)}"
                    ),
                    trailing = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (backupUsage.second > 0) {
                                SettingsActionPill(
                                    label = tr("管理", "Manage"),
                                    onClick = onManageBackups,
                                    onClickLabel = tr("管理原版备份", "Manage original backups"),
                                )
                            }
                            Switch(
                                checked = backupOn,
                                onCheckedChange = viewModel::setBackupOriginals,
                                modifier = Modifier.semantics { contentDescription = autoBackupDesc },
                            )
                        }
                    },
                )
                SettingsDivider()
                val progress = prepackProgress
                val hasPreviewCache = previewCache.second > 0 || previewCache.first > 0L
                SettingsIconRow(
                    title = tr("预览缓存", "Preview Cache"),
                    icon = Icons.Default.Layers,
                    accent = SettingsAccent.AMBER,
                    subtitle = tr(
                        "已缓存 ${previewCache.second} 项 · ${formatBytes(previewCache.first)}",
                        "${previewCache.second} cached · ${formatBytes(previewCache.first)}"
                    ),
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsActionPill(
                                label = if (progress == null) tr("预解包", "Pre-unpack") else "${progress.done}/${progress.total}",
                                onClick = onPrepack,
                                enabled = progress == null,
                            )
                            if (hasPreviewCache) {
                                SettingsActionPill(
                                    label = tr("清空", "Clear"),
                                    onClick = viewModel::clearPreviewCache,
                                    onClickLabel = tr("清空预览缓存", "Clear preview cache"),
                                    warning = true,
                                )
                            }
                        }
                    },
                )
                previewPurge?.let { outcome ->
                    if (CachePurge.needsAttention(outcome)) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(start = SettingsTextInset, end = SettingsRowPadding),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                CachePurge.resultText(
                                    outcome,
                                    formatBytes(outcome.remainingBytes),
                                    tr("预览缓存", "preview cache")
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            SettingsActionPill(tr("知道了", "Got It"), viewModel::clearPreviewPurgeResult)
                        }
                    }
                }
                SettingsDivider()
                MaintenanceGrid(
                    accessReady = accessState.ready,
                    activeBackend = accessState.backend,
                    onConnectAccess = {
                        showShizukuWizard = true
                        if (accessState.ready) onRecheckShizuku()
                    },
                    onRebuildIndex = {
                        if (accessState.ready) {
                            onDismiss()
                            viewModel.requestGameScan()
                        } else {
                            showShizukuWizard = true
                        }
                    },
                    onUnpackTool = onUnpackTool,
                    onClearWikiCache = onClearWikiCache,
                )
                if (hiddenCount > 0) {
                    SettingsDivider()
                    SettingsIconRow(
                        title = tr("恢复已隐藏项 ($hiddenCount)", "Restore Hidden Items ($hiddenCount)"),
                        icon = Icons.Default.Visibility,
                        accent = SettingsAccent.VIOLET,
                        onClick = viewModel::clearHidden,
                    )
                }
                SettingsDivider()
                SettingsIconRow(
                    title = tr("一键还原全部原版", "Restore All Pristine Bundles"),
                    icon = Icons.Default.DeleteSweep,
                    accent = SettingsAccent.WARNING,
                    onClick = onUninstallAll,
                )
            }

            SettingsSection(
                tr("更新与关于", "Updates & About"),
                showDivider = false,
                modifier = Modifier.graphicsLayer { alpha = chromeAlpha },
            ) {
                SettingsIconRow(
                    title = tr("应用更新", "App Updates"),
                    icon = Icons.Default.Refresh,
                    accent = SettingsAccent.GREEN,
                    subtitle = when {
                        updateChecking -> tr("正在检查更新…", "Checking for updates…")
                        betaChannel -> tr("Beta 测试通道", "Beta Channel")
                        else -> tr("稳定版通道", "Stable Channel")
                    },
                    trailing = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SettingsActionPill(
                                label = "Beta",
                                onClick = { updateViewModel.setBetaChannel(!betaChannel) },
                                checked = betaChannel,
                            )
                            SettingsActionPill(
                                label = tr("检查", "Check"),
                                onClick = { updateViewModel.checkForUpdates() },
                                onClickLabel = tr("检查应用更新", "Check for updates"),
                                enabled = !updateChecking,
                                busy = updateChecking,
                            )
                        }
                    },
                )
                SettingsDivider()
                SettingsIconRow(
                    title = tr("关于与开源许可", "About & Open Source Licenses"),
                    icon = Icons.Default.Info,
                    accent = SettingsAccent.BLUE,
                    subtitle = "BD2 ToolsBox · $versionText",
                    maxSubtitleLines = 1,
                    onClick = { showAbout = true },
                    trailing = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SettingsActionPill(
                                label = tr("导出日志", "Export Logs"),
                                onClick = {
                                    onDismiss()
                                    viewModel.exportLogs()
                                },
                            )
                            SettingsChevron()
                        }
                    },
                )
            }
        }
        Spacer(modifier = Modifier.navigationBarsPadding())
        if (showLicenses) {
            Dialog(
                onDismissRequest = { showLicenses = false },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                ConfigureGlassPopupWindow()
                LicensesScreen(onBack = { showLicenses = false })
            }
        } else if (showAbout) {
            AboutDialog(
                versionText = versionText,
                onOpenLicenses = { showLicenses = true },
                onReplayOnboarding = {
                    showAbout = false
                    onReplayOnboarding()
                },
                onDismiss = { showAbout = false },
            )
        }
    }
    if (showShizukuWizard) ShizukuWizardSheet(onDismiss = { showShizukuWizard = false })
}

@Composable
private fun WorkbenchSettingsLayout(
    versionName: String?,
    onOpenAbout: () -> Unit,
    modifier: Modifier,
    headerAlpha: Float = 1f,
    content: @Composable ColumnScope.() -> Unit,
) {
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val headerHeight = if (headerHeightPx == 0) SettingsRowHeight else with(density) { headerHeightPx.toDp() }
    GlassSubSceneHost(
        modifier = modifier
            .widthIn(max = WorkbenchContentMaxWidth)
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        fillHeight = false,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = headerHeight + 4.dp, bottom = 8.dp),
                content = content,
            )
        },
        floatingHeader = {
            LiquidGlassCard(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = SettingsCardInset)
                    .graphicsLayer { alpha = headerAlpha }
                    .onSizeChanged { headerHeightPx = it.height },
                shape = RoundedCornerShape(20.dp),
                elevation = GlassElevation.Floating,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = SettingsRowHeight)
                        .padding(start = 12.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr("设置", "Settings"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    SettingsActionPill(
                        label = versionName?.let { "v$it" } ?: tr("版本未知", "Unknown Version"),
                        onClick = onOpenAbout,
                        onClickLabel = tr("打开关于", "Open About"),
                        modifier = Modifier.widthIn(max = 176.dp),
                    )
                }
            }
        },
    )
}

@Composable
private fun SettingsSection(
    title: String,
    showDivider: Boolean = true,
    modifier: Modifier = Modifier,
    surfaceAlpha: Float? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = SettingsCardInset)) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp)
                .graphicsLayer { alpha = surfaceAlpha ?: 1f }
                .semantics { heading() },
        )
        if (surfaceAlpha == null) {
            LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth(), content = content)
            }
        } else {
            // Fade the card surface independently so the preview slider stays visible.
            Box(Modifier.fillMaxWidth()) {
                LiquidGlassCard(
                    modifier = Modifier.matchParentSize().graphicsLayer { alpha = surfaceAlpha },
                ) {}
                Column(modifier = Modifier.fillMaxWidth(), content = content)
            }
        }
        if (showDivider) Spacer(Modifier.height(8.dp))
    }
}

private enum class SettingsAccent(val tint: Color) {
    VIOLET(Color(0xFF6650A4)),
    BLUE(Color(0xFF1C6496)),
    TEAL(Color(0xFF146A69)),
    GREEN(Color(0xFF266A49)),
    AMBER(Color(0xFF8A570D)),
    ROSE(Color(0xFF9B4163)),
    WARNING(Color(0xFF9F3556)),
}

private val SettingsCardInset = 12.dp
private val SettingsRowPadding = 12.dp
private val SettingsRowSpacing = 8.dp
private val SettingsRowHeight = 48.dp
private val SettingsTextInset = SettingsRowPadding + WorkbenchIconSize + SettingsRowSpacing
private val WorkbenchContentMaxWidth = 760.dp
internal val WallpaperClarityRange = 0f..1f

@Composable
private fun SettingsIconRow(
    title: String,
    icon: ImageVector,
    accent: SettingsAccent,
    subtitle: String? = null,
    maxSubtitleLines: Int = Int.MAX_VALUE,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val warning = accent == SettingsAccent.WARNING
    val action = if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .then(action)
            .heightIn(min = SettingsRowHeight)
            .padding(horizontal = SettingsRowPadding),
        horizontalArrangement = Arrangement.spacedBy(SettingsRowSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WorkbenchIconBadge(icon = icon, tint = accent.tint)
        Column(modifier = Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (warning) colors.error else colors.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = maxSubtitleLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) trailing() else if (onClick != null) SettingsChevron()
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    icon: ImageVector,
    accent: SettingsAccent,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    SettingsIconRow(
        title = title,
        icon = icon,
        accent = accent,
        subtitle = subtitle,
        modifier = Modifier.toggleable(
            value = checked,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = { Switch(checked = checked, onCheckedChange = null) },
    )
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = SettingsTextInset, end = SettingsRowPadding),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun SettingsChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SettingsActionPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickLabel: String? = null,
    enabled: Boolean = true,
    checked: Boolean? = null,
    warning: Boolean = false,
    busy: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val action = if (checked != null) {
        Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = { onClick() })
    } else {
        Modifier.clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
    }
    LiquidGlassPill(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = SettingsRowHeight)
            .clip(CircleShape)
            .then(action)
            .padding(vertical = 7.dp),
        enabled = enabled,
        active = checked == true,
        contentColor = when {
            !enabled -> colors.onSurfaceVariant
            warning -> colors.error
            checked == true -> colors.primary
            else -> colors.onSurface
        },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp).semantics { contentDescription = label },
                strokeWidth = 2.dp,
            )
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AppLanguagePill(selectedLanguage: AppLanguage, onSelect: (AppLanguage) -> Unit) {
    LiquidSegmentedSwitch(
        items = AppLanguage.entries,
        selected = selectedLanguage,
        onSelect = onSelect,
        modifier = Modifier.width(196.dp),
        elevation = GlassElevation.Subtle,
    ) { lang, selected ->
        Text(
            text = when (lang) {
                AppLanguage.ZH -> "中文"
                AppLanguage.EN -> "English"
                AppLanguage.SYSTEM -> tr("系统", "System")
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ThemeModePill(selectedMode: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    LiquidSegmentedSwitch(
        items = ThemeMode.entries,
        selected = selectedMode,
        onSelect = onSelect,
        modifier = Modifier.width(196.dp),
        elevation = GlassElevation.Subtle,
    ) { mode, selected ->
        Text(
            text = when (mode) {
                ThemeMode.LIGHT -> tr("浅色", "Light")
                ThemeMode.DARK -> tr("深色", "Dark")
                ThemeMode.SYSTEM -> tr("系统", "System")
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeSwatches(selectedTheme: AppTheme, onSelect: (AppTheme) -> Unit) {
    val isEn = isEnUi()
    FlowRow(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 8.dp)
            .selectableGroup(),
    ) {
        AppTheme.entries.forEach { theme ->
            val selected = theme == selectedTheme
            val swatchLabel = if (isEn) theme.labelEn else theme.label
            Box(
                modifier = Modifier.size(40.dp)
                    .clip(CircleShape)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onSelect(theme) },
                    )
                    .semantics { contentDescription = swatchLabel },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(28.dp)
                        .background(theme.swatch, CircleShape)
                        .then(
                            if (selected) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun MaintenanceGrid(
    accessReady: Boolean,
    activeBackend: ActiveAccessBackend,
    onConnectAccess: () -> Unit,
    onRebuildIndex: () -> Unit,
    onUnpackTool: () -> Unit,
    onClearWikiCache: (() -> Unit)?,
) {
    val spacing = Arrangement.spacedBy(8.dp)
    val connectLabel = when {
        accessReady && activeBackend == ActiveAccessBackend.LOCAL_ADB ->
            tr("无线调试已就绪", "Wireless ADB Ready")
        accessReady ->
            tr("Shizuku 已就绪", "Shizuku Ready")
        else ->
            tr("连接游戏目录", "Connect Access")
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = spacing,
    ) {
        Row(horizontalArrangement = spacing) {
            MaintenanceTile(
                connectLabel,
                if (accessReady) Icons.Default.Check else Icons.Default.Sync,
                onConnectAccess,
                Modifier.weight(1f)
            )
            MaintenanceTile(tr("重建资源索引", "Rebuild Bundle Index"), Icons.Default.FindInPage, onRebuildIndex, Modifier.weight(1f))
        }
        Row(horizontalArrangement = spacing) {
            MaintenanceTile(tr("解包工具", "Unpack Tool"), Icons.Default.FolderOpen, onUnpackTool, Modifier.weight(1f))
            if (onClearWikiCache != null) {
                MaintenanceTile(tr("清 Wiki 缓存", "Clear Wiki Cache"), Icons.AutoMirrored.Filled.MenuBook, onClearWikiCache, Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MaintenanceTile(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LiquidGlassCard(
        modifier = modifier.heightIn(min = 42.dp),
        shape = RoundedCornerShape(14.dp),
        elevation = GlassElevation.Subtle,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 应用版本、双语开源声明和项目地址。 */
@Composable
private fun AboutDialog(
    versionText: String,
    onOpenLicenses: () -> Unit,
    onReplayOnboarding: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { WorkbenchIconBadge(icon = Icons.Default.Info, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(tr("关于", "About")) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    tr("BD2 ToolsBox · 版本 $versionText", "BD2 ToolsBox · Version $versionText"),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    tr(
                        "BD2 ToolsBox 是一款免费开源软件，如果你在任何渠道付费购买了 BD2 ToolsBox，请退款。",
                        "BD2 ToolsBox is free and open-source software. If you paid for it through any channel, please request a refund."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "github.com/Haru762/BD2ToolsBox",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    // 复制与打开分开：只想复制的人不该被拉去浏览器。
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(PROJECT_URL))
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            Toast.makeText(context, I18n.tr("地址已复制", "URL copied"), Toast.LENGTH_SHORT).show()
                        }
                    }) { Icon(Icons.Default.ContentCopy, contentDescription = tr("复制地址", "Copy URL"), modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = { openUrl(context, PROJECT_URL) }) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = tr("在浏览器中打开", "Open in browser"),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                TextButton(onClick = onReplayOnboarding) {
                    Text(tr("重看引导", "Replay Onboarding Guide"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            GlassPrimaryButton(onClick = onOpenLicenses) { Text(tr("开源许可", "Open Source Licenses")) }
        },
        dismissButton = {
            GlassSecondaryButton(onClick = onDismiss) { Text(tr("关闭", "Close")) }
        }
    )
}

/** 项目主页。「复制」与「在浏览器中打开」用的是同一个地址。 */
private const val PROJECT_URL = "https://github.com/Haru762/BD2ToolsBox"

/** 开系统浏览器。没有能处理 http 的应用时给一句提示，别让点击石沉大海。 */
private fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        Toast.makeText(context, I18n.tr("没有能打开这个地址的应用", "No app available to open this URL"), Toast.LENGTH_SHORT).show()
    }
}
