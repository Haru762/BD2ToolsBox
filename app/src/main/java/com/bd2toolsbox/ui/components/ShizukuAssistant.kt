package com.bd2toolsbox.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.ui.dialogs.GlassPrimaryButton
import com.bd2toolsbox.ui.dialogs.GlassSecondaryButton
import com.bd2toolsbox.ui.dialogs.GlassSheetDragHandle
import com.bd2toolsbox.ui.i18n.tr
import rikka.shizuku.Shizuku

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_DOWNLOAD_URL_ZH = "https://shizuku.rikka.app/zh-hans/download/"
private const val SHIZUKU_DOWNLOAD_URL_EN = "https://shizuku.rikka.app/download/"
internal const val SHIZUKU_PERMISSION_REQUEST_CODE = 1001

// The first three states correspond to the active step; READY means all three are done.
enum class ShizukuStepState { NOT_INSTALLED, NOT_RUNNING, PERMISSION_NEEDED, READY }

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
        // Shizuku dispatches unqualified listeners on the main thread.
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

fun openShizukuDownload(context: Context) {
    val url = if (I18n.isEn()) SHIZUKU_DOWNLOAD_URL_EN else SHIZUKU_DOWNLOAD_URL_ZH
    runCatching {
        context.startGuideActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        context.shizukuTip(
            I18n.tr(
                "无法打开浏览器，请手动访问 shizuku.rikka.app 下载",
                "Unable to open browser. Visit shizuku.rikka.app manually to download."
            )
        )
    }
}

fun openDeveloperWirelessDebugging(context: Context) {
    runCatching {
        val enabled = Settings.Global.getInt(
            context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0
        ) == 1
        if (enabled) {
            context.startGuideActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            context.shizukuTip(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    I18n.tr(
                        "向下滑找到「无线调试」，开启后再点「使用配对码配对设备」",
                        "Scroll down to \"Wireless debugging\", enable it, then tap \"Pair device with pairing code\"."
                    )
                } else {
                    I18n.tr(
                        "此系统没有「无线调试」，请开启「USB 调试」，再按 Shizuku 的电脑启动说明操作",
                        "Wireless debugging requires Android 11+. Enable USB debugging and start Shizuku via PC."
                    )
                }
            )
        } else {
            context.startGuideActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            context.shizukuTip(
                I18n.tr(
                    "请找到「版本号」（或系统版本）连续点击 7 次开启开发者选项，再返回点此按钮",
                    "Tap \"Build number\" 7 times to enable Developer options, then return and tap this button."
                )
            )
        }
    }.onFailure {
        context.shizukuTip(
            I18n.tr(
                "无法打开设置，请手动进入「关于手机」或「开发者选项」",
                "Unable to open Settings. Navigate to About phone or Developer options manually."
            )
        )
    }
}

fun openShizukuApp(context: Context) {
    runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (intent != null) context.startGuideActivity(intent) else openShizukuDownload(context)
    }.onFailure {
        context.shizukuTip(I18n.tr("无法打开 Shizuku，请从桌面手动打开", "Unable to launch Shizuku. Open it from your home screen."))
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
                "Permission prompt failed. Open Shizuku and enable BD2 ToolsBox under \"Authorized applications\"."
            )
        )
    }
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

private fun installInstructionsText(): String = I18n.tr(
    "安卓系统保护了游戏目录，需借助免费开源工具 Shizuku 授权写入（免 Root）。",
    "Android restricts access to game folders. Shizuku grants write access without root."
)

private fun authorizeInstructionsText(): String = I18n.tr(
    "Shizuku 服务已在运行！最后一步：给本工具点「始终允许」即可。",
    "Shizuku service is running! Tap \"Allow all the time\" to authorize BD2 ToolsBox."
)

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
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = GlassElevation.Subtle
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ShizukuStepProgress(state)
            when (state) {
                ShizukuStepState.NOT_INSTALLED -> GuideBody(installInstructionsText())
                ShizukuStepState.NOT_RUNNING -> GuideBody(shizukuStartNote())
                ShizukuStepState.PERMISSION_NEEDED -> GuideBody(authorizeInstructionsText())
                ShizukuStepState.READY -> ShizukuReadyBadge(tr("Shizuku 已连接就绪", "Shizuku connected and ready"))
            }
            ShizukuStepActions(state, context)
            if (state == ShizukuStepState.READY && onPrimaryRetry != null) {
                GlassPrimaryButton(onClick = onPrimaryRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(primaryRetryLabel ?: tr("重试", "Retry"))
                }
            }
            if (state != ShizukuStepState.READY || onPrimaryRetry == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state != ShizukuStepState.READY && onOpenFullWizard != null) {
                        GuideTextButton(tr("查看详细图文步骤", "Step-by-step Setup Guide"), onOpenFullWizard)
                    }
                    GuideTextButton(tr("重新检测", "Re-check"), onRecheck)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShizukuWizardSheet(onDismiss: () -> Unit, onReady: () -> Unit = {}) {
    val state by rememberShizukuStepState(onBecameReady = onReady)
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val wirelessSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 560.dp,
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
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                tr("Shizuku 连接向导", "Shizuku Setup Wizard"),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall
            )
            if (state != ShizukuStepState.READY) {
                GuideBody(
                    tr(
                        "跟着当前亮起的一步操作，回到这里会自动更新进度。",
                        "Follow the highlighted step below. Status updates automatically upon return."
                    )
                )
            }
            WizardStep(ShizukuStepState.NOT_INSTALLED, state, tr("安装 Shizuku", "Install Shizuku")) {
                GuideBody(installInstructionsText())
                GuideBody(tr("下载并安装 Shizuku 后返回这里。", "Download and install Shizuku, then return here."))
                ShizukuStepActions(ShizukuStepState.NOT_INSTALLED, context)
            }
            WizardStep(
                ShizukuStepState.NOT_RUNNING, state,
                if (wirelessSupported) {
                    tr("开启无线调试并配对", "Enable Wireless Debugging & Pair")
                } else {
                    tr("通过电脑启动 Shizuku", "Start Shizuku via PC")
                }
            ) {
                GuideBody(shizukuStartNote())
                if (wirelessSupported) WirelessDebuggingInstructions()
                ShizukuStepActions(ShizukuStepState.NOT_RUNNING, context)
            }
            WizardStep(ShizukuStepState.PERMISSION_NEEDED, state, tr("授权 BD2 ToolsBox", "Authorize BD2 ToolsBox")) {
                GuideBody(authorizeInstructionsText())
                ShizukuStepActions(ShizukuStepState.PERMISSION_NEEDED, context)
            }
            if (state == ShizukuStepState.READY) {
                ShizukuReadyBadge(
                    tr(
                        "🎉 已全部就绪，现在可以一键装入 Mod 与建立索引了！",
                        "All set! You can now install mods and index game bundles."
                    )
                )
                GlassPrimaryButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("完成", "Done"))
                }
            } else {
                GuideTextButton(tr("稍后继续", "Later"), onDismiss, Modifier.align(Alignment.End))
            }
        }
    }
}

private fun shizukuStartNote(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        I18n.tr(
            "未 Root 手机走「无线调试」（需连 Wi-Fi）；已 Root 手机直接打开 Shizuku 点启动即可。",
            "Non-root devices use Wireless Debugging (Wi-Fi required); rooted devices can tap Start directly in Shizuku."
        )
    } else {
        I18n.tr(
            "Android 10 没有无线调试。未 Root 手机请打开 Shizuku，按「通过连接电脑启动」操作；已 Root 手机可直接在 Shizuku 点启动。",
            "Android 10 lacks Wireless Debugging. Follow Shizuku's ADB-via-PC guide, or tap Start directly if rooted."
        )
    }

@Composable
private fun WirelessDebuggingInstructions() {
    val instructions = listOf(
        tr(
            "连接 Wi-Fi，打开开发者选项，开启「无线调试」。若还没有开发者选项，在「关于手机」里连续点 7 次「版本号」，再回到这里点一次。",
            "Connect to Wi-Fi, open Developer options, and enable Wireless debugging. (Tap Build number 7 times in About phone if Developer options is hidden.)"
        ),
        tr(
            "打开 Shizuku，在「通过无线调试启动」里点「配对」。已经配对过的手机只需开启无线调试，再到 Shizuku 点「启动」。",
            "Open Shizuku and tap \"Pairing\" under Start via Wireless debugging. If already paired, simply tap \"Start\"."
        ),
        tr(
            "回到系统的「无线调试」，点「使用配对码配对设备」。保留配对窗口，下拉通知栏，展开 Shizuku 的通知，点「输入配对码」，填入刚显示的 6 位数字。看不到通知时，先允许 Shizuku 发送通知。",
            "In system Wireless debugging, tap \"Pair device with pairing code\", pull down the notification shade, and enter the 6-digit code into Shizuku's notification."
        ),
        tr(
            "配对成功后，回到 Shizuku 点「启动」，再切回本工具。",
            "Once paired, tap \"Start\" in Shizuku and switch back to BD2 ToolsBox."
        )
    )
    instructions.forEachIndexed { index, instruction ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${index + 1}.",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            GuideBody(instruction, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ShizukuStepActions(state: ShizukuStepState, context: Context) {
    when (state) {
        ShizukuStepState.NOT_INSTALLED -> {
            GlassPrimaryButton(
                onClick = { openShizukuDownload(context) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("下载安装 Shizuku", "Download Shizuku"), textAlign = TextAlign.Center) }
        }
        ShizukuStepState.NOT_RUNNING -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                GlassSecondaryButton(
                    onClick = { openDeveloperWirelessDebugging(context) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(tr("① 打开开发者选项", "1. Open Developer Options"), textAlign = TextAlign.Center) }
                GlassPrimaryButton(
                    onClick = { openShizukuApp(context) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(tr("② 打开 Shizuku 启动", "2. Open Shizuku & Start"), textAlign = TextAlign.Center) }
            }
        }
        ShizukuStepState.PERMISSION_NEEDED -> {
            GlassPrimaryButton(
                onClick = { requestShizukuPermissionSafely(context) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(tr("一键弹出授权", "Grant Permission")) }
        }
        ShizukuStepState.READY -> Unit
    }
}

@Composable
private fun ShizukuStepProgress(state: ShizukuStepState) {
    val labels = listOf(
        tr("安装", "Install"),
        tr("启动服务", "Start Service"),
        tr("允许授权", "Authorize")
    )
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEachIndexed { index, label ->
            if (index > 0) {
                Text(
                    "→",
                    modifier = Modifier.padding(top = 5.dp).clearAndSetSemantics {},
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(
                modifier = Modifier.weight(1f).stepSemantics(index, state),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ShizukuStepDot(index, state)
                Text(
                    label,
                    textAlign = TextAlign.Center,
                    fontWeight = if (index == state.ordinal) FontWeight.Bold else FontWeight.Medium,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun WizardStep(
    step: ShizukuStepState,
    current: ShizukuStepState,
    title: String,
    content: @Composable () -> Unit
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = GlassElevation.Subtle,
        active = step == current
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.stepSemantics(step.ordinal, current),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShizukuStepDot(step.ordinal, current)
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            if (step == current) content()
        }
    }
}

private fun Modifier.stepSemantics(index: Int, state: ShizukuStepState) =
    semantics(mergeDescendants = true) {
        stateDescription = when {
            index < state.ordinal -> I18n.tr("已完成", "Completed")
            index == state.ordinal -> I18n.tr("当前步骤", "Current step")
            else -> I18n.tr("尚未完成", "Pending")
        }
    }

@Composable
private fun ShizukuStepDot(index: Int, state: ShizukuStepState) {
    val colors = MaterialTheme.colorScheme
    val complete = index < state.ordinal
    val active = index == state.ordinal
    val green = shizukuReadyColor()
    Box(
        modifier = Modifier
            .size(26.dp)
            .background(
                when {
                    complete -> green.copy(alpha = 0.14f)
                    active -> colors.primary
                    else -> colors.onSurface.copy(alpha = 0.08f)
                },
                CircleShape
            )
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center
    ) {
        if (complete) {
            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = green)
        } else {
            Text(
                "${index + 1}",
                style = MaterialTheme.typography.labelMedium,
                color = if (active) colors.onPrimary else colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ShizukuReadyBadge(message: String) {
    val green = shizukuReadyColor()
    Row(
        modifier = Modifier
            .background(green.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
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
        interactionSource = interaction
    ) { Text(label) }
}
