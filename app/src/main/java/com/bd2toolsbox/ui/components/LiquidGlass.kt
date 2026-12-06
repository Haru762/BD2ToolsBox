package com.bd2toolsbox.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.IBinder
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.round

enum class GlassElevation { Subtle, Regular, Floating, Sheet }

@Stable
class ModalBlurState {
    private var activeCount by mutableIntStateOf(0)

    val isBlurred: Boolean get() = activeCount > 0

    fun acquire() {
        activeCount++
    }

    fun release() {
        if (activeCount > 0) activeCount--
    }
}

val LocalModalBlurState = staticCompositionLocalOf<ModalBlurState?> { null }

@Composable
fun RegisterModalBlur(active: Boolean = true) {
    val state = LocalModalBlurState.current
    DisposableEffect(state, active) {
        if (active) state?.acquire()
        onDispose { if (active) state?.release() }
    }
}

val LocalBlurredWallpaperLayer = compositionLocalOf<GraphicsLayer?> { null }
val LocalBlurredSceneLayer = compositionLocalOf<GraphicsLayer?> { null }
val LocalGlassRootOrigin = compositionLocalOf { Offset.Zero }
val LocalGlassChromePadding = compositionLocalOf { PaddingValues(0.dp) }

private val GlassCardShape = RoundedCornerShape(22.dp)
private val GlassIconShape = RoundedCornerShape(13.dp)
private val GlassMenuShape = RoundedCornerShape(18.dp)
private val LocalWallpaperPlacement = staticCompositionLocalOf<GlassPlacement?> { null }
private val LocalScenePlacement = staticCompositionLocalOf<GlassPlacement?> { null }

private data class GlassPosition(val origin: Offset, val windowToken: IBinder?)

private class GlassPlacement(private val view: View) {
    private var coordinates: LayoutCoordinates? = null
    var position by mutableStateOf<GlassPosition?>(null)
        private set

    fun place(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        update()
    }

    fun update() {
        val placed = coordinates ?: return
        if (!placed.isAttached) return
        val origin = placed.positionInWindow()
        if (origin != Offset.Unspecified) position = GlassPosition(origin, view.windowToken)
    }
}

@Composable
private fun rememberGlassPlacement(): GlassPlacement {
    val view = LocalView.current
    return remember(view) { GlassPlacement(view) }
}

private fun Modifier.trackGlassPlacement(placement: GlassPlacement): Modifier =
    onPlaced(placement::place).onGloballyPositioned { placement.update() }

private class BackdropCapture(val raw: GraphicsLayer, val blurred: GraphicsLayer)

@RequiresApi(Build.VERSION_CODES.S)
private fun backdropEffect(radiusPx: Float, saturation: Float): RenderEffect {
    val matrix = ColorMatrix().apply { setSaturation(saturation) }
    return AndroidRenderEffect.createChainEffect(
        AndroidRenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP),
        AndroidRenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
    ).asComposeRenderEffect()
}

@Composable
private fun rememberBackdropCapture(radius: Dp, saturation: Float): BackdropCapture? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null

    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    val effect = remember(radiusPx, saturation) { backdropEffect(radiusPx, saturation) }
    val raw = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    SideEffect { blurred.renderEffect = effect }
    return remember(raw, blurred) { BackdropCapture(raw, blurred) }
}

private fun Modifier.captureBackdrop(
    capture: BackdropCapture?,
    behind: DrawScope.() -> Unit = {}
): Modifier {
    if (capture == null) return this
    return drawWithContent {
        if (size.width <= 1f || size.height <= 1f || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            drawContent()
            return@drawWithContent
        }
        // Reuse the same display list for the filtered copy and the visible content.
        capture.raw.record { this@drawWithContent.drawContent() }
        capture.blurred.record {
            behind()
            drawLayer(capture.raw)
        }
        drawLayer(capture.raw)
    }
}

@Composable
fun GlassBackdropHost(
    modifier: Modifier = Modifier,
    wallpaper: @Composable () -> Unit,
    scene: @Composable () -> Unit,
    overlays: @Composable BoxScope.() -> Unit
) {
    val wallpaperCapture = rememberBackdropCapture(20.dp, 1.38f)
    val sceneCapture = rememberBackdropCapture(28.dp, 1.60f)
    val placement = rememberGlassPlacement()

    Box(modifier.trackGlassPlacement(placement)) {
        Box(Modifier.matchParentSize().captureBackdrop(wallpaperCapture)) {
            wallpaper()
        }
        CompositionLocalProvider(
            LocalBlurredWallpaperLayer provides wallpaperCapture?.blurred,
            LocalWallpaperPlacement provides placement,
            LocalGlassRootOrigin provides (placement.position?.origin ?: Offset.Zero)
        ) {
            CompositionLocalProvider(
                LocalBlurredSceneLayer provides null,
                LocalScenePlacement provides null
            ) {
                Box(
                    Modifier.fillMaxSize().captureBackdrop(sceneCapture) {
                        val rawWallpaper = wallpaperCapture?.raw
                        if (rawWallpaper != null && rawWallpaper.isRecorded()) {
                            drawLayer(rawWallpaper)
                        }
                    }
                ) {
                    scene()
                }
            }
            CompositionLocalProvider(
                LocalBlurredSceneLayer provides sceneCapture?.blurred,
                LocalScenePlacement provides placement
            ) {
                overlays()
            }
        }
    }
}

@Composable
fun GlassSubSceneHost(
    modifier: Modifier = Modifier,
    fillHeight: Boolean = true,
    content: @Composable () -> Unit,
    floatingHeader: @Composable BoxScope.() -> Unit
) {
    val sceneCapture = rememberBackdropCapture(26.dp, 1.55f)
    val wallpaper = LocalBlurredWallpaperLayer.current
    val wallpaperPlacement = LocalWallpaperPlacement.current
    val rootOrigin = LocalGlassRootOrigin.current
    val placement = rememberGlassPlacement()
    val backdropColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 1f)
    val contentSize = if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()

    Box(modifier.trackGlassPlacement(placement)) {
        CompositionLocalProvider(
            LocalBlurredSceneLayer provides null,
            LocalScenePlacement provides null
        ) {
            Box(
                contentSize.captureBackdrop(sceneCapture) {
                    if (!drawBackdrop(wallpaper, wallpaperPlacement, rootOrigin, placement.position)) {
                        // In a separate window the filtered copy still needs to hide the sharp pixels below it.
                        drawRect(backdropColor)
                    }
                }
            ) {
                content()
            }
        }
        CompositionLocalProvider(
            LocalBlurredSceneLayer provides sceneCapture?.blurred,
            LocalScenePlacement provides placement,
            LocalGlassRootOrigin provides (placement.position?.origin ?: rootOrigin)
        ) {
            floatingHeader()
        }
    }
}

private fun GraphicsLayer.isRecorded(): Boolean = size.width > 1 && size.height > 1

private fun DrawScope.drawBackdrop(
    layer: GraphicsLayer?,
    sourcePlacement: GlassPlacement?,
    rootOrigin: Offset,
    targetPosition: GlassPosition?
): Boolean {
    if (layer == null || !layer.isRecorded() || targetPosition == null ||
        !drawContext.canvas.nativeCanvas.isHardwareAccelerated
    ) return false

    val sourceOrigin = if (sourcePlacement == null) {
        rootOrigin
    } else {
        val sourcePosition = sourcePlacement.position ?: return false
        if (sourcePosition.windowToken != targetPosition.windowToken) return false
        sourcePosition.origin
    }
    if (sourceOrigin == Offset.Unspecified) return false
    val delta = sourceOrigin - targetPosition.origin
    if (!delta.x.isFinite() || !delta.y.isFinite() ||
        delta.x >= size.width || delta.y >= size.height ||
        delta.x + layer.size.width <= 0f || delta.y + layer.size.height <= 0f
    ) return false

    translate(delta.x, delta.y) { drawLayer(layer) }
    return true
}

@Composable
fun Modifier.liquidGlass(
    shape: Shape = GlassCardShape,
    elevation: GlassElevation = GlassElevation.Regular,
    tint: Color = Color.Unspecified,
    active: Boolean = false
): Modifier = glassSurface(shape, elevation, tint, active)

@Composable
fun Modifier.bouncyPress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.95f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 620f),
        label = "bouncyPress"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun Modifier.glassSurface(
    shape: Shape,
    elevation: GlassElevation,
    tint: Color,
    active: Boolean,
    sampleBackdrop: Boolean = true,
    tintInactive: Boolean = false
): Modifier {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val selection by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "glassSelection"
    )
    if (elevation == GlassElevation.Subtle) {
        val accent = scheme.primary.withTint(tint)
        val neutralFill = scheme.onSurface.copy(alpha = if (isDark) 0.08f else 0.06f)
        val fill = if (tintInactive && tint != Color.Unspecified) {
            tint.copy(alpha = tint.alpha * 0.62f).compositeOver(neutralFill)
        } else neutralFill
        val activeFill = accent.copy(alpha = if (isDark) 0.28f else 0.18f)
        val rim = Color.White.copy(alpha = if (isDark) 0.14f else 0.50f)
        val activeRim = accent.copy(alpha = if (isDark) 0.62f else 0.48f)
        return drawWithCache {
            val path = shape.createOutline(size, layoutDirection, this).toPath()
            val idleStroke = Stroke(1.5.dp.toPx())
            val activeStroke = Stroke(2.dp.toPx())
            val glow = Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (isDark) 0.14f else 0.32f),
                0.55f to accent.copy(alpha = if (isDark) 0.10f else 0.07f),
                1f to accent.copy(alpha = 0f)
            )
            onDrawWithContent {
                val progress = selection
                val stroke = when (progress) {
                    0f -> idleStroke
                    1f -> activeStroke
                    else -> Stroke(idleStroke.width + (activeStroke.width - idleStroke.width) * progress)
                }
                clipPath(path) {
                    drawRect(blendSelection(fill, activeFill, progress))
                    if (progress > 0f) drawRect(glow, alpha = progress)
                    this@onDrawWithContent.drawContent()
                    drawPath(path, blendSelection(rim, activeRim, progress), style = stroke)
                }
            }
        }
    }

    val useBackdrop = sampleBackdrop && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val wallpaper = if (useBackdrop) LocalBlurredWallpaperLayer.current else null
    val scene = if (useBackdrop && elevation != GlassElevation.Regular) {
        LocalBlurredSceneLayer.current
    } else null
    val hasBackdrop = wallpaper != null || scene != null
    val placement = if (hasBackdrop) rememberGlassPlacement() else null
    val wallpaperPlacement = if (wallpaper != null) LocalWallpaperPlacement.current else null
    val scenePlacement = if (scene != null) LocalScenePlacement.current else null
    val needsRootOrigin =
        (wallpaper != null && wallpaperPlacement == null) || (scene != null && scenePlacement == null)
    val rootOrigin = if (needsRootOrigin) LocalGlassRootOrigin.current else Offset.Zero

    val base = when (elevation) {
        GlassElevation.Floating -> if (isDark) scheme.surfaceContainerLowest
        else lerp(Color.White, scheme.surface, 0.12f)
        GlassElevation.Sheet -> if (isDark) scheme.surfaceContainer else Color.White
        else -> if (isDark) scheme.surfaceContainerLow else lerp(Color.White, scheme.surface, 0.15f)
    }
    val opacity = when (elevation) {
        GlassElevation.Floating -> 0.34f
        GlassElevation.Sheet -> if (isDark) 0.62f else 0.66f
        else -> if (isDark) 0.44f else 0.46f
    }
    val fill = base.withTint(tint).copy(alpha = opacity)
    val activeFill = if (elevation == GlassElevation.Regular) {
        lerp(base, scheme.primaryContainer, 0.28f).withTint(tint).copy(alpha = 0.48f)
    } else fill
    val fallback = fill.copy(alpha = 0.82f)
    val activeFallback = activeFill.copy(alpha = 0.82f)
    val shadowTint = lerp(Color.Black, scheme.primary, 0.16f)
    val highlight = Color.White.copy(alpha = if (isDark) 0.42f else 0.88f)
    val activeHighlight = lerp(highlight, scheme.primary.copy(alpha = highlight.alpha), 0.18f)
    val positionTracking = if (placement != null) Modifier.trackGlassPlacement(placement) else Modifier

    return this.then(positionTracking).drawWithCache {
        val path = shape.createOutline(size, layoutDirection, this).toPath()
        val rimEnd = lerp(Color.White, scheme.primary, 0.40f)
            .copy(alpha = if (isDark) 0.26f else 0.55f)
        fun rimBrush(glint: Color) = Brush.linearGradient(
            0f to glint,
            0.48f to Color.White.copy(alpha = if (isDark) 0.07f else 0.22f),
            1f to rimEnd
        )
        val rim = rimBrush(highlight)
        val activeRim = rimBrush(activeHighlight)
        // The interior clip keeps exactly half of the centered stroke.
        val rimStroke = Stroke(2.dp.toPx())
        val shadowScale = if (elevation == GlassElevation.Regular) 0.32f else 1f
        val shadowDrop = 3.dp.toPx() * shadowScale
        val shadowRings = if (elevation == GlassElevation.Sheet) emptyList() else listOf(
            28.dp to 0.02f,
            19.dp to 0.028f,
            12.dp to 0.04f,
            6.dp to 0.055f
        ).map { (width, alpha) ->
            Stroke(width.toPx() * shadowScale, join = StrokeJoin.Round) to
                shadowTint.copy(alpha = if (isDark) alpha * 1.5f else alpha)
        }
        onDrawWithContent {
            if (shadowRings.isNotEmpty()) {
                clipPath(path, ClipOp.Difference) {
                    translate(top = shadowDrop) {
                        for ((stroke, color) in shadowRings) drawPath(path, color, style = stroke)
                    }
                }
            }
            clipPath(path) {
                val progress = selection
                val targetPosition = placement?.position
                val sampled = drawBackdrop(scene, scenePlacement, rootOrigin, targetPosition) ||
                    drawBackdrop(wallpaper, wallpaperPlacement, rootOrigin, targetPosition)
                drawRect(
                    if (sampled) blendSelection(fill, activeFill, progress)
                    else blendSelection(fallback, activeFallback, progress)
                )
                this@onDrawWithContent.drawContent()
                val currentRim = when (progress) {
                    0f -> rim
                    1f -> activeRim
                    else -> rimBrush(lerp(highlight, activeHighlight, progress))
                }
                drawPath(path, currentRim, style = rimStroke)
            }
        }
    }
}

private fun blendSelection(idle: Color, active: Color, progress: Float): Color = when {
    progress == 0f || idle == active -> idle
    progress == 1f -> active
    else -> lerp(idle, active, progress)
}

private fun Outline.toPath(): Path = when (this) {
    is Outline.Rectangle -> Path().apply { addRect(rect) }
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
    is Outline.Generic -> path
}

private fun Color.withTint(tint: Color): Color =
    if (tint == Color.Unspecified) this else lerp(this, tint.copy(alpha = 1f), tint.alpha)

@Composable
private fun glassContentColor(
    active: Boolean,
    elevation: GlassElevation = GlassElevation.Regular
): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        !active -> colors.onSurface
        elevation == GlassElevation.Subtle && colors.background.luminance() >= 0.5f -> colors.primary
        else -> colors.onPrimaryContainer
    }
}

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    elevation: GlassElevation = GlassElevation.Regular,
    tint: Color = Color.Unspecified,
    active: Boolean = false,
    contentColor: Color = glassContentColor(active, elevation),
    onClick: (() -> Unit)? = null,
    pressedScale: Float = 0.975f,
    content: @Composable BoxScope.() -> Unit
) {
    val interactionSource = if (onClick != null) remember { MutableInteractionSource() } else null
    val interaction = if (onClick != null && interactionSource != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onClick
        ).bouncyPress(interactionSource, pressedScale = pressedScale)
    } else Modifier
    // Keep the click bounds fixed and the ripple clipped by the moving glass.
    val ripple = if (interactionSource != null) {
        Modifier.indication(interactionSource, LocalIndication.current)
    } else Modifier
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(modifier.then(interaction).glassSurface(shape, elevation, tint, active).then(ripple)) {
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
    contentColor: Color = if (enabled) glassContentColor(active || selected == true, GlassElevation.Subtle)
        else MaterialTheme.colorScheme.onSurfaceVariant,
    contentPadding: PaddingValues? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = if (onClick != null) remember { MutableInteractionSource() } else null
    val touchTarget = if (onClick != null && interactionSource != null) {
        val indication = LocalIndication.current
        val interaction = if (selected == null) {
            Modifier.clickable(
                interactionSource = interactionSource,
                indication = indication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
        } else {
            Modifier.selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = indication,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            )
        }
        Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clip(CircleShape)
            .then(interaction)
            .padding(vertical = 5.dp)
    } else Modifier
    val pillPadding = contentPadding ?: if (onClick == null) {
        PaddingValues(horizontal = 7.dp, vertical = 2.dp)
    } else {
        PaddingValues(horizontal = 11.dp, vertical = 5.dp)
    }
    val isActive = (active || selected == true) && enabled
    val press = if (interactionSource != null) {
        Modifier.bouncyPress(interactionSource, enabled, pressedScale = 0.93f)
    } else Modifier
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Box(modifier.then(touchTarget), propagateMinConstraints = true) {
                Row(
                    modifier = press.glassSurface(CircleShape, GlassElevation.Subtle, tint, isActive)
                        .padding(pillPadding),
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
    contentColor: Color = if (enabled) glassContentColor(active, GlassElevation.Subtle)
        else MaterialTheme.colorScheme.onSurfaceVariant,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier.size(48.dp).clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(40.dp)
                .bouncyPress(interactionSource, enabled, pressedScale = 0.90f)
                .glassSurface(shape, GlassElevation.Subtle, tint, active && enabled, tintInactive = enabled),
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
        }
    }
}

@Composable
fun <T> LiquidSegmentedSwitch(
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    elevation: GlassElevation = GlassElevation.Floating,
    height: Dp = 40.dp,
    itemContent: @Composable RowScope.(item: T, isSelected: Boolean) -> Unit
) {
    if (items.isEmpty()) return

    val selectedIndex = items.indexOf(selected)
    val slide = animateFloatAsState(
        targetValue = selectedIndex.coerceAtLeast(0).toFloat(),
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 500f),
        label = "segmentSlide"
    )
    val colors = MaterialTheme.colorScheme
    val indication = LocalIndication.current
    Box(
        modifier = modifier.fillMaxWidth().widthIn(min = 48.dp * items.size + 6.dp).height(height)
            .glassSurface(CircleShape, elevation, Color.Unspecified, active = false)
            .padding(horizontal = 3.dp),
        propagateMinConstraints = true
    ) {
        if (selectedIndex >= 0) ActiveGlassThumb(items.size, slide)
        Row(Modifier.fillMaxSize().selectableGroup()) {
            items.forEachIndexed { index, item ->
                val isSelected = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                val contentColor by animateColorAsState(
                    targetValue = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    animationSpec = tween(durationMillis = 180),
                    label = "segmentContent"
                )
                Row(
                    modifier = Modifier.weight(1f).fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            interactionSource = interactionSource,
                            indication = indication,
                            role = Role.Tab,
                            onClick = { onSelect(item) }
                        )
                        .bouncyPress(interactionSource),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompositionLocalProvider(LocalContentColor provides contentColor) {
                        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                            itemContent(item, isSelected)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.ActiveGlassThumb(itemCount: Int, slide: State<Float>) {
    val fromLeft = LocalLayoutDirection.current == LayoutDirection.Ltr
    val fraction = 1f / itemCount
    Box(
        Modifier.matchParentSize().graphicsLayer {
            val position = slide.value
            val stretch = 2f * abs(position - round(position))
            // The full-width layer translates by one measured slot and scales around its first slot.
            transformOrigin = TransformOrigin(if (fromLeft) fraction / 2f else 1f - fraction / 2f, 0.5f)
            translationX = size.width * fraction * position * if (fromLeft) 1f else -1f
            scaleX = 1f + 0.04f * stretch
            scaleY = 1f - 0.07f * stretch
        }
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(fraction).fillMaxHeight()
                .padding(vertical = 3.dp)
                .glassSurface(CircleShape, GlassElevation.Subtle, Color.Unspecified, active = true)
        )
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
        // A Popup owns a separate window and must not sample the Activity's display lists.
        modifier = Modifier.glassSurface(
            GlassMenuShape, GlassElevation.Sheet, Color.Unspecified, active = false, sampleBackdrop = false
        ),
        shape = GlassMenuShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = content
    )
}
