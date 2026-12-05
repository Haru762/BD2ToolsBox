package com.bd2toolsbox.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer

/**
 * 开源许可页（T38）。
 *
 * 用 AboutLibraries 的 Material3 `LibrariesContainer` 替换手写展示：数据来自
 * **构建期生成、随 APK 分发的 `res/raw/aboutlibraries.json`**（见 T37），所以
 * **离线可读**，无需网络；长列表自带滚动；配色与文字样式跟随当前 `MaterialTheme`
 * （明暗/主题切换自动生效）。
 *
 * 非 Maven 组件（Python/原生/JS）的定义与全文见
 * `config/aboutlibraries/libraries/`、`licenses/` 与 `THIRD-PARTY-NOTICES.md`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sheen = Brush.verticalGradient(
        0f to colors.surfaceBright.copy(alpha = 0.86f),
        0.22f to colors.surfaceContainerLow.copy(alpha = 0.88f),
        1f to colors.surface.copy(alpha = 0.94f),
    )
    val rim = Brush.linearGradient(
        0f to lerp(colors.surfaceBright, colors.primary, 0.26f),
        0.45f to colors.outlineVariant.copy(alpha = 0.52f),
        1f to colors.primary.copy(alpha = 0.28f),
    )
    fun Modifier.licenseGlass(shape: Shape) = clip(shape)
        .background(sheen)
        .border(1.dp, rim, shape)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(colors.surfaceContainer, colors.surface, colors.surfaceContainerLow),
                ),
            ),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("开源许可", modifier = Modifier.semantics { heading() }) },
                modifier = Modifier.licenseGlass(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LibrariesContainer(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .licenseGlass(RoundedCornerShape(24.dp))
        )
    }
}
