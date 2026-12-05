package com.bd2toolsbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.workbenchGlassSurface(
    shape: Shape,
    tint: Color = MaterialTheme.colorScheme.primary,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val face = Brush.verticalGradient(
        0f to lerp(colors.surfaceContainerLow, tint, if (dark) 0.12f else 0.06f).copy(alpha = 0.96f),
        0.52f to colors.surface.copy(alpha = 0.91f),
        1f to lerp(colors.surfaceContainer, tint, if (dark) 0.10f else 0.06f).copy(alpha = 0.94f),
    )
    val rim = Brush.linearGradient(
        0f to Color.White.copy(alpha = if (dark) 0.39f else 0.96f),
        0.36f to colors.outlineVariant.copy(alpha = if (dark) 0.42f else 0.60f),
        0.68f to tint.copy(alpha = if (dark) 0.24f else 0.18f),
        1f to Color.White.copy(alpha = if (dark) 0.29f else 0.9f),
    )
    return clip(shape)
        .background(face)
        .drawWithCache {
            val sheenHeight = minOf(32.dp.toPx(), size.height * 0.44f)
            val sheen = Brush.verticalGradient(
                colors = listOf(Color.White.copy(alpha = if (dark) 0.12f else 0.64f), Color.Transparent),
                endY = sheenHeight.coerceAtLeast(1f),
            )
            onDrawBehind {
                drawRect(sheen, size = Size(size.width, sheenHeight))
            }
        }
        .border(1.dp, rim, shape)
}

internal val WorkbenchIconSize = 32.dp
private val WorkbenchIconShape = RoundedCornerShape(11.dp)

@Composable
internal fun WorkbenchIconBadge(
    icon: ImageVector,
    tint: Color,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val foreground = if (dark) lerp(tint, colors.onSurface, 0.64f) else tint
    val intensity = if (enabled) 1f else 0.54f
    val glow = if (dark) 0.42f else 0.24f
    Box(
        modifier = Modifier
            .size(WorkbenchIconSize)
            .workbenchGlassSurface(WorkbenchIconShape, tint)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        tint.copy(alpha = intensity * glow),
                        tint.copy(alpha = intensity * 0.07f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = foreground.copy(alpha = intensity),
        )
    }
}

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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .workbenchGlassSurface(RoundedCornerShape(24.dp)),
            content = content,
        )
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
