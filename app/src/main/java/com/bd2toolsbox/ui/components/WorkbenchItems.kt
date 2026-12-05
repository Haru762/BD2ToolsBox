package com.bd2toolsbox.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * 工作台里的一个分组。
 *
 * @param showDivider 在分组后保留额外间距，不再绘制分割线。最后一组可传 false。
 */
@Composable
fun WorkbenchSection(
    title: String,
    showDivider: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.primary,
            modifier = Modifier
                .padding(start = 4.dp, end = 4.dp, bottom = 6.dp)
                .semantics { heading() }
        )
        val tonalElevationEnabled = LocalTonalElevationEnabled.current
        // Keep the white card face distinct from the slightly tinted sheet.
        CompositionLocalProvider(LocalTonalElevationEnabled provides false) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = scheme.surface,
                tonalElevation = 1.dp,
                shadowElevation = 1.dp
            ) {
                CompositionLocalProvider(LocalTonalElevationEnabled provides tonalElevationEnabled) {
                    Column(content = content)
                }
            }
        }
        if (showDivider) {
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * 工作台里的一行。
 *
 * [trailing] 放右侧控件（开关、chip 组、箭头都行）；整行可点时传 [onClick]。
 * [enabled] 为 false 时整行变灰并且不可点 —— 用于「当前设备不支持」这类情况，
 * 配合 [subtitle] 说明原因，比直接隐藏更不容易让人以为功能丢了。
 */
@Composable
fun WorkbenchRow(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    WorkbenchRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        onClick = onClick,
        leading = null,
        trailing = trailing
    )
}

/** [leading] 可用于放置左侧图标或其他装饰内容。 */
@Composable
fun WorkbenchRow(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val rowModifier = Modifier
        .fillMaxWidth()
        .let { if (onClick != null) it.clickable(enabled = enabled, onClick = onClick) else it }
        .heightIn(min = 48.dp)
        .padding(horizontal = 12.dp, vertical = 8.dp)

    Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}
