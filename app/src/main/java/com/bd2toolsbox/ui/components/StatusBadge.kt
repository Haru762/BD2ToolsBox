package com.bd2toolsbox.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.data.model.ModInstallState
import com.bd2toolsbox.ui.i18n.tr

/**
 * 状态语义（T41）。**状态标签与操作按钮是两回事**：
 * - 标签只表达「现在是什么状态」，不可点击、不承担动作；
 * - 动作由按钮承担（[AppDialog] 的确认/重试、列表行上的操作）。
 *
 * 语义色一律取自 [MaterialTheme.colorScheme]，明暗模式下同一语义保持一致的对比关系；
 * 不在各页散落自定义 alpha/hex。
 */
enum class StatusTone(val label: String) {
    NEUTRAL("中性"),
    INFO("信息"),
    SUCCESS("成功"),
    WARNING("警告"),
    ERROR("错误");

    companion object {
        /**
         * 安装状态的语义映射（**唯一落点**，页面不各自判断）。
         *
         * 这里接的是真实枚举 [ModInstallState]，不是猜出来的字符串名 —— 早先的版本按
         * `"INSTALLED"/"NEEDS_REAPPLY"` 这类字符串匹配，而真实枚举是
         * `STALE`/`MODIFIED_BY_OTHER`/`UNVERIFIED`，一个都对不上，映射实际从未生效。
         */
        fun forInstallState(state: ModInstallState): StatusTone = when (state) {
            ModInstallState.INSTALLED -> SUCCESS
            ModInstallState.STALE -> WARNING
            ModInstallState.MODIFIED_BY_OTHER -> WARNING
            ModInstallState.UNVERIFIED -> INFO
            ModInstallState.NOT_INSTALLED -> NEUTRAL
        }
    }
}

/**
 * 状态标签：语义化、不可点击、明暗可读。
 *
 * [tone] 决定配色；文字用对应的 on*Container 色，保证明暗下都可辨识。
 */
@Composable
fun StatusBadge(
    text: String,
    tone: StatusTone = StatusTone.NEUTRAL,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val accent = when (tone) {
        StatusTone.NEUTRAL -> Color.Unspecified
        StatusTone.INFO -> scheme.primary
        StatusTone.SUCCESS -> scheme.tertiary
        StatusTone.WARNING -> scheme.secondary
        StatusTone.ERROR -> scheme.error
    }
    val content: Color = when (tone) {
        StatusTone.NEUTRAL -> scheme.onSurfaceVariant
        StatusTone.INFO -> scheme.onPrimaryContainer
        StatusTone.SUCCESS -> scheme.onTertiaryContainer
        StatusTone.WARNING -> scheme.onSecondaryContainer
        StatusTone.ERROR -> scheme.onErrorContainer
    }
    val statusDesc = tr("状态：$text", "Status: $text")
    LiquidGlassPill(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = statusDesc },
        tint = accent,
        active = tone != StatusTone.NEUTRAL,
        contentColor = content,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}
