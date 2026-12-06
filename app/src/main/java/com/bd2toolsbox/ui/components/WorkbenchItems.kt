package com.bd2toolsbox.ui.components

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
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
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

// Sheets pass zero dim because Material3 already draws their scrim.
@Composable
internal fun ConfigureGlassPopupWindow(
    blurBehindDp: Int = 26,
    backgroundBlurDp: Int = 34,
    dimAmount: Float = 0.16f,
    active: Boolean = true,
) {
    RegisterModalBlur(active = active)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

    val view = LocalView.current
    val window = generateSequence(view.parent) { it.parent }
        .filterIsInstance<DialogWindowProvider>()
        .firstOrNull()
        ?.window
    val density = LocalDensity.current
    val blurBehindPx = with(density) { blurBehindDp.dp.roundToPx() }
    val backgroundBlurDpPx = with(density) { backgroundBlurDp.dp.roundToPx() }
    val effectiveBlurBehindPx = if (active) blurBehindPx else 0
    val effectiveBackgroundBlurPx = if (active) backgroundBlurDpPx else 0
    val effectiveDimAmount = if (active) dimAmount else 0f

    if (window != null) {
        val background = remember(window) { ColorDrawable(android.graphics.Color.TRANSPARENT) }
        SideEffect {
            runCatching {
                window.configureGlassBlur(
                    background,
                    effectiveBlurBehindPx,
                    effectiveBackgroundBlurPx,
                    effectiveDimAmount,
                )
            }
        }
    } else {
        // Material3 sheets can be WindowManager popups rather than Dialog windows.
        SideEffect {
            runCatching { view.configureStandaloneGlassBlur(effectiveBlurBehindPx) }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun View.configureStandaloneGlassBlur(blurBehindPx: Int) {
    val root = rootView
    val current = root.layoutParams as? WindowManager.LayoutParams ?: return
    val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    val effectiveFlags = if (blurBehindPx > 0) current.flags or flag else current.flags and flag.inv()
    if (current.flags == effectiveFlags && current.blurBehindRadius == blurBehindPx) return
    val windowManager = context.getSystemService(WindowManager::class.java) ?: return
    val attributes = WindowManager.LayoutParams().apply {
        copyFrom(current)
        flags = effectiveFlags
        blurBehindRadius = blurBehindPx
    }
    windowManager.updateViewLayout(root, attributes)
}

@RequiresApi(Build.VERSION_CODES.S)
private fun Window.configureGlassBlur(
    background: ColorDrawable,
    blurBehindPx: Int,
    backgroundBlurPx: Int,
    dimAmount: Float,
) {
    setBackgroundDrawable(background)
    val blurFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    if (blurBehindPx > 0) {
        if ((attributes.flags and blurFlag) == 0) addFlags(blurFlag)
    } else {
        clearFlags(blurFlag)
    }
    val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
    if ((attributes.flags and dimFlag) == 0) addFlags(dimFlag)
    if (attributes.dimAmount != dimAmount) setDimAmount(dimAmount)
    if (attributes.blurBehindRadius != blurBehindPx) {
        attributes = attributes.apply { blurBehindRadius = blurBehindPx }
    }
    setBackgroundBlurRadius(backgroundBlurPx)
}

@Composable
internal fun glassPopupContainerColor(): Color {
    return glassPopupContainerColor(
        colors = MaterialTheme.colorScheme,
        supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    )
}

internal fun glassPopupContainerColor(colors: ColorScheme, supportsBlur: Boolean): Color {
    return when {
        !supportsBlur -> colors.surfaceContainerLow.copy(alpha = 0.90f)
        colors.surface.luminance() < 0.5f -> colors.surfaceContainerLow.copy(alpha = 0.62f)
        else -> lerp(Color.White, colors.surface, 0.15f).copy(alpha = 0.70f)
    }
}

@Composable
internal fun Modifier.glassSheetRim(): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return drawWithCache {
        val inset = minOf(28.dp.toPx(), size.width * 0.2f)
        val rimHeight = minOf(1.dp.toPx(), size.height)
        val rim = Brush.horizontalGradient(
            0f to Color.Transparent,
            0.24f to Color.White.copy(alpha = if (dark) 0.44f else 0.88f),
            0.72f to Color.White.copy(alpha = if (dark) 0.16f else 0.40f),
            1f to Color.Transparent,
            startX = inset,
            endX = size.width - inset,
        )
        onDrawWithContent {
            drawContent()
            if (rimHeight > 0f && size.width > 0f) {
                drawRect(
                    brush = rim,
                    topLeft = Offset(inset, 0f),
                    size = Size(size.width - 2f * inset, rimHeight),
                )
            }
        }
    }
}

@Composable
internal fun Modifier.workbenchGlassSurface(
    shape: Shape,
    tint: Color = Color.Unspecified,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val rimTint = if (tint == Color.Unspecified) colors.primary else tint
    return glassSpecularFinish(shape, colors, rimTint)
        .background(glassCardContainerColor(colors, tint))
}

internal fun glassCardContainerColor(colors: ColorScheme, tint: Color = Color.Unspecified): Color =
    when {
        colors.surface.luminance() >= 0.5f -> Color.White.copy(alpha = 0.44f)
        tint != Color.Unspecified -> tint.copy(alpha = 0.32f)
        else -> colors.surfaceContainerHigh.copy(alpha = 0.36f)
    }

internal fun glassSpecularRim(colors: ColorScheme, tint: Color = colors.primary): Brush {
    val dark = colors.surface.luminance() < 0.5f
    return Brush.linearGradient(
        0f to Color.White.copy(alpha = if (dark) 0.34f else 0.82f),
        0.54f to Color.White.copy(alpha = if (dark) 0.06f else 0.20f),
        1f to tint.copy(alpha = if (dark) 0.24f else 0.35f),
    )
}

internal fun Modifier.glassSpecularFinish(
    shape: Shape,
    colors: ColorScheme,
    tint: Color = colors.primary,
): Modifier {
    val dark = colors.surface.luminance() < 0.5f
    return border(1.dp, glassSpecularRim(colors, tint), shape)
        .clip(shape)
        .drawWithCache {
            val gleamHeight = minOf(2.dp.toPx(), size.height)
            val gleam = Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (dark) 0.16f else 0.42f),
                1f to Color.White.copy(alpha = 0f),
                endY = gleamHeight.coerceAtLeast(1f),
            )
            onDrawWithContent {
                drawContent()
                if (gleamHeight > 0f) {
                    drawRect(gleam, size = Size(size.width, gleamHeight))
                }
            }
        }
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
    val glow = if (dark) 0.20f else 0.14f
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
