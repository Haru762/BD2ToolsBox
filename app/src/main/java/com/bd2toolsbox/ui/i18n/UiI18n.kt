package com.bd2toolsbox.ui.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import com.bd2toolsbox.core.i18n.EffectiveLanguage
import com.bd2toolsbox.core.i18n.I18n

/**
 * 当前生效的界面语言 CompositionLocal。
 *
 * 由 `AppRoot`（及独立 `SpinePreviewActivity`）在根部提供；用户在设置里切换语言时，
 * 所有读取 [LocalEffectiveLanguage] / [tr] 的 Composable 自动立即重组刷新，无需重启 Activity。
 */
val LocalEffectiveLanguage = compositionLocalOf { EffectiveLanguage.ZH }

@Composable
@ReadOnlyComposable
fun isEnUi(): Boolean = LocalEffectiveLanguage.current == EffectiveLanguage.EN

@Composable
@ReadOnlyComposable
fun tr(zh: String, en: String): String =
    if (LocalEffectiveLanguage.current == EffectiveLanguage.EN) en else zh

@Composable
@ReadOnlyComposable
fun trRuntime(text: String): String =
    I18n.localizeRuntimeNonNull(text, LocalEffectiveLanguage.current)

@Composable
@ReadOnlyComposable
fun trRuntimeOrNull(text: String?): String? =
    I18n.localizeRuntimeText(text, LocalEffectiveLanguage.current)

@Composable
@ReadOnlyComposable
fun trVariant(label: String): String =
    I18n.localizeVariantLabel(label, LocalEffectiveLanguage.current)

@Composable
@ReadOnlyComposable
fun trModName(name: String): String =
    I18n.localizeModDisplayName(name, LocalEffectiveLanguage.current)
