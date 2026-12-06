package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.ModScanProgress
import com.bd2toolsbox.data.model.BundleScanState
import com.bd2toolsbox.data.model.FinalInstallResult
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.MoveState
import com.bd2toolsbox.data.model.PreviewState
import com.bd2toolsbox.data.model.UninstallState
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.ui.components.ConfigureGlassPopupWindow
import com.bd2toolsbox.ui.components.GlassSubSceneHost
import com.bd2toolsbox.ui.components.InstallJobRow
import com.bd2toolsbox.ui.components.LiquidGlassIconButton
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.glassPopupContainerColor
import com.bd2toolsbox.ui.components.glassSheetRim
import com.bd2toolsbox.ui.components.workbenchGlassSurface
import java.util.Locale

@Immutable
data class TaskCenterSummary(
    val installTotal: Int,
    val installDone: Int,
    val installRunning: Int,
    val installPending: Int,
    val installFailed: Int,
    val isMoving: Boolean,
    val installActive: Boolean,
    val awaitingManualMove: Boolean,
    val uninstallActive: Boolean,
    val uninstallPendingMove: Boolean,
    val scanActive: Boolean,
    val scanConfirm: Boolean,
    val prepackActive: Boolean,
    val modScanActive: Boolean,
    val previewActive: Boolean,
    val isRunning: Boolean,
    val needsAttention: Boolean,
    val hasCompletedHistory: Boolean,
    val badgeText: String?,
    val shortStatus: String
)

@Composable
fun rememberTaskCenterSummary(
    installJobs: List<InstallJob>,
    finalResult: FinalInstallResult?,
    moveState: MoveState,
    uninstallState: UninstallState,
    bundleScanState: BundleScanState,
    prepackProgress: PrepackService.Progress?,
    modScanProgress: ModScanProgress?,
    previewState: PreviewState
): TaskCenterSummary = remember(
    installJobs, finalResult, moveState, uninstallState, bundleScanState,
    prepackProgress, modScanProgress, previewState
) {
    val installTotal = installJobs.size
    val installDone = installJobs.count { it.status is JobStatus.Finished || it.status is JobStatus.Failed }
    val installRunning = installJobs.count { it.status is JobStatus.Downloading || it.status is JobStatus.Installing }
    val installPending = installJobs.count { it.status is JobStatus.Pending }
    val installFailed = installJobs.count { it.status is JobStatus.Failed }
    val isMoving = moveState is MoveState.Moving
    val installActive = (installTotal > 0 && finalResult == null) || isMoving
    val awaitingManualMove = finalResult != null && !finalResult.alreadyInGame &&
        finalResult.successfulJobs > 0 && finalResult.command != null &&
        moveState !is MoveState.Success && !isMoving
    val uninstallActive = uninstallState is UninstallState.Downloading
    val uninstallPendingMove = (uninstallState as? UninstallState.Finished)?.command != null &&
        moveState !is MoveState.Success
    val scan = bundleScanState as? BundleScanState.Scanning
    val scanActive = scan != null
    val scanConfirm = bundleScanState is BundleScanState.Confirmation
    val prepackActive = prepackProgress != null
    val modScanActive = modScanProgress != null
    val previewActive = previewState is PreviewState.Preparing
    val isRunning = installActive || uninstallActive || scanActive || prepackActive ||
        modScanActive || previewActive
    val needsAttention = awaitingManualMove || uninstallPendingMove || scanConfirm ||
        installFailed > 0 || moveState is MoveState.Failed ||
        uninstallState is UninstallState.Failed || bundleScanState is BundleScanState.Failed
    val hasCompletedHistory = !isRunning && (installJobs.isNotEmpty() ||
        uninstallState !is UninstallState.Idle || bundleScanState is BundleScanState.Finished)
    val badgeText = when {
        installActive && installTotal > 0 -> "$installDone/$installTotal"
        prepackProgress != null -> "${prepackProgress.done}/${prepackProgress.total}"
        scan != null && scan.totalCount > 0 && scan.currentIndex >= 0 -> "${scan.currentIndex + 1}/${scan.totalCount}"
        needsAttention -> "!"
        else -> null
    }
    val shortStatus = when {
        isMoving -> "正在装入…"
        installActive -> "转换 $installDone/$installTotal"
        uninstallActive -> "还原原版中"
        prepackProgress != null -> "预解包 ${prepackProgress.done}/${prepackProgress.total}"
        scanActive -> "建立索引中"
        modScanActive -> "扫描目录中"
        previewActive -> "准备预览中"
        awaitingManualMove || uninstallPendingMove -> "待装入游戏"
        scanConfirm -> "索引待确认"
        needsAttention -> "有任务待处理"
        hasCompletedHistory -> "任务已完成"
        else -> "后台任务"
    }
    TaskCenterSummary(
        installTotal, installDone, installRunning, installPending, installFailed,
        isMoving, installActive, awaitingManualMove, uninstallActive, uninstallPendingMove,
        scanActive, scanConfirm, prepackActive, modScanActive, previewActive,
        isRunning, needsAttention, hasCompletedHistory, badgeText, shortStatus
    )
}

@Composable
fun TaskCenterTopButton(
    summary: TaskCenterSummary,
    showLabel: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val accent = when {
        summary.needsAttention -> colors.error
        summary.isRunning -> colors.primary
        summary.hasCompletedHistory -> colors.tertiary
        else -> colors.onSurfaceVariant
    }
    val semantics = Modifier.semantics {
        contentDescription = "后台任务中心"
        stateDescription = summary.shortStatus
    }
    if (showLabel && (summary.isRunning || summary.needsAttention)) {
        LiquidGlassPill(
            modifier = modifier.then(semantics),
            active = true,
            tint = accent.copy(alpha = 0.14f),
            contentColor = accent,
            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
            onClick = onClick
        ) {
            if (summary.isRunning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp).clearAndSetSemantics {},
                    color = accent,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    if (summary.needsAttention) Icons.Default.ErrorOutline
                    else Icons.AutoMirrored.Filled.PlaylistAddCheck,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                summary.shortStatus,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        Box(modifier) {
            LiquidGlassIconButton(
                onClick = onClick,
                modifier = Modifier.size(42.dp).then(semantics),
                shape = CircleShape,
                active = summary.isRunning || summary.needsAttention || summary.hasCompletedHistory,
                contentColor = accent
            ) {
                if (summary.isRunning) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp).clearAndSetSemantics {},
                            color = accent.copy(alpha = 0.7f),
                            strokeWidth = 2.dp
                        )
                        Icon(
                            Icons.AutoMirrored.Filled.PlaylistAddCheck,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.PlaylistAddCheck,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (summary.badgeText != null) {
                Badge(
                    modifier = Modifier.align(Alignment.TopEnd).clearAndSetSemantics {},
                    containerColor = accent,
                    contentColor = if (summary.needsAttention) colors.onError else colors.onPrimary
                ) {
                    Text(summary.badgeText, style = MaterialTheme.typography.labelSmall)
                }
            } else if (summary.hasCompletedHistory) {
                Badge(
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).clearAndSetSemantics {},
                    containerColor = colors.tertiary
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskCenterSheet(
    summary: TaskCenterSummary,
    installJobs: List<InstallJob>,
    finalResult: FinalInstallResult?,
    moveState: MoveState,
    isConversionQueueOpen: Boolean,
    uninstallState: UninstallState,
    bundleScanState: BundleScanState,
    prepackProgress: PrepackService.Progress?,
    modScanProgress: ModScanProgress?,
    previewState: PreviewState,
    onDismiss: () -> Unit,
    onClearCompleted: () -> Unit,
    onRemovePendingJob: (String) -> Unit,
    onMoveToGame: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onResetUninstall: () -> Unit,
    onConfirmBundleScan: () -> Unit,
    onDismissBundleScan: () -> Unit,
    onCancelPrepack: () -> Unit,
    onDismissPreview: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val showInstall = installJobs.isNotEmpty() || finalResult != null || moveState !is MoveState.Idle
    val showUninstall = uninstallState !is UninstallState.Idle
    val showScan = bundleScanState !is BundleScanState.Idle
    val showPreview = modScanProgress != null || previewState !is PreviewState.Idle
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = Dp.Unspecified,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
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
        GlassSubSceneHost(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .navigationBarsPadding(),
            fillHeight = false,
            content = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .workbenchGlassSurface(RoundedCornerShape(24.dp), tint = colors.primaryContainer)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "后台任务中心",
                                modifier = Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (summary.hasCompletedHistory) {
                                LiquidGlassPill(onClick = onClearCompleted) {
                                    Text("清空记录", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text(
                            if (isConversionQueueOpen) {
                                "转换进行中：现在可直接关掉面板去「按角色」或「全部」继续点装入，新选的 Mod 会实时排入当前队列。"
                            } else {
                                "集中查看转换、装入、索引建立与预解包进度，无需下拉系统通知栏。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }

                    if (showInstall) {
                        TaskCenterSection("Mod 转换与装入队列", Icons.AutoMirrored.Filled.PlaylistAddCheck) {
                            InstallOutcomeChips(
                                successfulJobs = finalResult?.successfulJobs ?: (summary.installDone - summary.installFailed),
                                failedJobs = finalResult?.failedJobs ?: summary.installFailed,
                                extraLabel = if (finalResult != null && finalResult.elapsedTimeMs > 0) {
                                    String.format(Locale.US, "耗时 %.1f 秒", finalResult.elapsedTimeMs / 1000.0)
                                } else if (finalResult == null) {
                                    "进行中 ${summary.installRunning} · 排队中 ${summary.installPending}"
                                } else null
                            )
                            if (finalResult != null) {
                                if (finalResult.alreadyInGame) {
                                    InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                                        InGameResultSection(
                                            moveState = moveState,
                                            successFallback = "已装入游戏目录，重启游戏后生效。",
                                            anyInstalled = finalResult.successfulJobs > 0
                                        )
                                    }
                                } else {
                                    MoveToGameSection(
                                        command = finalResult.command,
                                        shizukuAvailable = finalResult.shizukuAvailable,
                                        moveState = moveState,
                                        onMoveToGame = onMoveToGame,
                                        onRecheckShizuku = onRecheckShizuku,
                                        showLaunchGameOnSuccess = true
                                    )
                                }
                                if (finalResult.failedJobDetails.isNotEmpty()) FailedJobList(finalResult.failedJobDetails)
                                if (finalResult.unfinishedBackups.isNotEmpty()) UnfinishedBackupList(finalResult.unfinishedBackups)
                            } else {
                                when (moveState) {
                                    is MoveState.Moving -> {
                                        Text("正在装入游戏目录…", style = MaterialTheme.typography.bodySmall)
                                        GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                    is MoveState.Failed -> Text(moveState.error, color = colors.error)
                                    is MoveState.Success -> Text(moveState.message, style = MaterialTheme.typography.bodySmall)
                                    is MoveState.Idle -> Unit
                                }
                            }
                            installJobs.forEach { installJob ->
                                key(installJob.jobId) {
                                    InstallJobRow(
                                        installJob = installJob,
                                        trailing = if (isConversionQueueOpen && installJob.status is JobStatus.Pending) {
                                            {
                                                LiquidGlassPill(
                                                    onClick = { onRemovePendingJob(installJob.jobId) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                                ) {
                                                    Icon(Icons.Default.Close, "移出队列", Modifier.size(14.dp))
                                                    Text("移除", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        } else null
                                    )
                                }
                            }
                        }
                    }

                    if (showUninstall) {
                        TaskCenterSection("原版还原任务", Icons.Default.RestartAlt) {
                            when (uninstallState) {
                                is UninstallState.Downloading -> {
                                    TaskCenterDetail("包 ${uninstallState.hashedName.take(12)}…")
                                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    TaskCenterDetail(uninstallState.progressMessage)
                                }
                                is UninstallState.Finished -> {
                                    MoveToGameSection(
                                        command = uninstallState.command,
                                        shizukuAvailable = uninstallState.shizukuAvailable,
                                        moveState = moveState,
                                        onMoveToGame = onMoveToGame,
                                        onRecheckShizuku = onRecheckShizuku,
                                        showLaunchGameOnSuccess = true
                                    )
                                    if (uninstallState.command == null || moveState is MoveState.Success) {
                                        GlassSecondaryButton(onClick = onResetUninstall) { Text("关闭") }
                                    }
                                }
                                is UninstallState.Failed -> {
                                    Text(uninstallState.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
                                    GlassSecondaryButton(onClick = onResetUninstall) { Text("清除") }
                                }
                                is UninstallState.Idle -> Unit
                            }
                        }
                    }

                    if (showScan) {
                        TaskCenterSection("游戏资源索引", Icons.Default.Search) {
                            when (bundleScanState) {
                                is BundleScanState.Confirmation -> {
                                    TaskCenterDetail("检测到 ${bundleScanState.bundleCount} 个新增或已更新的资源，建立索引后即可使用。")
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GlassPrimaryButton(onClick = onConfirmBundleScan) { Text("开始扫描") }
                                        GlassSecondaryButton(onClick = onDismissBundleScan) { Text("跳过") }
                                    }
                                }
                                is BundleScanState.Scanning -> {
                                    val known = bundleScanState.totalCount > 0 && bundleScanState.currentIndex >= 0
                                    Text(
                                        if (known) "${bundleScanState.currentIndex + 1} / ${bundleScanState.totalCount}"
                                        else "正在建立索引…",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    TaskCenterProgress(if (known) bundleScanState.currentIndex + 1 else 0, if (known) bundleScanState.totalCount else 0)
                                    TaskCenterDetail(bundleScanState.currentBundle)
                                    TaskCenterDetail(bundleScanState.progressMessage)
                                }
                                is BundleScanState.Finished -> {
                                    TaskCenterDetail(bundleScanState.message)
                                    if (bundleScanState.failedCount > 0) {
                                        Text("${bundleScanState.failedCount} 个资源索引失败", color = colors.error, style = MaterialTheme.typography.bodySmall)
                                    }
                                    GlassSecondaryButton(onClick = onDismissBundleScan) { Text("关闭") }
                                }
                                is BundleScanState.Failed -> {
                                    Text(bundleScanState.error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                                    GlassSecondaryButton(onClick = onDismissBundleScan) { Text("关闭") }
                                }
                                is BundleScanState.Idle -> Unit
                            }
                        }
                    }

                    if (prepackProgress != null) {
                        TaskCenterSection("批量预解包", Icons.Default.Unarchive) {
                            Text("${prepackProgress.done} / ${prepackProgress.total}", style = MaterialTheme.typography.labelLarge)
                            TaskCenterProgress(prepackProgress.done, prepackProgress.total)
                            TaskCenterDetail(prepackProgress.current)
                            TaskCenterDetail(prepackProgress.detail)
                            GlassSecondaryButton(onClick = onCancelPrepack) {
                                Text("停止预解包", color = colors.error)
                            }
                        }
                    }

                    if (showPreview) {
                        TaskCenterSection("目录扫描与预览准备", Icons.Default.FolderOpen) {
                            if (modScanProgress != null) {
                                Text("目录 ${modScanProgress.doneDirs} / ${modScanProgress.totalDirs}", style = MaterialTheme.typography.labelLarge)
                                TaskCenterProgress(modScanProgress.doneDirs, modScanProgress.totalDirs)
                                TaskCenterDetail(modScanProgress.stage)
                            }
                            when (previewState) {
                                is PreviewState.Preparing -> {
                                    TaskCenterDetail(previewState.message)
                                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                is PreviewState.Failed -> {
                                    Text(previewState.error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                                    GlassSecondaryButton(onClick = onDismissPreview) { Text("清除") }
                                }
                                is PreviewState.Idle -> Unit
                            }
                        }
                    }

                    if (!showInstall && !showUninstall && !showScan && prepackProgress == null && !showPreview) {
                        TaskCenterSection("当前没有运行中的后台任务", Icons.AutoMirrored.Filled.PlaylistAddCheck) {
                            TaskCenterDetail(
                                "在角色卡片或全部列表点「装入 / 转换所选」后，任务会自动在后台执行并实时汇总到这里；转换途中还可以继续点选其他 Mod 实时追加。"
                            )
                        }
                    }
                }
            },
            floatingHeader = {}
        )
    }
}

@Composable
private fun TaskCenterSection(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .workbenchGlassSurface(RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        content()
    }
}

@Composable
private fun TaskCenterDetail(text: String) {
    if (text.isNotBlank()) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TaskCenterProgress(done: Int, total: Int) {
    GlassProgressIndicator(
        modifier = Modifier.fillMaxWidth(),
        progress = if (total > 0) ({ (done.toFloat() / total).coerceIn(0f, 1f) }) else null
    )
}
