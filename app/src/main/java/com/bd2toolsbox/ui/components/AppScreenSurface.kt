package com.bd2toolsbox.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape

/** 全屏阅读面使用更厚的玻璃，减少图案对正文的干扰。 */
@Composable
fun AppScreenSurface(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.background,
    content: @Composable () -> Unit
) {
    LiquidGlassCard(
        modifier = modifier.fillMaxSize(),
        shape = RectangleShape,
        elevation = GlassElevation.Sheet,
        tint = color,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        content()
    }
}
