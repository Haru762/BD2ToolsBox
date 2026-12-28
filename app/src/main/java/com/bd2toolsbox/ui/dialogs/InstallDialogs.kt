package com.bd2toolsbox.ui.dialogs

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.ConvertedOverwritePlan
import com.bd2toolsbox.core.model.AstcAdvisor
import com.bd2toolsbox.core.model.AstcRecommendationWarning
import com.bd2toolsbox.core.model.GameRunningWarning
import com.bd2toolsbox.core.model.PrepackPlan
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.ui.components.InstallJobRow
import com.bd2toolsbox.ui.components.SelectionRow
import com.bd2toolsbox.ui.components.ShizukuStepState
import com.bd2toolsbox.ui.components.ShizukuWizardSheet
import com.bd2toolsbox.ui.components.rememberAccessReadyState
import com.bd2toolsbox.ui.components.rememberShizukuStepState
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime
import java.util.Locale

private val InstallPanelShape = RoundedCornerShape(18.dp)

@Composable
internal fun InstallPanel(
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = InstallPanelShape,
        color = dialogPanelContainerColor(tint),
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            horizontalAlignment = horizontalAlignment,
            content = content
        )
    }
}

@Composable
private fun InstallDialogIcon(
    icon: ImageVector,
    contentDescription: String? = null,
    isError: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    GlassBadge(
        modifier = Modifier.size(48.dp),
        color = if (isError) colors.errorContainer else colors.primaryContainer,
        contentColor = if (isError) colors.onErrorContainer else colors.onPrimaryContainer
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.align(Alignment.Center))
    }
}

@Composable
private fun InstallWarningButton(onClick: () -> Unit, label: String) {
    val colors = MaterialTheme.colorScheme
    GlassSurface(
        shape = CircleShape,
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer
    ) {
        TextButton(
            onClick = onClick,
            shape = CircleShape,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
            contentPadding = ButtonDefaults.ContentPadding
        ) {
            Text(label)
        }
    }
}

@Composable
fun PrepackPlanDialog(
    plan: PrepackPlan?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (plan == null) return

    val nothingToDo = plan.todo == 0
    val warnAboutSpace = !plan.enoughSpace && !nothingToDo
    val colors = MaterialTheme.colorScheme
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            InstallDialogIcon(
                if (warnAboutSpace) Icons.Default.Warning else Icons.Default.Unarchive,
                isError = warnAboutSpace
            )
        },
        title = {
            Text(
                when {
                    nothingToDo -> tr("已经全部解包过了", "All Bundles Already Cached")
                    !plan.enoughSpace -> tr("空间可能不足", "Low Storage Space")
                    else -> tr("批量预解包", "Batch Pre-unpack")
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (nothingToDo) {
                    InstallPanel(
                        tint = colors.tertiaryContainer,
                        contentColor = colors.onTertiaryContainer,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            tr(
                                "全部 ${plan.total} 个产物都已缓存，预览会直接秒开。",
                                "All ${plan.total} bundle(s) are already cached. Previews open instantly."
                            ),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    Text(
                        tr(
                            "共 ${plan.total} 个产物，其中 ${plan.alreadyCached} 个已缓存，本次需解包 ${plan.todo} 个。",
                            "${plan.total} total bundle(s): ${plan.alreadyCached} cached, ${plan.todo} to unpack."
                        ),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    InstallPanel {
                        Text(
                            tr(
                                "· 预计占用 ${formatBytes(plan.estimatedBytes)}" +
                                    if (plan.ratioFromSamples) "（按已有缓存实测比例）" else "（估算）",
                                "· Estimated size: ${formatBytes(plan.estimatedBytes)}" +
                                    if (plan.ratioFromSamples) " (sampled from cache)" else " (estimated)"
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            tr("· 当前可用 ${formatBytes(plan.freeBytes)}", "· Free storage: ${formatBytes(plan.freeBytes)}"),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (warnAboutSpace) colors.error else colors.onSurfaceVariant
                        )
                    }
                    if (warnAboutSpace) {
                        InstallPanel(
                            tint = colors.errorContainer,
                            contentColor = colors.onErrorContainer
                        ) {
                            Text(
                                tr(
                                    "预计占用已接近或超过可用空间，建议先清理存储。",
                                    "Estimated cache size approaches or exceeds available storage. Free up space first."
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    } else {
                        Text(
                            tr(
                                "已完成的部分会保留，中断后再点会接着做。",
                                "Completed items are kept; resuming later continues from where it stopped."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                nothingToDo -> GlassPrimaryButton(onClick = onDismiss) { Text(tr("好", "OK")) }
                warnAboutSpace -> InstallWarningButton(onClick = onConfirm, label = tr("仍要继续", "Continue Anyway"))
                else -> GlassPrimaryButton(onClick = onConfirm) { Text(tr("开始", "Start")) }
            }
        },
        dismissButton = {
            if (!nothingToDo) GlassSecondaryButton(onClick = onDismiss) { Text(tr("取消", "Cancel")) }
        }
    )
}
@Composable
fun PrepackProgressDialog(
    progress: PrepackService.Progress?,
    onCancel: () -> Unit,
    onHide: () -> Unit
) {
    if (progress == null) return
    val (done, total, current, detail) = progress

    GlassAlertDialog(
        onDismissRequest = onHide,
        icon = { InstallDialogIcon(Icons.Default.Unarchive) },
        title = { Text(tr("正在预解包 $done / $total", "Pre-unpacking $done / $total")) },
        text = {
            InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                GlassProgressIndicator(
                    progress = { if (total > 0) done.toFloat() / total else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(trRuntime(current), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                if (detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        trRuntime(detail),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    GlassProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                    )
                }
            }
        },
        confirmButton = {
            GlassPrimaryButton(onClick = onHide) { Text(tr("后台运行", "Run in Background")) }
        },
        dismissButton = {
            GlassSecondaryButton(onClick = onCancel) {
                Text(tr("停止", "Stop"), color = MaterialTheme.colorScheme.error)
            }
        }
    )
}
@Composable
fun UnpackDialog(
    unpackState: UnpackState,
    inputFile: Uri?,
    onSetInputFile: (Uri) -> Unit,
    onInitiateUnpack: () -> Unit,
    onResetState: () -> Unit,
    onDismiss: () -> Unit
) {
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri -> uri?.let(onSetInputFile) }
    )

    GlassAlertDialog(
        onDismissRequest = { if (unpackState !is UnpackState.Unpacking) resetAndDismiss(onResetState, onDismiss) },
        icon = { InstallDialogIcon(Icons.Default.Unarchive, contentDescription = tr("解包工具", "Unpack Tool")) },
        title = { Text(tr("解包工具", "Unpack Bundle")) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                when (val state = unpackState) {
                    is UnpackState.Idle -> InstallPanel {
                        SelectionRow(
                            label = tr("输入文件：", "Input File:"),
                            value = inputFile?.lastPathSegment ?: tr("未选择", "Not selected"),
                            onClick = { filePicker.launch(arrayOf("*/*")) }
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            tr("输出将保存到 Download/outputs/", "Output saved to Download/outputs/"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    is UnpackState.Unpacking -> InstallPanel(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(tr("正在解包...", "Unpacking..."), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(12.dp))
                        GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text(
                            trRuntime(state.progressMessage),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    is UnpackState.Finished -> ResultBlock(
                        icon = Icons.Default.CheckCircle,
                        title = tr("成功！", "Completed"),
                        message = trRuntime(state.message)
                    )
                    is UnpackState.Failed -> ResultBlock(
                        icon = Icons.Default.Error,
                        title = tr("操作失败", "Unpack Failed"),
                        message = trRuntime(state.error),
                        isError = true
                    )
                }
            }
        },
        confirmButton = {
            when (unpackState) {
                is UnpackState.Idle ->
                    GlassPrimaryButton(onClick = onInitiateUnpack, enabled = inputFile != null) { Text(tr("解包", "Unpack")) }
                is UnpackState.Finished, is UnpackState.Failed ->
                    GlassPrimaryButton(onClick = { resetAndDismiss(onResetState, onDismiss) }) { Text(tr("关闭", "Close")) }
                is UnpackState.Unpacking -> {}
            }
        },
        dismissButton = {
            if (unpackState is UnpackState.Idle) {
                GlassSecondaryButton(onClick = { resetAndDismiss(onResetState, onDismiss) }) { Text(tr("关闭", "Close")) }
            }
        }
    )
}
@Composable
private fun ResultBlock(
    icon: ImageVector,
    title: String,
    message: String = "",
    isError: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    InstallPanel(
        tint = if (isError) colors.errorContainer else colors.tertiaryContainer,
        contentColor = if (isError) colors.onErrorContainer else colors.onTertiaryContainer,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        GlassBadge(
            modifier = Modifier.size(44.dp),
            color = if (isError) colors.errorContainer else colors.tertiaryContainer,
            contentColor = if (isError) colors.onErrorContainer else colors.onTertiaryContainer
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        if (message.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                message,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
@Composable
internal fun InGameResultSection(
    moveState: MoveState,
    successFallback: String,
    anyInstalled: Boolean
) {
    val context = LocalContext.current
    // Direct install can end partially or wholly failed; never paint that as a green success.
    val failure = moveState as? MoveState.Failed
    val tint = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    InstallDialogIcon(
        if (failure != null) Icons.Default.Error else Icons.Default.CheckCircle,
        contentDescription = if (failure != null) tr("未全部装入", "Partially failed") else tr("成功", "Succeeded"),
        isError = failure != null
    )
    Spacer(Modifier.height(8.dp))
    val displayText = failure?.error?.let { trRuntime(it) }
        ?: (moveState as? MoveState.Success)?.message?.let { trRuntime(it) }
        ?: successFallback
    Text(
        displayText,
        style = MaterialTheme.typography.bodyMedium,
        color = tint,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(12.dp))
    // Nothing committed → nothing new to see in game; partial success still offers launch.
    val gameIntent = remember {
        context.packageManager.getLaunchIntentForPackage("com.neowizgames.game.browndust2")
    }
    if (gameIntent != null && anyInstalled) {
        GlassPrimaryButton(onClick = { context.startActivity(gameIntent) }) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr("启动游戏", "Launch Game"))
        }
    }
}
@Composable
fun ParallelInstallDialog(
    installJobs: List<InstallJob>,
    finalResult: FinalInstallResult?,
    moveState: MoveState,
    onMoveToGame: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onDismiss: () -> Unit,
    onHideToBackground: () -> Unit = onDismiss,
    canCancel: Boolean = false,
    onCancel: (() -> Unit)? = null
) {
    GlassAlertDialog(
        onDismissRequest = { if (finalResult != null) onDismiss() else onHideToBackground() },
        modifier = Modifier
            .then(
                if (finalResult == null) Modifier.fillMaxHeight(0.8f)
                else Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.8f).dp)
            )
            .fillMaxWidth(0.95f),
        title = {
            Text(
                when {
                    finalResult == null -> tr("正在处理", "Processing")
                    finalResult.successfulJobs == 0 && finalResult.failedJobs == 0 && finalResult.cancelledJobs > 0 ->
                        tr("任务已终止", "Task Stopped")
                    finalResult.successfulJobs == 0 && finalResult.failedJobs > 0 ->
                        tr("转换未完成", "Conversion Failed")
                    installJobs.size <= 1 -> tr("装入完成", "Install Complete")
                    else -> tr("批量转换完成", "Batch Conversion Complete")
                },
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        },
        text = {
            if (finalResult == null) {
                val successfulJobs = installJobs.count { it.status is JobStatus.Finished }
                val cancelledJobs = installJobs.count { (it.status as? JobStatus.Failed)?.cancelled == true }
                val failedJobs = installJobs.count { (it.status as? JobStatus.Failed)?.cancelled == false }
                val remaining = installJobs.size - successfulJobs - failedJobs - cancelledJobs
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    InstallOutcomeChips(
                        successfulJobs = successfulJobs,
                        failedJobs = failedJobs,
                        cancelledJobs = cancelledJobs,
                        extraLabel = tr("待完成 $remaining 个", "$remaining Pending")
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(installJobs, key = { idx, item -> "${item.job.hashedName}#$idx" }) { _, installJob ->
                            InstallPanel(contentPadding = PaddingValues(horizontal = 12.dp)) {
                                InstallJobRow(installJob)
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val isEn = isEnUi()
                    val elapsedLabel = if (finalResult.elapsedTimeMs > 0) {
                        if (isEn) String.format(Locale.US, "%.1f s", finalResult.elapsedTimeMs / 1000.0)
                        else String.format(Locale.US, "总耗时 %.1f 秒", finalResult.elapsedTimeMs / 1000.0)
                    } else {
                        null
                    }
                    val resultSummary = if (finalResult.cancelledJobs > 0 && finalResult.failedJobs == 0) {
                        tr(
                            "结果：成功 ${finalResult.successfulJobs} 个，已终止 ${finalResult.cancelledJobs} 个。",
                            "Result: ${finalResult.successfulJobs} succeeded, ${finalResult.cancelledJobs} stopped."
                        )
                    } else {
                        tr(
                            "结果：成功 ${finalResult.successfulJobs} 个，失败 ${finalResult.failedJobs} 个。",
                            "Result: ${finalResult.successfulJobs} succeeded, ${finalResult.failedJobs} failed."
                        )
                    }
                    InstallOutcomeChips(
                        successfulJobs = finalResult.successfulJobs,
                        failedJobs = finalResult.failedJobs,
                        cancelledJobs = finalResult.cancelledJobs,
                        extraLabel = elapsedLabel,
                        modifier = Modifier.clearAndSetSemantics {
                            text = AnnotatedString(
                                if (elapsedLabel == null) resultSummary else "$resultSummary $elapsedLabel"
                            )
                        }
                    )

                    if (finalResult.alreadyInGame) {
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            InGameResultSection(
                                moveState = moveState,
                                successFallback = tr("已装入游戏目录，重启游戏后生效。", "Installed into game directory. Restart the game to take effect."),
                                anyInstalled = finalResult.successfulJobs > 0
                            )
                        }
                    } else if (finalResult.successfulJobs > 0 || moveState !is MoveState.Idle) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            MoveToGameSection(
                                command = finalResult.command,
                                shizukuAvailable = finalResult.shizukuAvailable,
                                moveState = moveState,
                                onMoveToGame = onMoveToGame,
                                onRecheckShizuku = onRecheckShizuku,
                                showLaunchGameOnSuccess = true
                            )
                        }
                    } else if (finalResult.cancelledJobs > 0 && finalResult.failedJobs == 0) {
                        CancelledBatchNotice()
                    }
                    if (finalResult.failedJobDetails.isNotEmpty()) {
                        FailedJobList(finalResult.failedJobDetails)
                    }

                    if (finalResult.unfinishedBackups.isNotEmpty()) {
                        UnfinishedBackupList(finalResult.unfinishedBackups)
                    }
                }
            }
        },
        confirmButton = {
            if (finalResult != null) {
                GlassPrimaryButton(onClick = onDismiss) { Text(tr("确定", "OK")) }
            } else {
                GlassPrimaryButton(onClick = onHideToBackground) { Text(tr("后台运行", "Run in Background")) }
            }
        },
        dismissButton = if (finalResult == null && canCancel && onCancel != null) {
            {
                GlassSecondaryButton(onClick = onCancel) {
                    Text(tr("终止任务", "Stop Task"), color = MaterialTheme.colorScheme.error)
                }
            }
        } else null
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InstallOutcomeChips(
    successfulJobs: Int,
    failedJobs: Int,
    extraLabel: String?,
    modifier: Modifier = Modifier,
    cancelledJobs: Int = 0
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        InstallStatChip(
            label = tr("成功 $successfulJobs 个", "$successfulJobs Succeeded"),
            tint = colors.tertiaryContainer,
            contentColor = colors.onTertiaryContainer
        )
        if (failedJobs > 0 || cancelledJobs == 0) {
            InstallStatChip(
                label = tr("失败 $failedJobs 个", "$failedJobs Failed"),
                tint = if (failedJobs > 0) colors.errorContainer else Color.Unspecified,
                contentColor = if (failedJobs > 0) colors.onErrorContainer else colors.onSurfaceVariant
            )
        }
        if (cancelledJobs > 0) {
            InstallStatChip(
                label = tr("已终止 $cancelledJobs 个", "$cancelledJobs Stopped"),
                tint = colors.surfaceContainerHigh,
                contentColor = colors.onSurfaceVariant
            )
        }
        if (extraLabel != null) {
            InstallStatChip(
                label = extraLabel,
                contentColor = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun CancelledBatchNotice() {
    val colors = MaterialTheme.colorScheme
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = dialogPanelContainerColor(colors.surfaceContainerHigh),
        contentColor = colors.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.RemoveCircleOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = colors.onSurfaceVariant
            )
            Text(
                text = tr("任务已终止，游戏目录未做任何改动。", "Task stopped. Game directory was not modified."),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun InstallStatChip(label: String, tint: Color = Color.Unspecified, contentColor: Color) {
    GlassSurface(shape = CircleShape, color = dialogPanelContainerColor(tint), contentColor = contentColor) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
internal fun FailedJobList(details: List<FailedJobInfo>) {
    val colors = MaterialTheme.colorScheme
    InstallDetailGroup(
        title = tr("失败的分组：", "Failed Bundles:"),
        details = details,
        accent = colors.error,
        rowColor = colors.errorContainer,
        rowContentColor = colors.onErrorContainer,
        copyMessage = I18n.tr("错误日志已复制！", "Error log copied!")
    )
}

@Composable
internal fun UnfinishedBackupList(details: List<FailedJobInfo>) {
    val colors = MaterialTheme.colorScheme
    InstallDetailGroup(
        title = tr("未完成的备份：", "Unfinished Backups:"),
        notice = tr(
            "这些分组没能存下原版备份，装入本身不受影响；卸载时需重新下载原版。",
            "Pristine backups could not be saved for these bundles. Installation succeeded; uninstalling later will download from official CDN."
        ),
        details = details,
        accent = colors.tertiary,
        rowColor = colors.tertiaryContainer,
        rowContentColor = colors.onTertiaryContainer,
        copyMessage = I18n.tr("信息已复制！", "Info copied!")
    )
}

@Composable
private fun InstallDetailGroup(
    title: String,
    details: List<FailedJobInfo>,
    accent: Color,
    rowColor: Color,
    rowContentColor: Color,
    copyMessage: String,
    notice: String? = null
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    InstallPanel {
        Text(title, style = MaterialTheme.typography.titleSmall, color = accent)
        if (notice != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        details.forEach { detail ->
            Spacer(Modifier.height(8.dp))
            val localizedError = trRuntime(detail.error)
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = dialogPanelContainerColor(rowColor),
                contentColor = rowContentColor
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = tr("复制详情", "Copy details")) {
                            clipboardManager.setText(AnnotatedString(localizedError))
                            Toast.makeText(context, copyMessage, Toast.LENGTH_SHORT).show()
                        }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (!detail.displayLabel.isNullOrBlank()) {
                                "${detail.displayLabel} (${detail.hashedName.take(10)}…)"
                            } else {
                                tr("资源包：${detail.hashedName.take(16)}…", "Bundle: ${detail.hashedName.take(16)}…")
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text(
                            text = localizedError,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        )
                    }
                }
            }
        }
    }
}
@Composable
fun ConvertedOverwriteDialog(
    plan: ConvertedOverwritePlan?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (plan == null) return
    val colors = MaterialTheme.colorScheme
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { InstallDialogIcon(Icons.Default.Warning, isError = true) },
        title = { Text(tr("会覆盖同一资源包里的 ${plan.total} 个 mod", "Overwrites ${plan.total} Mod(s) in Shared Bundle")) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    tr(
                        "游戏把多个角色的资源打包在一起，而「直接装入」是整包覆盖，没法把已装的合并进去。继续的话这些会被还原成原版：",
                        "Multiple character assets share this bundle. Direct bundle installation replaces the entire bundle and resets these active mods to pristine:"
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                plan.casualties.forEach { (hash, names) ->
                    InstallPanel {
                        names.take(6).forEach {
                            Text("· $it", style = MaterialTheme.typography.bodySmall)
                        }
                        if (names.size > 6) {
                            Text(tr("· 还有 ${names.size - 6} 个…", "· +${names.size - 6} more…"), style = MaterialTheme.typography.bodySmall)
                        }
                        if (hash in plan.recoverable) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                tr(
                                    "这些 mod 的源文件都还在 —— 改用「转换所选」可以把它们一起重新打包、都保住。",
                                    "Source files for these mods are available — use \"Convert & Install\" instead to repack and keep all of them."
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { InstallWarningButton(onClick = onConfirm, label = tr("仍要装入", "Overwrite Anyway")) },
        dismissButton = { GlassSecondaryButton(onClick = onDismiss) { Text(tr("取消", "Cancel")) } }
    )
}
@Composable
fun VersionMismatchWarningDialog(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { InstallDialogIcon(Icons.Default.Warning, contentDescription = tr("警告", "Warning"), isError = true) },
        title = { Text(tr("游戏资源需要更新", "Game Assets Out of Date")) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    tr(
                        "检测到游戏出了新版本，但手机上的游戏资源还没更新。",
                        "A new game update was detected, but local game assets on this device have not been updated yet."
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                InstallPanel(
                    tint = colors.errorContainer,
                    contentColor = colors.onErrorContainer
                ) {
                    Text(
                        tr(
                            "请先去更新游戏并启动一次（让它下载好最新资源），然后重新打开本应用。",
                            "Update Brown Dust 2 and launch it once to download the latest assets, then reopen this app."
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = { GlassPrimaryButton(onClick = onDismiss) { Text(tr("确定", "OK")) } }
    )
}

@Composable
fun BundleScanDialog(
    state: BundleScanState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onHide: () -> Unit = onDismiss
) {
    if (state is BundleScanState.Idle) return
    val colors = MaterialTheme.colorScheme
    var showShizukuWizard by rememberSaveable { mutableStateOf(false) }
    val showConnectionHelp = if (state is BundleScanState.Failed) {
        val access by rememberAccessReadyState()
        state.error.isShizukuConnectionError() || !access.ready
    } else {
        false
    }

    GlassAlertDialog(
        onDismissRequest = {
            if (state is BundleScanState.Scanning) onHide() else onDismiss()
        },
        icon = {
            when (state) {
                is BundleScanState.Confirmation ->
                    InstallDialogIcon(Icons.Default.FindInPage, contentDescription = tr("待扫描", "Pending scan"))
                is BundleScanState.Scanning ->
                    InstallDialogIcon(Icons.Default.Search, contentDescription = tr("扫描中", "Scanning"))
                is BundleScanState.Finished ->
                    InstallDialogIcon(Icons.Default.CheckCircle, contentDescription = tr("完成", "Completed"))
                is BundleScanState.Failed ->
                    InstallDialogIcon(Icons.Default.Error, contentDescription = tr("错误", "Error"), isError = true)
                else -> {}
            }
        },
        title = {
            val text = when (state) {
                is BundleScanState.Confirmation -> tr("需要建立文件索引", "Bundle Index Required")
                is BundleScanState.Scanning -> tr("正在建立文件索引...", "Building Bundle Index...")
                is BundleScanState.Finished -> tr("扫描完成", "Index Built")
                is BundleScanState.Failed -> tr("扫描失败", "Indexing Failed")
                else -> ""
            }
            Text(text)
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (val s = state) {
                    is BundleScanState.Confirmation -> {
                        Text(
                            tr(
                                "检测到 ${s.bundleCount} 个新增或已更新的游戏资源，需要扫描建立索引。",
                                "Detected ${s.bundleCount} new or updated game bundle(s) that need indexing."
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                tr(
                                    "扫描耗时取决于资源数量。也可以跳过并使用上次的缓存索引。",
                                    "Indexing time depends on bundle count. You may skip and reuse the cached index."
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    is BundleScanState.Scanning -> {
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            val hasProgress = s.currentIndex >= 0 && s.totalCount > 0
                            Text(
                                if (hasProgress) tr("正在扫描 ${s.currentIndex + 1} / ${s.totalCount}", "Indexing ${s.currentIndex + 1} / ${s.totalCount}")
                                else tr("正在扫描", "Indexing"),
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(12.dp))
                            GlassProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                progress = if (hasProgress) {
                                    { ((s.currentIndex + 1).toFloat() / s.totalCount).coerceIn(0f, 1f) }
                                } else null
                            )
                            if (s.currentBundle.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    tr("正在扫描：${s.currentBundle}", "Scanning: ${s.currentBundle}"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                tr(
                                    "索引将在后台继续建立，收起后可在顶部进度条随时查看",
                                    "Indexing continues in the background. You can check progress from the top bar."
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    is BundleScanState.Finished -> {
                        ResultBlock(
                            icon = Icons.Default.CheckCircle,
                            title = trRuntime(s.message)
                        )
                        if (s.failedCount > 0) {
                            InstallPanel(
                                tint = colors.errorContainer,
                                contentColor = colors.onErrorContainer,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    tr(
                                        "有 ${s.failedCount} 个文件索引失败（不影响其余的）。",
                                        "${s.failedCount} bundle(s) failed to index (other bundles unaffected)."
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                    is BundleScanState.Failed -> {
                        ResultBlock(
                            icon = Icons.Default.Error,
                            title = trRuntime(s.error),
                            message = tr("没有对游戏目录做任何改动。", "No changes were made to the game directory."),
                            isError = true
                        )
                        if (showConnectionHelp) {
                            GlassSecondaryButton(onClick = { showShizukuWizard = true }) {
                                Text(tr("打开连接向导（无线调试 / Shizuku）", "Open Connection Wizard"), textAlign = TextAlign.Center)
                            }
                        }
                    }
                    else -> {}
                }
            }
        },
        confirmButton = {
            when (state) {
                is BundleScanState.Confirmation ->
                    GlassPrimaryButton(onClick = onConfirm) { Text(tr("开始扫描", "Start Indexing")) }
                is BundleScanState.Scanning ->
                    GlassPrimaryButton(onClick = onHide) { Text(tr("后台运行", "Run in Background")) }
                is BundleScanState.Finished, is BundleScanState.Failed ->
                    GlassPrimaryButton(onClick = onDismiss) { Text(tr("确定", "OK")) }
                else -> {}
            }
        },
        dismissButton = {
            if (state is BundleScanState.Confirmation) {
                GlassSecondaryButton(onClick = onDismiss) { Text(tr("跳过", "Skip")) }
            }
        }
    )
    if (showShizukuWizard) ShizukuWizardSheet(onDismiss = { showShizukuWizard = false })
}

@Composable
fun GameRunningWarningDialog(
    warning: GameRunningWarning?,
    onForceStopAndProceed: () -> Unit,
    onProceedAnyway: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (warning == null) return
    val colors = MaterialTheme.colorScheme
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { InstallDialogIcon(Icons.Default.Warning, contentDescription = tr("游戏运行中", "Game running"), isError = true) },
        title = { Text(tr("《棕色尘埃2》正在运行", "Brown Dust 2 Is Running")) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (warning.isRestore) {
                        tr(
                            "游戏正在运行，此时还原资源可能因内存缓存未刷新而失效。",
                            "The game is currently running. Restoring assets now may be masked by cached data."
                        )
                    } else {
                        tr(
                            "游戏正在运行，此时装入 Mod 不会立即生效，并可能导致贴图异常。",
                            "The game is currently running. Installing mods now will not reload assets and may cause texture glitches."
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                InstallPanel(
                    tint = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ) {
                    Text(
                        tr(
                            "建议先关闭游戏再继续。",
                            "Close the game before continuing."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (warning.canForceStop) {
                    GlassPrimaryButton(
                        onClick = onForceStopAndProceed,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(
                            tr("关闭游戏并继续", "Close & Continue"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassSecondaryButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            tr("取消", "Cancel"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassSecondaryButton(
                        onClick = onProceedAnyway,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            tr("仍要继续", "Continue"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    )
}

@Composable
fun AstcRecommendationDialog(
    warning: AstcRecommendationWarning?,
    onEnableAndProceed: () -> Unit,
    onKeepOffAndProceed: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (warning == null) return
    val colors = MaterialTheme.colorScheme
    val ramLabel = AstcAdvisor.formatRamGb(warning.totalRamBytes)
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            InstallDialogIcon(
                Icons.Default.Memory,
                contentDescription = tr("低内存建议", "Low-RAM recommendation"),
            )
        },
        title = { Text(tr("建议开启 ASTC 贴图压缩", "Enable ASTC Compression?")) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    tr(
                        "检测到当前设备运存较小（约 $ramLabel），且本次包含多张高清贴图。",
                        "Detected lower device RAM (~$ramLabel) with multiple high-resolution textures in this batch."
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                InstallPanel(
                    tint = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ) {
                    Text(
                        tr(
                            "开启 ASTC 压缩可降低显存占用、减少游戏闪退，转换耗时略有增加。后续可在设置中随时更改。",
                            "ASTC compression lowers VRAM usage and reduces crashes on low-RAM devices, with slightly longer conversion time. You can change this anytime in Settings."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassPrimaryButton(
                    onClick = onEnableAndProceed,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        tr("开启并继续", "Enable & Continue"),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassSecondaryButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            tr("取消", "Cancel"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassSecondaryButton(
                        onClick = onKeepOffAndProceed,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            tr("暂不开启", "Keep Off"),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    )
}
