package com.bd2toolsbox.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * 可选的界面配色。
 *
 * 为什么是手写的几套、而不是「给个取色盘、从任意 seed 算出整套配色」：
 * 从 seed 生成 Material3 全套色需要 material-color-utilities（HCT 色彩空间那一套），
 * 而本项目没有这个依赖，本地 Gradle 缓存里也没有，离线构建拉不到。
 * 几套调好的预设覆盖了实际需求，还省掉一整个依赖 —— 也不会出现「用户选了个亮黄色
 * 结果界面上的状态色全都看不清」那种事。
 *
 * 强调色用于按钮、选中态和徽章；背景和容器按预设微调色相，保持清晰的层级。
 * error 系仍沿用 M3 默认值，避免卸载、失败和警告的提示色随预设变动。
 */
enum class AppTheme(
    val label: String,
    val labelEn: String,
    /** 设置里那个小圆点用的颜色，取 primary。 */
    val swatch: Color
) {
    PURPLE("紫", "Purple", Color(0xFF6650A4)),
    BLUE("蓝", "Blue", Color(0xFF1B6BB5)),
    TEAL("青", "Teal", Color(0xFF00696E)),
    GREEN("绿", "Green", Color(0xFF2E6B33)),
    ORANGE("橙", "Orange", Color(0xFF9A4A0A)),
    ROSE("粉", "Rose", Color(0xFFA23A62)),
    GRAPHITE("石墨", "Graphite", Color(0xFF4A4A55));

    companion object {
        fun fromName(name: String?): AppTheme =
            entries.firstOrNull { it.name == name } ?: PURPLE
    }
}

/** 浅色用微染色页面衬托白色卡片，容器层级越高，色调越深。 */
fun colorSchemeFor(theme: AppTheme): ColorScheme = when (theme) {
    AppTheme.PURPLE -> lightColorScheme(
        primary = Color(0xFF6650A4),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE9DDFF),
        onPrimaryContainer = Color(0xFF22005D),
        secondary = Color(0xFF625B71),
        secondaryContainer = Color(0xFFE8DEF8),
        onSecondaryContainer = Color(0xFF1E192B),
        tertiary = Color(0xFF7D5260),
        background = Color(0xFFF4F5F9),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF8F8FC),
        surfaceContainer = Color(0xFFEEF0F6),
        surfaceContainerHigh = Color(0xFFE8EAF2),
        surfaceContainerHighest = Color(0xFFDFE2EC),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFDFE2EC),
        surfaceVariant = Color(0xFFE8EAF2),
        outlineVariant = Color(0xFFD9DCE6)
    )

    AppTheme.BLUE -> lightColorScheme(
        primary = Color(0xFF1B6BB5),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD3E4FF),
        onPrimaryContainer = Color(0xFF001C39),
        secondary = Color(0xFF54606F),
        secondaryContainer = Color(0xFFD8E4F6),
        onSecondaryContainer = Color(0xFF111C2B),
        tertiary = Color(0xFF6B5778),
        background = Color(0xFFF3F6FA),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF8FAFC),
        surfaceContainer = Color(0xFFECF1F8),
        surfaceContainerHigh = Color(0xFFE6EDF6),
        surfaceContainerHighest = Color(0xFFDDE6F2),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFDDE6F2),
        surfaceVariant = Color(0xFFE6EDF6),
        outlineVariant = Color(0xFFD6DFEC)
    )

    AppTheme.TEAL -> lightColorScheme(
        primary = Color(0xFF00696E),
        onPrimary = Color.White,
        primaryContainer = Color(0xFF9EF0F6),
        onPrimaryContainer = Color(0xFF002022),
        secondary = Color(0xFF4A6365),
        secondaryContainer = Color(0xFFCCE8E9),
        onSecondaryContainer = Color(0xFF051F21),
        tertiary = Color(0xFF4C5F7D),
        background = Color(0xFFF2F6F7),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF7FAFA),
        surfaceContainer = Color(0xFFECF2F3),
        surfaceContainerHigh = Color(0xFFE4EDEE),
        surfaceContainerHighest = Color(0xFFDCE8E9),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFDCE8E9),
        surfaceVariant = Color(0xFFE4EDEE),
        outlineVariant = Color(0xFFD4E0E2)
    )

    AppTheme.GREEN -> lightColorScheme(
        primary = Color(0xFF2E6B33),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFB1F2AC),
        onPrimaryContainer = Color(0xFF002104),
        secondary = Color(0xFF52634F),
        secondaryContainer = Color(0xFFD5E8CF),
        onSecondaryContainer = Color(0xFF101F10),
        tertiary = Color(0xFF39656B),
        background = Color(0xFFF3F6F3),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF8FAF8),
        surfaceContainer = Color(0xFFECF2EC),
        surfaceContainerHigh = Color(0xFFE5EEE5),
        surfaceContainerHighest = Color(0xFFDCE8DC),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFDCE8DC),
        surfaceVariant = Color(0xFFE5EEE5),
        outlineVariant = Color(0xFFD6E0D6)
    )

    AppTheme.ORANGE -> lightColorScheme(
        primary = Color(0xFF9A4A0A),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFDBC8),
        onPrimaryContainer = Color(0xFF341100),
        secondary = Color(0xFF755846),
        secondaryContainer = Color(0xFFFFDCC5),
        onSecondaryContainer = Color(0xFF2B1708),
        tertiary = Color(0xFF5F6236),
        background = Color(0xFFF8F4F1),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFCF9F7),
        surfaceContainer = Color(0xFFF3EDE9),
        surfaceContainerHigh = Color(0xFFEEE5DF),
        surfaceContainerHighest = Color(0xFFE8DBD3),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFE8DBD3),
        surfaceVariant = Color(0xFFEEE5DF),
        outlineVariant = Color(0xFFE2D5CC)
    )

    AppTheme.ROSE -> lightColorScheme(
        primary = Color(0xFFA23A62),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFD9E2),
        onPrimaryContainer = Color(0xFF3E001D),
        secondary = Color(0xFF74565F),
        secondaryContainer = Color(0xFFFFD9E2),
        onSecondaryContainer = Color(0xFF2B151C),
        tertiary = Color(0xFF7C5635),
        background = Color(0xFFF8F3F5),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFCF8FA),
        surfaceContainer = Color(0xFFF2ECF0),
        surfaceContainerHigh = Color(0xFFEDE4EA),
        surfaceContainerHighest = Color(0xFFE7DAE2),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFE7DAE2),
        surfaceVariant = Color(0xFFEDE4EA),
        outlineVariant = Color(0xFFE0D4DB)
    )

    AppTheme.GRAPHITE -> lightColorScheme(
        primary = Color(0xFF4A4A55),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFDDE1EC),
        onPrimaryContainer = Color(0xFF171A22),
        secondary = Color(0xFF5A5C63),
        secondaryContainer = Color(0xFFE0E1E9),
        onSecondaryContainer = Color(0xFF171A22),
        tertiary = Color(0xFF6B5A6E),
        background = Color(0xFFF4F5F7),
        surface = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF9F9FB),
        surfaceContainer = Color(0xFFEDEFF3),
        surfaceContainerHigh = Color(0xFFE5E8EE),
        surfaceContainerHighest = Color(0xFFDDE1E8),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFDDE1E8),
        surfaceVariant = Color(0xFFE5E8EE),
        outlineVariant = Color(0xFFD7DAE2)
    )
}

/** 深色把卡面从近黑背景中提亮，容器随层级递增亮度。 */
fun darkColorSchemeFor(theme: AppTheme): ColorScheme = when (theme) {
    AppTheme.PURPLE -> darkColorScheme(
        primary = Color(0xFFCFBCFF), onPrimary = Color(0xFF381E72),
        primaryContainer = Color(0xFF4F378A), onPrimaryContainer = Color(0xFFE9DDFF),
        secondary = Color(0xFFCBC2DB), secondaryContainer = Color(0xFF4A4458),
        onSecondaryContainer = Color(0xFFE8DEF8), tertiary = Color(0xFFEFB8C8),
        background = Color(0xFF14121B),
        surface = Color(0xFF1C1B25),
        surfaceContainerLowest = Color(0xFF14121B),
        surfaceContainerLow = Color(0xFF211F2A),
        surfaceContainer = Color(0xFF282632),
        surfaceContainerHigh = Color(0xFF302D3A),
        surfaceContainerHighest = Color(0xFF373441),
        surfaceBright = Color(0xFF3E3B48),
        surfaceDim = Color(0xFF14121B),
        surfaceVariant = Color(0xFF373441),
        outlineVariant = Color(0xFF494753)
    )
    AppTheme.BLUE -> darkColorScheme(
        primary = Color(0xFFA5C8FF), onPrimary = Color(0xFF00315C),
        primaryContainer = Color(0xFF00497F), onPrimaryContainer = Color(0xFFD3E4FF),
        secondary = Color(0xFFBCC7DB), secondaryContainer = Color(0xFF3C4858),
        onSecondaryContainer = Color(0xFFD8E4F6), tertiary = Color(0xFFD5BEE3),
        background = Color(0xFF111419),
        surface = Color(0xFF1A1E26),
        surfaceContainerLowest = Color(0xFF111419),
        surfaceContainerLow = Color(0xFF20252E),
        surfaceContainer = Color(0xFF272C36),
        surfaceContainerHigh = Color(0xFF2F3440),
        surfaceContainerHighest = Color(0xFF363D49),
        surfaceBright = Color(0xFF3D4451),
        surfaceDim = Color(0xFF111419),
        surfaceVariant = Color(0xFF363D49),
        outlineVariant = Color(0xFF464F5F)
    )
    AppTheme.TEAL -> darkColorScheme(
        primary = Color(0xFF82D3DA), onPrimary = Color(0xFF00363A),
        primaryContainer = Color(0xFF004F53), onPrimaryContainer = Color(0xFF9EF0F6),
        secondary = Color(0xFFB0CCCE), secondaryContainer = Color(0xFF334B4D),
        onSecondaryContainer = Color(0xFFCCE8E9), tertiary = Color(0xFFB3C7E9),
        background = Color(0xFF101619),
        surface = Color(0xFF1A1F23),
        surfaceContainerLowest = Color(0xFF101619),
        surfaceContainerLow = Color(0xFF202629),
        surfaceContainer = Color(0xFF272E31),
        surfaceContainerHigh = Color(0xFF2F373A),
        surfaceContainerHighest = Color(0xFF373F42),
        surfaceBright = Color(0xFF3E474B),
        surfaceDim = Color(0xFF101619),
        surfaceVariant = Color(0xFF373F42),
        outlineVariant = Color(0xFF485254)
    )
    AppTheme.GREEN -> darkColorScheme(
        primary = Color(0xFF96D592), onPrimary = Color(0xFF00390A),
        primaryContainer = Color(0xFF13521A), onPrimaryContainer = Color(0xFFB1F2AC),
        secondary = Color(0xFFB9CCB4), secondaryContainer = Color(0xFF3A4B38),
        onSecondaryContainer = Color(0xFFD5E8CF), tertiary = Color(0xFFA1CED5),
        background = Color(0xFF121613),
        surface = Color(0xFF1B211D),
        surfaceContainerLowest = Color(0xFF121613),
        surfaceContainerLow = Color(0xFF212723),
        surfaceContainer = Color(0xFF282F2A),
        surfaceContainerHigh = Color(0xFF303732),
        surfaceContainerHighest = Color(0xFF373E39),
        surfaceBright = Color(0xFF3F4741),
        surfaceDim = Color(0xFF121613),
        surfaceVariant = Color(0xFF373E39),
        outlineVariant = Color(0xFF4A524C)
    )
    AppTheme.ORANGE -> darkColorScheme(
        primary = Color(0xFFFFB688), onPrimary = Color(0xFF552F00),
        primaryContainer = Color(0xFF763700), onPrimaryContainer = Color(0xFFFFDBC8),
        secondary = Color(0xFFE6BEA6), secondaryContainer = Color(0xFF5C4130),
        onSecondaryContainer = Color(0xFFFFDCC5), tertiary = Color(0xFFC6C68F),
        background = Color(0xFF171411),
        surface = Color(0xFF211D1A),
        surfaceContainerLowest = Color(0xFF171411),
        surfaceContainerLow = Color(0xFF272320),
        surfaceContainer = Color(0xFF2F2A26),
        surfaceContainerHigh = Color(0xFF37312D),
        surfaceContainerHighest = Color(0xFF3F3934),
        surfaceBright = Color(0xFF47403B),
        surfaceDim = Color(0xFF171411),
        surfaceVariant = Color(0xFF3F3934),
        outlineVariant = Color(0xFF534C46)
    )
    AppTheme.ROSE -> darkColorScheme(
        primary = Color(0xFFFFB0C8), onPrimary = Color(0xFF5E1133),
        primaryContainer = Color(0xFF7D2949), onPrimaryContainer = Color(0xFFFFD9E2),
        secondary = Color(0xFFE3BDC6), secondaryContainer = Color(0xFF5B3F47),
        onSecondaryContainer = Color(0xFFFFD9E2), tertiary = Color(0xFFEFBD94),
        background = Color(0xFF171317),
        surface = Color(0xFF211B21),
        surfaceContainerLowest = Color(0xFF171317),
        surfaceContainerLow = Color(0xFF272126),
        surfaceContainer = Color(0xFF2E272D),
        surfaceContainerHigh = Color(0xFF362E35),
        surfaceContainerHighest = Color(0xFF3F363D),
        surfaceBright = Color(0xFF473E45),
        surfaceDim = Color(0xFF171317),
        surfaceVariant = Color(0xFF3F363D),
        outlineVariant = Color(0xFF534952)
    )
    AppTheme.GRAPHITE -> darkColorScheme(
        primary = Color(0xFFC5C6D0), onPrimary = Color(0xFF2F3037),
        primaryContainer = Color(0xFF45464F), onPrimaryContainer = Color(0xFFDDE1EC),
        secondary = Color(0xFFC5C6CF), secondaryContainer = Color(0xFF46474F),
        onSecondaryContainer = Color(0xFFE0E1E9), tertiary = Color(0xFFD4BFD5),
        background = Color(0xFF111318),
        surface = Color(0xFF1A1D24),
        surfaceContainerLowest = Color(0xFF111318),
        surfaceContainerLow = Color(0xFF20242B),
        surfaceContainer = Color(0xFF272B33),
        surfaceContainerHigh = Color(0xFF2E333B),
        surfaceContainerHighest = Color(0xFF373C45),
        surfaceBright = Color(0xFF3E444D),
        surfaceDim = Color(0xFF111318),
        surfaceVariant = Color(0xFF373C45),
        outlineVariant = Color(0xFF494F59)
    )
}

/**
 * T39：主题方案的唯一入口，**可独立测试**（不接收壁纸透明度）。
 *
 * - [dynamicScheme] 非空（Android 12+ 动态取色）时优先，直接用它；
 * - 否则按 [dark] 取 [darkColorSchemeFor] / [colorSchemeFor]。
 *
 * 保证 `surface` 与 `background` 的 alpha 恒为 1：语义面色必须不透明，
 * 壁纸遮罩由调用方在主题之外处理（见 `BD2ModManagerTheme` 的 transparentBackground）。
 */
fun appColorScheme(
    theme: AppTheme,
    dark: Boolean,
    dynamicScheme: ColorScheme? = null
): ColorScheme {
    val base = dynamicScheme ?: if (dark) darkColorSchemeFor(theme) else colorSchemeFor(theme)
    return base.copy(
        surface = base.surface.copy(alpha = 1f),
        background = base.background.copy(alpha = 1f)
    )
}
