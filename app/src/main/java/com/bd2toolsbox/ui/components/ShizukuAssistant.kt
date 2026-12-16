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
 */
fun openDeveloperWirelessDebugging(context: Context, forBuiltInPairing: Boolean = false) {
    runCatching {
        val enabled = LocalAdbManager.isDeveloperOptionsEnabled(context)
        if (enabled) {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val highlightKey = "toggle_adb_wireless"
                    val args = Bundle().apply { putString(":settings:fragment_args_key", highlightKey) }
                    putExtra(":settings:fragment_args_key", highlightKey)
                    putExtra(":settings:show_fragment_args", args)
                }
            }
            context.startGuideActivity(intent)
            context.shizukuTip(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (forBuiltInPairing) {
                        I18n.tr(
                            "开启「无线调试」后点「使用配对码配对设备」，在通知栏填入 6 位码即可",
                            "Turn on \"Wireless debugging\", tap \"Pair device with pairing code\", and submit the 6 digits in the notification."
                        )
                    } else {
                        I18n.tr(
                            "拨开「无线调试」开关即可自动连接",
                            "Toggle \"Wireless debugging\" ON to connect automatically."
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
            context.startGuideActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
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

private fun Context.startGuideActivity(intent: Intent) {
    if (generateSequence(this) { (it as? ContextWrapper)?.baseContext }.none { it is Activity }) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
                                    localStatus.isBusy -> tr("按提示完成配对即可", "Finish pairing to continue")
                                    localStatus.paired -> tr("开启开关即可自动重连", "Toggle ON to auto-connect")
                                    else -> tr("免装 Shizuku，一步配置", "No Shizuku needed")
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
                                else tr("去连接", "Connect"),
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
                        GuideTextButton(tr("重检", "Re-check"), onRecheck)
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
    val wifiReady = remember(envTick) { LocalAdbManager.isLocalWifiOrLanActive() }

    var manualCodeOpen by rememberSaveable { mutableStateOf(false) }
    var codeDigits by rememberSaveable { mutableStateOf("") }
    var manualPort by rememberSaveable { mutableStateOf("") }
    var pendingActionAfterPerm by remember { mutableStateOf<String?>(null) }
    var autoTriedOnce by rememberSaveable { mutableStateOf(false) }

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
        }
    }

    fun launchPairingFlow() {
        LocalAdbManager.startPairingService(context)
        openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
    }

    fun launchAutoReconnectFlow() {
        LocalAdbManager.startAutoReconnectService(context)
        openDeveloperWirelessDebugging(context, forBuiltInPairing = false)
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = {
            envTick++
            val action = pendingActionAfterPerm
            pendingActionAfterPerm = null
            when (action) {
                "pair" -> launchPairingFlow()
                "reconnect" -> launchAutoReconnectFlow()
            }
        }
    )

    fun runWithOptionalNotificationPerm(actionTag: String, block: () -> Unit) {
        if (!areNotificationsReady(context) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingActionAfterPerm = actionTag
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            block()
        }
    }

    fun submitSixDigitCode(digits: String) {
        val cleanCode = digits.filter(Char::isDigit)
        if (cleanCode.length != 6) return
        val port = localStatus.discoveredPairingPort ?: manualPort.toIntOrNull()
        if (port == null || port !in 1..65535) {
            Toast.makeText(
                context,
                I18n.tr("请先填写配对窗口显示的 5 位端口号", "Enter the 5-digit pairing port shown on screen"),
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
        manualCodeOpen || localStatus.phase == LocalAdbPhase.PAIRING_LISTENING -> WirelessGuidedStage.CODE_ENTRY
        localStatus.paired -> WirelessGuidedStage.PAIRED_RECONNECT
        !devEnabled -> WirelessGuidedStage.DEV_OPTIONS_OFF
        !wifiReady -> WirelessGuidedStage.WIFI_OFF
        else -> WirelessGuidedStage.PAIR_READY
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
                    "现在可关闭无线调试，不影响装入 Mod",
                    "You can turn off Wireless debugging now"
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
                heroSubtitle = tr("仅需开启一次", "One-time setup")
            }
            WirelessGuidedStage.WIFI_OFF -> {
                heroIcon = Icons.Default.WifiOff
                heroTint = Color(0xFFC47A16)
                heroTitle = tr("请先连 Wi-Fi", "Connect Wi-Fi")
                heroSubtitle = tr("任意 Wi-Fi 或热点都行，连上后可切回流量", "Any Wi-Fi or hotspot works")
            }
            WirelessGuidedStage.PAIRED_RECONNECT -> {
                heroIcon = Icons.Default.Wifi
                heroTint = colors.primary
                heroTitle = tr("重新连接", "Reconnect")
                heroSubtitle = tr("打开「无线调试」开关即可自动连上", "Turn on Wireless debugging to auto-connect")
            }
            WirelessGuidedStage.CODE_ENTRY -> {
                heroIcon = Icons.Default.Pin
                heroTint = colors.primary
                heroTitle = tr("输入 6 位配对码", "Enter 6-Digit Code")
                heroSubtitle = if (localStatus.discoveredPairingPort != null) {
                    tr("已识别端口 ${localStatus.discoveredPairingPort}，填满自动连接", "Port ${localStatus.discoveredPairingPort} detected")
                } else {
                    tr("填满 6 位自动连接", "Connects automatically")
                }
            }
            WirelessGuidedStage.PAIR_READY -> {
                heroIcon = Icons.Default.Wifi
                heroTint = colors.primary
                heroTitle = tr("无线调试配对", "Wireless Pairing")
                heroSubtitle = tr("仅需配对一次，免装 Shizuku", "Pair once · No Shizuku needed")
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
                    Text(tr("去开启", "Open Settings"), maxLines = 1, softWrap = false)
                }
            }

            WirelessGuidedStage.WIFI_OFF -> {
                GlassPrimaryButton(
                    onClick = { openWifiQuickPanel(context) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(tr("连 Wi-Fi", "Choose Wi-Fi"), maxLines = 1, softWrap = false)
                }
                GuideTextButton(
                    label = tr("已连好，继续", "Continue"),
                    onClick = {
                        runWithOptionalNotificationPerm("pair") { launchPairingFlow() }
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
                                "开「无线调试」→ 点「使用配对码」",
                                "Turn on Wireless debugging → Pair with code"
                            ),
                        )
                        SimpleIconStepRow(
                            icon = Icons.Default.NotificationsActive,
                            text = tr(
                                "在通知栏输入 6 位码，自动完成",
                                "Enter the 6-digit code in the notification"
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
                GlassPrimaryButton(
                    onClick = {
                        runWithOptionalNotificationPerm("pair") { launchPairingFlow() }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(tr("去配对", "Start Pairing"), maxLines = 1, softWrap = false)
                }
            }

            WirelessGuidedStage.CODE_ENTRY -> {
                val detectedPort = localStatus.discoveredPairingPort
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
                        if (detectedPort != null) {
                            StatusChip(
                                label = tr("已识别端口 $detectedPort", "Port $detectedPort detected"),
                                tint = green,
                            )
                        } else {
                            if (localStatus.phase == LocalAdbPhase.PAIRING_LISTENING) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Text(
                                        tr("正在等待配对弹窗…", "Waiting for pairing dialog…"),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.primary,
                                    )
                                }
                            }
                            CompactGlassPortInput(
                                value = manualPort,
                                onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                                placeholder = tr("配对端口（如 37281）", "Pairing port (e.g. 37281)"),
                            )
                        }

                        OtpSixDigitInput(
                            code = codeDigits,
                            enabled = !localStatus.isBusy || localStatus.phase == LocalAdbPhase.PAIRING_LISTENING,
                            onCodeChange = { next ->
                                val clean = next.filter(Char::isDigit).take(6)
                                codeDigits = clean
                                if (clean.length == 6 && (detectedPort != null || manualPort.toIntOrNull() in 1..65535)) {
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
                            if (codeDigits.length == 6) {
                                submitSixDigitCode(codeDigits)
                            } else {
                                openDeveloperWirelessDebugging(context, forBuiltInPairing = true)
                            }
                        },
                        modifier = Modifier.weight(1.4f).heightIn(min = 46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            if (codeDigits.length == 6) tr("配对", "Pair")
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
                        else tr("去开启无线调试", "Open Wireless Debugging"),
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
                        runWithOptionalNotificationPerm("pair") { launchPairingFlow() }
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
                    CompactFooterLink(tr("输入配对码", "Enter Code")) {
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
                                "打开 Shizuku 点「启动」后返回。",
                                "Open Shizuku, tap Start, then return."
                            )
                            else -> tr(
                                "点击下方授权并选「始终允许」。",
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
            CompactFooterLink(tr("改用免 Shizuku 直连", "Switch to Wireless ADB")) {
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
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.55f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.65f), shape)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant.copy(alpha = 0.72f),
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
                fontWeight = FontWeight.Medium,
            ),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.fillMaxWidth(),
        )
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
