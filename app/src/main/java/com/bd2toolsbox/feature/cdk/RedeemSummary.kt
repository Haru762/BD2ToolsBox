package com.bd2toolsbox.feature.cdk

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
    total == 0 -> "未处理"
    // 有未知就不能声称失败也不能声称成功 —— 未知优先。
    successCount == 0 && alreadyRedeemedCount == 0 && unknownCount > 0 -> "结果未知"
    successCount == 0 && alreadyRedeemedCount == 0 && terminalFailureCount > 0 && !canRetry ->
        "兑换失败"
    successCount == 0 && alreadyRedeemedCount == 0 -> "待重试"
    allRedeemed -> "已兑换"
    else -> "部分成功"
}

/**
 * 账号级说明文案：数量 + 原因。全失败时**必须**带原因，不出现成功字样。
 */
fun AccountRedeemResult.describe(): String {
    val s = summary
    val parts = buildList {
        if (s.successCount > 0) add("成功 ${s.successCount}")
        if (s.alreadyRedeemedCount > 0) add("已兑换 ${s.alreadyRedeemedCount}")
        if (s.terminalFailureCount > 0) add("失败 ${s.terminalFailureCount}")
        if (s.pendingCount > 0) add("待重试 ${s.pendingCount}")
        if (s.unknownCount > 0) add("结果未知 ${s.unknownCount}")
    }
    return "$accountName：" + if (parts.isEmpty()) "未处理" else parts.joinToString("，")
}

/** 账号级标签：与 [describe] 一致，成功只在真有成功时出现。 */
fun AccountRedeemResult.label(): String = summary.resultLabel()
