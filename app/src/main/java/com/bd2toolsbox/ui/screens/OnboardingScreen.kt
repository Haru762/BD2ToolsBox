package com.bd2toolsbox.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.ui.components.ShizukuQuickGuideCard
import com.bd2toolsbox.ui.components.ShizukuWizardSheet
import com.bd2toolsbox.ui.components.rememberShizukuStepState
import com.bd2toolsbox.ui.dialogs.GlassPrimaryButton
import com.bd2toolsbox.ui.dialogs.GlassSecondaryButton
import com.bd2toolsbox.ui.i18n.LocalEffectiveLanguage
import com.bd2toolsbox.ui.i18n.isEnUi
import com.bd2toolsbox.ui.i18n.tr
import kotlinx.coroutines.launch

/**
 * 首次启动的使用引导 —— 把「装一个 mod」这件事从头到尾讲一遍。
 *
 * 首次启动时列表是空的，所以用分步说明，并允许用户在介绍目录时直接选一个文件夹。
 *
 * 顺序是按「卡住的先后」排的，不是按功能重要性：Shizuku 排在选文件夹前面，
 * 因为它没跑起来的话，后面每一步都能做、只有最后装入会失败 ——
 * 那时候用户已经等完一轮转换了，最挫败。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingScreen(
    onPickFolder: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onFinish: () -> Unit
) {
    val lang = LocalEffectiveLanguage.current
    val pages = remember(lang) { onboardingPages(isEn = lang == com.bd2toolsbox.core.i18n.EffectiveLanguage.EN) }
    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val isLast = currentPage == pages.lastIndex
    val colors = MaterialTheme.colorScheme
    val navigationColors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface
    ) {
        // 全屏浮层自己避让系统栏和横屏时侧边的刘海。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .onboardingAurora()
                .safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .onboardingContentWidth()
                    .padding(start = 22.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(colors.primary, CircleShape)
                )
                Text(
                    tr("使用引导", "Getting Started"),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = onFinish, colors = navigationColors) { Text(tr("跳过", "Skip")) }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { index ->
                OnboardingStepPage(
                    page = pages[index],
                    index = index,
                    onPickFolder = onPickFolder,
                    onRecheckShizuku = onRecheckShizuku
                )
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
                            TextButton(
                                onClick = {
                                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                                },
                                colors = navigationColors
                            ) {
                                Text(tr("上一步", "Back"), textAlign = TextAlign.Center)
                            }
                        }
                    }

                    GlassPrimaryButton(
                        onClick = {
                            if (isLast) onFinish()
                            else scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        },
                        modifier = Modifier.weight(1.45f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Text(
                            if (isLast) tr("开始使用", "Get Started") else tr("下一步", "Next"),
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
            val width by animateDpAsState(
                targetValue = if (active) 26.dp else 8.dp,
                animationSpec = spring(stiffness = 300f),
                label = "page indicator width"
            )
            val amount by animateFloatAsState(
                targetValue = if (active) 1f else 0f,
                label = "page indicator tint"
            )
            val fill = lerp(colors.outlineVariant, colors.primary, amount)
            Box(
                modifier = Modifier
                    .size(width, 8.dp)
                    .background(
                        Brush.verticalGradient(listOf(lerp(fill, colors.surfaceBright, 0.38f), fill)),
                        CircleShape
                    )
                    .border(1.dp, fill.copy(alpha = 0.62f), CircleShape)
            )
        }
        val pageDesc = tr("第 ${currentPage + 1} 页，共 $pageCount 页", "Page ${currentPage + 1} of $pageCount")
        Text(
            "${currentPage + 1} / $pageCount",
            modifier = Modifier
                .padding(start = 4.dp)
                .clearAndSetSemantics {
                    contentDescription = pageDesc
                },
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurface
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
    val withFolderAction: Boolean = false,
    val withShizukuGuide: Boolean = false
)

private fun onboardingPages(isEn: Boolean = false) = if (isEn) listOf(
    OnboardingPage(
        icon = Icons.Default.Extension,
        title = "Install Mods on Android",
        body = "Converts PC Brown Dust 2 mods into Android-compatible Unity bundles and applies them to local game cache.",
        bullets = listOf(
            "Runs 100% offline on your device — nothing is uploaded",
            "Only touches local asset cache; restore official bundles anytime"
        )
    ),
    OnboardingPage(
        icon = Icons.Default.Key,
        title = "Start Shizuku First",
        body = "Follow the highlighted step below. Progress updates automatically when you return.",
        withShizukuGuide = true,
        note = "You can convert mods without Shizuku, but Shizuku is required to write into the game folder."
    ),
    OnboardingPage(
        icon = Icons.Default.FolderOpen,
        title = "Add Mod Folders",
        body = "Use the folder button at the top-left of the home screen to authorize where your mods are stored.",
        bullets = listOf(
            "Subfolders and archives are scanned recursively",
            "Multiple folders are merged into one unified library",
            "Manage or remove authorized folders anytime from the same menu"
        ),
        withFolderAction = true
    ),
    OnboardingPage(
        icon = Icons.Default.PlaylistAddCheck,
        title = "Pick a Costume & Install",
        body = "Open any character card, select a costume or variant, and tap Install.",
        bullets = listOf(
            "PC source mods convert automatically; pre-converted bundles install directly",
            "Select multiple costumes in a character sheet to batch-install together"
        ),
        note = "Existing local game bundles are reused first; missing baselines are fetched from CDN."
    ),
    OnboardingPage(
        icon = Icons.Default.RestartAlt,
        title = "Restart the Game",
        body = "Force-close and relaunch Brown Dust 2 after installing — switching back from background will not reload assets.",
        bullets = listOf(
            "Uninstall a single costume from its card, or restore all pristine assets in Settings",
            "Keep Auto-Backup enabled for instant offline uninstallation"
        ),
        note = "You can replay this guide anytime under Settings → Advanced."
    )
) else listOf(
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
        title = "先启动 Shizuku",
        body = "跟着下方亮起的步骤操作。返回这里后，进度会自动更新。",
        withShizukuGuide = true,
        note = "没有 Shizuku 也能转换，但不能把 mod 装进游戏。"
    ),
    OnboardingPage(
        icon = Icons.Default.FolderOpen,
        title = "添加 mod 文件夹",
        body = "从首页左上角的文件夹按钮添加目录，选择存放 mod 的文件夹。",
        bullets = listOf(
            "子目录会一起扫描，不用一个个添加",
            "可以添加多个目录，找到的 mod 会显示在同一份列表里",
            "想查看或移除已添加的目录，也从左上角的文件夹按钮进入"
        ),
        withFolderAction = true
    ),
    OnboardingPage(
        icon = Icons.Default.PlaylistAddCheck,
        title = "选好皮肤，一键装入",
        body = "在首页打开一个角色，找到喜欢的皮肤，点旁边的「装入」就好。",
        bullets = listOf(
            "需要转换的 PC 版 mod 会自动转换；已经转换好的不用再转",
            "想一次装入几套，可以在角色面板里勾选后一起装入"
        ),
        note = "转换时会优先使用游戏里已有的原版资源；缺少的资源才需要联网下载。"
    ),
    OnboardingPage(
        icon = Icons.Default.RestartAlt,
        title = "重启游戏，看看效果",
        body = "装入后把游戏完全关掉再打开，只切到后台不会刷新皮肤。",
        bullets = listOf(
            "只卸载一套皮肤，在角色面板里点「卸载」；想全部还原，在设置里选「一键还原全部原版」",
            "开启「装入前自动备份」后，卸载时有备份就不用重新下载原版资源"
        ),
        note = "以后也可以在设置的「高级」里重看这份引导。"
    )
)

@Composable
private fun OnboardingStepPage(
    page: OnboardingPage,
    index: Int,
    onPickFolder: () -> Unit,
    onRecheckShizuku: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val accent = when (index % 3) {
        1 -> colors.secondary
        2 -> colors.tertiary
        else -> colors.primary
    }
    val cardShape = RoundedCornerShape(28.dp)
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 短卡居中，窄屏、横屏或大字体使内容超高时只滚动卡片区域。
        Column(
            modifier = Modifier
                .onboardingContentWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onboardingCrystalPane(cardShape, accent, dark)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    OnboardingStepHeader(page.icon, index, accent)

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
                        OnboardingBulletList(page.bullets, accent)
                    }

                    if (page.withShizukuGuide) {
                        val stepState by rememberShizukuStepState()
                        var showWizard by rememberSaveable { mutableStateOf(false) }
                        ShizukuQuickGuideCard(
                            state = stepState,
                            onRecheck = onRecheckShizuku,
                            onOpenFullWizard = { showWizard = true }
                        )
                        if (showWizard) ShizukuWizardSheet(onDismiss = { showWizard = false })
                    }

                    if (page.withFolderAction) {
                        GlassSecondaryButton(
                            onClick = onPickFolder,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                tr("现在就选一个文件夹", "Select a Folder Now"),
                                modifier = Modifier.weight(1f, fill = false),
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    page.note?.let { OnboardingNote(it, accent) }
                }
            }
        }
    }
}

@Composable
private fun OnboardingStepHeader(icon: ImageVector, index: Int, accent: Color) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .onboardingCrystalPane(shape, accent, dark),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = lerp(colors.onSurface, accent, 0.7f)
            )
        }
        Text(
            (index + 1).toString().padStart(2, '0'),
            modifier = Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.headlineMedium,
            color = lerp(colors.onSurfaceVariant, accent, 0.45f),
            fontWeight = FontWeight.Light
        )
    }
}

@Composable
private fun OnboardingBulletList(bullets: List<String>, accent: Color) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        bullets.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .background(accent.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = lerp(colors.onSurface, accent, 0.65f),
                        modifier = Modifier.size(14.dp)
                    )
                }
                Text(line, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun OnboardingNote(note: String, accent: Color) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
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

private fun Modifier.onboardingCrystalPane(
    shape: RoundedCornerShape,
    accent: Color,
    dark: Boolean
): Modifier {
    val tint = lerp(if (dark) Color(0xFF122137) else Color(0xFFC2D7EF), accent, 0.08f)
    // Keep the bright reflection on the bevel, not across the face of the pane.
    val bevel = Brush.linearGradient(
        0f to Color(0xFFF2FCFF).copy(alpha = 0.96f),
        0.24f to Color(0xFFCDF3FF).copy(alpha = 0.64f),
        0.48f to accent.copy(alpha = 0.22f),
        0.76f to Color(0xFF243963).copy(alpha = if (dark) 0.60f else 0.32f),
        1f to Color(0xFFF3BBEF).copy(alpha = if (dark) 0.72f else 0.82f)
    )
    return clip(shape)
        .background(tint.copy(alpha = 0.44f))
        .border(width = 1.dp, brush = bevel, shape = shape)
}

@Composable
private fun Modifier.onboardingAurora(): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return drawWithCache {
        val reach = ((size.width + size.height) * 0.5f).coerceAtLeast(1f)
        val wash = Brush.verticalGradient(
            0f to lerp(colors.surfaceContainerLow, if (dark) Color(0xFF061221) else Color(0xFFF2F8FF), 0.72f),
            0.53f to lerp(colors.surface, if (dark) Color(0xFF10182F) else Color(0xFFE9F4FF), 0.72f),
            1f to lerp(colors.surfaceContainerHigh, if (dark) Color(0xFF100E24) else Color(0xFFEBE9FA), 0.72f)
        )
        val blooms = listOf(
            onboardingBloom(
                if (dark) Color(0xFFF59B63) else Color(0xFFFFBA83),
                if (dark) 0.28f else 0.51f,
                Offset(size.width * 0.06f, size.height * 0.06f),
                reach * 0.44f
            ),
            onboardingBloom(
                if (dark) Color(0xFF3D65FF) else Color(0xFF519FFF),
                if (dark) 0.82f else 0.80f,
                Offset(size.width * 0.91f, size.height * 0.19f),
                reach * 0.76f
            ),
            onboardingBloom(
                if (dark) Color(0xFF18D3BC) else Color(0xFF39D8CD),
                if (dark) 0.52f else 0.68f,
                Offset(size.width * 0.02f, size.height * 0.59f),
                reach * 0.72f
            ),
            onboardingBloom(
                if (dark) Color(0xFFE45EC6) else Color(0xFFED80DD),
                if (dark) 0.64f else 0.72f,
                Offset(size.width * 0.88f, size.height * 0.92f),
                reach * 0.72f
            )
        )
        onDrawBehind {
            drawRect(wash)
            blooms.forEach { drawRect(it) }
        }
    }
}

private fun onboardingBloom(color: Color, strength: Float, center: Offset, radius: Float): Brush =
    Brush.radialGradient(
        0f to color.copy(alpha = strength),
        0.35f to color.copy(alpha = strength * 0.59f),
        0.72f to color.copy(alpha = strength * 0.13f),
        1f to color.copy(alpha = 0f),
        center = center,
        radius = radius
    )
