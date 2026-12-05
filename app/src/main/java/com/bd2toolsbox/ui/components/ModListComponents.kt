package com.bd2toolsbox.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.JobStatus

private val CompactRowShape = RoundedCornerShape(16.dp)

/** 设置弹层里的目录选择行：标签 + 当前值 + 文件夹图标，整行可点。 */
@Composable
fun SelectionRow(label: String, value: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CompactRowShape,
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f))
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
                contentDescription = "选择",
                tint = colors.secondary
            )
        }
    }
}

/** 转换/装入弹层里的一条任务：状态图标 + 进度消息 + 进行中的进度条。 */
@Composable
fun InstallJobRow(installJob: InstallJob) {
    val colors = MaterialTheme.colorScheme
    val status = installJob.status
    val (statusIcon, progressMessage) = when (status) {
        is JobStatus.Pending -> Icons.Default.Schedule to "排队等待中..."
        is JobStatus.Downloading -> Icons.Default.Download to status.progressMessage
        is JobStatus.Installing -> Icons.Default.Build to status.progressMessage
        is JobStatus.Finished -> Icons.Default.CheckCircle to "转换成功！"
        is JobStatus.Failed -> Icons.Default.Error to status.displayMessage
    }
    val statusTint = when (status) {
        is JobStatus.Pending -> colors.onSurfaceVariant
        is JobStatus.Downloading, is JobStatus.Installing -> colors.primary
        is JobStatus.Finished -> colors.tertiary
        is JobStatus.Failed -> colors.error
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = CompactRowShape,
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                statusIcon,
                contentDescription = "状态",
                modifier = Modifier.size(20.dp),
                tint = statusTint
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    "目标：${installJob.job.hashedName.take(12)}...",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    progressMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                if (status is JobStatus.Downloading || status is JobStatus.Installing) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                    )
                }
            }
        }
    }
}
