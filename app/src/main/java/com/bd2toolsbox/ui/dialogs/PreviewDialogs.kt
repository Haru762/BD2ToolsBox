package com.bd2toolsbox.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.PreviewState

private val previewDialogShape = RoundedCornerShape(24.dp)
private val previewDetailShape = RoundedCornerShape(16.dp)

@Composable
fun PreviewProgressDialog(
    state: PreviewState,
    onDismiss: () -> Unit,
    onHide: () -> Unit = onDismiss
) {
    when (state) {
        PreviewState.Idle -> return
        // T43：返回、点框外或「收起」只隐藏面板，不取消任务。
        is PreviewState.Preparing -> AlertDialog(
            onDismissRequest = onHide,
            shape = previewDialogShape,
            containerColor = dialogContainerColor(),
            title = { Text("正在准备预览", style = MaterialTheme.typography.titleMedium) },
            text = {
                PreviewDetailCard(message = state.message) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        strokeCap = StrokeCap.Round
                    )
                }
            },
            confirmButton = { FilledTonalButton(onClick = onHide) { Text("收起，继续处理") } }
        )
        is PreviewState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            shape = previewDialogShape,
            containerColor = dialogContainerColor(),
            icon = {
                Icon(
                    Icons.Default.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("无法预览", style = MaterialTheme.typography.titleMedium) },
            text = {
                PreviewDetailCard(
                    message = state.error,
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            },
            confirmButton = { Button(onClick = onDismiss) { Text("好") } }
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
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = previewDialogShape,
        containerColor = dialogContainerColor(),
        title = {
            Text(
                if (onReconcile != null) "上次装入未完整收尾" else "装入记录提示",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = { PreviewDetailCard(message = notice) },
        confirmButton = {
            if (onReconcile != null) {
                Button(onClick = {
                    onDismiss()
                    onReconcile()
                }) { Text("核对并修复记录") }
            } else {
                Button(onClick = onDismiss) { Text("知道了") }
            }
        },
        dismissButton = {
            // 各操作交给 AlertDialog 独立换行，窄屏下不会挤在同一行。
            if (onReconcile != null) {
                if (onDiscard != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onDiscard()
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) { Text("忽略并清除记录") }
                }
                TextButton(onClick = onDismiss) { Text("稍后") }
            }
        }
    )
}

@Composable
private fun PreviewDetailCard(
    message: String,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    indicator: (@Composable () -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = previewDetailShape,
        color = color,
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
