package com.bd2toolsbox.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class WallpaperVisuals(
    val blurDp: Float,
    val scrimAlpha: Float,
)

internal fun computeWallpaperVisuals(scrim: Float): WallpaperVisuals {
    val clamped = scrim.coerceIn(0f, 1f)
    return WallpaperVisuals(
        blurDp = clamped * 26f,
        scrimAlpha = clamped * 0.86f,
    )
}

/** 玻璃组件共用的背景层：默认液态棱镜色场，自定义壁纸仍保留主题遮罩。 */
@Composable
fun WallpaperBackdrop(uri: Uri?, scrim: Float) {
    val colors = MaterialTheme.colorScheme
    val visuals = computeWallpaperVisuals(scrim)
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(colors.background)
    ) {
        if (uri == null) {
            LiquidPrismMesh()
            return@Box
        }

        val context = LocalContext.current
        val config = LocalConfiguration.current
        val density = LocalDensity.current

        // 按屏幕像素宽解码，别把一张 4000×3000 的原图整个读进内存 ——
        // 它只是背景，超过屏幕的分辨率一个像素都用不上。
        val targetPx = remember(config.screenWidthDp, density) {
            with(density) { config.screenWidthDp.dp.toPx() }.toInt().coerceAtLeast(720)
        }

        var image by remember(uri, targetPx) { mutableStateOf<ImageBitmap?>(null) }

        LaunchedEffect(uri, targetPx) {
            image = withContext(Dispatchers.IO) { decodeScaled(context, uri, targetPx) }
        }

        val wallpaper = image
        if (wallpaper == null) {
            LiquidPrismMesh()
        } else {
            val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && visuals.blurDp > 0.25f) {
                Modifier.graphicsLayer {
                    val px = visuals.blurDp.dp.toPx()
                    renderEffect = if (px > 0.5f) {
                        android.graphics.RenderEffect
                            .createBlurEffect(px, px, android.graphics.Shader.TileMode.CLAMP)
                            .asComposeRenderEffect()
                    } else null
                }
            } else {
                Modifier
            }
            Image(
                bitmap = wallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().then(blurModifier)
            )
            if (visuals.scrimAlpha > 0.001f) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(colors.surfaceContainerLowest.copy(alpha = visuals.scrimAlpha))
                )
            }
        }
    }
}

@Composable
private fun LiquidPrismMesh() {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Box(
        Modifier.fillMaxSize().drawWithCache {
            val spread = maxOf(size.width, size.height * 0.72f).coerceAtLeast(1f)
            val azure = lerp(colors.primary, Color(0xFF12D6FF), 0.74f)
            val rose = lerp(colors.tertiary, Color(0xFFFF379B), 0.74f)
            fun bloom(tint: Color, x: Float, y: Float, radius: Float, alpha: Float) = Brush.radialGradient(
                0f to tint.copy(alpha = alpha),
                0.32f to tint.copy(alpha = alpha * 0.80f),
                0.68f to tint.copy(alpha = alpha * 0.26f),
                1f to tint.copy(alpha = 0f),
                center = Offset(size.width * x, size.height * y),
                radius = spread * radius
            )
            val blooms = listOf(
                bloom(colors.primary, 0.10f, 0.10f, 0.63f, if (dark) 0.62f else 0.44f),
                bloom(azure, 0.94f, 0.35f, 0.58f, if (dark) 0.58f else 0.42f),
                bloom(colors.tertiary, 0.05f, 0.65f, 0.61f, if (dark) 0.52f else 0.40f),
                bloom(rose, 0.85f, 0.94f, 0.66f, if (dark) 0.60f else 0.43f)
            )

            // A single diagonal gradient keeps both soft silk bands in one draw pass.
            val midpoint = Offset(size.width * 0.50f, size.height * 0.50f)
            val diagonal = Offset(spread * 0.68f, spread * 0.50f)
            val glint = if (dark) 0.24f else 0.19f
            val ribbons = Brush.linearGradient(
                0.12f to azure.copy(alpha = 0f),
                0.27f to azure.copy(alpha = glint * 0.48f),
                0.34f to lerp(azure, Color.White, 0.55f).copy(alpha = glint),
                0.39f to azure.copy(alpha = glint * 0.30f),
                0.49f to azure.copy(alpha = 0f),
                0.54f to rose.copy(alpha = 0f),
                0.63f to rose.copy(alpha = glint * 0.55f),
                0.68f to lerp(rose, Color.White, 0.55f).copy(alpha = glint),
                0.72f to rose.copy(alpha = glint * 0.36f),
                0.88f to rose.copy(alpha = 0f),
                start = midpoint - diagonal,
                end = midpoint + diagonal
            )
            onDrawBehind {
                blooms.forEach { drawRect(it) }
                drawRect(ribbons)
            }
        }
    )
}

private fun decodeScaled(context: Context, uri: Uri, targetPx: Int): ImageBitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx) sample *= 2

    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)?.asImageBitmap()
    }
} catch (e: Exception) {
    // 权限被回收、文件被删、格式不认 —— 都退回没有壁纸，不打扰用户
    Log.w("WallpaperBackdrop", "壁纸读取失败: $uri", e)
    null
} catch (e: OutOfMemoryError) {
    Log.w("WallpaperBackdrop", "壁纸太大，内存不足: $uri")
    null
}
