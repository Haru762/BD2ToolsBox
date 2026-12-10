package com.bd2toolsbox.feature.cdk

import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.RedeemOutcome
import com.bd2toolsbox.data.model.countRedemption
import com.bd2toolsbox.data.model.redemptionDisposition

typealias RedeemDisposition = com.bd2toolsbox.data.model.RedeemDisposition
typealias RedeemSummary = com.bd2toolsbox.data.model.RedeemSummary
typealias AccountRedeemResult = com.bd2toolsbox.data.model.AccountRedeemResult
typealias BatchRedeemSummary = com.bd2toolsbox.data.model.BatchRedeemSummary

fun dispositionOf(outcome: RedeemOutcome): RedeemDisposition = redemptionDisposition(outcome)

fun summarizeRedemption(dispositions: Collection<RedeemDisposition>): RedeemSummary =
    countRedemption(dispositions)

fun summarizeOutcomes(outcomes: Collection<RedeemOutcome>): RedeemSummary =
    countRedemption(outcomes.map(::redemptionDisposition))

/**
 * 行级/账号级标签（T45 的核心修复）。
 *
 * **绝不因为「都处理完了」就输出成功**：成功标签只在真的有成功时出现；
 * 全终局失败给失败标签，混合给「部分成功」。
 */
fun RedeemSummary.resultLabel(): String = when {
    total == 0 -> I18n.tr("未处理", "Not Attempted")
    // 有未知就不能声称失败也不能声称成功 —— 未知优先。
    successCount == 0 && alreadyRedeemedCount == 0 && unknownCount > 0 ->
        I18n.tr("结果未知", "Unknown")
    successCount == 0 && alreadyRedeemedCount == 0 && terminalFailureCount > 0 && !canRetry ->
        I18n.tr("兑换失败", "Failed")
    successCount == 0 && alreadyRedeemedCount == 0 ->
        I18n.tr("待重试", "Retryable")
    allRedeemed -> I18n.tr("已兑换", "Redeemed")
    else -> I18n.tr("部分成功", "Partial")
}

/**
 * 账号级说明文案：数量 + 原因。全失败时**必须**带原因，不出现成功字样。
 */
fun AccountRedeemResult.describe(): String {
    val s = summary
    val isEn = I18n.isEn()
    val parts = buildList {
        if (s.successCount > 0) add(if (isEn) "${s.successCount} succeeded" else "成功 ${s.successCount}")
        if (s.alreadyRedeemedCount > 0) add(if (isEn) "${s.alreadyRedeemedCount} already redeemed" else "已兑换 ${s.alreadyRedeemedCount}")
        if (s.terminalFailureCount > 0) add(if (isEn) "${s.terminalFailureCount} failed" else "失败 ${s.terminalFailureCount}")
        if (s.pendingCount > 0) add(if (isEn) "${s.pendingCount} retryable" else "待重试 ${s.pendingCount}")
        if (s.unknownCount > 0) add(if (isEn) "${s.unknownCount} unknown" else "结果未知 ${s.unknownCount}")
    }
    return if (isEn) {
        "$accountName: " + if (parts.isEmpty()) "Not attempted" else parts.joinToString(", ")
    } else {
        "$accountName：" + if (parts.isEmpty()) "未处理" else parts.joinToString("，")
    }
}

/** 账号级标签：与 [describe] 一致，成功只在真有成功时出现。 */
fun AccountRedeemResult.label(): String = summary.resultLabel()
