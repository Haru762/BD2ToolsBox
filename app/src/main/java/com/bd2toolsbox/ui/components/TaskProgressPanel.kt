package com.bd2toolsbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.ui.i18n.tr
import com.bd2toolsbox.ui.i18n.trRuntime
import com.bd2toolsbox.ui.i18n.trRuntimeOrNull

/**
 * 任务面板的展示态（T43）。**收起只改展示，绝不取消任务或释放 Binder。**
 *
 * 纯数据、可 JVM 测：`toggled()` 只翻转 collapsed；任务本身的状态由任务宿主
 * （协调器/executor）持有，与这里无关。
 */
data class TaskPanelUiState(val collapsed: Boolean = false) {
    fun toggled(): TaskPanelUiState = copy(collapsed = !collapsed)
}

/**
 * 任务进度面板（T41 建立，T43 加可收起）。
 *
 * 契约：
 * - 进度由**任务宿主**持有（T21/T22–T24 的协调器/executor），面板只显示，不驱动业务；
 * - [progress] 为 `null` = 不确定进度（转圈）；`0f..1f` = 确定进度（进度条）；
 * - **收起/展开只改变展示**：`onToggleCollapse` 不触碰任务；按任务 ID 重连显示同一任务；
 * - 取消只在**安全阶段**开放：由 [cancelEnabled] 决定，禁用时按钮可见但不可点
 *   （不用「隐藏」冒充「不可取消」）。提交临界区禁用取消，但仍允许收起。
 * - 文案含当前目标与细粒度阶段，避免只有一个不动的百分比。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskProgressPanel(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    progress: Float? = null,
    collapsed: Boolean = false,
    onToggleCollapse: (() -> Unit)? = null,
    cancelLabel: String = "取消",
    cancelEnabled: Boolean = false,
    onCancel: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val displayTitle = trRuntime(title)
    val displayDetail = trRuntimeOrNull(detail)
    val effectiveCancelLabel = if (cancelLabel == "取消") tr("取消", "Cancel") else cancelLabel
    val progressDesc = tr("任务进度：$displayTitle", "Task progress: $displayTitle")
    LiquidGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = progressDesc },
        elevation = GlassElevation.Sheet
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = 16.dp,
                vertical = if (collapsed) 8.dp else 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (collapsed) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 10.dp).size(16.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(
                    displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (onToggleCollapse != null && (collapsed || onCancel == null)) {
                    LiquidGlassPill(
                        active = collapsed,
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = onToggleCollapse
                    ) {
                        Text(if (collapsed) tr("展开", "Expand") else tr("收起", "Minimize"))
                    }
                }
            }
            if (onCancel != null) {
                FlowRow(
                    modifier = Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!collapsed && onToggleCollapse != null) {
                        LiquidGlassPill(onClick = onToggleCollapse) { Text(tr("收起", "Minimize")) }
                    }
                    LiquidGlassPill(onClick = onCancel, enabled = cancelEnabled) { Text(effectiveCancelLabel) }
                }
            }
            if (!collapsed) {
                if (displayDetail != null) {
                    Text(
                        displayDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                when {
                    progress == null -> CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                    else -> LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
