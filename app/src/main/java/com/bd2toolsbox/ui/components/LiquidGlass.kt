package com.bd2toolsbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

enum class GlassElevation { Subtle, Regular, Floating, Sheet }

private val GlassCardShape = RoundedCornerShape(22.dp)
private val GlassIconShape = RoundedCornerShape(13.dp)
private val GlassMenuShape = RoundedCornerShape(18.dp)

@Composable
fun Modifier.liquidGlass(
    shape: Shape = GlassCardShape,
    elevation: GlassElevation = GlassElevation.Regular,
    tint: Color = Color.Unspecified,
    active: Boolean = false
): Modifier = glassSurface(shape, elevation, tint, active, glassContentColor(active))

@Composable
private fun Modifier.glassSurface(
    shape: Shape,
    elevation: GlassElevation,
    tint: Color,
    active: Boolean,
    contentColor: Color
): Modifier {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val opacity = when (elevation) {
        GlassElevation.Subtle -> 0.78f
        GlassElevation.Regular -> 0.84f
        GlassElevation.Floating -> 0.82f
        GlassElevation.Sheet -> 0.94f
    }
    val glassTint = when {
        tint != Color.Unspecified -> tint
        active -> scheme.primaryContainer.copy(alpha = 0.55f)
        else -> Color.Transparent
    }
    val base = lerp(scheme.surface, scheme.surfaceContainerLow, 0.6f)
    val tintedBase = lerp(base, glassTint.copy(alpha = 1f), glassTint.alpha)
    val catchlight = Color.White.copy(alpha = if (isDark) 0.09f else 0.42f)
    val refraction = lerp(scheme.primaryContainer, Color.White, 0.4f)
        .copy(alpha = if (isDark) 0.08f else 0.19f)
    val fill = remember(tintedBase, contentColor, opacity, catchlight, refraction) {
        readableGlassFill(tintedBase, contentColor, opacity, catchlight, refraction)
    }
    val depth = when (elevation) {
        GlassElevation.Regular -> 2.dp
        GlassElevation.Floating -> 9.dp
        else -> 0.dp
    }
    val shadowTint = lerp(Color.Black, scheme.primary, 0.32f)
    val shadow = if (depth > 0.dp) {
        Modifier.shadow(
            elevation = depth,
            shape = shape,
            clip = false,
            ambientColor = shadowTint.copy(alpha = 0.5f),
            spotColor = shadowTint.copy(alpha = 0.68f)
        )
    } else Modifier

    return this
        .then(shadow)
        .clip(shape)
        .background(fill)
        .drawWithCache {
            val top = Brush.verticalGradient(
                listOf(catchlight, catchlight.copy(alpha = 0f)),
                endY = (size.height * 0.30f).coerceAtLeast(1f)
            )
            val bottom = Brush.verticalGradient(
                listOf(refraction.copy(alpha = 0f), refraction),
                startY = size.height * 0.77f,
                endY = size.height.coerceAtLeast(1f)
            )
            onDrawWithContent {
                drawRect(top)
                drawRect(bottom)
                drawContent()
            }
        }
        .glassRim(shape, active)
}

@Composable
private fun Modifier.glassRim(shape: Shape, active: Boolean): Modifier {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val light = Color.White.copy(alpha = if (isDark) 0.28f else 0.82f)
    val catchlight = if (active) lerp(light, colors.primary.copy(alpha = 0.85f), 0.55f) else light
    val middle = colors.outlineVariant.copy(alpha = 0.28f)
    val rim = remember(middle, isDark, catchlight) {
        Brush.linearGradient(
            0f to catchlight,
            0.54f to middle,
            1f to Color.White.copy(alpha = if (isDark) 0.12f else 0.48f)
        )
    }
    return border(width = 1.dp, brush = rim, shape = shape)
}

private fun readableGlassFill(
    base: Color,
    ink: Color,
    opacity: Float,
    sheen: Color,
    reflection: Color
): Color {
    val inkLuminance = ink.luminance() + 0.05f
    val lightInk = ink.luminance() > base.luminance()
    // Test the least favorable wallpaper pixel, including the two internal highlights.
    val wallpaper = if (lightInk) Color.White else Color.Black
    val solid = if (lightInk) Color.Black else Color.White
    fun legible(fill: Color): Boolean {
        val background = fill.compositeOver(wallpaper)
        val a = background.luminance() + 0.05f
        val b = sheen.compositeOver(background).luminance() + 0.05f
        val c = reflection.compositeOver(background).luminance() + 0.05f
        return if (lightInk) inkLuminance / maxOf(a, b, c) >= 4.5f
        else minOf(a, b, c) / inkLuminance >= 4.5f
    }
    var fill = base.copy(alpha = opacity)
    while (!legible(fill) && fill.alpha < 1f) {
        fill = base.copy(alpha = (fill.alpha + 0.06f).coerceAtMost(1f))
    }
    if (legible(fill)) return fill

    var low = 0f
    var high = 1f
    repeat(6) {
        val mix = (low + high) / 2f
        if (legible(lerp(fill, solid, mix))) high = mix else low = mix
    }
    return lerp(fill, solid, high)
}

@Composable
private fun glassContentColor(active: Boolean): Color =
    if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    elevation: GlassElevation = GlassElevation.Regular,
    tint: Color = Color.Unspecified,
    active: Boolean = false,
    contentColor: Color = glassContentColor(active),
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
    else Modifier
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(modifier.glassSurface(shape, elevation, tint, active, contentColor).then(interaction)) {
            content()
        }
    }
}

@Composable
fun LiquidGlassPill(
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    active: Boolean = false,
    selected: Boolean? = null,
    enabled: Boolean = true,
    contentColor: Color = if (enabled) glassContentColor(active || selected == true)
        else MaterialTheme.colorScheme.onSurfaceVariant,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val interaction = when {
        onClick == null -> Modifier
        selected == null -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        else -> Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }
    val touchTarget = if (onClick != null) {
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .then(interaction)
            .padding(vertical = 4.dp)
    } else Modifier
    val isActive = (active || selected == true) && enabled
    val fillTint = if (enabled) tint else MaterialTheme.colorScheme.surfaceContainerLow
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Box(modifier.then(touchTarget), propagateMinConstraints = true) {
                Row(
                    modifier = Modifier
                        .glassSurface(CircleShape, GlassElevation.Subtle, fillTint, isActive, contentColor)
                        .padding(contentPadding),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }
    }
}

@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = Color.Unspecified,
    shape: Shape = GlassIconShape,
    contentColor: Color = if (enabled) glassContentColor(active)
        else MaterialTheme.colorScheme.onSurfaceVariant,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.size(48.dp).clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(40.dp).glassSurface(
                shape, GlassElevation.Subtle, tint, active && enabled, contentColor
            ),
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
        }
    }
}

@Composable
internal fun LiquidGlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.liquidGlass(GlassMenuShape, GlassElevation.Sheet),
        shape = GlassMenuShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        content = content
    )
}
