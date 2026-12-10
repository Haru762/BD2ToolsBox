package com.bd2toolsbox.feature.preview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.data.model.ModKind
import com.bd2toolsbox.data.repository.VariantThumbnailRepository

/**
 * 在 Compose 层按需异步加载多形态条目的包内预览图或主贴图缩略图。
 * 位于 `feature/preview` 层以遵守 `ui -> feature -> data` 架构分层约束。
 */
@Composable
fun rememberVariantThumbnail(mod: ModInfo?, enabled: Boolean = true): ImageBitmap? {
    if (!enabled || mod == null || mod.kind != ModKind.PC_SOURCE) return null
    val context = LocalContext.current
    val cacheKey = remember(mod.uri, mod.sourceSignature, mod.variantPreviewEntry) {
        VariantThumbnailRepository.cacheKeyFor(mod)
    }
    var bitmap by remember(cacheKey) {
        mutableStateOf(VariantThumbnailRepository.peekMemory(mod)?.asImageBitmap())
    }
    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            bitmap = VariantThumbnailRepository.loadThumbnail(context, mod)?.asImageBitmap()
        }
    }
    return bitmap
}
