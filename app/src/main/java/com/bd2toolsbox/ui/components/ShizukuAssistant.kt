package com.bd2toolsbox.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.AccessTransportMode
import com.bd2toolsbox.core.model.ActiveAccessBackend
import com.bd2toolsbox.core.model.LocalAdbPhase
import com.bd2toolsbox.core.model.LocalAdbStatus
import com.bd2toolsbox.core.model.resolveOemPairGuidance
import com.bd2toolsbox.service.LocalAdbManager
import com.bd2toolsbox.ui.dialogs.GlassPrimaryButton
import com.bd2toolsbox.ui.dialogs.GlassSecondaryButton
import com.bd2toolsbox.ui.dialogs.GlassSheetDragHandle
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_DOWNLOAD_URL_ZH = "https://shizuku.rikka.app/zh-hans/download/"
private const val SHIZUKU_DOWNLOAD_URL_EN = "https://shizuku.rikka.app/download/"
internal const val SHIZUKU_PERMISSION_REQUEST_CODE = 1001

// The first three states correspond to the active step; READY means all three are done.
enum class ShizukuStepState { NOT_INSTALLED, NOT_RUNNING, PERMISSION_NEEDED, READY }

/** 统一游戏目录访问通道的实时就绪状态（同时覆盖内置无线调试直连与 Shizuku）。 */
data class AccessReadyState(
    val ready: Boolean,
    val backend: ActiveAccessBackend,
    val shizukuStep: ShizukuStepState,
    val localAdbStatus: LocalAdbStatus,
    val transportMode: AccessTransportMode,
)

@Suppress("DEPRECATION")
fun queryShizukuStepState(context: Context): ShizukuStepState {
    try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        return ShizukuStepState.NOT_INSTALLED
    }

    if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return ShizukuStepState.NOT_RUNNING
    val granted = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    return if (granted) ShizukuStepState.READY else ShizukuStepState.PERMISSION_NEEDED
}

@Composable
fun rememberShizukuStepState(onBecameReady: (() -> Unit)? = null): State<ShizukuStepState> {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val step = remember(context) { mutableStateOf(queryShizukuStepState(context)) }
    val readyCallback by rememberUpdatedState(onBecameReady)

    DisposableEffect(context, lifecycle) {
        var observing = true
        fun refresh() {
            if (!observing) return
            val previous = step.value
            val current = queryShizukuStepState(context)
            step.value = current
            if (current == ShizukuStepState.READY && previous != current) readyCallback?.invoke()
        }

        val received = Shizuku.OnBinderReceivedListener { refresh() }
        val dead = Shizuku.OnBinderDeadListener { refresh() }
        val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
        val resumed = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        Shizuku.addBinderReceivedListener(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        lifecycle.addObserver(resumed)
        refresh()

        onDispose {
            observing = false
            lifecycle.removeObserver(resumed)
            Shizuku.removeRequestPermissionResultListener(permission)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeBinderReceivedListener(received)
        }
    }
    return step
}

@Composable
fun rememberAccessReadyState(onBecameReady: (() -> Unit)? = null): State<AccessReadyState> {
    val shizukuStep by rememberShizukuStepState()
    val localStatus by LocalAdbManager.status.collectAsStateWithLifecycle()
    val transportMode by LocalAdbManager.transportMode.collectAsStateWithLifecycle()
    val readyCallback by rememberUpdatedState(onBecameReady)

    val computed = remember(shizukuStep, localStatus, transportMode) {
        val shizukuReady = shizukuStep == ShizukuStepState.READY
        val localReady = localStatus.isReady
        val backend = when (transportMode) {
            AccessTransportMode.SHIZUKU -> if (shizukuReady) ActiveAccessBackend.SHIZUKU else ActiveAccessBackend.NONE
            AccessTransportMode.LOCAL_ADB -> if (localReady) ActiveAccessBackend.LOCAL_ADB else ActiveAccessBackend.NONE
            AccessTransportMode.AUTO -> when {
                localReady -> ActiveAccessBackend.LOCAL_ADB
                shizukuReady -> ActiveAccessBackend.SHIZUKU
                else -> ActiveAccessBackend.NONE
            }
        }
        AccessReadyState(
            ready = backend != ActiveAccessBackend.NONE,
            backend = backend,
            shizukuStep = shizukuStep,
            localAdbStatus = localStatus,
            transportMode = transportMode,
        )
    }

    val stateHolder = remember { mutableStateOf(computed) }
    LaunchedEffect(computed) {
        val wasReady = stateHolder.value.ready
        stateHolder.value = computed
        if (computed.ready && !wasReady) {
            readyCallback?.invoke()
        }
    }
    return stateHolder
}

fun openShizukuDownload(context: Context) {
    val url = if (I18n.isEn()) SHIZUKU_DOWNLOAD_URL_EN else SHIZUKU_DOWNLOAD_URL_ZH
    runCatching {
        context.startGuideActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        context.shizukuTip(
            I18n.tr(
                "无法打开浏览器，请手动访问 shizuku.rikka.app 下载",
                "Unable to open browser. Visit shizuku.rikka.app manually."
            )
        )
    }
}

/**
 * 打开系统「开发者选项」并自动定位高亮「无线调试」开关（Android 11+ AOSP / 多数主流 ROM 支持）；
 * 若尚未开启开发者选项，则直接跳转到「关于手机」并提示当前品牌路径。
 *
 * 始终以独立任务栈打开系统设置（分屏模式下额外附带 `FLAG_ACTIVITY_LAUNCH_ADJACENT` 直接在另一半屏打开），
 * 避免系统设置被压在本应用任务栈内导致无法分屏或返回即关闭配对弹窗。
 */
fun openDeveloperWirelessDebugging(context: Context, forBuiltInPairing: Boolean = false) {
    runCatching {
        val enabled = LocalAdbManager.isDeveloperOptionsEnabled(context)
        val inMultiWindow = context.findActivity()?.isInMultiWindowMode == true
        if (enabled) {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val highlightKey = "toggle_adb_wireless"
                    val args = Bundle().apply { putString(":settings:fragment_args_key", highlightKey) }
                    putExtra(":settings:fragment_args_key", highlightKey)
                    putExtra(":settings:show_fragment_args", args)
                }
            }
            context.startSettingsActivity(intent)
            context.shizukuTip(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    when {
                        forBuiltInPairing && inMultiWindow -> I18n.tr(
                            "打开「使用配对码配对设备」，端口将自动填入本页",
                            "Open \"Pair device with pairing code\"; the port will auto-fill here."
                        )
                        forBuiltInPairing -> I18n.tr(
                            "开启「无线调试」并打开配对码弹窗，请保持开启并在通知栏输入配对码",
                            "Enable Wireless debugging, keep the pairing dialog open, and enter the code in the notification."
                        )
                        else -> I18n.tr(
                            "开启「无线调试」后将自动连接",
                            "Enable Wireless debugging to connect automatically."
                        )
                    }
                } else {
                    I18n.tr(
                        "Android 10 请开启「USB 调试」，再按 Shizuku 电脑启动步骤操作",
                        "Enable USB debugging and start Shizuku via PC on Android 10."
                    )
                }
            )
        } else {
            context.startSettingsActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            val guidance = resolveOemPairGuidance(Build.MANUFACTURER, Build.BRAND, Build.MODEL)
            context.shizukuTip(
                I18n.tr(
                    guidance.devOptionsPathZh,
                    guidance.devOptionsPathEn
                )
            )
        }
    }.onFailure {
        context.shizukuTip(
            I18n.tr(
                "无法打开系统设置，请手动进入「关于手机」或「开发者选项」",
                "Unable to open Settings. Open About phone or Developer options manually."
            )
        )
    }
}

/** 唤起系统原生底部 Wi-Fi 浮层（不离开 App），低版本自动回退系统 Wi-Fi 设置页。 */
fun openWifiQuickPanel(context: Context) {
    val launched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching {
            context.startGuideActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            true
        }.getOrDefault(false)
    } else false
    if (!launched) {
        runCatching { context.startGuideActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
    }
}

fun openAppNotificationSettings(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        context.startGuideActivity(intent)
    }.onFailure {
        runCatching {
            context.startGuideActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        }
    }
}

fun openShizukuApp(context: Context) {
    runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (intent != null) context.startGuideActivity(intent) else openShizukuDownload(context)
    }.onFailure {
        context.shizukuTip(I18n.tr("无法打开 Shizuku，请从桌面手动打开", "Unable to launch Shizuku."))
    }
}

fun requestShizukuPermissionSafely(
    context: Context,
    requestCode: Int = SHIZUKU_PERMISSION_REQUEST_CODE
) {
    runCatching {
        when {
            !Shizuku.pingBinder() -> context.shizukuTip(
                I18n.tr(
                    "Shizuku 服务尚未启动，请先打开 Shizuku 点「启动」",
                    "Shizuku is not running. Open Shizuku and tap \"Start\" first."
                )
            )
            Shizuku.isPreV11() -> {
                context.shizukuTip(I18n.tr("Shizuku 版本过旧，请更新后再授权", "Shizuku version is outdated. Please update it first."))
                openShizukuDownload(context)
            }
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> Unit
            Shizuku.shouldShowRequestPermissionRationale() -> {
                context.shizukuTip(
                    I18n.tr(
                        "请在 Shizuku 的「已授权应用」中开启 BD2 ToolsBox",
                        "Enable BD2 ToolsBox under \"Authorized applications\" in Shizuku."
                    )
                )
                openShizukuApp(context)
            }
            else -> Shizuku.requestPermission(requestCode)
        }
    }.onFailure {
        context.shizukuTip(
            I18n.tr(
                "未能弹出授权，请打开 Shizuku，在「已授权应用」中开启 BD2 ToolsBox",
                "Permission prompt failed. Enable BD2 ToolsBox in Shizuku."
            )
        )
    }
}

private fun areNotificationsReady(context: Context): Boolean {
    val enabled = runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)
    if (!enabled) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    return true
}

private fun Context.findActivity(): Activity? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>()
        .firstOrNull()

private fun Context.startGuideActivity(intent: Intent) {
    if (findActivity() == null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    startActivity(intent)
}

/**
 * 以独立任务栈启动系统设置页；若当前应用正处于分屏/多窗口模式，自动附带邻屏标志，
 * 让系统设置直接开在另一半屏幕，不遮挡当前填码界面。
 */
private fun Context.startSettingsActivity(intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    if (findActivity()?.isInMultiWindowMode == true) {
        intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
    }
    startActivity(intent)
}

private fun Context.shizukuTip(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

// =========================================================================
// 嵌入式精简连接卡片（用于首次引导第 2 页与装入失败面板）
// =========================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShizukuQuickGuideCard(
    state: ShizukuStepState,
    onRecheck: () -> Unit,
    onOpenFullWizard: (() -> Unit)? = null,
    primaryRetryLabel: String? = null,
    onPrimaryRetry: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val access by rememberAccessReadyState()
    val scope = rememberCoroutineScope()
    val wirelessSupported = LocalAdbManager.isSupportedApi()
    var internalWizard by rememberSaveable { mutableStateOf(false) }
    val openWizard: () -> Unit = onOpenFullWizard ?: { internalWizard = true }

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        elevation = GlassElevation.Subtle,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (access.ready) {
                val readyLabel = when (access.backend) {
                    ActiveAccessBackend.LOCAL_ADB -> tr("内置无线调试已就绪", "Wireless ADB Ready")
                    else -> tr("Shizuku 已就绪", "Shizuku Ready")
                }
                ShizukuReadyBadge(readyLabel)
                if (onPrimaryRetry != null) {
                    GlassPrimaryButton(
                        onClick = onPrimaryRetry,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) { Text(primaryRetryLabel ?: tr("重试", "Retry"), maxLines = 1, softWrap = false) }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    ) {
                        GuideTextButton(tr("连接管理", "Manage"), openWizard)
                        GuideTextButton(tr("重新检测", "Re-check"), onRecheck)
                    }
                }
            } else {
                val localStatus = access.localAdbStatus
                if (wirelessSupported && state != ShizukuStepState.PERMISSION_NEEDED) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WorkbenchIconBadge(
                            icon = if (localStatus.paired) Icons.Default.Refresh else Icons.Default.Wifi,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                when {
                                    localStatus.isBusy -> tr("正在连接…", "Connecting…")
                                    localStatus.paired -> tr("无线调试 · 已配对", "Wireless ADB · Paired")
                                    else -> tr("无线调试直连", "Wireless ADB")
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                when {
                                    localStatus.isBusy -> tr("请按引导完成配对", "Complete pairing to continue")
                                    localStatus.paired -> tr("开启无线调试后自动重连", "Enable Wireless debugging to reconnect")
                                    else -> tr("无需安装 Shizuku，直接配对", "No Shizuku required")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (localStatus.paired && !localStatus.isBusy) {
                        GlassPrimaryButton(
                            onClick = {
                                if (LocalAdbManager.isWirelessDebuggingEnabled(context)) {
                                    scope.launch {
                                        val (ok, msg) = LocalAdbManager.connectNow(context)
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        if (ok) onRecheck()
                                    }
                                } else {
                                    openWizard()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) {
                            Text(tr("一键连接", "Connect Now"), maxLines = 1, softWrap = false)
                        }
                    } else {
                        GlassPrimaryButton(
                            onClick = openWizard,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        ) {
                            Text(
                                if (localStatus.isBusy) tr("查看进度", "View Progress")
                                else tr("开始连接", "Connect"),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GuideTextButton(tr("换用 Shizuku", "Use Shizuku"), openWizard)
                        GuideTextButton(tr("重新检测", "Re-check"), onRecheck)
                    }
                } else {
                    ShizukuStepProgress(state)
                    GuideBody(
                        when (state) {
                            ShizukuStepState.NOT_INSTALLED -> tr(
                                "需要 Shizuku 授权写入游戏目录。",
                                "Shizuku is required to write into the game folder."
                            )
                            ShizukuStepState.NOT_RUNNING -> shizukuStartNote()
                            ShizukuStepState.PERMISSION_NEEDED -> tr(
                                "Shizuku 服务已在运行，点下方授权即可。",
                                "Shizuku is running. Tap below to authorize."
                            )
                            ShizukuStepState.READY -> tr("Shizuku 已就绪", "Shizuku Ready")
                        }
                    )
                    ShizukuStepActions(state, context)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        GuideTextButton(tr("连接步骤", "Setup Guide"), openWizard)
                        GuideTextButton(tr("重新检测", "Re-check"), onRecheck)
                    }
                }
            }
        }
    }

    if (internalWizard) {
        ShizukuWizardSheet(
            onDismiss = { internalWizard = false },
            onReady = {
                internalWizard = false
                onRecheck()
            }
        )
    }
}

// =========================================================================
// 全新液态玻璃 · 单步渐进式傻瓜向导（ShizukuWizardSheet）
// =========================================================================

private enum class AccessWizardMode { WIRELESS_ADB, SHIZUKU }

private enum class WirelessGuidedStage {
    UNSUPPORTED,
    CONNECTED,
    CONNECTING,
    DEV_OPTIONS_OFF,
    WIFI_OFF,
    PAIRED_RECONNECT,
    PAIR_READY,
    PAIRING_IN_SETTINGS,
    CODE_ENTRY,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShizukuWizardSheet(onDismiss: () -> Unit, onReady: () -> Unit = {}) {
    val access by rememberAccessReadyState(onBecameReady = onReady)
    val shizukuStep = access.shizukuStep
    val localStatus = access.localAdbStatus
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val wirelessSupported = LocalAdbManager.isSupportedApi()

    var mode by rememberSaveable {
        mutableStateOf(
            when {
                !wirelessSupported -> AccessWizardMode.SHIZUKU
                access.backend == ActiveAccessBackend.SHIZUKU -> AccessWizardMode.SHIZUKU
                shizukuStep == ShizukuStepState.PERMISSION_NEEDED -> AccessWizardMode.SHIZUKU
                else -> AccessWizardMode.WIRELESS_ADB
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 520.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = glassPopupContainerColor(),
        contentColor = colors.onSurface,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.16f),
        dragHandle = {
            Box(Modifier.fillMaxWidth().glassSheetRim(), contentAlignment = Alignment.Center) {
                GlassSheetDragHandle()
            }
        }
    ) {
        ConfigureGlassPopupWindow(dimAmount = 0f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedContent(
                targetState = mode,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "wizardModeSwitch",
            ) { currentMode ->
                if (currentMode == AccessWizardMode.WIRELESS_ADB) {
                    BuiltInWirelessAdbWizard(
                        localStatus = localStatus,
                        wirelessSupported = wirelessSupported,
                        onSwitchToShizuku = { mode = AccessWizardMode.SHIZUKU },
                        onDone = onDismiss,
                    )
                } else {
                    ShizukuFallbackWizard(
                        state = shizukuStep,
                        wirelessSupported = wirelessSupported,
                        onSwitchToWireless = { mode = AccessWizardMode.WIRELESS_ADB },
                        onDone = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun BuiltInWirelessAdbWizard(
    localStatus: LocalAdbStatus,
    wirelessSupported: Boolean,
    onSwitchToShizuku: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val isEn = isEnUi()
    val colors = MaterialTheme.colorScheme
    val green = shizukuReadyColor()
    val guidance = remember { resolveOemPairGuidance(Build.MANUFACTURER, Build.BRAND, Build.MODEL) }

    var envTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) envTick++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val devEnabled = remember(envTick) { LocalAdbManager.isDeveloperOptionsEnabled(context) }
    val wirelessOn = remember(envTick) { LocalAdbManager.isWirelessDebuggingEnabled(context) }
    val wifiReady = remember(envTick) { LocalAdbManager.isLocalWifiOrLanActive(context) }
    val notifReady = remember(envTick) { areNotificationsReady(context) }
    val config = LocalConfiguration.current
    val isInMultiWindow = remember(config, envTick) {
        context.findActivity()?.isInMultiWindowMode == true
    }

    var manualCodeOpen by rememberSaveable { mutableStateOf(false) }
    var codeDigits by rememberSaveable { mutableStateOf("") }
    var manualPort by rememberSaveable { mutableStateOf("") }
    var portAutoFilled by rememberSaveable { mutableStateOf(false) }
    var lastAutoPort by rememberSaveable { mutableStateOf<Int?>(null) }
    var notifBlockedHint by rememberSaveable { mutableStateOf(false) }
    var pendingActionAfterPerm by remember { mutableStateOf<String?>(null) }
    var autoTriedOnce by rememberSaveable { mutableStateOf(false) }

    val detectedPort = localStatus.discoveredPairingPort

    // 通知权限一旦开启，自动收起权限提醒。
    LaunchedEffect(notifReady) {
        if (notifReady) notifBlockedHint = false
    }

    // mDNS 识别到配对端口时，自动填入端口输入框；弹窗关闭后清空失效的自动值，用户手填值不覆盖。
    LaunchedEffect(detectedPort) {
        if (detectedPort != null) {
            if (detectedPort != lastAutoPort || manualPort.isBlank() || portAutoFilled) {
                manualPort = detectedPort.toString()
                portAutoFilled = true
                lastAutoPort = detectedPort
            }
        } else if (portAutoFilled) {
            manualPort = ""
            portAutoFilled = false
            lastAutoPort = null
        }
    }

    // 已配对设备若打开向导或回到前台时「无线调试」已开着，自动静默连接，无需用户多点一次按钮。
    LaunchedEffect(envTick, localStatus.paired, localStatus.phase, wirelessOn) {
        if (wirelessSupported &&
            localStatus.paired &&
            wirelessOn &&
            localStatus.phase == LocalAdbPhase.PAIRED_DISCONNECTED &&
            !autoTriedOnce
        ) {
            autoTriedOnce = true
            LocalAdbManager.connectNow(context)
        }
    }

    // 成功连接后清空本地输入草稿
    LaunchedEffect(localStatus.phase) {
        if (localStatus.phase == LocalAdbPhase.CONNECTED) {
            manualCodeOpen = false
            codeDigits = ""
            manualPort = ""
            portAutoFilled = false
            lastAutoPort = null
        }
    }

    fun launchPairingFlow() {
        notifBlockedHint = false
        LocalAdbManager.startPairingService(context)
        openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
    }

    fun launchAutoReconnectFlow() {
        LocalAdbManager.startAutoReconnectService(context)
        openDeveloperWirelessDebugging(context, forBuiltInPairing = false)
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted ->
            envTick++
            val action = pendingActionAfterPerm
            pendingActionAfterPerm = null
            when (action) {
                "pair" -> {
                    if (granted || areNotificationsReady(context)) {
                        launchPairingFlow()
                    } else {
                        notifBlockedHint = true
                    }
                }
                "reconnect" -> launchAutoReconnectFlow()
            }
        }
    )

    fun runWithOptionalNotificationPerm(actionTag: String, requireForPairing: Boolean = false, block: () -> Unit) {
        if (areNotificationsReady(context)) {
            block()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingActionAfterPerm = actionTag
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (requireForPairing) {
            notifBlockedHint = true
        } else {
            block()
        }
    }

    fun submitSixDigitCode(digits: String) {
        val cleanCode = digits.filter(Char::isDigit)
        if (cleanCode.length != 6) return
        val port = manualPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: detectedPort
        if (port == null || port !in 1..65535) {
            Toast.makeText(
                context,
                I18n.tr("请保持系统配对弹窗开启，或手动输入端口号", "Keep the pairing dialog open or enter the port manually"),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        scope.launch {
            val (ok, msg) = LocalAdbManager.pairManually(context, null, port, cleanCode)
            if (ok) {
                Toast.makeText(context, I18n.tr("配对并连接成功", "Paired and connected"), Toast.LENGTH_SHORT).show()
                onDone()
            } else {
                codeDigits = ""
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val stage = when {
        !wirelessSupported -> WirelessGuidedStage.UNSUPPORTED
        localStatus.phase == LocalAdbPhase.CONNECTED -> WirelessGuidedStage.CONNECTED
        localStatus.phase == LocalAdbPhase.CONNECTING ||
            localStatus.phase == LocalAdbPhase.PAIRING_SUBMITTING -> WirelessGuidedStage.CONNECTING
        manualCodeOpen ||
            (localStatus.phase == LocalAdbPhase.PAIRING_LISTENING && (isInMultiWindow || detectedPort != null)) ->
            WirelessGuidedStage.CODE_ENTRY
        localStatus.phase == LocalAdbPhase.PAIRING_LISTENING -> WirelessGuidedStage.PAIRING_IN_SETTINGS
        localStatus.paired -> WirelessGuidedStage.PAIRED_RECONNECT
        !devEnabled -> WirelessGuidedStage.DEV_OPTIONS_OFF
        !wifiReady -> WirelessGuidedStage.WIFI_OFF
        else -> WirelessGuidedStage.PAIR_READY
    }

    // 处于填码页时自动开启轻量 mDNS 端口监听（服务已在监听时自动复用，离开自动释放）。
    DisposableEffect(stage == WirelessGuidedStage.CODE_ENTRY) {
        val watch = stage == WirelessGuidedStage.CODE_ENTRY && wirelessSupported
        if (watch) {
            LocalAdbManager.setUiPairingWatch(context, true)
        }
        onDispose {
            if (watch) {
                LocalAdbManager.setUiPairingWatch(context, false)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 1) 居中液态玻璃 Hero 徽章 + 简短大标题
        val heroIcon: ImageVector
        val heroTint: Color
        val heroTitle: String
        val heroSubtitle: String
        val heroLoading = stage == WirelessGuidedStage.CONNECTING

        when (stage) {
            WirelessGuidedStage.CONNECTED -> {
                heroIcon = Icons.Default.Check
                heroTint = green
                heroTitle = tr("已连接", "Connected")
                heroSubtitle = tr(
                    "可关闭无线调试，不影响装入 Mod",
                    "Wireless debugging may now be turned off"
                )
            }
            WirelessGuidedStage.CONNECTING -> {
                heroIcon = Icons.Default.Wifi
                heroTint = colors.primary
                heroTitle = if (localStatus.phase == LocalAdbPhase.PAIRING_SUBMITTING) {
                    tr("正在配对…", "Pairing…")
                } else {
                    tr("正在连接…", "Connecting…")
                }
                heroSubtitle = tr("请稍候", "Please wait")
            }
            WirelessGuidedStage.DEV_OPTIONS_OFF -> {
                heroIcon = Icons.Default.DeveloperMode
                heroTint = colors.primary
                heroTitle = tr("开启开发者选项", "Enable Developer Options")
                heroSubtitle = tr("仅需配置一次", "One-time setup")
            }
            WirelessGuidedStage.WIFI_OFF -> {
                heroIcon = Icons.Default.WifiOff
                heroTint = Color(0xFFC47A16)
                heroTitle = tr("请连接 Wi-Fi", "Connect Wi-Fi")
                heroSubtitle = tr("需连接任意 Wi-Fi，就绪后可切回移动网络", "Requires Wi-Fi; mobile data works once connected")
            }
            WirelessGuidedStage.PAIRED_RECONNECT -> {
                heroIcon = Icons.Default.Wifi
                heroTint = colors.primary
                heroTitle = tr("重新连接", "Reconnect")
                heroSubtitle = tr("开启「无线调试」后将自动连接", "Enable Wireless debugging to auto-connect")
            }
            WirelessGuidedStage.PAIRING_IN_SETTINGS -> {
                heroIcon = Icons.Default.NotificationsActive
                heroTint = colors.primary
                heroTitle = tr("在通知栏输入配对码", "Enter Code in Notification")
                heroSubtitle = tr(
                    "切回本应用将关闭系统弹窗并重置配对码",
                    "Switching back closes the system dialog and resets the code"
                )
            }
            WirelessGuidedStage.CODE_ENTRY -> {
                heroIcon = Icons.Default.Pin
                heroTint = colors.primary
                heroTitle = tr("分屏输入配对码", "Split-Screen Pairing")
                heroSubtitle = if (detectedPort != null) {
                    tr("已自动填入端口 $detectedPort，输入 6 位码自动连接", "Port $detectedPort auto-filled · Enter 6 digits")
                } else {
                    tr("保持系统弹窗开启，端口将自动填入", "Keep pairing dialog open to auto-fill port")
                }
            }
            WirelessGuidedStage.PAIR_READY -> {
                heroIcon = Icons.Default.Wifi
                heroTint = colors.primary
                heroTitle = tr("无线调试配对", "Wireless Pairing")
                heroSubtitle = tr("首次配对即可，无需安装 Shizuku", "One-time pairing · No Shizuku required")
            }
            WirelessGuidedStage.UNSUPPORTED -> {
                heroIcon = Icons.Default.Settings
                heroTint = colors.secondary
                heroTitle = tr("Android 10 不支持无线调试", "Requires Android 11+")
                heroSubtitle = tr("请改用 Shizuku 连接", "Please use Shizuku instead")
            }
        }

        WizardHeroHeader(
            icon = heroIcon,
            tint = heroTint,
            title = heroTitle,
            subtitle = heroSubtitle,
            loading = heroLoading,
        )

        // 2) 极简 3 步横向进度条（仅首次未配对流程展示）
        if (stage == WirelessGuidedStage.DEV_OPTIONS_OFF ||
            stage == WirelessGuidedStage.WIFI_OFF ||
            stage == WirelessGuidedStage.PAIR_READY ||
            stage == WirelessGuidedStage.PAIRING_IN_SETTINGS ||
            (stage == WirelessGuidedStage.CODE_ENTRY && !localStatus.paired)
        ) {
            val activeIndex = when (stage) {
                WirelessGuidedStage.DEV_OPTIONS_OFF -> 0
                else -> 1
            }
            CompactThreeStepBar(
                steps = listOf(
                    tr("开发者选项", "Developer"),
                    tr("无线配对", "Pair"),
                    tr("自动就绪", "Ready"),
                ),
                activeIndex = activeIndex,
            )
        }

        // 错误柔和提示条（仅最近一次连接/配对失败时出现）
        if (localStatus.phase == LocalAdbPhase.ERROR && localStatus.message.isNotBlank()) {
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                elevation = GlassElevation.Subtle,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        localStatus.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 3) 唯一焦点玻璃卡片 + 主按钮（每次只做 1 件事）
        when (stage) {
            WirelessGuidedStage.UNSUPPORTED -> {
                GlassPrimaryButton(
                    onClick = onSwitchToShizuku,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(tr("切换到 Shizuku", "Switch to Shizuku"), maxLines = 1, softWrap = false) }
            }

            WirelessGuidedStage.CONNECTED -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassSecondaryButton(
                        onClick = {
                            scope.launch {
                                LocalAdbManager.disconnect(context)
                                autoTriedOnce = true
                                Toast.makeText(
                                    context,
                                    I18n.tr("已断开无线调试连接", "Disconnected"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) { Text(tr("断开", "Disconnect"), maxLines = 1, softWrap = false) }
                    GlassPrimaryButton(
                        onClick = onDone,
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) { Text(tr("完成", "Done"), maxLines = 1, softWrap = false) }
                }
            }

            WirelessGuidedStage.CONNECTING -> {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    elevation = GlassElevation.Subtle,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            localStatus.message.ifBlank { tr("正在建立本地桥接…", "Starting local bridge…") },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            WirelessGuidedStage.DEV_OPTIONS_OFF -> {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    elevation = GlassElevation.Subtle,
                    active = true,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatusChip(
                            label = if (isEn) guidance.labelEn else guidance.labelZh,
                            tint = colors.primary,
                        )
                        Text(
                            if (isEn) guidance.devOptionsPathEn else guidance.devOptionsPathZh,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                        )
                    }
                }
                GlassPrimaryButton(
                    onClick = { openDeveloperWirelessDebugging(context, forBuiltInPairing = true) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(tr("前往开启", "Open Settings"), maxLines = 1, softWrap = false)
                }
            }

            WirelessGuidedStage.WIFI_OFF -> {
                GlassPrimaryButton(
                    onClick = { openWifiQuickPanel(context) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(tr("连接 Wi-Fi", "Connect Wi-Fi"), maxLines = 1, softWrap = false)
                }
                GuideTextButton(
                    label = tr("已连接，继续", "Continue"),
                    onClick = {
                        runWithOptionalNotificationPerm("pair", requireForPairing = true) { launchPairingFlow() }
                    },
                )
            }

            WirelessGuidedStage.PAIR_READY -> {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    elevation = GlassElevation.Subtle,
                    active = true,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SimpleIconStepRow(
                            icon = Icons.Default.ToggleOn,
                            text = tr(
                                "开启「无线调试」→「使用配对码配对设备」",
                                "Enable Wireless debugging → Pair with code"
                            ),
                        )
                        SimpleIconStepRow(
                            icon = Icons.Default.NotificationsActive,
                            text = tr(
                                "保持弹窗开启，在通知栏输入 6 位配对码",
                                "Keep dialog open and enter the 6-digit code in notification"
                            ),
                        )
                        val oemTip = if (guidance.vendorKey == "generic") null
                        else (if (isEn) guidance.extraTipsEn else guidance.extraTipsZh).firstOrNull()
                        if (!oemTip.isNullOrBlank()) {
                            Text(
                                oemTip,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (notifBlockedHint && !notifReady) {
                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        elevation = GlassElevation.Subtle,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = Color(0xFFC47A16),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                tr("请开启通知权限以使用通知栏输入，或改用分屏输入", "Enable notifications to reply on top, or use Split-screen"),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            GuideTextButton(
                                label = tr("前往开启", "Enable"),
                                onClick = { openAppNotificationSettings(context) },
                            )
                        }
                    }
                }
                GlassPrimaryButton(
                    onClick = {
                        if (isInMultiWindow) {
                            manualCodeOpen = true
                            openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
                        } else {
                            runWithOptionalNotificationPerm("pair", requireForPairing = true) { launchPairingFlow() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(
                        if (isInMultiWindow) tr("打开无线调试", "Open Settings")
                        else tr("开始配对", "Start Pairing"),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            WirelessGuidedStage.PAIRING_IN_SETTINGS -> {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    elevation = GlassElevation.Subtle,
                    active = true,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SimpleIconStepRow(
                            icon = Icons.Default.ToggleOn,
                            text = tr(
                                "打开「使用配对码配对设备」并保持开启",
                                "Open \"Pair with pairing code\" and keep it open"
                            ),
                        )
                        SimpleIconStepRow(
                            icon = Icons.Default.NotificationsActive,
                            text = tr(
                                "在通知栏输入 6 位配对码（端口自动识别）",
                                "Enter the 6-digit code in notification (port auto-detected)"
                            ),
                        )
                        if (!notifReady) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    tr("通知权限未开启", "Notifications are disabled"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFC47A16),
                                    modifier = Modifier.weight(1f),
                                )
                                GuideTextButton(
                                    label = tr("前往开启", "Enable"),
                                    onClick = { openAppNotificationSettings(context) },
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassSecondaryButton(
                        onClick = {
                            LocalAdbManager.stopPairingService(context)
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) { Text(tr("取消", "Cancel"), maxLines = 1, softWrap = false) }
                    GlassPrimaryButton(
                        onClick = {
                            openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
                        },
                        modifier = Modifier.weight(1.4f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(tr("打开无线调试", "Open Settings"), maxLines = 1, softWrap = false)
                    }
                }
            }

            WirelessGuidedStage.CODE_ENTRY -> {
                LiquidGlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    elevation = GlassElevation.Subtle,
                    active = true,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (!isInMultiWindow && detectedPort == null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFC47A16),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    tr(
                                        "请使用分屏或小窗保持弹窗开启，切回将失效",
                                        "Use split-screen to keep the pairing dialog open"
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        CompactGlassPortInput(
                            value = manualPort,
                            onValueChange = { next ->
                                val clean = next.filter(Char::isDigit).take(5)
                                manualPort = clean
                                portAutoFilled = detectedPort != null && clean == detectedPort.toString()
                            },
                            placeholder = tr("端口号（自动填入，支持手动输入）", "Port (auto-filled)"),
                            autoFilled = portAutoFilled && detectedPort != null,
                            detecting = detectedPort == null,
                            readyTint = green,
                        )

                        OtpSixDigitInput(
                            code = codeDigits,
                            enabled = !localStatus.isBusy || localStatus.phase == LocalAdbPhase.PAIRING_LISTENING,
                            onCodeChange = { next ->
                                val clean = next.filter(Char::isDigit).take(6)
                                codeDigits = clean
                                val effectivePort = manualPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: detectedPort
                                if (clean.length == 6 && effectivePort != null) {
                                    submitSixDigitCode(clean)
                                }
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassSecondaryButton(
                        onClick = {
                            if (localStatus.phase == LocalAdbPhase.PAIRING_LISTENING) {
                                LocalAdbManager.stopPairingService(context)
                            }
                            manualCodeOpen = false
                            codeDigits = ""
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) { Text(tr("返回", "Back"), maxLines = 1, softWrap = false) }
                    GlassPrimaryButton(
                        onClick = {
                            val effectivePort = manualPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: detectedPort
                            if (codeDigits.length == 6 && effectivePort != null) {
                                submitSixDigitCode(codeDigits)
                            } else {
                                openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
                            }
                        },
                        modifier = Modifier.weight(1.4f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        val readyToPair = codeDigits.length == 6 &&
                            (manualPort.toIntOrNull()?.takeIf { it in 1..65535 } != null || detectedPort != null)
                        Text(
                            if (readyToPair) tr("配对", "Pair")
                            else tr("打开无线调试", "Open Settings"),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            WirelessGuidedStage.PAIRED_RECONNECT -> {
                GlassPrimaryButton(
                    onClick = {
                        if (wirelessOn) {
                            scope.launch {
                                val (ok, msg) = LocalAdbManager.connectNow(context)
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                if (ok) onDone()
                            }
                        } else {
                            runWithOptionalNotificationPerm("reconnect") { launchAutoReconnectFlow() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(
                        if (wirelessOn) tr("立即连接", "Connect")
                        else tr("开启无线调试", "Open Wireless Debugging"),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompactFooterLink(tr("重新配对", "Re-pair")) {
                        runWithOptionalNotificationPerm("pair", requireForPairing = true) { launchPairingFlow() }
                    }
                    FooterDot()
                    CompactFooterLink(tr("清除", "Reset")) {
                        scope.launch {
                            LocalAdbManager.clearPairing(context)
                            autoTriedOnce = false
                            Toast.makeText(context, I18n.tr("已清除配对", "Pairing cleared"), Toast.LENGTH_SHORT).show()
                        }
                    }
                    FooterDot()
                    CompactFooterLink(tr("改用 Shizuku", "Shizuku")) {
                        onSwitchToShizuku()
                    }
                }
            }
        }

        // 4) 底部极克制切换行（不抢主流程视觉焦点；已配对态已在上方单行整合）
        if (stage != WirelessGuidedStage.CONNECTED &&
            stage != WirelessGuidedStage.UNSUPPORTED &&
            stage != WirelessGuidedStage.PAIRED_RECONNECT
        ) {
            Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (stage != WirelessGuidedStage.CODE_ENTRY) {
                    CompactFooterLink(tr("分屏输入", "Split-screen")) {
                        manualCodeOpen = true
                    }
                    FooterDot()
                }
                CompactFooterLink(tr("改用 Shizuku", "Use Shizuku")) {
                    onSwitchToShizuku()
                }
            }
        }
    }
}

@Composable
private fun ShizukuFallbackWizard(
    state: ShizukuStepState,
    wirelessSupported: Boolean,
    onSwitchToWireless: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val green = shizukuReadyColor()

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WizardHeroHeader(
            icon = if (state == ShizukuStepState.READY) Icons.Default.Check else Icons.Default.Settings,
            tint = if (state == ShizukuStepState.READY) green else colors.primary,
            title = if (state == ShizukuStepState.READY) tr("Shizuku 已连接", "Shizuku Connected")
            else tr("使用 Shizuku", "Use Shizuku"),
            subtitle = if (state == ShizukuStepState.READY) {
                tr("现在可直接装入 Mod", "Ready to install mods")
            } else {
                tr("支持 Root 与 Android 10", "For Root and Android 10")
            },
        )

        if (state != ShizukuStepState.READY) {
            CompactThreeStepBar(
                steps = listOf(
                    tr("安装", "Install"),
                    tr("启动", "Start"),
                    tr("授权", "Authorize"),
                ),
                activeIndex = state.ordinal.coerceAtMost(2),
            )
            LiquidGlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                elevation = GlassElevation.Subtle,
                active = true,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GuideBody(
                        when (state) {
                            ShizukuStepState.NOT_INSTALLED -> tr(
                                "安装 Shizuku 后返回即可。",
                                "Install Shizuku and return here."
                            )
                            ShizukuStepState.NOT_RUNNING -> tr(
                                "请启动 Shizuku 服务后返回。",
                                "Start Shizuku, then return here."
                            )
                            else -> tr(
                                "点击下方授权并选择「始终允许」。",
                                "Tap below and choose Allow all the time."
                            )
                        }
                    )
                }
            }
            ShizukuStepActions(state, context)
        } else {
            GlassPrimaryButton(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(tr("完成", "Done"), maxLines = 1, softWrap = false) }
        }

        if (wirelessSupported) {
            CompactFooterLink(tr("改用无线调试直连", "Switch to Wireless ADB")) {
                onSwitchToWireless()
            }
        }
    }
}

// =========================================================================
// Liquid Glass 精致基础构件（Hero 徽章 / 3 步胶囊 / 6 格 OTP / 底部轻链接）
// =========================================================================

@Composable
private fun WizardHeroHeader(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    loading: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(shape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            tint.copy(alpha = if (dark) 0.28f else 0.18f),
                            tint.copy(alpha = if (dark) 0.10f else 0.06f),
                        )
                    )
                )
                .border(1.dp, tint.copy(alpha = if (dark) 0.36f else 0.24f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.6.dp,
                    color = tint,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = tint,
                )
            }
        }
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun CompactThreeStepBar(steps: List<String>, activeIndex: Int) {
    val colors = MaterialTheme.colorScheme
    val green = shizukuReadyColor()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        steps.forEachIndexed { idx, label ->
            val done = idx < activeIndex
            val active = idx == activeIndex
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.5.dp)
                        .padding(horizontal = 6.dp)
                        .background(
                            if (done) green.copy(alpha = 0.45f)
                            else colors.outlineVariant.copy(alpha = 0.55f),
                            CircleShape
                        )
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .background(
                            when {
                                done -> green.copy(alpha = 0.16f)
                                active -> colors.primary
                                else -> colors.onSurface.copy(alpha = 0.08f)
                            },
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done) {
                        Icon(Icons.Default.Check, null, Modifier.size(12.dp), tint = green)
                    } else {
                        Text(
                            "${idx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        done -> green
                        active -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    },
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun SimpleIconStepRow(icon: ImageVector, text: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(colors.primary.copy(alpha = 0.11f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.primary)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatusChip(label: String, tint: Color) {
    Row(
        modifier = Modifier
            .background(tint.copy(alpha = 0.12f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(tint, CircleShape))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompactGlassPortInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    autoFilled: Boolean = false,
    detecting: Boolean = false,
    readyTint: Color = shizukuReadyColor(),
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val borderColor = when {
        autoFilled -> readyTint.copy(alpha = 0.50f)
        else -> colors.outlineVariant.copy(alpha = 0.65f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(shape)
            .background(
                if (autoFilled) readyTint.copy(alpha = 0.06f)
                else colors.surface.copy(alpha = 0.55f)
            )
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = TextStyle(
                    color = colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        when {
            autoFilled -> {
                Row(
                    modifier = Modifier
                        .background(readyTint.copy(alpha = 0.14f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.size(6.dp).background(readyTint, CircleShape))
                    Text(
                        tr("已自动填入", "Auto"),
                        style = MaterialTheme.typography.labelSmall,
                        color = readyTint,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            detecting && value.isEmpty() -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.6.dp,
                        color = colors.primary,
                    )
                    Text(
                        tr("识别中", "Detecting"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/**
 * 6 格液态玻璃验证码输入框（适配 6 位无线调试配对码，输满自动提交）。
 */
@Composable
private fun OtpSixDigitInput(
    code: String,
    enabled: Boolean,
    onCodeChange: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = enabled,
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) { runCatching { focusRequester.requestFocus() } },
        contentAlignment = Alignment.Center,
    ) {
        BasicTextField(
            value = code,
            onValueChange = onCodeChange,
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
                .focusRequester(focusRequester),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            repeat(6) { idx ->
                val ch = code.getOrNull(idx)?.toString().orEmpty()
                val focused = idx == code.length.coerceAtMost(5) && enabled
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(shape)
                        .background(
                            if (ch.isNotEmpty()) colors.primary.copy(alpha = 0.10f)
                            else colors.surface.copy(alpha = 0.62f)
                        )
                        .border(
                            width = if (focused) 1.6.dp else 1.dp,
                            color = when {
                                focused -> colors.primary
                                ch.isNotEmpty() -> colors.primary.copy(alpha = 0.45f)
                                else -> colors.outlineVariant.copy(alpha = 0.65f)
                            },
                            shape = shape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = ch.ifEmpty { "·" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (ch.isNotEmpty()) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactFooterLink(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun FooterDot() {
    Box(
        modifier = Modifier
            .size(3.dp)
            .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
    )
}

private fun shizukuStartNote(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        I18n.tr(
            "已 Root 设备可直接打开 Shizuku 点启动；未 Root 设备也可使用内置无线调试免装直连。",
            "Rooted devices can tap Start in Shizuku; non-root devices can use Built-in Wireless ADB."
        )
    } else {
        I18n.tr(
            "Android 10 无无线调试，请在 Shizuku 内按「连接电脑启动」或 Root 模式启动。",
            "Android 10 lacks Wireless debugging. Start Shizuku via PC ADB or Root."
        )
    }

@Composable
private fun ShizukuStepActions(state: ShizukuStepState, context: Context) {
    when (state) {
        ShizukuStepState.NOT_INSTALLED -> {
            GlassPrimaryButton(
                onClick = { openShizukuDownload(context) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(tr("下载安装 Shizuku", "Download Shizuku"), maxLines = 1, softWrap = false) }
        }
        ShizukuStepState.NOT_RUNNING -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                GlassSecondaryButton(
                    onClick = { openDeveloperWirelessDebugging(context) },
                    modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                ) { Text(tr("开发者选项", "Dev Options"), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                GlassPrimaryButton(
                    onClick = { openShizukuApp(context) },
                    modifier = Modifier.weight(1.2f).heightIn(min = 46.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                ) { Text(tr("打开 Shizuku", "Open Shizuku"), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            }
        }
        ShizukuStepState.PERMISSION_NEEDED -> {
            GlassPrimaryButton(
                onClick = { requestShizukuPermissionSafely(context) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(tr("一键弹出授权", "Grant Permission"), maxLines = 1, softWrap = false) }
        }
        ShizukuStepState.READY -> Unit
    }
}

@Composable
private fun ShizukuStepProgress(state: ShizukuStepState) {
    CompactThreeStepBar(
        steps = listOf(
            tr("安装", "Install"),
            tr("启动", "Start"),
            tr("授权", "Authorize"),
        ),
        activeIndex = state.ordinal.coerceAtMost(2),
    )
}

@Composable
private fun ShizukuReadyBadge(message: String) {
    val green = shizukuReadyColor()
    Row(
        modifier = Modifier
            .background(green.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp), tint = green)
        Text(message, style = MaterialTheme.typography.labelLarge, color = green)
    }
}

@Composable
private fun shizukuReadyColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFF96E1B6) else Color(0xFF20683F)

@Composable
private fun GuideBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun GuideTextButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    TextButton(
        onClick = onClick,
        modifier = modifier.bouncyPress(interaction),
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) { Text(label, maxLines = 1, softWrap = false) }
}
