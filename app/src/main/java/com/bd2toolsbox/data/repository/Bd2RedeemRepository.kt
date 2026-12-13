package com.bd2toolsbox.data.repository

import android.util.Log
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.log.LogRedactor
import com.bd2toolsbox.data.model.AccountRedeemResult
import com.bd2toolsbox.data.model.BatchRedeemSummary
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.RedeemCodeSettlement
import com.bd2toolsbox.data.model.RedeemDisposition
import com.bd2toolsbox.data.model.countRedemption
import com.bd2toolsbox.data.model.redemptionDisposition
import com.bd2toolsbox.data.model.RedeemOutcome
import com.bd2toolsbox.data.model.RedeemRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 棕尘2官方兑换码接口（官方兑换页 redeem.bd2.pmang.cloud 背后的 AWS 网关）。
 *
 * 官方兑换页是个极简 Preact 表单：游戏昵称 + 兑换码，两个输入框直接 POST 到
 * 网关，没有登录、验证码和会话，App 里可以完全原生复刻。接口行为（2026-09
 * 从官方页面的 settings.js/翻译表与假数据实测确认）：
 *
 *   POST ENDPOINT {"appId":"bd2-live","userId":"<游戏昵称>","code":"<兑换码>"}
 *
 * - appId 全区只有一个 `bd2-live`：网页商店的 /CT/、/KR/ 等前缀只是界面语言，
 *   兑换后端不分服（bd2-kr-live 之类的变体会被 appId 白名单挡掉）
 * - Origin/Referer 服务端其实不校验，带上只是为了贴近官方页面的请求样子
 *   （社区报告里「缺 Origin 会 400」实为撞上限流的误判，见下条）
 * - `userId` 是游戏内昵称（官方文案五种语言均为 Nickname/닉네임/ニックネーム/
 *   暱稱/昵称），对不上返回 IncorrectUser。实测纯数字 5-12 位也能通过用户
 *   校验（疑似 UID 兼容路径），但官方表单从不收 UID，按昵称实现
 * - 业务错误时 HTTP 也是 200，错误码在 body 的 error / errorCode 字段，完整
 *   枚举与文案见 [errorText]（比社区实现多出 ValidationFailed / ExceededUses /
 *   ClaimRewardsFailed 三个）
 * - 限流是「软」的：同 IP 快速打约 25 发后，合法请求也会统一回 BadRequest
 *   "Failed for unknown reason"，静置 5-8 分钟才恢复（没有 429）。批量兑换
 *   逐条串行留间隔（社区工具按 ≤2.5 QPS 限速），并把泛化 BadRequest 当限流
 *   提示处理，不当业务错误
 *
 * 官方没有「查询兑换历史」的端点，成功记录由 App 记在 filesDir 的 JSON 里。
 * 沿用全项目惯例：HttpURLConnection + kotlinx.serialization，不引网络库。
 */
@Singleton
class Bd2RedeemRepository @Inject constructor(@param:ApplicationContext private val appContext: android.content.Context) {

    companion object {
        private const val TAG = "Bd2RedeemRepository"

        /** 官方兑换网关。兑换页 settings.js 里写死的端点，社区项目（kingko 插件、
         *  BD2Pulse）直连的也是它。 */
        private const val ENDPOINT =
            "https://loj2urwaua.execute-api.ap-northeast-1.amazonaws.com/prod/coupon"

        /** 全区唯一的 appId。 */
        private const val APP_ID = "bd2-live"

        /** 来源页伪装。服务端不校验，带上让请求长得像官方页面发的。 */
        private const val ORIGIN = "https://redeem.bd2.pmang.cloud"

        private const val UA = "Mozilla/5.0 (Linux; Android) BD2ToolsBox"

        /** 批量兑换的条间隔，压着限流阈值走。 */
        private const val BATCH_INTERVAL_MS = 600L

        /** 本地成功记录的上限，超出丢最旧的。多账号共用一份，按 500 给足。 */
        private const val HISTORY_CAP = 500

        private val CODE_ERRORS = setOf("InvalidCode", "ExpiredCode", "Expired", "ExceededUses", "QuotaExhausted", "UnavailableCode")
        private val ACCOUNT_ERRORS = setOf("IncorrectUser", "InvalidNickname")
        private val CODE_SEPARATOR = Regex("[\\s\\p{Z},，、;；]+")

        internal fun splitManualCodes(rawInput: String): List<String> =
            rawInput.split(CODE_SEPARATOR).map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
    }

    private val prefs by lazy {
        appContext.getSharedPreferences("bd2_redeem", android.content.Context.MODE_PRIVATE)
    }
    private val startupStarted = AtomicBoolean(false)
    private val accountLock = Any()
    private val batchMutex = Mutex()
    private val writer = AtomicFileWriter()
    private val historyFile get() = File(appContext.filesDir, "redeem_history.json")
    private val autoDoneFile get() = File(appContext.filesDir, "auto_redeem_done.json")

    /** 进程级单例：Activity 重建时不要再发起冷启动兑换。 */
    internal fun tryStartStartupRedemption(): Boolean = startupStarted.compareAndSet(false, true)

    fun savedUserIds(): List<String> = synchronized(accountLock) {
        if (!prefs.getBoolean("user_migrated", false)) {
            val legacy = prefs.getString("user_id", "").orEmpty().trim()
            if (legacy.isNotEmpty()) {
                writeUserIds((readUserIds() + legacy).distinct())
                try {
                    val history = loadHistory()
                    if (history.any { it.userId.isBlank() }) {
                        writeHistory(history.map { if (it.userId.isBlank()) it.copy(userId = legacy) else it })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "旧记录迁移失败，下次重试", e)
                    return@synchronized readUserIds()
                }
            }
            prefs.edit().putBoolean("user_migrated", true).remove("user_id").apply()
        }
        readUserIds()
    }

    private fun readUserIds(): List<String> = try {
        (Json.parseToJsonElement(prefs.getString("user_ids", "[]") ?: "[]") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString).jsonText() }
            ?.map(String::trim)?.filter(String::isNotEmpty)?.distinct().orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "账号列表读取失败", e)
        emptyList()
    }

    fun addUserId(userId: String): Boolean = synchronized(accountLock) {
        val id = userId.trim()
        val current = savedUserIds()
        if (id.isEmpty() || id in current) return@synchronized false
        writeUserIds(current + id)
        true
    }

    suspend fun removeUserId(userId: String) = withContext(Dispatchers.IO) {
        batchMutex.withLock {
            synchronized(accountLock) { writeUserIds(savedUserIds().filterNot { it == userId }) }
            val root = readDone()
            if (userId in root) writeDone(JsonObject(root - userId))
        }
    }

    private fun writeUserIds(list: List<String>) {
        prefs.edit().putString("user_ids", buildJsonArray { list.forEach { add(it) } }.toString()).apply()
    }

    fun loadHistory(): List<RedeemRecord> = try {
        if (!historyFile.isFile) emptyList()
        else (Json.parseToJsonElement(historyFile.readText()) as? JsonArray)?.mapNotNull { el ->
            val row = el as? JsonObject ?: return@mapNotNull null
            val code = row.str("code")?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            RedeemRecord(code, row.str("reward").orEmpty(), row.str("at")?.toLongOrNull() ?: 0L,
                row.str("user_id").orEmpty())
        }.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "兑换记录读取失败", e)
        emptyList()
    }

    fun historyCodes(userId: String): Set<String> =
        loadHistory().filter { it.userId == userId }.map { it.code }.toSet()

    private fun appendHistory(userId: String, record: RedeemRecord) = synchronized(accountLock) {
        try {
            val list = listOf(record) + loadHistory().filterNot { it.code == record.code && it.userId == userId }
            writeHistory(list.take(HISTORY_CAP))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "兑换成功，但本地历史写入失败", e)
        }
    }

    private fun writeHistory(list: List<RedeemRecord>) {
        val arr = buildJsonArray {
            list.forEach { record ->
                add(buildJsonObject {
                    put("code", record.code)
                    put("reward", record.reward)
                    put("at", record.at)
                    put("user_id", record.userId)
                })
            }
        }
        writer.write(historyFile) { it.write(arr.toString().toByteArray(Charsets.UTF_8)) }
    }

    internal fun codeSettlements(history: List<RedeemRecord>): Map<String, Map<String, RedeemCodeSettlement>> {
        val persisted = readDone().mapValues { (_, row) -> readSettlements(row as? JsonObject) }.toMutableMap()
        for ((account, records) in history.groupBy { it.userId }) {
            persisted[account] = persisted[account].orEmpty() + records.associate { it.code to RedeemCodeSettlement.REDEEMED }
        }
        return persisted
    }

    fun autoDoneCodes(userId: String): Set<String> = readSettlements(readDone()[userId] as? JsonObject).keys

    // 旧数组无法区分已兑换、过期或昵称错误。成功历史仍保留，其余让服务端重新判定。
    private fun readSettlements(row: JsonObject?): Map<String, RedeemCodeSettlement> =
        row?.mapNotNull { (code, value) ->
            val normalCode = code.trim().uppercase().takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val settlement = RedeemCodeSettlement.entries.firstOrNull { it.name == value.jsonText() }
            settlement?.let { normalCode to it }
        }?.toMap().orEmpty()

    private fun markAutoDone(userId: String, code: String, settlement: RedeemCodeSettlement) {
        val root = readDone()
        val user = (root[userId] as? JsonObject).orEmpty() + (code to JsonPrimitive(settlement.name))
        writeDone(JsonObject(root + (userId to JsonObject(user))))
    }

    private fun readDone(): JsonObject = try {
        (if (autoDoneFile.isFile) Json.parseToJsonElement(autoDoneFile.readText()) as? JsonObject else null)
            ?: JsonObject(emptyMap())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "本地清单损坏，按空表重建", e)
        JsonObject(emptyMap())
    }

    private fun writeDone(root: JsonObject) {
        try {
            writer.write(autoDoneFile) { it.write(root.toString().toByteArray(Charsets.UTF_8)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "自动兑换清单写入失败", e)
        }
    }

    suspend fun redeem(userId: String, code: String, reward: String = ""): RedeemOutcome =
        withContext(Dispatchers.IO) {
            batchMutex.withLock {
                val account = userId.trim()
                val typedCode = code.trim().uppercase()
                if (typedCode.isEmpty()) return@withLock RedeemOutcome(typedCode, false, I18n.tr("请输入兑换码", "Enter a coupon code"))
                when (codeSettlements(loadHistory())[account]?.get(typedCode)) {
                    RedeemCodeSettlement.REDEEMED -> RedeemOutcome(typedCode, false, errorText("AlreadyUsed"), false, errorCode = "AlreadyUsed")
                    RedeemCodeSettlement.TERMINAL_FAILURE -> RedeemOutcome(typedCode, false, I18n.tr("此兑换码已失效", "Coupon code is no longer valid"), false)
                    null -> submitAndSettle(account, CdkItem(typedCode, reward, 0L, false))
                }
            }
        }

    suspend fun autoRedeem(items: List<CdkItem>): List<Pair<String, RedeemOutcome>> =
        redeemBatch(items.filterNot { it.expired }).attempts

    suspend fun redeemCodeForAll(code: String, reward: String): List<Pair<String, RedeemOutcome>> =
        redeemBatch(listOf(CdkItem(code, reward, 0L, false))).attempts

    suspend fun redeemManualCodes(rawInput: String): BatchRedeemSummary =
        redeemBatch(splitManualCodes(rawInput).map { CdkItem(it, "", 0L, false) }, includeSettled = true).summary

    internal suspend fun redeemAutoBatch(items: List<CdkItem>): BatchRedeemSummary =
        redeemBatch(items.filterNot { it.expired }).summary

    private data class BatchResult(val attempts: List<Pair<String, RedeemOutcome>>, val summary: BatchRedeemSummary)

    private suspend fun redeemBatch(items: List<CdkItem>, includeSettled: Boolean = false): BatchResult = withContext(Dispatchers.IO) {
        batchMutex.withLock {
            val codes = items.map { it.copy(code = it.code.trim().uppercase()) }
                .filter { it.code.isNotEmpty() }.distinctBy { it.code }
            if (codes.isEmpty()) return@withLock BatchResult(emptyList(), BatchRedeemSummary(emptyList()))

            val accounts = savedUserIds()
            val done = codeSettlements(loadHistory())
            val attempts = mutableListOf<Pair<String, RedeemOutcome>>()
            var rateLimitHits = 0
            val summaries = accounts.mapNotNull { userId ->
                var accountRejected = false
                val results = codes.mapNotNull itemLoop@ { item ->
                    when (done[userId]?.get(item.code)) {
                        RedeemCodeSettlement.REDEEMED -> RedeemDisposition.ALREADY_REDEEMED.takeIf { includeSettled }
                        RedeemCodeSettlement.TERMINAL_FAILURE -> RedeemDisposition.TERMINAL_FAILURE.takeIf { includeSettled }
                        null -> {
                            if (accountRejected || rateLimitHits >= 3) return@itemLoop RedeemDisposition.NOT_ATTEMPTED
                            if (attempts.isNotEmpty()) delay(BATCH_INTERVAL_MS)
                            currentCoroutineContext().ensureActive()
                            val outcome = submitAndSettle(userId, item)
                            attempts += userId to outcome
                            accountRejected = outcome.errorCode in ACCOUNT_ERRORS
                            rateLimitHits = if (outcome.rateLimited) rateLimitHits + 1 else 0
                            redemptionDisposition(outcome)
                        }
                    }
                }
                AccountRedeemResult(userId, userId, countRedemption(results)).takeIf { results.isNotEmpty() }
            }
            BatchResult(attempts, BatchRedeemSummary(summaries))
        }
    }

    private fun submitAndSettle(userId: String, item: CdkItem): RedeemOutcome {
        val body = buildJsonObject {
            put("appId", APP_ID)
            put("userId", userId)
            put("code", item.code)
        }.toString()
        val resp = postCoupon(body)
        val outcome = when {
            resp == null -> RedeemOutcome(item.code, false, I18n.tr("网络错误，请检查网络后重试", "Network error. Check your connection and retry."))
            resp.status == 429 -> RedeemOutcome(item.code, false, I18n.tr("被官方限流了，请稍后重试", "Rate-limited by official server. Retry later."), rateLimited = true)
            resp.body == null -> RedeemOutcome(item.code, false, I18n.tr("官方服务异常（HTTP ${resp.status}），稍后再试", "Official server error (HTTP ${resp.status}). Retry later."))
            else -> parseOutcome(item.code, resp.body)
        }
        if (!outcome.success && outcome.errorCode != "AlreadyUsed") {
            AppLog.w(
                TAG,
                "Coupon redeem non-success",
                fields = mapOf(
                    "user" to LogRedactor.maskNickname(userId),
                    "code" to item.code,
                    "httpStatus" to (resp?.status ?: -1),
                    "errorCode" to (outcome.errorCode ?: "none"),
                    "rateLimited" to outcome.rateLimited,
                ),
            )
        }
        if (outcome.success) {
            appendHistory(userId, RedeemRecord(item.code, item.reward, System.currentTimeMillis() / 1000, userId))
        }
        val settlement = when {
            outcome.success || outcome.errorCode == "AlreadyUsed" -> RedeemCodeSettlement.REDEEMED
            outcome.errorCode in CODE_ERRORS -> RedeemCodeSettlement.TERMINAL_FAILURE
            else -> null
        }
        if (settlement != null) markAutoDone(userId, item.code, settlement)
        return outcome
    }

    /**
     * 错误码 → 给用户看的文案，对齐官方兑换页自己的翻译表。BadRequest 是
     * 特殊货色：泛化的 "Failed for unknown reason" 是软限流（见类注释），
     * 只有带具体 message 的才是真业务拒绝。
     */
    private fun errorText(error: String, message: String = ""): String = when (error) {
        "ValidationFailed" -> I18n.tr("输入格式不对，请检查昵称与兑换码", "Invalid format. Check your nickname and coupon code.")
        "InvalidCode" -> I18n.tr("兑换码无效，请检查有没有输错", "Invalid coupon code. Check for typos.")
        "ExpiredCode", "Expired" -> I18n.tr("兑换码已过期", "Coupon code has expired.")
        "AlreadyUsed" -> I18n.tr("这个码已经兑换过了", "Coupon code has already been redeemed.")
        "ExceededUses", "QuotaExhausted" -> I18n.tr("这个码的兑换次数已用完", "Coupon code redemption limit reached.")
        "UnavailableCode" -> I18n.tr("这个码现在不可用", "Coupon code is currently unavailable.")
        "IncorrectUser", "InvalidNickname" -> I18n.tr("账号没对上：官方按游戏昵称发奖，请核对昵称拼写", "Nickname not found. Verify your exact in-game nickname.")
        "ClaimRewardsFailed" -> I18n.tr("发奖失败，稍后重启游戏看看邮箱", "Reward delivery error. Restart the game later and check your mailbox.")
        "BadRequest" -> when {
            message.contains("unknown reason") ->
                I18n.tr("请求太快，被官方临时限流了（约几分钟后恢复），稍等再试", "Temporary official rate limit reached (recovers in a few minutes). Retry shortly.")
            else -> {
                val detail = message.ifBlank { I18n.tr("格式问题", "format error") }
                I18n.tr("请求被官方拒绝（$detail），请重试", "Request rejected by server ($detail). Please retry.")
            }
        }
        else -> I18n.tr("兑换失败（$error）", "Redemption failed ($error)")
    }

    /**
     * 解析网关响应。错误时 HTTP 仍是 200，错误码在 error / errorCode 字段
     * （error 也可能是装着错误码的 {message:"..."} 对象形态，社区实现里见过）；
     * 仅在明确返回成功时记入已领集合；空对象和 null 状态视为未知。
     */
    internal fun parseOutcome(code: String, body: String): RedeemOutcome {
        return try {
            val root = Json.parseToJsonElement(body) as? JsonObject
                ?: throw IllegalArgumentException("兑换响应不是 JSON 对象")
            val error = errorField(root)
            val successFlag = root.bool("success")
            when {
                !error.isNullOrBlank() -> {
                    val msg = root.str("message").orEmpty()
                    RedeemOutcome(
                        code, false, errorText(error, msg),
                        retryable = error !in CODE_ERRORS && error != "AlreadyUsed",
                        rateLimited = error == "BadRequest" && msg.contains("unknown reason"),
                        errorCode = error
                    )
                }
                successFlag == false ->
                    RedeemOutcome(code, false, root.str("message") ?: I18n.tr("兑换失败", "Redemption failed"), retryable = true)
                successFlag == true -> {
                    RedeemOutcome(code, true, I18n.tr("兑换成功，奖励已发往游戏内邮箱（重启游戏后查收）", "Redeemed successfully. Check your in-game mailbox after restarting the game."))
                }
                else -> unknownOutcome(code)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "兑换响应解析失败", e)
            unknownOutcome(code)
        }
    }

    private fun unknownOutcome(code: String) =
        RedeemOutcome(code, false, I18n.tr("官方返回了意外的格式，兑换结果未知", "Unexpected server response; redemption status unknown."), retryable = true, errorCode = "UnknownResult")

    private fun errorField(root: JsonObject): String? {
        fun read(key: String) = when (val error = root[key]) {
            is JsonPrimitive -> error.jsonText()
            is JsonObject -> error.str("code") ?: error.str("message")
            else -> null
        }?.trim()?.takeIf(String::isNotEmpty)
        return read("errorCode") ?: read("error")
    }

    internal data class HttpResult(val status: Int, val body: String?)

    internal var postCoupon: (String) -> HttpResult? = ::httpPost

    private fun httpPost(jsonBody: String): HttpResult? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Origin", ORIGIN)
                setRequestProperty("Referer", "$ORIGIN/")
            }
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val body = if (status == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else null
            HttpResult(status, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG, "兑换请求网络异常", e)
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun JsonObject.str(key: String): String? = text(key)
}
