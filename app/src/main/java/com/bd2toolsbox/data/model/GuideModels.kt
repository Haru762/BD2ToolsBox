package com.bd2toolsbox.data.model

/**
 * 「攻略」与「兑换码」板块的数据模型：列表类数据来自 GameKee 棕色尘埃2分区，
 * 兑换动作走游戏官方接口（见 Bd2RedeemRepository）。
 *
 * GameKee 的动态 JSON 在仓库层显式解析，界面只依赖这里的结构化数据。
 */

/**
 * 攻略分类（gamekee 叫 entry）。
 *
 * gamekee 的 wiki 本质是「一棵由页面组成的树」：[contentId] > 0 表示这个节点
 * 绑定了一篇文章（叶子页面，点开即读）；为 0 则是纯目录，展开后继续选。
 * 映射来自 `query-entry-list-from-cdn` 接口的全站 dict 表 —— 精简树
 * （/v1/wiki/entry）里没有这个字段，而文章 id 与条目 id 是两套编号，不能混用。
 */
data class GuideCategory(
    val id: Long,
    val name: String,
    val contentId: Long = 0,
    /** 条目图标（protocol-relative 地址，仓库层已补 https:），目录节点为 null。 */
    val icon: String? = null,
    val children: List<GuideCategory> = emptyList()
)

/** 文章列表里的一条。[thumb] 是 protocol-relative（`//cdn...`）缩略图地址，可能为空。 */
data class GuideArticle(
    val id: Long,
    val title: String,
    val summary: String,
    val thumb: String?,
    val updatedAt: Long,
    val comments: Int,
    /** 服装图鉴链接指定的页签；0 为基础信息。 */
    val preferredStyleTab: Int = 0
)

/**
 * 一篇文章的完整内容。[html] 是已经渲染好的完整 HTML 文档（含样式），
 * 由仓库统一渲染 Slate、表格图鉴和旧版 HTML。
 */
data class GuideDetail(
    val article: GuideArticle,
    val html: String,
    /** 正文生成时间（epoch 毫秒），给「缓存于 xx」的提示用。 */
    val renderedAt: Long,
    val fromCache: Boolean = false
)

/**
 * 一条兑换码。[endAt] 为 0 表示官方未标注有效期（当作永久）；[expired] 由仓库层
 * 按 [endAt] 与当前时间算好，界面直接用。
 */
data class CdkItem(
    val code: String,
    val reward: String,
    val endAt: Long,
    val expired: Boolean,
    val rewardEn: String = "",
)

/** 文章评论区的一条留言。[replyTo] 非空表示这是对某人的回复（「回复 @xx」）。 */
data class GuideComment(
    val id: Long,
    val author: String,
    val avatar: String?,
    val content: String,
    val replyTo: String?,
    val createdAt: Long,
    val likes: Int
)

/**
 * 官方兑换的单码结果：成功与否 + 直接给用户看的文案。[retryable] 说的是「下次
 * 拉到新清单要不要再自动试一次」——网络错误、限流这类值得重试；过期/无效/已
 * 兑换这类终局判定（以及成功本身）不值得。
 */
data class RedeemOutcome(
    val code: String,
    val success: Boolean,
    val message: String,
    val retryable: Boolean = true,
    /** 这次失败是官方限流（429 或软限流 BadRequest），批量流程据此提前收工。 */
    val rateLimited: Boolean = false,
    /** 官方错误码原文（成功为 null）。批量流程用它识别账号级错误（如 IncorrectUser）。 */
    val errorCode: String? = null
)

/**
 * 本地兑换记录的一条。官方接口没有「查历史」的端点，成功记录由 App 自己记
 * （见 Bd2RedeemRepository）；只记成功——失败原因每次都可能不同，记了没意义。
 */
data class RedeemRecord(
    val code: String,
    val reward: String,
    /** epoch 秒。 */
    val at: Long,
    /** 给哪个账号换的。单账号时代的老记录为空串，迁移时补上。 */
    val userId: String = ""
)

/** 可持久化的逐账号、逐码结论。账号错误不属于这两类。 */
enum class RedeemCodeSettlement { REDEEMED, TERMINAL_FAILURE }

enum class RedeemDisposition {
    SUCCESS, ALREADY_REDEEMED, TERMINAL_FAILURE, RETRYABLE_FAILURE, NOT_ATTEMPTED, UNKNOWN
}

fun redemptionDisposition(outcome: RedeemOutcome): RedeemDisposition = when {
    outcome.success -> RedeemDisposition.SUCCESS
    outcome.errorCode == "AlreadyUsed" -> RedeemDisposition.ALREADY_REDEEMED
    outcome.errorCode == "UnknownResult" -> RedeemDisposition.UNKNOWN
    !outcome.retryable -> RedeemDisposition.TERMINAL_FAILURE
    else -> RedeemDisposition.RETRYABLE_FAILURE
}

data class RedeemSummary(
    val successCount: Int = 0,
    val alreadyRedeemedCount: Int = 0,
    val terminalFailureCount: Int = 0,
    val pendingCount: Int = 0,
    val unknownCount: Int = 0
) {
    val total: Int
        get() = successCount + alreadyRedeemedCount + terminalFailureCount + pendingCount + unknownCount
    val settled: Boolean get() = total > 0 && !canRetry
    val allRedeemed: Boolean get() = total > 0 && successCount + alreadyRedeemedCount == total
    val canRetry: Boolean get() = pendingCount > 0 || unknownCount > 0

    internal operator fun plus(other: RedeemSummary) = RedeemSummary(
        successCount + other.successCount, alreadyRedeemedCount + other.alreadyRedeemedCount,
        terminalFailureCount + other.terminalFailureCount, pendingCount + other.pendingCount,
        unknownCount + other.unknownCount
    )
}

fun countRedemption(dispositions: Iterable<RedeemDisposition>): RedeemSummary {
    val counts = IntArray(RedeemDisposition.entries.size)
    for (disposition in dispositions) counts[disposition.ordinal]++
    fun count(type: RedeemDisposition) = counts[type.ordinal]
    return RedeemSummary(
        successCount = count(RedeemDisposition.SUCCESS),
        alreadyRedeemedCount = count(RedeemDisposition.ALREADY_REDEEMED),
        terminalFailureCount = count(RedeemDisposition.TERMINAL_FAILURE),
        pendingCount = count(RedeemDisposition.RETRYABLE_FAILURE) + count(RedeemDisposition.NOT_ATTEMPTED),
        unknownCount = count(RedeemDisposition.UNKNOWN)
    )
}

data class AccountRedeemResult(val accountId: String, val accountName: String, val summary: RedeemSummary)

data class BatchRedeemSummary(val perAccount: List<AccountRedeemResult>) {
    val aggregate: RedeemSummary get() = perAccount.fold(RedeemSummary()) { acc, row -> acc + row.summary }
    val retryableAccounts: List<AccountRedeemResult> get() = perAccount.filter { it.summary.canRetry }
    val canRetry: Boolean get() = perAccount.any { it.summary.canRetry }

    companion object {
        fun fromOutcomes(outcomes: List<Pair<String, RedeemOutcome>>) = BatchRedeemSummary(
            outcomes.groupBy({ it.first }, { redemptionDisposition(it.second) })
                .toSortedMap()
                .map { (account, results) -> AccountRedeemResult(account, account, countRedemption(results)) }
        )
    }
}
