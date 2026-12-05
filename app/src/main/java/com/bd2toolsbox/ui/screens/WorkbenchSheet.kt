package com.bd2toolsbox.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Brightness6
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.core.model.CachePurge
import com.bd2toolsbox.core.model.ThemeMode
import com.bd2toolsbox.feature.settings.LicensesScreen
import com.bd2toolsbox.feature.update.UpdateViewModel
import com.bd2toolsbox.ui.components.WorkbenchSection
import com.bd2toolsbox.ui.theme.AppTheme
import com.bd2toolsbox.ui.viewmodel.MainViewModel
import kotlin.math.roundToInt

/** 设置弹层覆盖当前页面，不改变顶层导航。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkbenchSheet(
    viewModel: MainViewModel,
    updateViewModel: UpdateViewModel,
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
    val useAstc by viewModel.useAstc.collectAsStateWithLifecycle()
    val backupOn by viewModel.backupOriginals.collectAsStateWithLifecycle()
    val backupUsage by viewModel.backupUsage.collectAsStateWithLifecycle()
    val dynamicColor by viewModel.dynamicColor.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val wallpaperUri by viewModel.wallpaperUri.collectAsStateWithLifecycle()
    val wallpaperScrim by viewModel.wallpaperScrim.collectAsStateWithLifecycle()
    val hiddenCount by viewModel.hiddenCount.collectAsStateWithLifecycle()
    val previewCache by viewModel.previewCacheUsage.collectAsStateWithLifecycle()
    val previewPurge by viewModel.previewPurgeResult.collectAsStateWithLifecycle()
    val spineRuntime by viewModel.spineRuntimeUsage.collectAsStateWithLifecycle()
    val prepackProgress by viewModel.prepackProgress.collectAsStateWithLifecycle()
    val pcExclusiveActiveCount by viewModel.pcExclusiveActiveCount.collectAsStateWithLifecycle()

    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val context = LocalContext.current
    val updateChecking by updateViewModel.updateChecking.collectAsStateWithLifecycle()
    val betaChannel by updateViewModel.betaChannel.collectAsStateWithLifecycle()
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    val versionText = remember(context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = info.longVersionCode
            "${info.versionName}（$code）"
        } catch (_: Exception) {
            "未知"
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            "设置",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp).semantics { heading() }
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            WorkbenchSection("外观") {
                SettingsIconRow("明暗模式", Icons.Default.Brightness6, SettingsAccent.VIOLET)
                ThemeModePill(themeMode, viewModel::setThemeMode)
                SettingsDivider()
                SettingsSwitchRow(
                    title = "跟随壁纸取色",
                    icon = Icons.Default.Colorize,
                    accent = SettingsAccent.TEAL,
                    subtitle = if (dynamicSupported) "开启后下面的预设配色不生效"
                    else "需要 Android 12 或更高版本",
                    enabled = dynamicSupported,
                    checked = dynamicColor && dynamicSupported,
                    onCheckedChange = viewModel::setDynamicColor,
                )
                SettingsDivider()
                val presetsLocked = dynamicColor && dynamicSupported
                SettingsIconRow(
                    title = "界面配色",
                    icon = Icons.Default.Palette,
                    accent = SettingsAccent.AMBER,
                    subtitle = if (presetsLocked) "已被「跟随壁纸取色」接管" else "当前：${appTheme.label}",
                )
                ThemeSwatches(appTheme, presetsLocked, viewModel::setAppTheme)
                SettingsDivider()
                SettingsIconRow(
                    title = if (wallpaperUri == null) "自定义壁纸" else "更换壁纸",
                    icon = Icons.Default.Wallpaper,
                    accent = SettingsAccent.ROSE,
                    onClick = onPickWallpaper,
                    trailing = {
                        if (wallpaperUri == null) {
                            SettingsChevron()
                        } else {
                            SettingsClearButton("移除") { viewModel.setWallpaper(null) }
                        }
                    },
                )
                if (wallpaperUri != null) {
                    var sliderClarity by remember(wallpaperScrim) { mutableFloatStateOf(1f - wallpaperScrim) }
                    SettingsDivider()
                    SettingsIconRow(
                        title = "壁纸清晰度",
                        icon = Icons.Default.Tune,
                        accent = SettingsAccent.BLUE,
                        trailing = {
                            Text(
                                "${(sliderClarity * 100).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        },
                    )
                    Slider(
                        value = sliderClarity,
                        onValueChange = {
                            sliderClarity = it
                            viewModel.previewWallpaperScrim(1f - it)
                        },
                        onValueChangeFinished = { viewModel.commitWallpaperScrim() },
                        // 保留至少 25% 的遮罩，避免壁纸影响文字可读性。
                        valueRange = 0f..0.75f,
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = SettingsTextInset, end = SettingsRowPadding, bottom = 6.dp)
                            .semantics { contentDescription = "壁纸清晰度" },
                    )
                }
            }

            WorkbenchSection("游戏目录") {
                SettingsIconRow(
                    title = "官方 PC 独占与反和谐",
                    icon = Icons.Default.AutoAwesome,
                    accent = SettingsAccent.VIOLET,
                    subtitle = if (pcExclusiveActiveCount > 0) "点击管理或还原资源包"
                    else "一键装入官方 PC 端 _v3 动画、演出与去圣光迷雾",
                    onClick = onOpenPcExclusive,
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (pcExclusiveActiveCount > 0) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    shape = CircleShape,
                                ) {
                                    Text(
                                        "已生效 $pcExclusiveActiveCount",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            SettingsChevron()
                        }
                    },
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "一键卸载全部 mod",
                    icon = Icons.Default.DeleteSweep,
                    accent = SettingsAccent.ROSE,
                    subtitle = "把改过的资源还原成官方原版",
                    onClick = onUninstallAll,
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "重新检测 Shizuku",
                    icon = Icons.Default.Sync,
                    accent = SettingsAccent.BLUE,
                    subtitle = "无需重跑转换",
                    onClick = onRecheckShizuku,
                )
            }

            WorkbenchSection("转换设置") {
                SettingsSwitchRow(
                    title = "ASTC 压缩",
                    icon = Icons.Default.GridOn,
                    accent = SettingsAccent.TEAL,
                    subtitle = "产物体积更小，转换更慢",
                    checked = useAstc,
                    onCheckedChange = viewModel::setUseAstc,
                )
            }

            WorkbenchSection("原版备份") {
                SettingsSwitchRow(
                    title = "装入前自动备份",
                    icon = Icons.Default.Backup,
                    accent = SettingsAccent.BLUE,
                    subtitle = "卸载时可直接拷回，无需重新下载",
                    checked = backupOn,
                    onCheckedChange = viewModel::setBackupOriginals,
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "已备份 ${backupUsage.second} 个",
                    icon = Icons.Default.Archive,
                    accent = SettingsAccent.GREEN,
                    subtitle = "占用 ${formatBytes(backupUsage.first)}" +
                        if (backupUsage.second > 0) " · 清空后卸载将改为重新下载" else "",
                    trailing = {
                        if (backupUsage.second > 0) {
                            SettingsClearButton("清空", onManageBackups)
                        }
                    },
                )
            }

            WorkbenchSection(if (onClearWikiCache != null) "预览与 Wiki 缓存" else "预览缓存") {
                val progress = prepackProgress
                SettingsIconRow(
                    title = "批量预解包",
                    icon = Icons.Default.Layers,
                    accent = SettingsAccent.AMBER,
                    subtitle = "提前解包，之后预览秒开",
                    enabled = progress == null,
                    onClick = onPrepack,
                    trailing = {
                        if (progress != null) {
                            Text(
                                "${progress.done}/${progress.total}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            SettingsChevron()
                        }
                    },
                )
                SettingsDivider()
                val hasPreviewCache = previewCache.second > 0 || previewCache.first > 0L
                SettingsIconRow(
                    title = "已缓存 ${previewCache.second} 个",
                    icon = Icons.Default.Storage,
                    accent = SettingsAccent.TEAL,
                    subtitle = "占用 ${formatBytes(previewCache.first)}" +
                        if (hasPreviewCache) " · 清空后预览需重新解包" else "",
                    trailing = {
                        if (hasPreviewCache) {
                            SettingsClearButton("清空", viewModel::clearPreviewCache)
                        }
                    },
                )
                // T29：清理失败或部分成功时显示实际剩余用量。
                previewPurge?.let { outcome ->
                    if (CachePurge.needsAttention(outcome)) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(start = SettingsTextInset, end = SettingsRowPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                CachePurge.resultText(
                                    outcome,
                                    formatBytes(outcome.remainingBytes),
                                    "预览缓存"
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = viewModel::clearPreviewPurgeResult) {
                                Text("知道了")
                            }
                        }
                    }
                }
                if (onClearWikiCache != null) {
                    SettingsDivider()
                    SettingsIconRow(
                        title = "清空 Wiki 离线缓存",
                        icon = Icons.AutoMirrored.Filled.MenuBook,
                        accent = SettingsAccent.ROSE,
                        subtitle = "移除本地攻略缓存，下次打开时重新加载",
                        onClick = onClearWikiCache,
                    )
                }
                SettingsDivider()
                SettingsIconRow(
                    title = if (spineRuntime > 0) "渲染组件已就绪" else "渲染组件未下载",
                    icon = Icons.Default.Movie,
                    accent = SettingsAccent.VIOLET,
                    subtitle = if (spineRuntime > 0) "占用 ${formatBytes(spineRuntime)}"
                    else "首次预览时自动下载（约 1.2 MB）",
                )
            }

            WorkbenchSection("高级") {
                SettingsIconRow(
                    title = "重看使用引导",
                    icon = Icons.Default.School,
                    accent = SettingsAccent.GREEN,
                    onClick = onReplayOnboarding,
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "恢复已隐藏的项",
                    icon = Icons.Default.Visibility,
                    accent = SettingsAccent.VIOLET,
                    subtitle = if (hiddenCount > 0) "当前隐藏了 $hiddenCount 个" else "没有隐藏的条目",
                    enabled = hiddenCount > 0,
                    onClick = viewModel::clearHidden,
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "解包工具",
                    icon = Icons.Default.FolderOpen,
                    accent = SettingsAccent.AMBER,
                    subtitle = "导出资源到 Download/outputs/",
                    onClick = onUnpackTool,
                )
            }

            WorkbenchSection("关于与更新", showDivider = false) {
                SettingsIconRow(
                    title = "关于",
                    icon = Icons.Default.Info,
                    accent = SettingsAccent.BLUE,
                    subtitle = "BD2 ToolsBox · 版本 $versionText",
                    onClick = { showAbout = true },
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "开源许可",
                    icon = Icons.AutoMirrored.Filled.Article,
                    accent = SettingsAccent.VIOLET,
                    subtitle = "第三方组件、版本与许可证全文",
                    onClick = { showLicenses = true },
                )
                SettingsDivider()
                SettingsSwitchRow(
                    title = "接收 Beta 测试版更新",
                    icon = Icons.Default.Science,
                    accent = SettingsAccent.ROSE,
                    subtitle = if (betaChannel) "当前：Beta 通道（测试版与正式版）"
                    else "当前：GA 稳定通道（仅正式版）",
                    checked = betaChannel,
                    onCheckedChange = updateViewModel::setBetaChannel,
                )
                SettingsDivider()
                SettingsIconRow(
                    title = "检查更新",
                    icon = Icons.Default.Refresh,
                    accent = SettingsAccent.GREEN,
                    subtitle = when {
                        updateChecking -> "正在检查…"
                        betaChannel -> "检查最新 Beta / 正式版"
                        else -> "检查最新正式版 (GA)"
                    },
                    enabled = !updateChecking,
                    onClick = { updateViewModel.checkForUpdates() },
                    trailing = {
                        if (updateChecking) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            SettingsChevron()
                        }
                    },
                )
            }
        }
        if (showAbout) {
            AboutDialog(versionText = versionText, onDismiss = { showAbout = false })
        }
        if (showLicenses) {
            Dialog(
                onDismissRequest = { showLicenses = false },
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LicensesScreen(onBack = { showLicenses = false })
                }
            }
        }
    }
}

private enum class SettingsAccent(val tint: Color) {
    VIOLET(Color(0xFF6650A4)),
    BLUE(Color(0xFF1C6496)),
    TEAL(Color(0xFF146A69)),
    GREEN(Color(0xFF266A49)),
    AMBER(Color(0xFF8A570D)),
    ROSE(Color(0xFF9B4163)),
}

private val SettingsRowPadding = 12.dp
private val SettingsIconSize = 32.dp
private val SettingsRowSpacing = 10.dp
private val SettingsTextInset = SettingsRowPadding + SettingsIconSize + SettingsRowSpacing

@Composable
private fun SettingsIconRow(
    title: String,
    icon: ImageVector,
    accent: SettingsAccent,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val action = if (onClick != null) {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = modifier.fillMaxWidth()
            .then(action)
            .heightIn(min = 58.dp)
            .padding(horizontal = SettingsRowPadding, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(SettingsRowSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val darkSurface = colors.surface.luminance() < 0.5f
        val iconTint = if (darkSurface) lerp(accent.tint, Color.White, 0.65f) else accent.tint
        val iconBackground = accent.tint.copy(alpha = if (darkSurface) 0.32f else 0.14f)
            .compositeOver(colors.surface)
        Box(
            modifier = Modifier.size(SettingsIconSize).background(iconBackground, RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (enabled) iconTint else iconTint.copy(alpha = 0.56f),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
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
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingsIconRow(
        title = title,
        icon = icon,
        accent = accent,
        subtitle = subtitle,
        enabled = enabled,
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = { Switch(checked = checked, enabled = enabled, onCheckedChange = null) },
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
private fun SettingsClearButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { Text(label) }
}

@Composable
private fun ThemeModePill(selectedMode: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(start = SettingsTextInset, end = SettingsRowPadding, bottom = 10.dp)
            .clip(CircleShape)
            .background(colors.surfaceContainerLow)
            .selectableGroup()
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ThemeMode.entries.forEach { mode ->
            val selected = mode == selectedMode
            Box(
                modifier = Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.primaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(mode) })
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when (mode) {
                        ThemeMode.LIGHT -> "浅色"
                        ThemeMode.DARK -> "深色"
                        ThemeMode.SYSTEM -> "跟随系统"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ThemeSwatches(selectedTheme: AppTheme, locked: Boolean, onSelect: (AppTheme) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            .selectableGroup(),
    ) {
        AppTheme.entries.forEach { theme ->
            val selected = theme == selectedTheme && !locked
            Box(
                modifier = Modifier.size(48.dp)
                    .clip(CircleShape)
                    .selectable(
                        selected = selected,
                        enabled = !locked,
                        role = Role.RadioButton,
                        onClick = { onSelect(theme) },
                    )
                    .semantics { contentDescription = theme.label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(34.dp)
                        .background(if (locked) theme.swatch.copy(alpha = 0.35f) else theme.swatch, CircleShape)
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
                        Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}

/** 应用版本、双语开源声明和项目地址。 */
@Composable
private fun AboutDialog(versionText: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = { Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("关于") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "BD2 ToolsBox · 版本 $versionText",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "BD2 ToolsBox 是一款免费开源软件，如果你在任何渠道付费购买了 BD2 ToolsBox，请退款。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "BD2 ToolsBox is a free and open source software. If you paid for it " +
                            "through any channel, please request a refund.",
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
                        // Android 13+ 系统自己会弹「已复制」，再 toast 一次是双重提示；
                        // 老系统没有这层，保留自己的。
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            Toast.makeText(context, "地址已复制", Toast.LENGTH_SHORT).show()
                        }
                    }) { Icon(Icons.Default.ContentCopy, contentDescription = "复制地址", modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = { openUrl(context, PROJECT_URL) }) {
                        Icon(
                            Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "在浏览器中打开",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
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
        Toast.makeText(context, "没有能打开这个地址的应用", Toast.LENGTH_SHORT).show()
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
