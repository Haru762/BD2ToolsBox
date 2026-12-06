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
import com.bd2toolsbox.core.model.ConvertedOverwritePlan
import com.bd2toolsbox.core.model.PrepackPlan
import com.bd2toolsbox.data.model.*
import com.bd2toolsbox.service.PrepackService
import com.bd2toolsbox.ui.components.InstallJobRow
import com.bd2toolsbox.ui.components.SelectionRow
import com.bd2toolsbox.ui.components.ShizukuStepState
import com.bd2toolsbox.ui.components.ShizukuWizardSheet
import com.bd2toolsbox.ui.components.rememberShizukuStepState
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
                    nothingToDo -> "已经全部解包过了"
                    !plan.enoughSpace -> "空间可能不足"
                    else -> "批量预解包"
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
                            "全部 ${plan.total} 个产物都已缓存，预览会直接秒开。",
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    Text(
                        "共 ${plan.total} 个产物，其中 ${plan.alreadyCached} 个已缓存，" +
                            "本次需解包 ${plan.todo} 个。",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    InstallPanel {
                        Text(
                            "· 预计占用 ${formatBytes(plan.estimatedBytes)}" +
                                if (plan.ratioFromSamples) "（按已有缓存实测比例）" else "（估算）",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "· 当前可用 ${formatBytes(plan.freeBytes)}",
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
                                "预计占用已接近或超过可用空间，建议先清理存储。",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    } else {
                        Text(
                            "已完成的部分会保留，中断后再点会接着做。",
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
                nothingToDo -> GlassPrimaryButton(onClick = onDismiss) { Text("好") }
                warnAboutSpace -> InstallWarningButton(onClick = onConfirm, label = "仍要继续")
                else -> GlassPrimaryButton(onClick = onConfirm) { Text("开始") }
            }
        },
        dismissButton = {
            if (!nothingToDo) GlassSecondaryButton(onClick = onDismiss) { Text("取消") }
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
        // 点框外与按返回键都走「后台运行」，而不是什么都不做。
        // 进度在通知栏和设置里都看得到，关掉不会让人失去线索。
        onDismissRequest = onHide,
        icon = { InstallDialogIcon(Icons.Default.Unarchive) },
        title = { Text("正在预解包 $done / $total") },
        text = {
            InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                GlassProgressIndicator(
                    progress = { if (total > 0) done.toFloat() / total else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(current, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                if (detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    // 单个 bundle 要花几秒到几十秒，整体进度条那阵子一动不动。
                    // 这一行 + 下面那条不定长进度条就是为了让「还在干活」看得出来。
                    Text(
                        detail,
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
        // 「后台运行」放 confirm 位：它才是这个框的常规出路，
        // 「停止」是破坏性的，放 dismiss 位并染成错误色。
        confirmButton = {
            GlassPrimaryButton(onClick = onHide) { Text("后台运行") }
        },
        dismissButton = {
            GlassSecondaryButton(onClick = onCancel) {
                Text("停止", color = MaterialTheme.colorScheme.error)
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
        icon = { InstallDialogIcon(Icons.Default.Unarchive, contentDescription = "解包工具") },
        title = { Text("解包工具") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                when (val state = unpackState) {
                    is UnpackState.Idle -> InstallPanel {
                        SelectionRow(
                            label = "输入文件：",
                            value = inputFile?.lastPathSegment ?: "未选择",
                            onClick = { filePicker.launch(arrayOf("*/*")) }
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "输出将保存到 Download/outputs/",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    is UnpackState.Unpacking -> InstallPanel(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("正在解包...", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(12.dp))
                        GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text(
                            state.progressMessage,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    is UnpackState.Finished -> ResultBlock(
                        icon = Icons.Default.CheckCircle,
                        title = "成功！",
                        message = state.message
                    )
                    is UnpackState.Failed -> ResultBlock(
                        icon = Icons.Default.Error,
                        title = "操作失败",
                        message = state.error,
                        isError = true
                    )
                }
            }
        },
        confirmButton = {
            when (unpackState) {
                is UnpackState.Idle ->
                    GlassPrimaryButton(onClick = onInitiateUnpack, enabled = inputFile != null) { Text("解包") }
                is UnpackState.Finished, is UnpackState.Failed ->
                    GlassPrimaryButton(onClick = { resetAndDismiss(onResetState, onDismiss) }) { Text("关闭") }
                is UnpackState.Unpacking -> {}
            }
        },
        dismissButton = {
            if (unpackState is UnpackState.Idle) {
                GlassSecondaryButton(onClick = { resetAndDismiss(onResetState, onDismiss) }) { Text("关闭") }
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
        contentDescription = if (failure != null) "未全部装入" else "成功",
        isError = failure != null
    )
    Spacer(Modifier.height(8.dp))
    Text(
        failure?.error ?: (moveState as? MoveState.Success)?.message ?: successFallback,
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
            Text("启动游戏")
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
    onHideToBackground: () -> Unit = onDismiss
) {
    GlassAlertDialog(
        onDismissRequest = { if (finalResult != null) onDismiss() else onHideToBackground() },
        modifier = Modifier
            // 处理中固定 80% 屏高：任务行是一条条冒出来的，高度不固定的话
            // 对话框会随之上下跳。出结果后只剩几行字，再撑到 80% 就是一大片空白，
            // 所以改成「最多 80%」，让框贴着内容收。
            .then(
                if (finalResult == null) Modifier.fillMaxHeight(0.8f)
                else Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.8f).dp)
            )
            .fillMaxWidth(0.95f),
        title = {
            // 按角色装单个时也走这个对话框，那时说「批量转换」既不批量也没转换
            // （产物是直接拷进去的），所以按实际条数取措辞。
            Text(
                when {
                    finalResult == null -> "正在处理"
                    installJobs.size <= 1 -> "装入完成"
                    else -> "批量转换完成"
                },
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        },
        text = {
            if (finalResult == null) {
                val successfulJobs = installJobs.count { it.status is JobStatus.Finished }
                val failedJobs = installJobs.count { it.status is JobStatus.Failed }
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    InstallOutcomeChips(
                        successfulJobs = successfulJobs,
                        failedJobs = failedJobs,
                        extraLabel = "待完成 ${installJobs.size - successfulJobs - failedJobs} 个"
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
                    val elapsedLabel = if (finalResult.elapsedTimeMs > 0) {
                        String.format(Locale.US, "总耗时 %.1f 秒", finalResult.elapsedTimeMs / 1000.0)
                    } else {
                        null
                    }
                    val resultSummary =
                        "结果：成功 ${finalResult.successfulJobs} 个，失败 ${finalResult.failedJobs} 个。"
                    InstallOutcomeChips(
                        successfulJobs = finalResult.successfulJobs,
                        failedJobs = finalResult.failedJobs,
                        extraLabel = elapsedLabel,
                        modifier = Modifier.clearAndSetSemantics {
                            text = AnnotatedString(
                                if (elapsedLabel == null) resultSummary else "$resultSummary $elapsedLabel"
                            )
                        }
                    )

                    if (finalResult.alreadyInGame) {
                        // 产物直拷进游戏目录这条路没有「装入游戏」这一步。
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            InGameResultSection(
                                moveState = moveState,
                                successFallback = "已装入游戏目录，重启游戏后生效。",
                                anyInstalled = finalResult.successfulJobs > 0
                            )
                        }
                    } else {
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
                    }
                    if (finalResult.failedJobDetails.isNotEmpty()) {
                        FailedJobList(finalResult.failedJobDetails)
                    }

                    // 与失败的分组分开：这些 mod 装上了，只是卸载时没法本地还原。
                    if (finalResult.unfinishedBackups.isNotEmpty()) {
                        UnfinishedBackupList(finalResult.unfinishedBackups)
                    }
                }
            }
        },
        confirmButton = {
            if (finalResult != null) {
                GlassPrimaryButton(onClick = onDismiss) { Text("确定") }
            } else {
                GlassSecondaryButton(onClick = onHideToBackground) { Text("后台运行") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InstallOutcomeChips(
    successfulJobs: Int,
    failedJobs: Int,
    extraLabel: String?,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        InstallStatChip(
            label = "成功 $successfulJobs 个",
            tint = colors.tertiaryContainer,
            contentColor = colors.onTertiaryContainer
        )
        InstallStatChip(
            label = "失败 $failedJobs 个",
            tint = if (failedJobs > 0) colors.errorContainer else Color.Unspecified,
            contentColor = if (failedJobs > 0) colors.onErrorContainer else colors.onSurfaceVariant
        )
        if (extraLabel != null) {
            InstallStatChip(
                label = extraLabel,
                contentColor = colors.onSurfaceVariant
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
        title = "失败的分组：",
        details = details,
        accent = colors.error,
        rowColor = colors.errorContainer,
        rowContentColor = colors.onErrorContainer,
        copyMessage = "错误日志已复制！"
    )
}

@Composable
internal fun UnfinishedBackupList(details: List<FailedJobInfo>) {
    val colors = MaterialTheme.colorScheme
    InstallDetailGroup(
        title = "未完成的备份：",
        notice = "这些分组没能存下原版备份，装入本身不受影响；卸载时需重新下载原版。",
        details = details,
        accent = colors.tertiary,
        rowColor = colors.tertiaryContainer,
        rowContentColor = colors.onTertiaryContainer,
        copyMessage = "信息已复制！"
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
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = dialogPanelContainerColor(rowColor),
                contentColor = rowContentColor
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "复制详情") {
                            clipboardManager.setText(AnnotatedString(detail.error))
                            Toast.makeText(context, copyMessage, Toast.LENGTH_SHORT).show()
                        }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (!detail.displayLabel.isNullOrBlank()) {
                                "${detail.displayLabel}（${detail.hashedName.take(10)}…）"
                            } else {
                                "资源包：${detail.hashedName.take(16)}…"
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
                            text = detail.error,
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
        title = { Text("会覆盖同一资源包里的 ${plan.total} 个 mod") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "游戏把多个角色的资源打包在一起，而「直接装入」是整包覆盖，" +
                        "没法把已装的合并进去。继续的话这些会被还原成原版：",
                    style = MaterialTheme.typography.bodyMedium
                )
                plan.casualties.forEach { (hash, names) ->
                    InstallPanel {
                        names.take(6).forEach {
                            Text("· $it", style = MaterialTheme.typography.bodySmall)
                        }
                        if (names.size > 6) {
                            Text("· 还有 ${names.size - 6} 个…", style = MaterialTheme.typography.bodySmall)
                        }
                        if (hash in plan.recoverable) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "这些 mod 的源文件都还在 —— 改用「转换所选」可以把它们一起重新打包、都保住。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { InstallWarningButton(onClick = onConfirm, label = "仍要装入") },
        dismissButton = { GlassSecondaryButton(onClick = onDismiss) { Text("取消") } }
    )
}
@Composable
fun VersionMismatchWarningDialog(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { InstallDialogIcon(Icons.Default.Warning, contentDescription = "警告", isError = true) },
        title = { Text("游戏资源需要更新") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "检测到游戏出了新版本，但手机上的游戏资源还没更新。",
                    style = MaterialTheme.typography.bodyMedium
                )
                InstallPanel(
                    tint = colors.errorContainer,
                    contentColor = colors.onErrorContainer
                ) {
                    Text(
                        "请先去更新游戏并启动一次（让它下载好最新资源），然后重新打开本应用。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = { GlassPrimaryButton(onClick = onDismiss) { Text("确定") } }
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
        val step by rememberShizukuStepState()
        state.error.isShizukuConnectionError() || step != ShizukuStepState.READY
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
                    InstallDialogIcon(Icons.Default.FindInPage, contentDescription = "待扫描")
                is BundleScanState.Scanning ->
                    InstallDialogIcon(Icons.Default.Search, contentDescription = "扫描中")
                is BundleScanState.Finished ->
                    InstallDialogIcon(Icons.Default.CheckCircle, contentDescription = "完成")
                is BundleScanState.Failed ->
                    InstallDialogIcon(Icons.Default.Error, contentDescription = "错误", isError = true)
                else -> {}
            }
        },
        title = {
            val text = when (state) {
                is BundleScanState.Confirmation -> "需要建立文件索引"
                is BundleScanState.Scanning -> "正在建立文件索引..."
                is BundleScanState.Finished -> "扫描完成"
                is BundleScanState.Failed -> "扫描失败"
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
                            "检测到 ${s.bundleCount} 个新增或已更新的游戏资源，需要扫描建立索引。",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "扫描耗时取决于资源数量。也可以跳过并使用上次的缓存索引。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    is BundleScanState.Scanning -> {
                        InstallPanel(horizontalAlignment = Alignment.CenterHorizontally) {
                            // -1/-1 是「界面重建恢复」的不确定态：扫描在途但总进度未知
                            val hasProgress = s.currentIndex >= 0 && s.totalCount > 0
                            Text(
                                if (hasProgress) "正在扫描 ${s.currentIndex + 1} / ${s.totalCount}"
                                else "正在扫描",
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
                                    "正在扫描：${s.currentBundle}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "索引将在后台继续建立，收起后可在顶部进度条随时查看",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    is BundleScanState.Finished -> {
                        ResultBlock(
                            icon = Icons.Default.CheckCircle,
                            title = s.message
                        )
                        if (s.failedCount > 0) {
                            InstallPanel(
                                tint = colors.errorContainer,
                                contentColor = colors.onErrorContainer,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    "有 ${s.failedCount} 个文件索引失败（不影响其余的）。",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                    is BundleScanState.Failed -> {
                        ResultBlock(
                            icon = Icons.Default.Error,
                            title = s.error,
                            message = "没有对游戏目录做任何改动。",
                            isError = true
                        )
                        if (showConnectionHelp) {
                            GlassSecondaryButton(onClick = { showShizukuWizard = true }) {
                                Text("打开 Shizuku 连接向导", textAlign = TextAlign.Center)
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
                    GlassPrimaryButton(onClick = onConfirm) { Text("开始扫描") }
                is BundleScanState.Scanning ->
                    GlassPrimaryButton(onClick = onHide) { Text("后台运行") }
                is BundleScanState.Finished, is BundleScanState.Failed ->
                    GlassPrimaryButton(onClick = onDismiss) { Text("确定") }
                else -> {}
            }
        },
        dismissButton = {
            if (state is BundleScanState.Confirmation) {
                GlassSecondaryButton(onClick = onDismiss) { Text("跳过") }
            }
        }
    )
    if (showShizukuWizard) ShizukuWizardSheet(onDismiss = { showShizukuWizard = false })
}
