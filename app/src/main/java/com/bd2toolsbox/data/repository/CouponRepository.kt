package com.bd2toolsbox.data.repository

import android.content.Context
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.remote.CouponRemoteApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

fun interface CouponLoader {
    suspend fun loadCoupons(): List<CdkItem>
}

/**
 * 多源兑换码并发聚合仓库：
 * 1. 云端定时聚合源（仓库 `hotfix/coupons.json` + jsDelivr 国内镜像，覆盖 6 大海内外源）；
 * 2. 官网第一手公告接口直连（`webapi.browndust2.com`，官方发公告 0 延迟秒出新码）；
 * 3. 日本 GameWith 专页直连（0 延迟补齐日本电台码与新月度码）；
 * 4. GameKee 接口（国内直连保底与中文奖励补充）。
 *
 * 任一单源超时或改版均独立隔离；每次成功拉取后持久化离线缓存供弱网/离线回退。
 */
@Singleton
class CouponRepository @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val remoteApi: CouponRemoteApi,
    private val gamekee: GamekeeRepository,
) : CouponLoader {

    internal var nowSecondsProvider: () -> Long = { System.currentTimeMillis() / 1000L }

    private val writer = AtomicFileWriter()
    private val cacheFile: File get() = File(appContext.filesDir, CACHE_FILENAME)

    override suspend fun loadCoupons(): List<CdkItem> = withContext(Dispatchers.IO) {
        val nowSec = nowSecondsProvider()
        val fetchedGroups = coroutineScope {
            val cloudJob = async { runCatching { fetchCloudAggregatedFeed(nowSec) }.getOrNull() }
            val officialJob = async { runCatching { fetchOfficialNotices(nowSec) }.getOrNull() }
            val gameWithJob = async { runCatching { fetchGameWithActive(nowSec) }.getOrNull() }
            val gamekeeJob = async { runCatching { gamekee.loadCdk() }.getOrNull() }
            listOf(cloudJob.await(), officialJob.await(), gameWithJob.await(), gamekeeJob.await())
        }

        val anySucceeded = fetchedGroups.any { it != null }
        val cached = readDiskCache(nowSec)

        if (!anySucceeded) {
            if (cached.isNotEmpty()) return@withContext cached
            error("无法获取兑换码列表，请检查网络后重试")
        }

        // 将本地缓存中仍未过期的码作为垫底参与合并，防止单次某源抖动导致已发现的新码短暂闪失
        val activeCached = cached.filterNot { it.expired }
        val merged = mergeCouponSources(
            sourcesInPriorityOrder = listOfNotNull(
                fetchedGroups[1], // official notice (最权威)
                fetchedGroups[0], // cloud multi-source feed (6源聚合)
                fetchedGroups[3], // gamekee (中文描述准确)
                fetchedGroups[2], // gamewith direct (最新日服广播/月度码)
                activeCached.takeIf { it.isNotEmpty() },
            ),
            nowSec = nowSec,
        )

        if (merged.isNotEmpty()) {
            writeDiskCache(merged, nowSec)
        }
        merged
    }

    private fun fetchCloudAggregatedFeed(nowSec: Long): List<CdkItem>? {
        for (url in CLOUD_FEED_URLS) {
            val raw = remoteApi.getText(url) ?: continue
            val parsed = parseAggregatedJson(raw, nowSec)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun fetchOfficialNotices(nowSec: Long): List<CdkItem>? {
        val listJson = remoteApi.getText("$OFFICIAL_WEBAPI_BASE/notices?locale=zh-cn&page=0&limit=6")
            ?: return null
        val candidateIds = extractOfficialCandidateNoticeIds(listJson)
        val out = mutableListOf<CdkItem>()
        for (id in candidateIds) {
            val detailJson = remoteApi.getText("$OFFICIAL_WEBAPI_BASE/notices/$id?locale=zh-cn") ?: continue
            out += parseOfficialNoticeDetailJson(detailJson, nowSec)
        }
        return out
    }

    private fun fetchGameWithActive(nowSec: Long): List<CdkItem>? {
        val html = remoteApi.getText(GAMEWITH_COUPON_URL) ?: return null
        return parseGameWithHtml(html, nowSec)
    }

    private fun readDiskCache(nowSec: Long): List<CdkItem> {
        val file = runCatching { cacheFile }.getOrNull() ?: return emptyList()
        if (!file.isFile) return emptyList()
        return runCatching {
            parseAggregatedJson(file.readText(Charsets.UTF_8), nowSec).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun writeDiskCache(items: List<CdkItem>, nowSec: Long) {
        val file = runCatching { cacheFile }.getOrNull() ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val payload = buildJsonObject {
                put("schemaVersion", 1)
                put("updatedAt", nowSec)
                put("items", buildJsonArray {
                    for (it in items) {
                        add(buildJsonObject {
                            put("code", it.code)
                            put("reward", it.reward)
                            put("rewardEn", it.rewardEn)
                            put("endAt", it.endAt)
                        })
                    }
                })
            }.toString()
            writer.write(file) { out -> out.write(payload.toByteArray(Charsets.UTF_8)) }
        }
    }

    companion object {
        internal const val CACHE_FILENAME = "aggregated_coupons_cache.json"
        private const val RETENTION_EXPIRED_SEC = 21L * 86_400L

        internal val CLOUD_FEED_URLS = listOf(
            "https://raw.githubusercontent.com/Haru762/BD2ToolsBox/hotfix/coupons.json",
            "https://fastly.jsdelivr.net/gh/Haru762/BD2ToolsBox@hotfix/coupons.json",
        )
        internal const val OFFICIAL_WEBAPI_BASE = "https://webapi.browndust2.com/api"
        internal const val GAMEWITH_COUPON_URL = "https://gamewith.jp/browndust2/522280"

        private val CODE_TOKEN_RE = Regex("^[A-Z0-9]{6,24}$")
        private val BLACKLIST_CODES = setOf(
            "BD2LIVE", "BD2STORE", "BD2OFFICIAL", "BROWNDUST2",
            "AVAILABLE", "EXPIRED", "REDEEM", "COUPON", "COUPONS",
            "NOTICE", "UPDATE", "DEFAULT", "LOADING", "UNKNOWN",
        )

        private val HTML_TAG_RE = Regex("<[^>]+>")
        private val EXPLICIT_CODE_RE = Regex(
            "(?:优惠券代码|優惠券代碼|优惠码|兑换码|兌換碼|Coupon\\s*Code|クーポンコード)\\s*[:：\\-–—]\\s*([A-Z0-9]{6,24})",
            RegexOption.IGNORE_CASE,
        )
        private val REWARD_ZH_RE = Regex("(?:礼物内容|獎勵內容|奖励内容|优惠券奖励)\\s*[:：\\-–—]\\s*([^\\n]+)")
        private val ZH_DATE_RE = Regex(
            "(202\\d)\\s*年\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日[^\\d\\n]{0,6}(?:(\\d{1,2}):(\\d{2}))?"
        )
        private val JST_MD_RE = Regex("(?:(202\\d)\\s*[/年]\\s*)?(\\d{1,2})\\s*[/月]\\s*(\\d{1,2})")
        private val HM_RE = Regex("(\\d{1,2}):(\\d{2})")
        private val NOTICE_HINT_KEYWORDS = listOf(
            "优惠", "優惠", "兑换", "兌換", "寄语", "礼物", "直播", "纪念", "周年", "coupon", "gift"
        )

        internal fun isValidCouponCode(raw: String): Boolean {
            val c = raw.trim().uppercase()
            if (!CODE_TOKEN_RE.matches(c) || c in BLACKLIST_CODES) return false
            return c.any { it in 'A'..'Z' }
        }

        internal fun parseAggregatedJson(raw: String, nowSec: Long): List<CdkItem>? {
            val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            val arr = root["items"] as? JsonArray ?: return null
            val out = mutableListOf<CdkItem>()
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val code = (obj["code"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase() ?: continue
                if (!isValidCouponCode(code)) continue
                val reward = (obj["reward"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val rewardEn = (obj["rewardEn"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val endAt = (obj["endAt"] as? JsonPrimitive)?.longOrNull ?: 0L
                out += CdkItem(
                    code = code,
                    reward = reward,
                    endAt = endAt,
                    expired = endAt in 1..nowSec,
                    rewardEn = rewardEn,
                )
            }
            return out
        }

        internal fun extractOfficialCandidateNoticeIds(listJson: String): List<String> {
            val root = runCatching { Json.parseToJsonElement(listJson) as? JsonObject }.getOrNull()
                ?: return emptyList()
            val items = root["items"] as? JsonArray ?: return emptyList()
            val ids = mutableListOf<String>()
            for ((idx, el) in items.withIndex()) {
                val obj = el as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                val subject = (obj["subject"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val preview = (obj["contentPreview"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val combined = "$subject $preview".lowercase()
                // 前 2 条最新公告无条件检查，其余按关键词筛选，兼顾 0 漏抓与低请求数
                if (idx < 2 || NOTICE_HINT_KEYWORDS.any { it in combined }) {
                    ids += id
                }
            }
            return ids.distinct().take(4)
        }

        internal fun parseOfficialNoticeDetailJson(detailJson: String, nowSec: Long): List<CdkItem> {
            val obj = runCatching { Json.parseToJsonElement(detailJson) as? JsonObject }.getOrNull()
                ?: return emptyList()
            val subject = (obj["subject"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val contentHtml = (obj["contentHtml"] as? JsonPrimitive)?.contentOrNull
                ?: (obj["content"] as? JsonPrimitive)?.contentOrNull
                ?: return emptyList()
            val text = decodeBasicHtmlToLines("$subject\n$contentHtml")
            val low = text.lowercase()
            if (listOf("优惠券", "優惠券", "兑换码", "兌換碼", "coupon").none { it in low }) {
                return emptyList()
            }

            val codes = EXPLICIT_CODE_RE.findAll(text)
                .map { it.groupValues[1].trim().uppercase() }
                .filter(::isValidCouponCode)
                .distinct()
                .toList()
            if (codes.isEmpty()) return emptyList()

            val reward = REWARD_ZH_RE.find(text)?.groupValues?.get(1)?.trim().orEmpty()
            var endAt = 0L
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (i in lines.indices) {
                val ln = lines[i]
                if (listOf("兑换时间", "兑换有效期", "领取时间", "有效期间").any { it in ln }) {
                    val window = lines.subList(i, minOf(lines.size, i + 3)).joinToString(" ")
                    endAt = parseZhWindowEndEpoch(window)
                    if (endAt > 0L) break
                }
            }
            return codes.map { c ->
                CdkItem(
                    code = c,
                    reward = reward,
                    endAt = endAt,
                    expired = endAt in 1..nowSec,
                )
            }
        }

        internal fun parseGameWithHtml(html: String, nowSec: Long): List<CdkItem> {
            val activeHtml = html.substringBefore("期限切れのクーポン")
            var text = decodeAllTagsToNewlines(activeHtml)
            if ("使用可能なクーポンコード" in text) {
                text = text.substringAfter("使用可能なクーポンコード")
            }
            for (stop in listOf("使えるクーポンは公式Discord", "クーポンコードの入力方法", "クーポンコードの注意点")) {
                if (stop in text) text = text.substringBefore(stop)
            }
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val refUtc = LocalDateTime.ofEpochSecond(nowSec, 0, ZoneOffset.UTC)
            val out = mutableListOf<CdkItem>()
            val seen = HashSet<String>()
            var i = 0
            while (i < lines.size) {
                val c = lines[i].uppercase()
                if (isValidCouponCode(c) && seen.add(c)) {
                    val expLines = mutableListOf<String>()
                    val rewLines = mutableListOf<String>()
                    var mode = ""
                    var j = i + 1
                    while (j < minOf(lines.size, i + 10)) {
                        val cur = lines[j]
                        if (cur == "NEW" || cur == "受付中" || cur.endsWith("追加")) break
                        if (j > i + 2 && isValidCouponCode(cur.uppercase())) break
                        when (cur) {
                            "期限" -> mode = "exp"
                            "報酬" -> mode = "rew"
                            else -> if (mode == "exp") expLines += cur else if (mode == "rew") rewLines += cur
                        }
                        j++
                    }
                    val (zhRew, enRew) = translateJpReward(rewLines.joinToString(" "))
                    val endAt = parseJstExpiryEpoch(expLines.joinToString(" "), refUtc)
                    out += CdkItem(
                        code = c,
                        reward = zhRew,
                        endAt = endAt,
                        expired = endAt in 1..nowSec,
                        rewardEn = enRew,
                    )
                    i = j
                    continue
                }
                i++
            }
            return out
        }

        internal fun mergeCouponSources(
            sourcesInPriorityOrder: List<List<CdkItem>>,
            nowSec: Long,
        ): List<CdkItem> {
            val byCode = LinkedHashMap<String, CdkItem>()
            val minKeepEnd = nowSec - RETENTION_EXPIRED_SEC

            for (list in sourcesInPriorityOrder) {
                for (raw in list) {
                    val c = raw.code.trim().uppercase()
                    if (!isValidCouponCode(c)) continue
                    val prev = byCode[c]
                    if (prev == null) {
                        byCode[c] = raw.copy(code = c, expired = raw.endAt in 1..nowSec)
                    } else {
                        val mergedReward = prev.reward.ifBlank { raw.reward }
                        val mergedRewardEn = prev.rewardEn.ifBlank { raw.rewardEn }
                        val mergedEndAt = if (prev.endAt > 0L) prev.endAt else raw.endAt
                        byCode[c] = CdkItem(
                            code = c,
                            reward = mergedReward,
                            endAt = mergedEndAt,
                            expired = mergedEndAt in 1..nowSec,
                            rewardEn = mergedRewardEn,
                        )
                    }
                }
            }

            return byCode.values
                .filterNot { it.endAt in 1 until minKeepEnd }
                .sortedWith(
                    compareBy<CdkItem> { it.expired }
                        .thenBy { item ->
                            when {
                                !item.expired && item.endAt > 0L -> item.endAt
                                !item.expired -> Long.MAX_VALUE
                                else -> -item.endAt
                            }
                        }
                        .thenBy { it.code }
                )
        }

        private fun decodeBasicHtmlToLines(html: String): String =
            html.replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</tr>|</h[1-6]>"), "\n")
                .replace(HTML_TAG_RE, " ")
                .replace("&nbsp;", " ")
                .replace("&times;", "×")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")

        private fun decodeAllTagsToNewlines(html: String): String =
            html.replace(Regex("(?is)<head\\b[^>]*>.*?</head>|<script\\b[^>]*>.*?</script>|<style\\b[^>]*>.*?</style>"), "\n")
                .replace(HTML_TAG_RE, "\n")
                .replace("&nbsp;", " ")
                .replace("&times;", "×")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")

        private fun parseZhWindowEndEpoch(window: String): Long {
            val target = if ('~' in window || '～' in window) {
                val parts = window.split(Regex("[~～]"), limit = 2)
                val startYear = Regex("(202\\d)").find(parts[0])?.groupValues?.get(1)
                val endPart = parts[1].trimStart()
                if (startYear != null && !endPart.contains(Regex("202\\d"))) "${startYear}年$endPart" else endPart
            } else window

            val lastMatch = ZH_DATE_RE.findAll(target).lastOrNull() ?: return 0L
            val y = lastMatch.groupValues[1].toIntOrNull() ?: return 0L
            val m = lastMatch.groupValues[2].toIntOrNull() ?: return 0L
            val d = lastMatch.groupValues[3].toIntOrNull() ?: return 0L
            val hh = lastMatch.groupValues[4].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 23
            val mm = lastMatch.groupValues[5].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 59
            val low = window.lowercase()
            val offsetHours = when {
                "utc" in low -> 0
                "kst" in low -> 9
                else -> 8
            }
            return runCatching {
                LocalDateTime.of(y, m, d, hh, mm, 59).toEpochSecond(ZoneOffset.ofHours(offsetHours))
            }.getOrDefault(0L)
        }

        private fun parseJstExpiryEpoch(text: String, refUtc: LocalDateTime): Long {
            if (text.isBlank() || "不明" in text || "無期限" in text) return 0L
            val m = JST_MD_RE.find(text) ?: return 0L
            val explicitYear = m.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull()
            val month = m.groupValues[2].toIntOrNull() ?: return 0L
            val day = m.groupValues[3].toIntOrNull() ?: return 0L
            val year = explicitYear ?: when {
                refUtc.monthValue >= 11 && month <= 2 -> refUtc.year + 1
                refUtc.monthValue <= 2 && month >= 11 -> refUtc.year - 1
                else -> refUtc.year
            }
            val hm = HM_RE.find(text)
            val hh = hm?.groupValues?.get(1)?.toIntOrNull() ?: 23
            val mm = hm?.groupValues?.get(2)?.toIntOrNull() ?: 59
            return runCatching {
                LocalDateTime.of(year, month, day, hh, mm, 59).toEpochSecond(ZoneOffset.ofHours(9))
            }.getOrDefault(0L)
        }

        private fun translateJpReward(jpText: String): Pair<String, String> {
            val raw = jpText.trim()
            if (raw.isEmpty()) return "" to ""
            val zh = mutableListOf<String>()
            val en = mutableListOf<String>()

            Regex("(?:1回)?ガチャ券\\s*[x×*]\\s*(\\d+)", RegexOption.IGNORE_CASE).find(raw)?.let {
                val n = it.groupValues[1]
                zh += "抽抽乐券 ×$n"
                en += if (n == "1") "1 Draw Ticket" else "$n Draw Tickets"
            }
            Regex("(?:無料)?ダイヤ\\s*[x×*]\\s*(\\d+)", RegexOption.IGNORE_CASE).find(raw)?.let {
                val n = it.groupValues[1]
                zh += "钻石 ×$n"
                en += "$n Free Dia"
            }
            Regex("製錬粉\\s*[x×*]\\s*(\\d+)\\s*万", RegexOption.IGNORE_CASE).find(raw)?.let {
                val w = it.groupValues[1].toIntOrNull() ?: 0
                if (w > 0) {
                    zh += "${w}万精炼粉末"
                    en += "${w * 10}k Refining Powder"
                }
            }
            Regex("最高級スカウト契約書\\s*[x×*]\\s*(\\d+)", RegexOption.IGNORE_CASE).find(raw)?.let {
                val n = it.groupValues[1]
                zh += "5星招募券 ×$n"
                en += "5★ Recruit Scroll ×$n"
            }
            Regex("デココイン\\s*[x×*]\\s*(\\d+)", RegexOption.IGNORE_CASE).find(raw)?.let {
                val n = it.groupValues[1]
                zh += "${n}装饰币"
                en += "$n Deco Coins"
            }
            if ("毒蛇の手" in raw) {
                zh += "UR 毒蛇之手"
                en += "UR Venomous Touch"
            }
            if ("コーヒー" in raw || "アバター" in raw) {
                zh += "广场装饰道具"
                en += "Avatar Deco Item"
            }
            return if (zh.isNotEmpty()) zh.joinToString(" + ") to en.joinToString(" + ") else raw to ""
        }
    }
}
