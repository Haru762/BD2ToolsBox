package com.bd2toolsbox.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 首次启动的使用引导 —— 把「装一个 mod」这件事从头到尾讲一遍。
 *
 * **为什么不做成高亮真实按钮的那种**：首次启动时列表是空的、右下角的操作按钮
 * （要选中 mod 才出现）压根不存在，没有东西可高亮。所以改成分步说明，
 * 并在最要紧的那一步（选 mod 文件夹）直接给一个能用的按钮，看完就能接着做。
 *
 * 顺序是按「卡住的先后」排的，不是按功能重要性：Shizuku 排在选文件夹前面，
 * 因为它没跑起来的话，后面每一步都能做、只有最后装入会失败 ——
 * 那时候用户已经等完一轮转换了，最挫败。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(
    onPickFolder: () -> Unit,
    onFinish: () -> Unit
) {
    val pages = remember { onboardingPages() }
    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val isLast = currentPage == pages.lastIndex
    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface
    ) {
        // 全屏浮层自己避让系统栏和横屏时侧边的刘海。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            lerp(colors.surfaceContainerLow, colors.primaryContainer, 0.16f),
                            colors.surfaceContainerLow
                        )
                    )
                )
                .safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .onboardingContentWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "使用引导",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurfaceVariant
                )
                TextButton(onClick = onFinish) { Text("跳过") }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { index ->
                OnboardingStepPage(page = pages[index], onPickFolder = onPickFolder)
            }

            Column(
                modifier = Modifier
                    .onboardingContentWidth()
                    .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OnboardingProgress(currentPage = currentPage, pageCount = pages.size)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) {
                        if (currentPage > 0) {
                            TextButton(onClick = {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                            }) {
                                Text("上一步", textAlign = TextAlign.Center)
                            }
                        }
                    }

                    Button(
                        onClick = {
                            if (isLast) onFinish()
                            else scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        },
                        modifier = Modifier
                            .weight(1.45f)
                            .heightIn(min = 48.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(
                            if (isLast) "开始使用" else "下一步",
                            modifier = Modifier.weight(1f, fill = false),
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            if (isLast) Icons.Default.Check else Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun Modifier.onboardingContentWidth() = widthIn(max = 560.dp).fillMaxWidth()

@Composable
private fun OnboardingProgress(currentPage: Int, pageCount: Int) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(pageCount) { index ->
            val active = index == currentPage
            val width by animateDpAsState(if (active) 22.dp else 6.dp, label = "page indicator")
            Box(
                modifier = Modifier
                    .size(width, 6.dp)
                    .background(
                        if (active) colors.primary else colors.outlineVariant,
                        CircleShape
                    )
            )
        }
        Text(
            "${currentPage + 1} / $pageCount",
            modifier = Modifier
                .padding(start = 4.dp)
                .clearAndSetSemantics {
                    contentDescription = "第 ${currentPage + 1} 页，共 $pageCount 页"
                },
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant
        )
    }
}

/**
 * 一页引导的内容。
 *
 * [bullets] 是要点，[note] 是那种「不说会踩坑」的补充。分开而不是都塞进正文，
 * 是因为要点要能一眼扫完 —— 混在一起用户就一句都不看了。
 */
private data class OnboardingPage(
    val icon: ImageVector,
    val title: String,
    val body: String,
    val bullets: List<String> = emptyList(),
    val note: String? = null,
    /** 这一页要不要给「现在就选文件夹」的按钮 */
    val withFolderAction: Boolean = false
)

private fun onboardingPages() = listOf(
    OnboardingPage(
        icon = Icons.Default.Extension,
        title = "把 mod 装进游戏",
        body = "这个工具会把 PC 版的 mod 转成安卓版读得懂的格式，再替换进游戏的本地缓存。",
        bullets = listOf(
            "全程在你自己的手机上完成，不上传任何东西",
            "改的只是本机缓存，随时能一键还原成官方原版"
        )
    ),
    OnboardingPage(
        icon = Icons.Default.Key,
        title = "第一步：让 Shizuku 跑起来",
        body = "安卓 11 起不许普通应用读写别的应用的数据目录，而 mod 正是要写进游戏目录，" +
                "所以必须借 Shizuku 提权。",
        bullets = listOf(
            "先装 Shizuku，按它自己的说明启动（免 root 用无线调试，有 root 直接点启动）",
            "回到本工具，第一次会弹授权框，点「允许」"
        ),
        note = "没有 Shizuku 也能转换，但装不进游戏 —— 会白等一轮转换，所以先弄好它。"
    ),
    OnboardingPage(
        icon = Icons.Default.FolderOpen,
        title = "第二步：告诉工具 mod 放在哪",
        body = "点左上角的文件夹图标 →「添加 mod 文件夹」，选装着 mod 的那个目录。",
        bullets = listOf(
            "子目录会自动往下找，不必一个个选",
            "可以添加多个目录，它们会合并成同一份列表",
            "同一个菜单里的「管理文件夹」能看到都记住了哪些、并单独移除"
        ),
        withFolderAction = true
    ),
    OnboardingPage(
        icon = Icons.Default.PlaylistAddCheck,
        title = "第三步：勾选，然后装入",
        body = "在列表里勾上想装的 mod，右下角会出现操作按钮。",
        bullets = listOf(
            "PC 版 mod → 点「转换所选」，转换完再装入",
            "已经转换好的产物 → 点「直接装入」，几秒就好",
            "同一个资源包里只能装一个 mod，勾多了会提示哪些会被覆盖"
        ),
        note = "转换要联网从官方 CDN 取原版资源当底板。游戏目录里已有的会直接复用，能省不少流量。"
    ),
    OnboardingPage(
        icon = Icons.Default.RestartAlt,
        title = "最后：重启游戏",
        body = "装完必须把游戏完全关掉再打开，切后台不算。",
        bullets = listOf(
            "想还原：设置 →「一键卸载全部 mod」",
            "开着「装入前自动备份」的话，卸载能直接拷回原版、不用重新下载"
        ),
        note = "这份引导之后可以在 设置 → 高级 →「重看使用引导」再打开。"
    )
)

@Composable
private fun OnboardingStepPage(page: OnboardingPage, onPickFolder: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 短卡居中，窄屏、横屏或大字体使内容超高时只滚动卡片区域。
        Column(
            modifier = Modifier
                .onboardingContentWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = colors.surface,
                contentColor = colors.onSurface,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .background(colors.primaryContainer, RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            page.icon,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            page.title,
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            page.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }

                    if (page.bullets.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            page.bullets.forEach { line ->
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(colors.secondaryContainer, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = colors.onSecondaryContainer,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        line,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }

                    if (page.withFolderAction) {
                        FilledTonalButton(
                            onClick = onPickFolder,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = CircleShape
                        ) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "现在就选一个文件夹",
                                modifier = Modifier.weight(1f, fill = false),
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    page.note?.let { note ->
                        OnboardingNote(note)
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingNote(note: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainerHigh, RoundedCornerShape(12.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            Icons.Default.Info,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Text(
            note,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
    }
}
