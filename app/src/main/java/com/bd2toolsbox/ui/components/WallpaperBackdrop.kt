package com.bd2toolsbox.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 玻璃组件共用的背景层：默认极光色场，自定义壁纸仍保留主题遮罩。 */
@Composable
fun WallpaperBackdrop(uri: Uri?, scrim: Float) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        if (uri == null) {
            AuroraMesh()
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
            AuroraMesh()
        } else {
            Image(
                bitmap = wallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(colors.surfaceContainerLowest.copy(alpha = scrim.coerceIn(0f, 1f)))
            )
        }
    }
}

@Composable
private fun AuroraMesh() {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Box(
        Modifier.fillMaxSize().drawWithCache {
            val spread = maxOf(size.width, size.height * 0.68f).coerceAtLeast(1f)
            fun orb(tint: Color, x: Float, y: Float, radius: Float) = Brush.radialGradient(
                0f to tint,
                0.44f to tint.copy(alpha = tint.alpha * 0.54f),
                1f to tint.copy(alpha = 0f),
                center = Offset(size.width * x, size.height * y),
                radius = spread * radius
            )
            val aurora = listOf(
                orb(colors.primary.copy(alpha = if (dark) 0.28f else 0.20f), 0.04f, 0.09f, 0.74f),
                orb(colors.tertiary.copy(alpha = if (dark) 0.22f else 0.17f), 0.98f, 0.25f, 0.70f),
                orb(colors.secondaryContainer.copy(alpha = if (dark) 0.38f else 0.59f), 0.03f, 0.56f, 0.66f),
                orb(colors.primaryContainer.copy(alpha = if (dark) 0.42f else 0.61f), 0.59f, 0.98f, 0.78f)
            )
            onDrawBehind { aurora.forEach { drawRect(it) } }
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
