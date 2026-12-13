package com.bd2toolsbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.JobStatus
import com.bd2toolsbox.data.model.readableTitle
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime

private val CompactRowShape = RoundedCornerShape(16.dp)

/** 设置弹层里的目录选择行：标签 + 当前值 + 文件夹图标，整行可点。 */
@Composable
fun SelectionRow(label: String, value: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    LiquidGlassCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CompactRowShape,
        elevation = GlassElevation.Subtle
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Default.FolderOpen,
                contentDescription = tr("选择", "Select"),
                tint = colors.secondary
            )
        }
    }
}

fun formatInstallJobTitle(installJob: InstallJob): String = installJob.readableTitle()

/** 转换/装入弹层里的一条任务：可读名称、进度与可选的队列操作。 */
@Composable
fun InstallJobRow(installJob: InstallJob, trailing: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val status = installJob.status
    val (statusIcon, progressMessage) = when (status) {
        is JobStatus.Pending -> Icons.Default.Schedule to tr("排队等待中...", "Queued...")
        is JobStatus.Downloading -> Icons.Default.Download to trRuntime(status.progressMessage)
        is JobStatus.Installing -> Icons.Default.Build to trRuntime(status.progressMessage)
        is JobStatus.Finished -> Icons.Default.CheckCircle to tr("转换成功！", "Converted")
        is JobStatus.Failed -> (if (status.cancelled) Icons.Default.RemoveCircleOutline else Icons.Default.Error) to trRuntime(status.displayMessage)
    }
    val statusTint = when (status) {
        is JobStatus.Pending -> colors.onSurfaceVariant
        is JobStatus.Downloading, is JobStatus.Installing -> colors.primary
        is JobStatus.Finished -> colors.tertiary
        is JobStatus.Failed -> if (status.cancelled) colors.onSurfaceVariant else colors.error
    }
    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = CompactRowShape,
        elevation = GlassElevation.Subtle
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                statusIcon,
                contentDescription = tr("状态", "Status"),
                modifier = Modifier.size(20.dp),
                tint = statusTint
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    trRuntime(formatInstallJobTitle(installJob)),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    tr(
                        "包 ${installJob.job.hashedName.take(10)}… · $progressMessage",
                        "Bundle ${installJob.job.hashedName.take(10)}… · $progressMessage"
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
                if (status is JobStatus.Downloading || status is JobStatus.Installing) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }
            trailing?.invoke()
        }
    }
}
