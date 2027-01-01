@file:OptIn(ExperimentalFoundationApi::class)

package com.bd2toolsbox

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.provider.Settings
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.repository.UpdateRepository
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.lifecycle.Lifecycle
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.PreviewState
import com.bd2toolsbox.ui.components.RecoveryBanner
import com.bd2toolsbox.ui.components.SHIZUKU_PERMISSION_REQUEST_CODE
import com.bd2toolsbox.ui.components.ShizukuStepState
import com.bd2toolsbox.ui.components.TaskProgressPanel
import com.bd2toolsbox.ui.components.queryShizukuStepState
import com.bd2toolsbox.ui.components.requestShizukuPermissionSafely
import com.bd2toolsbox.ui.AppRoot
import com.bd2toolsbox.ui.AppSystemHandoffs
import com.bd2toolsbox.ui.TopLevelTab
import com.bd2toolsbox.ui.components.WallpaperBackdrop
import com.bd2toolsbox.ui.rememberTopLevelNavState
import com.bd2toolsbox.ui.dialogs.*
import com.bd2toolsbox.ui.screens.CharacterFilter
import com.bd2toolsbox.ui.screens.CharacterScreen
import com.bd2toolsbox.ui.screens.CharacterSheet
import com.bd2toolsbox.ui.screens.CdkScreen
import com.bd2toolsbox.ui.screens.GuideScreen
import com.bd2toolsbox.ui.screens.ModRoute
import com.bd2toolsbox.ui.screens.ModScreen
import com.bd2toolsbox.ui.screens.OnboardingScreen
import com.bd2toolsbox.ui.screens.WorkbenchSheet
import com.bd2toolsbox.ui.screens.buildCharacterEntries
import com.bd2toolsbox.ui.screens.buildSkinEntries
import com.bd2toolsbox.ui.theme.BD2ModManagerTheme
import android.widget.Toast
import com.bd2toolsbox.ui.viewmodel.GuideViewModel
import com.bd2toolsbox.ui.viewmodel.MainViewModel
import com.bd2toolsbox.service.LocalAdbManager
import com.bd2toolsbox.service.ShizukuManager
import rikka.shizuku.Shizuku

// T16：接入 Hilt 对象图。当前不注入任何字段（构造注入留给 T17），但登记为受支持
// 入口后，Compose 的 hiltViewModel() 与后续构造注入才能在本 Activity 生效。
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * 系统下载完成广播：只认我们自己排队的那个下载 id，交给 ViewModel 走
     * 「下载完成 → 弹安装框」的流程。
     */
    private val updateDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id != -1L &&
                id == updateRepository.currentDownloadId()
            ) {
                updateViewModel.onUpdateDownloadComplete(id)
            }
        }
    }

    private val viewModel: MainViewModel by viewModels()
    private val guideViewModel: GuideViewModel by viewModels()
    private val cdkViewModel: com.bd2toolsbox.feature.cdk.CdkViewModel by viewModels()
    private val updateViewModel: com.bd2toolsbox.feature.update.UpdateViewModel by viewModels()

    // T20：字段注入，不再经静态 UpdateRepository.get(context)
    @javax.inject.Inject lateinit var updateRepository: UpdateRepository

    companion object {
        const val ACTION_OPEN_TASK_CENTER = "com.bd2toolsbox.action.OPEN_TASK_CENTER"
        const val EXTRA_OPEN_TASK_CENTER = "open_task_center"

        fun createOpenTaskCenterIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_TASK_CENTER
                putExtra(EXTRA_OPEN_TASK_CENTER, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }

        // Key the prompt to the binder itself so rotating the Activity doesn't prompt again.
        private var autoPromptedShizukuBinder: IBinder? = null
    }

    /**
     * T19：Activity 自己持有的一份占用。旧行为是 `onDestroy` 时无条件 unbind，会切断
     * 仍在 installScope/ScanService 里跑着的任务的连接。现在只释放自己这一份，
     * 底层连接是否真正断开由 [ShizukuManager] 内部的占用计数决定。
     */
    private var shizukuConnectionToken: Any? = null

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { connectShizuku(allowAutoPrompt = false) }
            }
        }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread {
            connectShizuku(allowAutoPrompt = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 更新包下载完成的系统广播。EXPORTED 而非 NOT_EXPORTED：部分国产
        // ROM 对 NOT_EXPORTED 接收器的系统广播投递不可靠（实测过弹框不出现
        // 的场景），DownloadManager 广播本身无敏感数据，EXPORTED 更稳。
        ContextCompat.registerReceiver(
            this,
            updateDownloadReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
        // 手势条沉浸：状态栏/导航栏透明，内容画到系统栏后面（各内容区的
        // 避让交给各自的 statusBarsPadding / NavigationBar / Scaffold）
        enableEdgeToEdge()

        viewModel.initialize()
        handleNavigationIntent(intent)
        // 攻略板块的仓库现已构造注入（T17），这里顺手把分类树拉起来（进 tab 前就绪）
        guideViewModel.initialize()
        // T19：Activity 存活期间自己占用一份连接；即使这一份释放，连接也不会断，
        // 只要还有其他占用者（后台安装/扫描任务）。
        shizukuConnectionToken = ShizukuManager.acquireConnection()

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        Shizuku.addBinderReceivedListener(shizukuBinderReceivedListener)

        setContent {
            AppRoot(
                viewModel = viewModel,
                guideViewModel = guideViewModel,
                cdkViewModel = cdkViewModel,
                updateViewModel = updateViewModel,
                handoffs = AppSystemHandoffs(
                    installUpdateApk = { installUpdateApk() },
                    exportUpdateApk = { exportUpdateApkToDownloads() },
                    recheckShizuku = { recheckShizukuWithFeedback(viewModel) },
                )
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        if (intent == null) return
        val openTaskCenter = intent.action == ACTION_OPEN_TASK_CENTER ||
            intent.getBooleanExtra(EXTRA_OPEN_TASK_CENTER, false)
        if (openTaskCenter) {
            intent.removeExtra(EXTRA_OPEN_TASK_CENTER)
            if (intent.action == ACTION_OPEN_TASK_CENTER) {
                intent.action = Intent.ACTION_MAIN
            }
            viewModel.openTaskCenter()
        }
    }

    override fun onResume() {
        super.onResume()
        updateViewModel.refreshAfterResume()
        cdkViewModel.refreshAndAutoRedeemIfStale()
        connectShizuku(allowAutoPrompt = true)
        LocalAdbManager.probeOrAutoReconnectAsync(this) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) viewModel.recheckShizuku()
            }
        }
    }

    private fun connectShizuku(allowAutoPrompt: Boolean) {
        if (isFinishing || isDestroyed || !runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
        val granted = runCatching {
            if (Shizuku.isPreV11()) return
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrNull() ?: return
        if (granted) {
            viewModel.recheckShizuku()
        } else if (allowAutoPrompt) {
            runCatching {
                val binder = Shizuku.getBinder() ?: return@runCatching
                if (binder === autoPromptedShizukuBinder || Shizuku.shouldShowRequestPermissionRationale()) {
                    return@runCatching
                }
                autoPromptedShizukuBinder = binder
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            }
        }
    }

    override fun onRestart() {
        super.onRestart()
        viewModel.refreshModSourcesOnReturn()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
        // 更新下载广播注册于 onCreate，这里配对注销
        runCatching { unregisterReceiver(updateDownloadReceiver) }
        // T19：旧行为是 isFinishing 时无条件 unbind（会切断仍在 installScope/ScanService 里
        // 跑着的任务的连接），现在改成无条件释放 Activity 自己那一份占用——它只减去
        // 本实例的占用，后台任务自己持有的 token 不受影响，真正解绑只在全部 token 都
        // 释放时发生。
        //
        // 故意不沿用旧的 isFinishing 分支：那个优化建立在“unbind 是唯一直接操作”上，
        // 换成计数模型后会引发 token 泄漏：旋转屏幕时旧 Activity 实例销毁，如果这里不释放，
        // 它持有的 token 引用就永久丢失了，没有任何入口能把它 remove 掉，占用计数
        // 会每次旋转都多出一份永久不可回收的占用，最终连接永远不会真正解绑。
        // 没有后台任务时旋转会多一次解绑/重绑，但正确性优先于这点开销。
        shizukuConnectionToken?.let { ShizukuManager.releaseConnection(it) }
        shizukuConnectionToken = null
    }

    /**
     * 拉起系统安装器装下载好的更新包。
     *
     * Android 8+ 要求「允许来自此来源的应用安装」授权：没给过就先把设置页
     * 打开（系统没有授权完成的回调，用户回来后需要再点一次安装）。
     */
    private fun installUpdateApk() {
        val file = updateRepository.downloadedApkFile() ?: run {
            Toast.makeText(
                this,
                I18n.tr("安装包不存在，请重新检查更新", "Update APK not found. Check for updates again."),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                this,
                I18n.tr(
                    "请先允许 BD2 ToolsBox 安装应用，回来后再点一次安装",
                    "Allow BD2 ToolsBox to install unknown apps, then return and tap Install again."
                ),
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            return
        }
        val internalUpdatesDir = java.io.File(filesDir, "updates").apply { mkdirs() }
        val serveFile = if (file.parentFile?.canonicalPath == internalUpdatesDir.canonicalPath) {
            file
        } else {
            val staged = java.io.File(internalUpdatesDir, file.name)
            runCatching {
                if (!staged.exists() || staged.length() != file.length()) {
                    file.copyTo(staged, overwrite = true)
                }
                staged
            }.getOrDefault(file)
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", serveFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            packageManager.queryIntentActivities(installIntent, PackageManager.MATCH_DEFAULT_ONLY)
                .forEach { resolveInfo ->
                    val targetPkg = resolveInfo.activityInfo?.packageName
                    if (!targetPkg.isNullOrBlank()) {
                        grantUriPermission(targetPkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
        }
        runCatching {
            startActivity(installIntent)
        }.onFailure {
            Toast.makeText(
                this,
                I18n.tr("无法启动安装器：${it.message}", "Failed to launch package installer: ${it.message}"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun exportUpdateApkToDownloads() {
        val exportedPath = updateRepository.exportDownloadedApkToPublicDownloads()
        val msg = if (exportedPath != null) {
            I18n.tr("已保存至 $exportedPath，可在系统文件管理中点击安装", "Saved to $exportedPath")
        } else {
            I18n.tr("导出安装包失败，请检查存储空间", "Failed to save APK to Downloads")
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun recheckShizukuWithFeedback(viewModel: MainViewModel) {
        if (LocalAdbManager.isConnected()) {
            viewModel.recheckShizuku()
            Toast.makeText(
                this,
                I18n.tr("内置无线调试已连接就绪，可以装入游戏了", "Built-in Wireless ADB connected and ready."),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val message = when (queryShizukuStepState(this)) {
            ShizukuStepState.NOT_INSTALLED -> I18n.tr(
                "尚未连接无线调试，也未安装 Shizuku；可在连接向导中使用内置无线调试免装直连",
                "Not connected. Use Built-in Wireless ADB (no Shizuku needed) or install Shizuku."
            )
            ShizukuStepState.NOT_RUNNING -> I18n.tr(
                "Shizuku 服务尚未启动；也可直接使用内置无线调试直连",
                "Shizuku is not running. Start Shizuku or use Built-in Wireless ADB."
            )
            ShizukuStepState.PERMISSION_NEEDED -> {
                requestShizukuPermissionSafely(this, SHIZUKU_PERMISSION_REQUEST_CODE)
                return
            }
            ShizukuStepState.READY -> {
                viewModel.recheckShizuku()
                I18n.tr("Shizuku 已连接就绪，可以装入游戏了", "Shizuku connected and ready.")
            }
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}


