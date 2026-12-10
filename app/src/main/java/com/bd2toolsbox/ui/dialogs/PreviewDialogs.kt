package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.PreviewState
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime

private val previewDetailShape = RoundedCornerShape(18.dp)

@Composable
fun PreviewProgressDialog(
    state: PreviewState,
    onDismiss: () -> Unit,
    onHide: () -> Unit = onDismiss
) {
    when (state) {
        PreviewState.Idle -> return
        // T43：返回、点框外或「收起」只隐藏面板，不取消任务。
        is PreviewState.Preparing -> GlassAlertDialog(
            onDismissRequest = onHide,
            icon = { PreviewDialogIcon(Icons.Default.ImageSearch) },
            title = { Text(tr("正在准备预览", "Preparing Preview")) },
            text = {
                PreviewDetailCard(message = trRuntime(state.message)) {
                    GlassProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { GlassPrimaryButton(onClick = onHide) { Text(tr("收起，继续处理", "Run in Background")) } }
        )
        is PreviewState.Failed -> GlassAlertDialog(
            onDismissRequest = onDismiss,
            icon = { PreviewDialogIcon(Icons.Default.Error, isError = true) },
            title = { Text(tr("无法预览", "Preview Failed")) },
            text = {
                PreviewDetailCard(
                    message = trRuntime(state.error),
                    tint = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            },
            confirmButton = { GlassPrimaryButton(onClick = onDismiss) { Text(tr("好", "OK")) } }
        )
    }
}

@Composable
fun LedgerResetDialog(
    notice: String?,
    onDismiss: () -> Unit,
    onReconcile: (() -> Unit)? = null,
    onDiscard: (() -> Unit)? = null
) {
    if (notice == null) return
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        icon = { PreviewDialogIcon(Icons.Default.History) },
        title = {
            Text(
                if (onReconcile != null) tr("上次装入未完整收尾", "Incomplete Previous Install")
                else tr("装入记录提示", "Install Ledger Notice")
            )
        },
        text = { PreviewDetailCard(message = trRuntime(notice)) },
        confirmButton = {
            if (onReconcile != null) {
                GlassPrimaryButton(onClick = {
                    onDismiss()
                    onReconcile()
                }) { Text(tr("核对并修复记录", "Verify & Reconcile")) }
            } else {
                GlassPrimaryButton(onClick = onDismiss) { Text(tr("知道了", "Got It")) }
            }
        },
        dismissButton = {
            // 各操作交给对话框独立换行，窄屏下不会挤在同一行。
            if (onReconcile != null) {
                if (onDiscard != null) {
                    GlassSecondaryButton(onClick = {
                        onDismiss()
                        onDiscard()
                    }) {
                        Text(tr("忽略并清除记录", "Discard Record"), color = MaterialTheme.colorScheme.error)
                    }
                }
                GlassSecondaryButton(onClick = onDismiss) { Text(tr("稍后", "Later")) }
            }
        }
    )
}

@Composable
private fun PreviewDetailCard(
    message: String,
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    indicator: (@Composable () -> Unit)? = null
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = previewDetailShape,
        color = dialogPanelContainerColor(tint),
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            indicator?.invoke()
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun PreviewDialogIcon(icon: ImageVector, isError: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    GlassBadge(
        modifier = Modifier.size(48.dp),
        color = if (isError) colors.errorContainer else colors.primaryContainer,
        contentColor = if (isError) colors.onErrorContainer else colors.onPrimaryContainer
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.align(Alignment.Center))
    }
}
