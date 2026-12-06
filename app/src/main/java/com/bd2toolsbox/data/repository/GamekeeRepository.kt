package com.bd2toolsbox.data.repository

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.bd2toolsbox.core.images.BoundedImageCache
import com.bd2toolsbox.core.images.BoundedStringCache
import com.bd2toolsbox.data.cache.GuideCacheStore
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.model.GuideCategory
import com.bd2toolsbox.data.model.GuideComment
import com.bd2toolsbox.data.model.GuideDetail
import com.bd2toolsbox.data.remote.GamekeeApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GamekeeRepository @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val api: GamekeeApi,
    private val cache: GuideCacheStore
) {
    companion object {
        private const val TAG = "GamekeeRepository"
        private const val API = GamekeeApi.BASE_URL
        private const val EMOJI_TTL_MS = 24 * 60 * 60 * 1000L
        private const val COMMENT_IMG_MAX = 3
        private const val CACHE_SCHEMA_VERSION = 11

        const val THUMB_MEMORY_BUDGET_BYTES = 8L * 1024 * 1024
        const val HTML_MEMORY_BUDGET_BYTES = 4L * 1024 * 1024
        const val PAGE_SIZE = 10
        internal const val RENDERER_STAMP = "<!--renderer:v$CACHE_SCHEMA_VERSION"
        internal const val BATTLE_CACHE_PREFIX = "v${CACHE_SCHEMA_VERSION}_"
        internal const val BATTLE_UNAVAILABLE_STAMP = "<!--battle:unavailable-->"

        private val versionParam = Regex("""[?&]v=([\w.-]+)(?:[&#]|$)""")
        private val cacheHeader = Regex("""\A<!doctype html>\s*$RENDERER_STAMP\|v=([\w.-]*)(?:\|roles=([\w.-]+))?-->""")
        private val jumpArticle = Regex("""/(\d+)(?:\.html)?(?:[?#]|$)""")

        internal fun catalogRevision(html: String): String? =
            cacheHeader.find(html)?.groups?.get(2)?.value

        internal fun canReuseArticle(html: String, version: String? = null, roles: String? = null): Boolean {
            val header = cacheHeader.find(html) ?: return false
            // Offline reading can use a partial render of the current schema. Online, retry missing embeds.
            if (version == null) return true
            return version.isNotBlank() && version == header.groupValues[1] &&
                roles == header.groups[2]?.value && BATTLE_UNAVAILABLE_STAMP !in html
        }

        internal fun parseCdk(body: String, now: Long): List<CdkItem> =
            parseObject(body)?.array("data").objects().mapNotNull { row ->
                val code = row.text("code")?.trim()?.uppercase()?.takeIf(String::isNotEmpty)
                    ?: return@mapNotNull null
                val endAt = row.long("end_at") ?: 0L
                CdkItem(code, row.text("content").orEmpty(), endAt, endAt in 1..now)
            }.sortedWith(compareBy({ it.expired }, { if (it.endAt > 0) it.endAt else Long.MAX_VALUE }))
                .distinctBy { it.code }

        internal fun parseSearchPage(body: String): ArticlePage {
            val rows = parseObject(body)?.array("data") ?: return ArticlePage(emptyList(), false)
            return ArticlePage(rows.objects().mapNotNull(::parseArticle).distinctBy { it.id }, rows.size >= PAGE_SIZE)
        }

        private fun parseArticle(row: JsonObject): GuideArticle? {
            val id = row.long("id")?.takeIf { it > 0 } ?: return null
            val title = row.text("title")?.takeIf(String::isNotBlank) ?: return null
            return GuideArticle(
                id, title, row.text("summary").orEmpty(),
                row.text("thumb")?.split(',')?.firstNotNullOfOrNull { wikiUrl(it, allowRelative = true) },
                row.long("updated_at") ?: 0L, row.int("comment_count") ?: 0
            )
        }
    }

    data class TreeData(val categories: List<GuideCategory>, val recent: List<GuideArticle>)
    data class ArticlePage(val articles: List<GuideArticle>, val hasMore: Boolean)

    @Volatile private var treeCache: TreeData? = null
    @Volatile private var emojiMapMemory: Map<String, String>? = null
    private val thumbs = BoundedImageCache(THUMB_MEMORY_BUDGET_BYTES)
    private val battleHtmlMemory = BoundedStringCache(HTML_MEMORY_BUDGET_BYTES)
    private val cacheLock = Any()
    @Volatile private var cacheEpoch = 0L

    suspend fun loadTree(): TreeData = withContext(Dispatchers.IO) {
        GamekeeBattleRoleCatalog.refreshInBackground(appContext, api)
        val epoch = cacheEpoch
        val treeBody = api.getJson("$API/v1/wiki/entry?sub_id=0")
        val treeRoot = parseObject(treeBody)?.obj("data")
        if (treeRoot != null) {
            val dictBody = api.getJson("$API/v1/entry/query-entry-list-from-cdn")
            val dict = parseObject(dictBody)?.obj("data")
            val iconsBody = wikiUrl(dict?.text("cdn_path"), allowRelative = true)?.let { api.getJson(it, referer = true) }
            val icons = parseJson(iconsBody) as? JsonArray
            val data = parseTree(treeRoot, dict, icons)
            ensureActive()
            synchronized(cacheLock) {
                if (epoch == cacheEpoch) {
                    treeCache = data
                    cache.writeAtomic(cache.treeFile, """{"entry":$treeBody,"dict":${dictBody ?: "null"},"icons":${iconsBody ?: "null"}}""")
                }
            }
            return@withContext data
        }
        treeCache?.let { return@withContext it }
        val saved = parseObject(readFile(cache.treeFile))
        val savedTree = saved?.obj("entry")?.obj("data") ?: error("无法连接 GameKee，请检查网络")
        parseTree(savedTree, saved.obj("dict")?.obj("data"), saved.array("icons")).also { data ->
            synchronized(cacheLock) { if (epoch == cacheEpoch) treeCache = data }
        }
    }

    private fun parseTree(data: JsonObject, dict: JsonObject?, iconRows: JsonArray?): TreeData {
        val contentIds = buildMap {
            dict?.array("dict").objects().forEach { row ->
                val id = row.long("id") ?: return@forEach
                val contentId = row.long("c_id") ?: return@forEach
                if (id > 0 && contentId > 0) put(id, contentId)
            }
        }
        val icons = HashMap<Long, String>()
        fun collectIcons(rows: JsonArray?) {
            rows.objects().forEach { row ->
                val id = row.long("id")
                val url = wikiUrl(row.text("icon"), allowRelative = true)
                if (id != null && url != null) icons[id] = url
                collectIcons(row.array("child"))
            }
        }
        collectIcons(iconRows)
        fun category(node: JsonObject): GuideCategory? {
            val id = node.long("id")?.takeIf { it > 0 } ?: return null
            val name = node.text("name")?.takeIf { it.isNotBlank() && it != "第三方合作" } ?: return null
            if (node.int("status") == 0) return null
            val linked = node.text("jump_url")?.let { jumpArticle.find(it) }?.groupValues?.get(1)?.toLongOrNull()
            return GuideCategory(id, name, contentIds[id] ?: linked ?: 0, icons[id],
                node.array("child").objects().mapNotNull(::category))
        }
        return TreeData(
            data.array("entry_list").objects().mapNotNull(::category),
            data.array("new_update_list").objects().mapNotNull(::parseArticle).distinctBy { it.id }
        )
    }

    suspend fun loadCdk(): List<CdkItem> = withContext(Dispatchers.IO) {
        val body = api.postJson("$API/v1/game/cdk2/queryByServerIdPageList", """{"server_id":12}""")
            ?: error("无法连接 GameKee，请检查网络")
        parseCdk(body, System.currentTimeMillis() / 1000)
    }

    suspend fun searchArticles(keyword: String, page: Int = 1): ArticlePage = withContext(Dispatchers.IO) {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val body = api.getJson("$API/v1/content/searchArticle?keyword=$kw&page=$page&limit=$PAGE_SIZE")
            ?: error("无法连接 GameKee，请检查网络")
        parseSearchPage(body)
    }

    suspend fun loadArticleDetail(article: GuideArticle): GuideDetail = withContext(Dispatchers.IO) {
        val epoch = cacheEpoch
        val cached = cache.articleFile(article.id)
        val saved = readFile(cached)
        val detail = parseObject(api.getJson("$API/v1/content/detail/${article.id}"))
        if (detail == null) {
            if (saved != null && canReuseArticle(saved)) return@withContext cachedDetail(article, saved, cached)
            error("无法连接 GameKee，请检查网络")
        }
        val metadata = detail.obj("data") ?: error("文章不存在或已被删除")
        val current = article.copy(
            title = metadata.text("title")?.takeIf(String::isNotBlank) ?: article.title,
            comments = metadata.int("comment_count") ?: article.comments
        )
        val cdnUrl = wikiUrl(metadata.text("content_cdn"), allowRelative = true)
        val version = cdnUrl?.let { versionParam.find(it) }?.groupValues?.get(1)
            ?: metadata.long("updated_at")?.toString().orEmpty()
        val revision = saved?.let(::catalogRevision)?.let {
            GamekeeBattleRoleCatalog.refreshInBackground(appContext, api)
            GamekeeBattleRoleCatalog.load(appContext).revision
        }
        if (saved != null && canReuseArticle(saved, version, revision)) {
            return@withContext cachedDetail(current, saved, cached)
        }

        val cdn = parseObject(cdnUrl?.let { api.getJson(it, referer = true) })
        val raw = cdn?.get("content")
        val inner = when (raw) {
            is JsonObject, is JsonArray -> raw.toString()
            else -> raw.jsonText()
        }?.takeIf(String::isNotBlank)
        if (inner == null) {
            if (saved != null && canReuseArticle(saved)) return@withContext cachedDetail(current, saved, cached)
            error("正文下载失败，可稍后重试")
        }
        val editorType = cdn?.int("editor_type") ?: metadata.int("editor_type")
        var roles: String? = null
        val body = when {
            editorType == 3 || inner.trimStart().startsWith("{\"baseData\"") -> renderTableDocument(inner)
            editorType == 1 || inner.trimStart().startsWith('[') -> {
                val blocks = parseJson(inner) as? JsonArray ?: error("GameKee 返回了意外的正文格式")
                val refs = GamekeeArticleRenderer.collectBattleRefs(blocks)
                val cards = if (refs.isEmpty()) emptyMap() else {
                    GamekeeBattleRoleCatalog.refreshInBackground(appContext, api)
                    val catalog = GamekeeBattleRoleCatalog.load(appContext)
                    roles = catalog.revision
                    buildMap {
                        for (ref in refs) {
                            ensureActive()
                            battleCardHtml(ref, catalog, epoch)?.let { put(ref, it) }
                        }
                    }
                }
                GamekeeArticleRenderer.renderSlate(blocks, current.id, cards)
            }
            else -> sanitizeLegacyHtml(inner)
        }

        ensureActive()
        val comments = loadComments(current.id)
        val emojis = if (comments.isEmpty()) emptyMap() else loadEmojiMap(epoch)
        val html = renderArticleDocument(body, current.comments, comments, version, roles, emojis)
        ensureActive()
        synchronized(cacheLock) {
            if (epoch == cacheEpoch) cache.writeAtomic(cached, html)
        }
        GuideDetail(current, selectStyle(html, article.preferredStyleTab), System.currentTimeMillis())
    }

    private fun cachedDetail(article: GuideArticle, html: String, file: File): GuideDetail =
        GuideDetail(article, selectStyle(html, article.preferredStyleTab), file.lastModified(), fromCache = true)

    // Keep the canonical checked tab on disk; only change the view for an explicit caller hint.
    private fun selectStyle(html: String, tab: Int): String =
        if (tab > 0 && "id=\"tj_style_$tab\">" in html) html
            .replace("id=\"tj_style_0\" checked>", "id=\"tj_style_0\">")
            .replace("id=\"tj_style_$tab\">", "id=\"tj_style_$tab\" checked>")
        else html

    suspend fun loadThumb(article: GuideArticle): ImageBitmap? = withContext(Dispatchers.IO) {
        val url = article.thumb ?: return@withContext null
        thumbs.get(url)?.let { return@withContext it }
        val epoch = cacheEpoch
        val file = cache.thumbFile("${article.id}.img")
        if (file.isFile) decodeScaled(file)?.let { image ->
            synchronized(cacheLock) { if (epoch == cacheEpoch) thumbs.put(url, image) }
            return@withContext image
        }
        if (!api.download(url, file, referer = true)) return@withContext null
        val image = decodeScaled(file)
        synchronized(cacheLock) {
            if (epoch == cacheEpoch) {
                if (image != null) thumbs.put(url, image) else file.delete()
            }
        }
        image
    }

    private fun decodeScaled(file: File): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
        })?.asImageBitmap()
    } catch (e: Exception) {
        Log.w(TAG, "缩略图解码失败: ${file.name}", e)
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun battleCardHtml(ref: BattleRef, catalog: GamekeeBattleRoleCatalog.Snapshot, epoch: Long): String? {
        val key = "$BATTLE_CACHE_PREFIX${ref.version}_${ref.id}_${catalog.revision}"
        battleHtmlMemory.get(key)?.let { return it }
        val file = cache.battleFile(key)
        readFile(file)?.let { html ->
            synchronized(cacheLock) { if (epoch == cacheEpoch) battleHtmlMemory.put(key, html) }
            return html
        }
        val response = parseObject(when (ref.version) {
            2 -> api.getJson("$API/v1/userBattleTemp/detail?id=${ref.id}")
            3 -> api.postJson("$API/v1/bd2Battle/detail", """{"id":${ref.id}}""")
            else -> null
        }) ?: return null
        if (response.int("code") != 0) return null
        val data = response.obj("data") ?: return null
        val html = try {
            if (ref.version == 2) GamekeeBattleV2Renderer.render(ref.id, data, catalog)
            else GamekeeBattleV3Renderer.render(ref.id, data, catalog)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "阵容解析失败: $ref", e)
            return null
        }
        synchronized(cacheLock) {
            if (epoch == cacheEpoch) {
                cache.writeAtomic(file, html)
                battleHtmlMemory.put(key, html)
            }
        }
        return html
    }

    suspend fun loadComments(contentId: Long, maxPages: Int = 3): List<GuideComment> = withContext(Dispatchers.IO) {
        buildList {
            for (page in 1..maxPages) {
                ensureActive()
                val arr = parseObject(api.getJson(
                    "$API/v1/comment/pageList?limit=20&page_no=$page&page_total=1&total=0&content_id=$contentId"
                ))?.array("data") ?: break
                for (o in arr.objects()) {
                    val id = o.long("id") ?: continue
                    val user = o.obj("user")
                    add(GuideComment(
                        id = id,
                        author = user?.text("username")?.takeIf(String::isNotBlank) ?: "匿名",
                        avatar = wikiUrl(user?.text("avatar"), allowRelative = true),
                        content = o.text("content").orEmpty(),
                        replyTo = o.obj("to_user")?.text("username"),
                        createdAt = o.long("created_at") ?: 0L,
                        likes = o.int("like_count") ?: 0
                    ))
                }
                if (arr.size < 20) break
            }
        }
    }

    private fun loadEmojiMap(epoch: Long): Map<String, String> {
        emojiMapMemory?.let { return it }
        fun parse(raw: String?) = buildMap {
            parseObject(raw)?.array("data").objects().forEach { group ->
                group.array("children").objects().forEach { row ->
                    val name = row.text("name")?.takeIf { it.startsWith("_(") }
                    val icon = wikiUrl(row.text("icon"), allowRelative = true)
                    if (name != null && icon != null) put(name, icon)
                }
            }
        }
        val file = cache.emojiFile
        val disk = parse(readFile(file))
        val freshBody = if (disk.isEmpty() || System.currentTimeMillis() - file.lastModified() >= EMOJI_TTL_MS)
            api.getJson("$API/v1/emojiGroup/queryList") else null
        val fresh = parse(freshBody)
        val map = fresh.ifEmpty { disk }
        synchronized(cacheLock) {
            if (epoch == cacheEpoch && map.isNotEmpty()) {
                if (freshBody != null && fresh.isNotEmpty()) cache.writeAtomic(file, freshBody)
                emojiMapMemory = map
            }
        }
        return map
    }

    private fun readFile(file: File): String? = try {
        if (file.isFile) file.readText().takeIf(String::isNotBlank) else null
    } catch (e: java.io.IOException) {
        Log.w(TAG, "Wiki 缓存读取失败: ${file.name}", e)
        null
    }

    fun usage(): Pair<Long, Int> = cache.usage()

    /** Clear rendered pages and lineups without dropping offline navigation or thumbnails. */
    fun clearArticleCache() {
        synchronized(cacheLock) {
            cacheEpoch++
            cache.articleDir.deleteRecursively()
            cache.battleDir.deleteRecursively()
            battleHtmlMemory.clear()
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            cacheEpoch++
            cache.clear()
            treeCache = null
            battleHtmlMemory.clear()
            thumbs.clear()
            emojiMapMemory = null
        }
        GamekeeBattleRoleCatalog.clearOnlineCache(appContext)
    }

    internal fun renderTableDocument(inner: String): String = GamekeeDossierRenderer.render(inner)

    internal fun renderArticleDocument(
        body: String,
        commentCount: Int,
        comments: List<GuideComment>,
        contentVersion: String,
        roles: String?,
        emojis: Map<String, String>
    ): String {
        val commentsHtml = if (comments.isEmpty()) "" else buildString {
            append("<div class=\"cmt\"><div class=\"cmt-h\">评论")
            // 树导航进来的文章没有预置评论数，用实际拉到的条数兜底
            val shownCount = if (commentCount > 0) commentCount else comments.size
            append("（$shownCount）")
            append("</div>")
            for (c in comments) {
                append("<div class=\"c-i\">")
                if (c.avatar != null) {
                    append("<img class=\"c-av\" src=\"").append(esc(c.avatar)).append("\" loading=\"lazy\">")
                } else {
                    append("<span class=\"c-av c-av-e\"></span>")
                }
                append("<div class=\"c-b\"><div class=\"c-u\">").append(esc(c.author))
                if (c.replyTo != null && c.replyTo != c.author) {
                    append(" <span class=\"c-to\">回复 @").append(esc(c.replyTo)).append("</span>")
                }
                append("</div><div class=\"c-t\">").append(commentContentHtml(c.content, emojis))
                    .append("</div><div class=\"c-m\">")
                if (c.createdAt > 0) append(formatCommentDate(c.createdAt)).append(" · ")
                if (c.likes > 0) append("👍 ").append(c.likes)
                append("</div></div></div>")
            }
            if (commentCount > comments.size) {
                append("<div class=\"c-more\">仅加载了前 ").append(comments.size)
                    .append(" 条，剩余评论可在网页版查看</div>")
            }
            append("</div>")
        }

        return renderWikiDocument(body, contentVersion, roles, commentsHtml)
    }

    private fun formatCommentDate(epochSeconds: Long): String {
        val commentDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return commentDateFormat.format(Date(epochSeconds * 1000))
    }

    // ---------------------------------------------------------------- 评论正文 → HTML

    /** 评论表情标记，与网页端 replaceEmoji 的正则一致（惰性取到最近的右括号）。 */
    private val EMOJI_MARKER = Regex("_\\((.*?)\\)")

    /** 评论里发言上传的图片（`<div class="comment-img-wrapper">…<img src="//cdn…">`）。 */
    private val COMMENT_IMG = Regex("(?i)<img\\b[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']")

    /** 整段只有表情图时网页端会放大表情，用这个判定。 */
    private val ONLY_EMOJI_IMG = Regex("^\\s*(<img\\b[^>]*>\\s*)+$")

    /**
     * 一条评论的正文 → HTML。
     *
     * 评论 content 里混着三种东西，以前一律 esc 出来，用户看到的就是那「一块代码」：
     *   1) 文字，可能带 `<br>` 换行与 `&nbsp;` 这类实体；
     *   2) 发言时上传的图：`<div class="comment-img-wrapper"><div class="img-item">
     *      <img src="//cdnimg-v2…">…`，网页端也是单独抽出来排在文字下方（最多 3 张）；
     *   3) 表情贴图标记 `_(尤里表情包 [78])`，按 [loadEmojiMap] 查表换图。
     *
     * 顺序照网页端（deleteHtmlStr → replaceEmoji）：先只留文字（`<br>` 留作换行），
     * 实体解码后再 esc，最后在**转义过的文字上**替换表情标记 —— esc 不动
     * `_ ( ) [ ]`，标记能原样匹配，换进去的 `<img>` 也不会被二次转义；
     * 表里查不到的标记直接删干净（网页端同样是 `|| ""`），不留 `_(… […])` 残渣。
     */
    private fun commentContentHtml(raw: String, emojis: Map<String, String>): String {
        if (raw.isBlank()) return ""
        // 上传图先抽出来。src 的值取不到引号字符，塞进属性不会撑破结构；
        // 只认 https（cdnimg-v2 要 Referer，WebView 的 base 就是 gamekee，能过）
        val images = COMMENT_IMG.findAll(raw)
            .mapNotNull { wikiUrl(it.groupValues[1], allowRelative = true) }
            .filter { it.startsWith("https://") }
            .toList()
        val text = decodeEntities(
            raw.replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?s)<!--.*?-->"), "")
                // 只删「像标签的」：`<` 后面得跟字母才当标签。网页端是
                // /<(?!br\s*\/?)[^>]+>/（< 后面什么都吃），用户写
                // 「伤害 < 3 且 > 2」会被吃掉半句；这里收紧到字母开头，
                // 真标签（<div/<img/<span…）照样删干净
                .replace(Regex("</?[a-zA-Z][^>]*>"), "")
        )
        val escaped = esc(text)
        var body = escaped.replace(EMOJI_MARKER) { m ->
            emojis[m.value]?.let { emojiImg(it) } ?: ""
        }
        // 整条评论只有表情：网页端把 40px 放大到 60px，这里跟着放大一档。
        // body 里的 class="c-e" 只会来自上面刚生成的 <img>（用户文字里的引号
        // 已经被 esc 成 &quot;），替换是安全的
        if (ONLY_EMOJI_IMG.matches(body)) body = body.replace("class=\"c-e\"", "class=\"c-e c-e-lg\"")
        val sb = StringBuilder(body.replace("\n", "<br>"))
        if (images.isNotEmpty()) {
            val shown = images.take(COMMENT_IMG_MAX)
            sb.append("<div class=\"c-imgs c-imgs-").append(shown.size).append("\">")
            shown.forEach {
                sb.append("<img src=\"").append(esc(it)).append("\" alt=\"\" loading=\"lazy\">")
            }
            if (images.size > COMMENT_IMG_MAX) {
                sb.append("<span class=\"c-imgs-more\">+").append(images.size - COMMENT_IMG_MAX).append("</span>")
            }
            sb.append("</div>")
        }
        return sb.toString()
    }

    private fun emojiImg(url: String): String =
        "<img class=\"c-e\" src=\"" + esc(url) + "\" alt=\"\" loading=\"lazy\">"

    /**
     * 评论里的 HTML 实体。实体要**在 esc 之前**解掉：`&nbsp;` 得变回空格，
     * 否则 esc 会把 `&` 转成 `&amp;`，页面上原样显示一串 `&nbsp;` 代码。
     * 只认常见名字与数字实体，其余原样留着（宁可显示原文也不乱删字符）。
     */
}

private val COMMENT_ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")
internal fun decodeEntities(s: String): String = COMMENT_ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "nbsp" -> " "
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "amp" -> "&"
            else -> {
                val cp = when {
                    e.startsWith("#x", true) -> e.drop(2).toIntOrNull(16)
                    e.startsWith("#") -> e.drop(1).toIntOrNull()
                    else -> null
                }
                if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
            }
        }
    }

// kotlinx JsonNull is a JsonPrimitive; never read primitive.content from a dynamic field.
internal fun JsonElement?.jsonText(): String? = (this as? JsonPrimitive)?.contentOrNull
    ?.takeUnless { it.trim().equals("null", ignoreCase = true) }
internal fun JsonObject.text(key: String): String? = this[key].jsonText()
internal fun JsonObject.int(key: String): Int? = text(key)?.trim()?.toIntOrNull()
internal fun JsonObject.long(key: String): Long? = text(key)?.trim()?.toLongOrNull()
internal fun JsonObject.double(key: String): Double? = text(key)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
internal fun JsonObject.bool(key: String): Boolean? = when (text(key)?.trim()?.lowercase()) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonArray?.objects(): List<JsonObject> = this?.filterIsInstance<JsonObject>().orEmpty()
internal fun parseJson(text: String?): JsonElement? = try {
    text?.let { Json.parseToJsonElement(it) }
} catch (_: IllegalArgumentException) {
    null
}
internal fun parseObject(text: String?): JsonObject? = parseJson(text) as? JsonObject

internal fun wikiUrl(value: String?, allowRelative: Boolean = false): String? {
    val u = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val url = when {
        u.startsWith("//") -> "https:$u"
        u.startsWith("http://", true) -> "https://${u.substring(7)}"
        u.startsWith("https://", true) -> "https://${u.substring(8)}"
        allowRelative && u.startsWith('/') -> "${GamekeeApi.BASE_URL}$u"
        else -> return null
    }
    val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { return null }
    if (uri.host == null || uri.userInfo != null) return null
    return if (uri.host.equals("gamekee.com", true)) url.replaceFirst(uri.rawAuthority, "www.gamekee.com") else url
}

internal fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;")
internal fun wikiText(s: String): String = esc(s).replace("\n", "<br>")

internal fun StringBuilder.wikiImage(url: String?, cls: String, alt: String = "", lazy: Boolean = false) {
    if (url == null) return
    append("<img class=\"").append(cls).append("\" src=\"").append(esc(url))
        .append("\" alt=\"").append(esc(alt)).append('"')
    if (lazy) append(" loading=\"lazy\"")
    append('>')
}

internal fun StringBuilder.wikiTab(group: String, id: String, label: String, checked: Boolean, panel: StringBuilder.() -> Unit) {
    append("<input class=\"tr\" type=\"radio\" name=\"").append(esc(group))
        .append("\" id=\"").append(esc(id)).append('"')
    if (checked) append(" checked")
    append("><label class=\"tl\" for=\"").append(esc(id)).append("\">").append(esc(label))
        .append("</label><div class=\"tp\">")
    panel()
    append("</div>")
}

internal data class BattleRef(val version: Int, val id: Long)

internal object GamekeeArticleRenderer {
    private val dimension = Regex("""\d+(?:\.\d+)?(?:px|%|em|rem)""")
    private val color = Regex("""#[0-9a-fA-F]{3,8}|rgba?\([\d.,% ]+\)|[a-zA-Z]{3,20}""")

    private fun battleRefs(node: JsonObject?): List<BattleRef> {
        val version = node?.int("version")?.takeIf { it == 2 || it == 3 } ?: return emptyList()
        val ids = node.text("tempId")?.takeIf(String::isNotBlank) ?: node.text("battleIds")
        return ids.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull()?.takeIf { id -> id > 0 } }
            .distinct().map { BattleRef(version, it) }
    }

    fun collectBattleRefs(blocks: JsonArray): Set<BattleRef> = buildSet {
        fun walk(rows: JsonArray?) {
            for (row in rows.objects()) {
                if (row.text("type") == "battle-array") addAll(battleRefs(row.obj("data")))
                walk(row.array("children"))
            }
        }
        walk(blocks)
    }

    fun renderSlate(blocks: JsonArray, articleId: Long, cards: Map<BattleRef, String>): String =
        SlateDocument(articleId, cards).render(blocks)

    private class SlateDocument(val articleId: Long, val cards: Map<BattleRef, String>) {
        var group = 0
        var embed = 0

        fun render(blocks: JsonArray?): String = blocks.objects().joinToString("") { block(it) }

        private fun block(node: JsonObject): String {
            val children = node.array("children")
            val type = node.text("type").orEmpty()
            return when {
                type == "paragraph" -> "<p${blockAttrs(node)}>${inline(children)}</p>"
                type in HEADINGS -> "<h${type.last()}>${inline(children)}</h${type.last()}>"
                type == "divider" -> "<hr>"
                type == "highlight-block" -> {
                    val emoji = node.text("emoji")?.takeIf(String::isNotBlank)?.let { "<span class=\"hl-e\">${esc(it)}</span>" }.orEmpty()
                    "<aside class=\"hl\">$emoji<div>${render(children)}</div></aside>"
                }
                type == "flod" || type == "fold" ->
                    "<details class=\"fold gk-fold\"><summary>${esc(node.text("title").orEmpty().ifBlank { "查看详情" })}</summary>${render(children)}</details>"
                type == "grid" -> "<div class=\"grid\">${render(children)}</div>"
                type == "grid-column" -> {
                    val width = node.text("width")?.takeIf(dimension::matches) ?: "50%"
                    "<div class=\"col\" style=\"flex-basis:$width\">${render(children)}</div>"
                }
                type == "tabs" -> buildString {
                    val name = "wiki_tabs_${group++}"
                    append("<div class=\"tabs gk-tabs\">")
                    children.objects().forEachIndexed { index, tab ->
                        wikiTab(name, "${name}_$index", tab.text("title").orEmpty().ifBlank { "页签${index + 1}" }, index == 0) {
                            append(render(tab.array("children")).ifBlank { "<span class=\"tp-e\">此页签暂无可显示的内容</span>" })
                        }
                    }
                    append("</div>")
                }
                type == "battle-array" -> battleCards(node.obj("data"))
                type == "table" -> "<div class=\"table-scroll\"><table class=\"gktable\"><tbody>${render(children)}</tbody></table></div>"
                type == "table-row" -> "<tr>${render(children)}</tr>"
                type == "table-cell" -> "<td>${render(children)}</td>"
                type == "blockquote" -> "<blockquote>${render(children)}</blockquote>"
                type == "bulleted-list" -> "<ul>${render(children)}</ul>"
                type == "numbered-list" -> "<ol>${render(children)}</ol>"
                type == "list-item" -> "<li>${render(children)}</li>"
                type in INLINE_TYPES || node.text("text") != null -> run(node)
                else -> render(children)
            }
        }

        private fun battleCards(data: JsonObject?): String {
            val refs = battleRefs(data)
            if (refs.isEmpty()) {
                val id = data?.long("tempId")?.takeIf { it > 0 } ?: return ""
                return unavailableBattle(id, "暂不支持此版本的阵容组件")
            }
            return refs.joinToString("\n") { ref ->
                val card = cards[ref]
                if (card == null) GamekeeRepository.BATTLE_UNAVAILABLE_STAMP + unavailableBattle(ref.id, "阵容暂时无法加载，请重新打开文章")
                else GamekeeBattleV3Renderer.forEmbed(card, embed++)
            }
        }

        private fun unavailableBattle(id: Long, reason: String): String =
            "<aside class=\"array-card\"><strong>阵容组件 #$id</strong><div>$reason · " +
                "<a href=\"${GamekeeApi.BASE_URL}/${GamekeeApi.GAME_ALIAS}/$articleId.html\">网页版原文</a></div></aside>"

        private fun inline(children: JsonArray?): String = children.objects().joinToString("", transform = ::run)

        private fun run(node: JsonObject): String = when (node.text("type")) {
            "image" -> buildString {
                val url = wikiUrl(node.text("src"), allowRelative = true) ?: return@buildString
                val width = node.obj("style")?.text("width")?.takeIf(dimension::matches)
                if (width != null) append("<span class=\"wiki-image\" style=\"width:$width\">")
                wikiImage(url, "wiki-img", node.text("alt").orEmpty(), lazy = true)
                if (width != null) append("</span>")
            }
            "link" -> {
                val label = inline(node.array("children"))
                val url = wikiUrl(node.text("url"), allowRelative = true)
                if (url == null) label else "<a href=\"${esc(url)}\">${label.ifBlank { esc(url) }}</a>"
            }
            "mention-doc" -> {
                val label = node.text("content")?.takeIf(String::isNotBlank)
                    ?: node.array("children").objects().firstNotNullOfOrNull { it.text("text")?.takeIf(String::isNotBlank) }
                    ?: "相关攻略"
                val url = wikiUrl(node.text("url"), allowRelative = true)
                if (url == null) esc(label) else "<a class=\"mention-doc\" href=\"${esc(url)}\">&#x1F4C4; ${esc(label)} <span aria-hidden=\"true\">&rsaquo;</span></a>"
            }
            else -> {
                val raw = node.text("text")
                if (raw == null) inline(node.array("children")) else {
                    var content = wikiText(raw)
                    if (node.bool("bold") == true) content = "<strong>$content</strong>"
                    if (node.bool("italic") == true) content = "<em>$content</em>"
                    if (node.bool("underline") == true) content = "<u>$content</u>"
                    val size = node.text("fontSize")?.takeIf(dimension::matches)
                    val ink = node.text("color")?.takeIf(color::matches)
                    val bg = (node.text("bgColor") ?: node.text("background"))?.takeIf(color::matches)
                    if (size == null && ink == null && bg == null) content else buildString {
                        append("<span class=\"wiki-run\" style=\"")
                        if (size != null) append("font-size:$size;")
                        if (ink != null) append("--wiki-source-ink:$ink;")
                        if (bg != null) append("--wiki-source-bg:$bg;")
                        append("\">").append(content).append("</span>")
                    }
                }
            }
        }

        private fun blockAttrs(node: JsonObject): String {
            val align = node.text("textAlign")?.takeIf { it in setOf("left", "right", "center", "justify") }
            return if (align == null) "" else " style=\"text-align:$align\""
        }
    }

    private val HEADINGS = (1..6).map { "header$it" }.toSet()
    private val INLINE_TYPES = setOf("image", "link", "mention-doc")
}

private val LEGACY_EMBEDS = Regex("""(?is)<(script|iframe|style)\b[^>]*>.*?</\1\s*>""")
private val LEGACY_EVENTS = Regex("""(?i)\s+on\w+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""")
private val LEGACY_HTTP = Regex("""(?i)(\bsrc\s*=\s*["'])http://""")
private val LEGACY_STYLE = Regex("""(?i)(\sstyle\s*=\s*)("[^"]*"|'[^']*')""")
private val LEGACY_IMPORTANT = Regex("""(?i)!\s*important""")
private val LEGACY_DOCUMENT_TAG = Regex("""(?i)^<(?:meta|base)(?=[\s/>])""")
private fun sanitizeLegacyHtml(raw: String): String = raw.replace(LEGACY_EMBEDS, "")
    .replace(Regex("""<(?:"[^"]*"|'[^']*'|[^>'"])+>""")) { tag ->
        if (LEGACY_DOCUMENT_TAG.containsMatchIn(tag.value)) return@replace ""
        tag.value.replace(LEGACY_EVENTS, "").replace(LEGACY_HTTP, "$1https://").replace(LEGACY_STYLE) {
            it.groupValues[1] + it.groupValues[2].replace(LEGACY_IMPORTANT, "")
        }
    }

internal fun renderWikiDocument(
    body: String,
    contentVersion: String,
    roles: String? = null,
    commentsHtml: String = ""
): String {
    // The reader enables only the local layout script, never executable content from the Wiki.
    val nonce = UUID.randomUUID()
    return """<!doctype html>
${GamekeeRepository.RENDERER_STAMP}|v=${esc(contentVersion)}${roles?.let { "|roles=${esc(it)}" }.orEmpty()}-->
<html lang="zh-cn">
<head>
<meta charset="utf-8">
<meta id="bd2-wiki-auto-fit-policy" http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-$nonce'; style-src 'unsafe-inline'; img-src https: data:; media-src https:; frame-src 'none'; form-action 'none'; base-uri 'none'">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<style>
$WIKI_CSS
${if ("class=\"bv3-lineup\"" in body || "battle-v2" in body) GamekeeBattleAssets.css else ""}
${if ("class=\"tj-dossier\"" in body) GamekeeDossierRenderer.css else ""}
</style>
<script nonce="$nonce">
$WIKI_SCRIPT
</script>
</head>
<body class="wiki-page"><main class="wiki-content">$body</main>$commentsHtml</body>
</html>"""
}

private val WIKI_SCRIPT = """
(function () {
    var wrapperSelector = '.table-scroll, .bv3-matrix-wrap, .wiki-fit-scroll';
    var blockSelector = '.table-scroll > *, .bv3-matrix-wrap > table, .tj-dossier table, ' +
        '.wiki-content > *, .tp > *, .wiki-fit-scroll > *';
    var previousZoom = new Map();
    var frame = 0;

    function wrapBlock(block, className) {
        var wrapper = document.createElement('div');
        wrapper.className = className;
        block.before(wrapper);
        wrapper.appendChild(block);
        return wrapper;
    }

    function prepareTables() {
        // Legacy editor tables may not have the scroll container produced by the Slate renderer.
        document.querySelectorAll('.wiki-content table').forEach(function (table) {
            if (table.matches('.bv3-matrix') || table.parentElement.closest('table')) return;
            var dossier = table.matches('.tj-dossier table');
            if (!dossier) table.classList.add('gktable');
            if (table.closest(wrapperSelector)) return;
            wrapBlock(table, dossier ? 'wiki-fit-scroll' : 'table-scroll');
        });
    }

    function horizontalSpace(style, left, right) {
        return (parseFloat(style[left]) || 0) + (parseFloat(style[right]) || 0);
    }

    function autoFitNearWidthBlocks() {
        frame = 0;
        previousZoom.forEach(function (zoom, block) {
            block.style.zoom = zoom;
        });
        previousZoom.clear();

        // Contain inner overflow first so nested panels do not scale the same content twice.
        Array.from(document.querySelectorAll(blockSelector)).reverse().forEach(function (block) {
            if (block.matches(wrapperSelector) || !block.getClientRects().length) return;
            var parent = block.parentElement;
            var parentStyle = getComputedStyle(parent);
            var clientWidth = parent.clientWidth - horizontalSpace(parentStyle, 'paddingLeft', 'paddingRight');
            var blockStyle = getComputedStyle(block);
            var borderWidth = Math.max(0, (block.offsetWidth || 0) - block.clientWidth);
            var scrollWidth = block.scrollWidth + borderWidth +
                Math.max(0, horizontalSpace(blockStyle, 'marginLeft', 'marginRight'));
            if (clientWidth <= 0 || scrollWidth <= clientWidth + 1) return;

            // Very wide blocks keep their natural scale and scroll locally.
            if (!parent.matches(wrapperSelector)) wrapBlock(block, 'wiki-fit-scroll');
            if (scrollWidth <= clientWidth * 1.70) {
                previousZoom.set(block, block.style.zoom);
                block.style.zoom = Math.max(0.60, (clientWidth - 1) / scrollWidth);
            }
        });
    }

    function scheduleAutoFit() {
        if (!frame) frame = requestAnimationFrame(autoFitNearWidthBlocks);
    }

    document.addEventListener('DOMContentLoaded', function () {
        prepareTables();
        scheduleAutoFit();
        var page = document.querySelector('.wiki-page');
        if (page && typeof ResizeObserver === 'function') {
            var pageWidth = page.clientWidth;
            new ResizeObserver(function () {
                // Fitting changes page height; only width changes should trigger another pass.
                if (pageWidth === page.clientWidth) return;
                pageWidth = page.clientWidth;
                scheduleAutoFit();
            }).observe(page);
        }
    });
    window.addEventListener('load', scheduleAutoFit);
    window.addEventListener('resize', scheduleAutoFit);
    document.addEventListener('change', scheduleAutoFit);
    document.addEventListener('click', function (event) {
        if (event.target.closest('.gk-tabs-bar')) scheduleAutoFit();
    });
    document.addEventListener('toggle', scheduleAutoFit, true);
    document.addEventListener('load', function (event) {
        if (event.target.tagName === 'IMG') scheduleAutoFit();
    }, true);
})();
""".trimIndent()

// The reader already sets color-scheme on :root. System colors also follow it on older WebViews.
private val WIKI_CSS = """
:root {
    color-scheme: light dark;
    --wiki-page: Canvas; --wiki-text: CanvasText; --wiki-card: Canvas;
    --wiki-soft: Canvas; --wiki-line: GrayText; --wiki-muted: CanvasText;
    --wiki-link: LinkText; --wiki-accent: Highlight; --wiki-on-accent: HighlightText;
    --wiki-gold: CanvasText; --wiki-gold-bg: Canvas; --wiki-board: Canvas;
    --wiki-veil: rgba(10,22,26,.44); --wiki-ink-dark: CanvasText;
    --wiki-glass-fill: rgba(154,181,179,.56); --wiki-glass-rim: var(--wiki-line);
    --wiki-glass-specular: rgba(255,255,255,.65); --wiki-glass-shadow: 0 7px 22px rgba(12,31,36,.12);
    --wiki-aurora-mint: rgba(82,193,164,.28);
    --wiki-aurora-blue: rgba(115,169,229,.20);
    --wiki-aurora-gold: rgba(220,185,112,.16);
}
@supports (color: color-mix(in srgb, Canvas, CanvasText)) {
    :root {
        --wiki-card: color-mix(in srgb, Canvas 97%, CanvasText);
        --wiki-soft: color-mix(in srgb, Canvas 92%, CanvasText);
        --wiki-line: color-mix(in srgb, Canvas 77%, CanvasText);
        --wiki-board: color-mix(in srgb, Canvas 87%, CanvasText);
        --wiki-glass-fill: color-mix(in srgb, var(--wiki-card) 60%, transparent);
        --wiki-veil: color-mix(in srgb, Canvas 36%, transparent);
    }
}
@supports (color: light-dark(white, black)) {
    :root {
        --wiki-page: light-dark(#fbfcfa,#151c21); --wiki-text: light-dark(#1b292d,#e3eced);
        --wiki-card: light-dark(#fff,#1c272e); --wiki-soft: light-dark(#eaf1ef,#26363e);
        --wiki-line: light-dark(#cbdad7,#42555e); --wiki-muted: light-dark(#536970,#a8bdc4);
        --wiki-link: light-dark(#125c69,#9adfe5); --wiki-accent: light-dark(#165c62,#a7e4db);
        --wiki-on-accent: light-dark(#fff,#102b2d); --wiki-gold: light-dark(#815014,#f4cc79);
        --wiki-gold-bg: light-dark(#fff2d7,#3f3423); --wiki-board: light-dark(#e4edeb,#25353e);
        --wiki-ink-dark: #c6e1e8;
        --wiki-veil: light-dark(rgba(228,242,237,.26),rgba(10,22,26,.46));
        --wiki-glass-fill: light-dark(rgba(247,255,251,.60),rgba(30,45,54,.58));
        --wiki-glass-rim: light-dark(rgba(72,122,115,.25),rgba(142,184,193,.22));
        --wiki-glass-specular: light-dark(rgba(255,255,255,.96),rgba(186,239,235,.33));
        --wiki-aurora-mint: light-dark(rgba(82,193,164,.28),rgba(46,127,112,.38));
        --wiki-aurora-blue: light-dark(rgba(115,169,229,.20),rgba(68,121,184,.26));
        --wiki-aurora-gold: light-dark(rgba(220,185,112,.16),rgba(145,110,53,.22));
    }
}
*, *::before, *::after { box-sizing: border-box; }
html { font-size: clamp(12.5px, 3.6vw, 15px); scrollbar-gutter: stable; }
html, body {
    margin: 0; padding: 0; width: 100%; max-width: 100%; overflow-x: hidden; overflow-x: clip;
    -webkit-text-size-adjust: 100%; text-size-adjust: 100%;
}
.wiki-page {
    padding: 8px clamp(8px, 2.5vw, 14px) 36px;
    background-color: var(--wiki-page);
    background-image: radial-gradient(ellipse 86% 61% at 8% 4%, var(--wiki-aurora-mint), transparent),
                      radial-gradient(ellipse 66% 56% at 98% 41%, var(--wiki-aurora-blue), transparent),
                      radial-gradient(ellipse 76% 49% at 21% 100%, var(--wiki-aurora-gold), transparent);
    background-attachment: fixed;
    color: var(--wiki-text); overflow-wrap: anywhere;
    font: 1rem/1.62 'Noto Sans SC','PingFang SC','Microsoft YaHei',sans-serif;
}
.wiki-content, .cmt { max-width: 960px; margin-inline: auto; min-width: 0; }
.wiki-page img { max-width: 100%; height: auto; border-radius: 6px; vertical-align: middle; }
.wiki-page :is(video, audio, pre) { max-width: 100%; }
.wiki-page pre { white-space: pre-wrap; }
.wiki-page p { margin: .55em 0; }
.wiki-page p:empty { min-height: .4em; }
.wiki-page a { color: var(--wiki-link); }
.wiki-page h1, .wiki-page h2, .wiki-page h3 { line-height: 1.3; }
.wiki-page hr { border: 0; border-top: 1px solid var(--wiki-line); margin: 1.2em 0; }
.wiki-page blockquote { margin: .75em 0; padding: 4px 10px; border-left: 3px solid var(--wiki-line); }
.wiki-image { display: inline-block; max-width: 100%; }
.wiki-run { color: inherit; background-color: transparent; }
@supports (color: light-dark(white, black)) {
    .wiki-run { color: light-dark(var(--wiki-source-ink,currentColor),var(--wiki-ink-dark));
                background-color: light-dark(var(--wiki-source-bg,transparent),transparent); }
}
/* Give legacy inline palettes a readable surface and ink. */
.wiki-content [style*="background" i]:not(.gk-semantic) {
    background: var(--wiki-soft) !important; color: var(--wiki-text) !important;
}
.wiki-content [style*="color:" i]:not(.gk-semantic), .wiki-content font[color] { color: inherit !important; }
.wiki-page [style*="width" i] { max-width: 100% !important; }
.wiki-page [style*="min-width" i] { min-width: 0 !important; }
.wiki-page table[style*="width" i]:not(.bv3-matrix), .wiki-page col[style], .wiki-page colgroup[style],
.wiki-page table[width], .wiki-page col[width], .wiki-page colgroup[width] {
    width: 100% !important; min-width: 0 !important; max-width: 100% !important;
}
.wiki-page td[style], .wiki-page th[style], .wiki-page td[width], .wiki-page th[width] {
    width: auto !important; min-width: 0 !important; white-space: normal !important;
}
.wiki-page .table-scroll, .wiki-page .wiki-fit-scroll {
    overflow-x: auto; -webkit-overflow-scrolling: touch; max-width: 100%; min-width: 0;
    overscroll-behavior-x: contain;
}
.wiki-page .table-scroll { margin: .8em 0; }
.wiki-page .gktable {
    width: 100%; max-width: 100%; border-collapse: collapse; table-layout: auto; text-align: start;
}
.wiki-page .gktable td, .wiki-page .gktable th {
    border: 1px solid var(--wiki-line); min-width: 0; padding: 6px 6px; font-size: .82rem; line-height: 1.45;
    vertical-align: middle; word-break: break-word; overflow-wrap: anywhere;
}
.gktable th { background: var(--wiki-soft); color: var(--wiki-text); text-align: start; }
.wiki-page .gktable img { max-width: min(160px, 100%); }
.wiki-page .hl, .wiki-page .fold, .wiki-page .gk-fold, .wiki-page .array-card {
    margin: .8em 0; padding: 10px 12px; border: 1px solid var(--wiki-line);
    background: var(--wiki-card); color: var(--wiki-text); border-radius: 14px; min-width: 0;
}
.wiki-page :is(.fold, .gk-fold, .gk-tabs, .table-scroll, .tj-card, .tj-overview, .tj-costume-head,
               .bv3-card, .bv2-card, .bv3-matrix-wrap, .bv3-dialog) {
    background: var(--wiki-glass-fill);
    border: 1px solid var(--wiki-glass-rim);
    border-top-color: var(--wiki-glass-specular); border-left-color: var(--wiki-glass-specular);
    box-shadow: var(--wiki-glass-shadow);
    -webkit-backdrop-filter: blur(20px) saturate(165%);
    backdrop-filter: blur(20px) saturate(165%);
}
.wiki-page :is(.fold, .gk-fold, .gk-tabs, .table-scroll, .tj-card, .tj-overview, .tj-costume-head) { border-radius: 18px; }
/* A filter creates a containing block; let an open lineup modal stay fixed to the viewport. */
.wiki-page :is(.fold, .gk-fold, .gk-tabs, .table-scroll):has(.bv3-modal-toggle:checked) {
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
}
@supports not selector(:has(*)) {
    .wiki-page :is(.fold, .gk-fold, .gk-tabs, .table-scroll) {
        -webkit-backdrop-filter: none;
        backdrop-filter: none;
    }
}
.wiki-page .gk-tabs { padding: 8px; min-width: 0; }
.gk-tabs-bar {
    display: flex; flex-wrap: wrap; gap: 6px; align-items: center; min-width: 0; max-width: 100%;
    white-space: normal;
}
.gk-tabs-bar > :is(button, a, label) { padding: 5px 10px; font-size: .78rem; max-width: 100%; }
.wiki-page .hl { display: flex; gap: 8px; background: var(--wiki-soft); border-inline-start: 4px solid var(--wiki-accent); }
.hl-e { flex: none; }
.wiki-page .array-card { background: var(--wiki-gold-bg); color: var(--wiki-gold); }
.fold > summary, .b-v2-round > summary { list-style: none; cursor: pointer; font-weight: 700; }
.fold > summary::-webkit-details-marker, .b-v2-round > summary::-webkit-details-marker { display: none; }
.fold > summary::before, .b-v2-round > summary::before {
    content: '\203A'; display: inline-block; margin-inline-end: 8px;
    color: var(--wiki-link); transition: transform .18s ease-out;
}
.fold[open] > summary::before, .b-v2-round[open] > summary::before { transform: rotate(90deg); }
@media (prefers-reduced-motion: reduce) { .fold > summary::before, .b-v2-round > summary::before { transition: none; } }
.grid { display: flex; gap: 10px; flex-wrap: wrap; margin: .6em 0; }
.col { flex: 1 1 40%; min-width: min(140px, 100%); max-width: 100%; }
.wiki-page .mention-doc, .wiki-page .mention {
    display: inline-flex; align-items: center; gap: 6px; max-width: 100%; background: var(--wiki-soft);
    color: var(--wiki-link); border-radius: 999px; padding: 2px 10px; text-decoration: none; font-weight: 650;
}
.tabs { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin: 10px 0; }
.tabs > .tr { display: none; }
.wiki-page .tabs > .tl, .wiki-page .bv3-team-label {
    order: 1; display: inline-flex; align-items: center; justify-content: center;
    min-height: 34px; max-width: 100%; padding: 4px 10px; border-radius: 999px;
    border: 1px solid var(--wiki-line); background: var(--wiki-soft) !important;
    color: var(--wiki-text) !important; font-size: .84em; line-height: 1.25; cursor: pointer;
}
.wiki-page .tabs > .tr:checked + .tl {
    background: var(--wiki-accent) !important; color: var(--wiki-on-accent) !important;
    border-color: var(--wiki-accent); font-weight: 750;
}
.tabs > .tp { display: none; order: 2; width: 100%; flex-basis: 100%; min-width: 0; margin-top: 8px; }
.tabs > .tr:checked + .tl + .tp { display: block; }
.tp-e { font-size: .86em; color: var(--wiki-muted); }
.wiki-chip {
    display: inline-flex; align-items: center; gap: 4px; background: var(--wiki-soft); color: var(--wiki-text);
    min-width: 0; max-width: 100%; border-radius: 999px; padding: 3px 8px; font-size: .86rem; line-height: 1.3;
}
.wiki-chip.is-accent { background: var(--wiki-accent); color: var(--wiki-on-accent); font-weight: 700; }
.wiki-chip.is-gold { background: var(--wiki-gold-bg); color: var(--wiki-gold); font-weight: 750; }
.wiki-chip img { width: 17px; height: 17px; object-fit: contain; flex: none; }
.cmt { border-top: 1px solid var(--wiki-line); margin-top: 1.8em; padding-top: .75em; }
.cmt-h { font-weight: 750; margin-bottom: .4em; }
.c-i { display: flex; gap: 10px; padding: .6em 0; border-bottom: 1px solid var(--wiki-line); }
.wiki-page .c-av { width: 32px; height: 32px; border-radius: 50%; flex: none; object-fit: cover; background: var(--wiki-soft); }
.c-b { flex: 1; min-width: 0; }
.c-u, .c-m, .c-more, .c-imgs-more { font-size: .8em; color: var(--wiki-muted); }
.c-to { color: var(--wiki-gold); }
.c-t { margin: .1em 0; }
.c-more { text-align: center; padding: .6em 0; }
.wiki-page .c-e { width: 2.5em; height: 2.5em; margin: 0 2px; object-fit: contain; }
.wiki-page .c-e-lg { width: 3.75em; height: 3.75em; }
.c-imgs { display: flex; flex-wrap: wrap; gap: 6px; align-items: flex-start; margin-top: .35em; }
.c-imgs-1 img { max-width: 64%; }
.c-imgs-2 img { max-width: 48%; }
.c-imgs-3 img { max-width: 31%; }
""".trimIndent()

internal object GamekeeDossierRenderer {
    private data class Cell(val kind: String = "", val value: String = "") {
        val text: String get() = value.takeIf { kind.isEmpty() || kind == "text" || kind == "link" }.orEmpty()
        fun media(type: String): String? = if (kind == type) wikiUrl(value, allowRelative = true) else null
    }

    private data class Row(val cells: List<Cell>) {
        val label: String get() = get(0).text
        val blank: Boolean get() = cells.none { it.value.isNotEmpty() }
        val text: String get() = cells.drop(1).firstNotNullOfOrNull { it.text.takeIf(String::isNotEmpty) }.orEmpty()
        val image: String? get() = cells.drop(1).firstNotNullOfOrNull { it.media("image") }
        operator fun get(index: Int): Cell = cells.getOrNull(index) ?: Cell()
    }

    private class Sheet(val rows: List<Row>) {
        fun row(label: String): Row? = rows.firstOrNull { it.label == label }
        fun text(label: String): String = row(label)?.text.orEmpty()
        fun image(label: String): String? = row(label)?.image
        fun after(label: String): List<Row> {
            val start = rows.indexOfFirst { it.label == label }
            return if (start < 0) emptyList() else rows.drop(start + 1).takeWhile { !it.blank }
        }
    }

    private data class Costume(val tab: Int, val name: String, val sheet: Sheet)
    private data class Rating(val tier: String, val description: String, val tags: List<String>, val advice: String)

    private fun sheet(data: JsonArray?): Sheet = Sheet(data.orEmpty().mapNotNull { raw ->
        val cells = raw as? JsonArray ?: return@mapNotNull null
        Row(cells.map { cell ->
            val obj = cell as? JsonObject
            Cell(obj?.text("type").orEmpty(), obj?.text("value")?.trim().orEmpty())
        })
    })

    fun render(inner: String): String {
        val root = parseObject(inner) ?: return "<p class=\"tp-e\">图鉴数据暂不可用</p>"
        val base = sheet(root.array("baseData"))
        val styleData = root.array("styleData")
        if (styleData.isNullOrEmpty() && base.rows.firstOrNull { !it.blank }?.label != "角色名称") {
            return ordinaryTable(base)
        }
        val costumes = styleData.orEmpty().mapIndexedNotNull { index, el ->
            val style = el as? JsonObject ?: return@mapIndexedNotNull null
            val rows = sheet(style.array("data"))
            if (rows.rows.none { !it.blank }) return@mapIndexedNotNull null
            val name = rows.text("服装名称").ifBlank { style.text("name").orEmpty().ifBlank { "服装 ${index + 1}" } }
            Costume(index + 1, name, rows)
        }
        return buildString {
            append("<article class=\"tj-dossier\">")
            overview(base)
            append("<div class=\"tabs tj-style-tabs\">")
            wikiTab("tj_style_group", "tj_style_0", "📋 基础属性与专武", true) { basePanel(base) }
            for (outfit in costumes) {
                wikiTab("tj_style_group", "tj_style_${outfit.tab}", "👗 ${outfit.name}", false) { costumePanel(outfit) }
            }
            append("</div></article>")
        }
    }

    private fun ordinaryTable(sheet: Sheet): String = buildString {
        append("<div class=\"table-scroll\"><table class=\"gktable\"><tbody>")
        sheet.rows.filterNot(Row::blank).forEach { row ->
            append("<tr>")
            for (cell in row.cells) {
                append("<td>")
                when (cell.kind) {
                    "image" -> wikiImage(cell.media("image"), "wiki-img")
                    "video", "audio", "link" -> wikiUrl(cell.value, allowRelative = true)?.let {
                        append("<a href=\"").append(esc(it)).append("\">查看媒体</a>")
                    }
                    else -> append(wikiText(cell.text))
                }
                append("</td>")
            }
            append("</tr>")
        }
        append("</tbody></table></div>")
    }

    private fun StringBuilder.overview(base: Sheet) {
        val names = base.row("角色名称")
        val primary = names?.text.orEmpty().ifBlank { "角色档案" }
        val english = names?.get(2)?.text.orEmpty().takeUnless { it == primary }.orEmpty()
        val star = base.text("星级").firstOrNull(Char::isDigit)?.digitToInt()?.coerceIn(0, 6) ?: 0
        append("<header class=\"tj-overview\">")
        wikiImage(base.image("角色头像"), "tj-avatar", primary, lazy = false)
        append("<div class=\"tj-identity\"><div class=\"tj-kicker\">角色图鉴 <span> / </span> DOSSIER</div><h1>")
            .append(esc(primary)).append("</h1>")
        if (english.isNotBlank()) append("<p class=\"tj-english\">").append(esc(english)).append("</p>")
        if (star > 0) append("<div class=\"tj-stars\" aria-label=\"").append(star).append("星\">")
            .append("★".repeat(star)).append("</div>")
        append("<div class=\"tj-chips\">")
        val element = base.text("元素属性")
        val damage = base.text("攻击属性")
        chip(element, base.image("元素属性") ?: GamekeeBattleAssets.attrIcon(element).ifEmpty { null }, "is-gold")
        chip(damage, base.image("攻击属性") ?: GamekeeBattleAssets.damageIcon(damage).ifEmpty { null })
        base.row("攻击目标")?.let { chip(it.text.ifBlank { "目标" }, it.image) }
        (base.row("击退") ?: base.row("击退方向"))?.let { chip(it.text.ifBlank { "击退" }, it.image) }
        chip(base.text("角色定位"), tone = "is-accent")
        append("</div></div></header>")
    }

    private fun StringBuilder.basePanel(base: Sheet) {
        var displayed = false
        val stats = base.after("面板").filter { row -> row.label in PANEL_STATS || row.label.endsWith("属性伤害") }
        if (stats.isNotEmpty()) {
            displayed = true
            val titles = listOf("属性", "1级", "100级", "满刻印觉醒")
            section("等级面板", "01 / ATTRIBUTES") {
                append("<table class=\"tj-stats\"><thead><tr>")
                titles.forEach { append("<th scope=\"col\">").append(it).append("</th>") }
                append("</tr></thead><tbody>")
                for (row in stats) {
                    append("<tr><th scope=\"row\">").append(esc(row.label)).append("</th>")
                    for (index in 1..3) append("<td>").append(esc(row[index].text.ifBlank { "—" })).append("</td>")
                    append("</tr>")
                }
                append("</tbody></table>")
            }
        }
        val equip = base.text("装备名称")
        val equipIcon = base.image("装备图案")
        val exclusive = base.text("专用能力")
        val primary = listOf("基本能力1", "基本能力2").mapNotNull { field -> base.text(field).takeIf(String::isNotBlank) }
        if (equip.isNotBlank() || equipIcon != null || exclusive.isNotBlank() || primary.isNotEmpty()) {
            displayed = true
            section("专属装备", "02 / EXCLUSIVE") {
                append("<div class=\"tj-equip\">")
                wikiImage(equipIcon, "tj-equip-art", equip)
                append("<div><h3>").append(esc(equip.ifBlank { "专武" })).append("</h3><div class=\"tj-chips\">")
                chip(base.text("穿戴位置"))
                if (exclusive.isNotBlank()) chip("专用 · $exclusive", tone = "is-gold")
                append("</div>")
                primary.forEachIndexed { index, value -> append("<p class=\"tj-equip-stat\">基本能力 ").append(index + 1)
                    .append(" <strong>").append(esc(value)).append("</strong></p>") }
                append("</div></div>")
            }
        }
        val imprint = base.after("刻印")
        val sideBySide = base.row("刻印")?.get(2)?.text == "觉醒"
        val awake = if (sideBySide) imprint else base.after("觉醒")
        val boosts = listOf(
            "刻印" to boosts(imprint, 0),
            "觉醒" to boosts(awake, if (sideBySide) 2 else 0)
        ).filter { it.second.isNotEmpty() }
        if (boosts.isNotEmpty()) {
            displayed = true
            section("刻印与觉醒", "03 / UPGRADES") {
                append("<div class=\"tj-pair\">")
                for ((label, entries) in boosts) {
                    append("<div class=\"tj-mini\"><h3>").append(label).append("</h3><dl class=\"tj-facts\">")
                    for ((stat, value) in entries) fact(stat, value)
                    append("</dl></div>")
                }
                append("</div>")
            }
        }
        val talent = base.text("天赋名称")
        if (talent.isNotBlank()) {
            displayed = true
            section("角色天赋", "04 / TALENT") {
                append("<h3>").append(esc(talent)).append("</h3><dl class=\"tj-facts\">")
                for (label in TALENT_RANKS) fact(label, base.text(label))
                append("</dl>")
            }
        }
        if (!displayed) append("<p class=\"tp-e\">暂无基础属性与装备资料</p>")
        lore(base)
    }

    private fun boosts(rows: List<Row>, col: Int): List<Pair<String, String>> = rows.mapNotNull { row ->
        val label = row[col].text
        val value = row[col + 1].text
        if (label.isBlank() || value.isBlank() || label == "觉醒") null else label to value
    }

    private fun StringBuilder.costumePanel(outfit: Costume) {
        val sheet = outfit.sheet
        val rating = rating(sheet)
        val graduation = sheet.text("服装毕业破度").let { raw ->
            val count = BREAK_VALUE.matchEntire(raw)?.groupValues?.get(1)
            if (count == null) raw else "+$count"
        }
        val art = sheet.image("服装完整立绘") ?: sheet.image("服装立绘")
        append("<div class=\"tj-costume-head\">")
        if (art != null) {
            append("<figure class=\"tj-costume-frame\">")
            wikiImage(art, "tj-costume-art", outfit.name)
            append("</figure>")
        }
        append("<div class=\"tj-costume-info\"><div class=\"tj-kicker\">COSTUME / ")
            .append(outfit.tab.toString().padStart(2, '0')).append("</div><h2>").append(esc(outfit.name)).append("</h2>")
        append("<div class=\"tj-chips\">")
        if (rating.tier.isNotBlank()) append("<span class=\"tj-tier gk-semantic\">").append(esc(rating.tier)).append("</span>")
        chip(sheet.text("服装类别"))
        if (graduation.isNotBlank()) chip("毕业 $graduation", tone = "is-gold")
        chip(rating.advice, tone = "is-accent")
        append("</div>")
        if (rating.description.isNotBlank()) append("<strong class=\"tj-strength\">").append(esc(rating.description)).append("</strong>")
        if (rating.tags.isNotEmpty()) {
            append("<div class=\"tj-chips\">")
            rating.tags.forEach { chip(it) }
            append("</div>")
        }
        append("</div></div>")
        skill(sheet, outfit.tab, graduation)
        bursts(sheet)
        potentials(sheet)
        evaluate(sheet)
        lore(sheet)
    }

    private fun rating(sheet: Sheet): Rating {
        val index = sheet.rows.indexOfFirst { it.label.startsWith("服装梯度") }
        if (index < 0) return Rating("", "", emptyList(), "")
        val row = sheet.rows[index]
        // The live editor stores six column captions in one row, and their values in the next.
        val header = row.cells.any { it.text.startsWith("强度描述") || it.text.startsWith("强度标签") || it.text.startsWith("抽取建议") }
        val values = if (header) sheet.rows.getOrNull(index + 1) ?: Row(emptyList()) else row
        if (!header) return Rating(row.text, sheet.text("强度描述"),
            (1..3).map { sheet.text("强度标签$it") }.filter(String::isNotBlank), sheet.text("抽取建议"))
        fun columns(prefix: String): List<String> = row.cells.indices.filter { row[it].text.startsWith(prefix) }
            .map { values[it].text }.filter(String::isNotBlank).distinct()
        return Rating(values.label, columns("强度描述").firstOrNull().orEmpty(), columns("强度标签"),
            columns("抽取建议").firstOrNull().orEmpty())
    }

    private fun StringBuilder.skill(sheet: Sheet, tab: Int, graduation: String) {
        val levels = sheet.rows.filter { row -> (BREAK_LEVEL.matches(row.label) || row.label in MAX_LEVELS) &&
            row.cells.drop(1).any { it.value.isNotBlank() } }.distinctBy(Row::label)
        val name = sheet.text("技能名称")
        val icon = sheet.image("技能图标")
        if (levels.isEmpty() && name.isBlank() && icon == null) return
        val headers = sheet.row("技能效果")
        val range = column(headers, 1, "技能范围", "范围")
        val sp = column(headers, 2, "SP消耗", "消耗SP", "SP")
        val cd = column(headers, 3, "CD", "冷却")
        val effects = column(headers, 4, "效果", "技能描述", "描述")
        val recovery = column(headers, -1, "回复SP", "恢复SP")
        section("技能详情", "SKILL / 破度对比") {
            append("<div class=\"tj-skill-head\">")
            wikiImage(icon, "tj-skill-icon", name)
            append("<div><h3>").append(esc(name.ifBlank { "服装技能" })).append("</h3><div class=\"tj-chips\">")
            sheet.row("目标")?.let { if (it.image != null || it.text.isNotBlank()) chip(it.text.ifBlank { "目标" }, it.image) }
            sheet.row("击退")?.let { if (it.image != null || it.text.isNotBlank()) chip(it.text.ifBlank { "击退" }, it.image) }
            append("</div></div></div>")
            if (levels.isNotEmpty()) {
                val active = levels.indexOfLast { it.label in MAX_LEVELS }.takeIf { it >= 0 } ?: levels.lastIndex
                val group = "tj_skill_$tab"
                append("<div class=\"tabs tj-skill-tabs\">")
                levels.forEachIndexed { index, row ->
                    val label = if (row.label == graduation) "${row.label} ★" else row.label
                    wikiTab(group, "${group}_$index", label, index == active) {
                        append("<div class=\"tj-skill-panel\"><div class=\"tj-skill-metrics\">")
                        wikiImage(row[range].media("image"), "tj-range", "技能范围")
                        append("<div class=\"tj-chips\">")
                        if (row[sp].text.isNotBlank()) chip("SP 消耗 ${row[sp].text}", tone = "is-accent")
                        if (row[cd].text.isNotBlank()) chip("CD ${row[cd].text} 回合")
                        if (row[recovery].text.isNotBlank()) chip("SP 回复 ${row[recovery].text}")
                        append("</div></div>")
                        if (row[effects].text.isNotBlank()) append("<p>").append(effect(row[effects].text)).append("</p>")
                        append("</div>")
                    }
                }
                append("</div>")
            }
        }
    }

    private fun column(header: Row?, default: Int, vararg names: String): Int {
        val match = header?.cells?.indexOfFirst { cell ->
            val title = cell.text.replace(" ", "")
            names.any { title.equals(it, ignoreCase = true) }
        }
        return match?.takeIf { it >= 0 } ?: default
    }

    private fun StringBuilder.bursts(sheet: Sheet) {
        val rows = sheet.rows.filter { BURST_LABEL.matches(it.label) && it.cells.drop(1).any { cell -> cell.value.isNotBlank() } }
        if (rows.isEmpty()) return
        val headers = sheet.row("爆发")
        val sp = column(headers, 1, "消耗SP", "SP消耗", "SP")
        val effect = column(headers, 2, "爆发效果", "效果")
        val range = column(headers, 3, "范围改变", "技能范围")
        section("爆发效果", "BURST") {
            append("<ul class=\"tj-effects\">")
            for (row in rows) {
                append("<li><div class=\"tj-chips\">")
                chip("BURST ${row.label.last()}", tone = "is-gold")
                if (row[sp].text.isNotBlank()) chip("消耗 SP ${row[sp].text}")
                append("</div>")
                wikiImage(row[range].media("image"), "tj-potential-icon", "爆发范围")
                if (row[effect].text.isNotBlank()) append("<p>").append(effect(row[effect].text)).append("</p>")
                append("</li>")
            }
            append("</ul>")
        }
    }

    private fun StringBuilder.potentials(sheet: Sheet) {
        val rows = sheet.rows.filter { POTENTIAL_LABEL.matches(it.label) && it.cells.drop(1).any { c -> c.value.isNotBlank() } }
        val abilities = listOf("共享能力值", "绑定能力值").mapNotNull { field ->
            sheet.text(field).takeIf(String::isNotBlank)?.let { field to it }
        }
        if (rows.isEmpty() && abilities.isEmpty()) return
        val header = sheet.row("技能潜力")
        val desc = column(header, 1, "潜力描述", "潜能描述")
        val example = column(header, 5, "潜力描述（图片）", "潜能描述（图片）")
        val icon = column(header, 6, "潜力图标（图片）", "潜能图标（图片）")
        section("潜能解放", "POTENTIAL") {
            if (rows.isNotEmpty()) {
                append("<ul class=\"tj-effects\">")
                for (row in rows) {
                    append("<li class=\"tj-potential\">")
                    wikiImage(row[icon].media("image"), "tj-potential-icon")
                    append("<div><strong>").append(esc(row.label)).append("</strong>")
                    if (row[desc].text.isNotBlank()) append("<p>").append(effect(row[desc].text)).append("</p>")
                    wikiImage(row[example].media("image"), "tj-potential-icon", "潜能范围变化")
                    append("</div></li>")
                }
                append("</ul>")
            }
            if (abilities.isNotEmpty()) {
                append("<div class=\"tj-pair\">")
                for ((label, value) in abilities) {
                    append("<div class=\"tj-mini\"><h3>").append(label).append("</h3><div class=\"tj-chips\">")
                    value.split('；', ';', '\n').map(String::trim).filter(String::isNotEmpty).forEach { chip(it) }
                    append("</div></div>")
                }
                append("</div>")
            }
        }
    }

    private fun StringBuilder.evaluate(sheet: Sheet) {
        for (row in sheet.rows.filter { it.label == "角色评测" || it.label == "服装评测" }) {
            val url = wikiUrl(row[1].text, allowRelative = true) ?: continue
            append("<a class=\"tj-eval-card\" href=\"").append(esc(url)).append("\">")
            wikiImage(row.image, "tj-eval-art")
            append("<span><small>📖 查看详细服装测评</small><strong>")
                .append(esc(row[2].text.ifBlank { "服装测评" })).append("</strong></span><b aria-hidden=\"true\">&rsaquo;</b></a>")
        }
    }

    private fun StringBuilder.lore(sheet: Sheet) {
        val intro = sheet.text("服装简介")
        val facts = sheet.rows.filter { (it.label in LORE_FIELDS || RUMOR_LABEL.matches(it.label)) && it.text.isNotBlank() }
        val voice = sheet.rows.filter { VOICE_LABEL.matches(it.label) && (it.text.isNotBlank() || it[2].media("audio") != null) }
        if (facts.isEmpty() && voice.isEmpty() && intro.isBlank()) return
        append("<details class=\"fold tj-lore\"><summary>📜 角色背景档案与语音台词</summary>")
        if (intro.isNotBlank()) append("<blockquote>").append(wikiText(intro)).append("</blockquote>")
        append("<dl class=\"tj-facts\">")
        facts.forEach { fact(it.label, it.text) }
        append("</dl>")
        if (voice.isNotEmpty()) {
            append("<h3>语音台词</h3><dl class=\"tj-facts\">")
            for (line in voice) {
                append("<dt>").append(esc(line.label)).append("</dt><dd>").append(wikiText(line.text))
                line[2].media("audio")?.let { append("<audio controls preload=\"none\" src=\"").append(esc(it)).append("\"></audio>") }
                append("</dd>")
            }
            append("</dl>")
        }
        append("</details>")
    }

    private fun StringBuilder.fact(label: String, value: String) {
        if (value.isNotBlank()) append("<dt>").append(esc(label)).append("</dt><dd>").append(wikiText(value)).append("</dd>")
    }

    private fun StringBuilder.chip(label: String, image: String? = null, tone: String = "") {
        if (label.isBlank() && image == null) return
        append("<span class=\"wiki-chip").append(if (tone.isNotEmpty()) " $tone" else "").append("\">")
        wikiImage(image, "tj-chip-img")
        append(esc(label)).append("</span>")
    }

    private fun StringBuilder.section(heading: String, mark: String, body: StringBuilder.() -> Unit) {
        append("<section class=\"tj-card\"><div class=\"tj-kicker\">").append(mark).append("</div><h2>").append(heading).append("</h2>")
        body()
        append("</section>")
    }

    private fun effect(raw: String): String = PERCENT.replace(wikiText(raw)) { "<strong class=\"tj-percent\">${it.value}</strong>" }

    private val PANEL_STATS = setOf("生命力", "攻击力", "魔法力", "致命率", "致命伤害", "暴击率", "暴击伤害", "防御力", "魔法抵抗", "属性抵抗")
    private val TALENT_RANKS = listOf("新手", "进阶", "高手", "达人", "传说")
    private val LORE_FIELDS = setOf("年龄", "身高", "生日", "所属", "职位", "所属/职位", "兴趣", "喜欢的东西", "讨厌的东西", "珍爱的东西", "传闻")
    private val MAX_LEVELS = setOf("满破满潜力", "满破满潜能", "满破满潜")
    private val BREAK_LEVEL = Regex("""[+＋]\s*[0-5]""")
    private val BREAK_VALUE = Regex("""[+＋]?\s*([0-5])""")
    private val PERCENT = Regex("""[+\-−]?\d+(?:\.\d+)?\s*[%％]""")
    private val BURST_LABEL = Regex("""爆发\s*[1-3]""")
    private val POTENTIAL_LABEL = Regex("""潜[力能]\s*[1-3]""")
    private val RUMOR_LABEL = Regex("""传闻\s*\d+""")
    private val VOICE_LABEL = Regex("""语音\s*\d+""")

    val css = """
.tj-dossier { width: 100%; max-width: 760px; min-width: 0; margin-inline: auto; }
.tj-overview, .tj-costume-head {
    display: flex; align-items: center; gap: clamp(10px, 3vw, 20px); min-width: 0;
    padding: clamp(10px, 3vw, 20px);
}
.tj-overview .tj-avatar { width: clamp(64px, 22vw, 122px); aspect-ratio: 3/4; object-fit: cover; align-self: start;
    flex: none; border: 1px solid var(--wiki-line); border-radius: 11px; background: var(--wiki-soft); }
.tj-identity, .tj-costume-info { flex: 1; min-width: 0; }
.tj-kicker { font: 700 .72rem/1.3 Georgia,'Noto Serif SC',serif; letter-spacing: .12em; color: var(--wiki-muted); }
.tj-kicker span { color: var(--wiki-gold); }
.tj-overview h1 { margin: 4px 0 0; font: 750 clamp(1.28rem, 5.8vw, 2.28rem)/1.2 'Noto Serif SC',Georgia,serif; }
.tj-overview .tj-english { font: italic 1.07rem/1.3 Georgia,serif; margin: 4px 0; color: var(--wiki-muted); }
.tj-stars { color: var(--wiki-gold); letter-spacing: .15em; margin: 4px 0; }
.tj-chips { display: flex; flex-wrap: wrap; gap: 5px; align-items: center; min-width: 0; }
.tj-card { width: 100%; min-width: 0; padding: clamp(10px, 2.8vw, 18px); margin: 10px 0; }
.tj-card h2, .tj-costume-info h2 { font-size: 1.28rem; margin: 4px 0 10px; }
.tj-card h3, .tj-lore h3 { font-size: 1rem; margin: 0 0 6px; }
.tj-stats, .tj-equip, .tj-skill-panel { width: 100%; min-width: 0; font-size: .82rem; }
.tj-stats { border-collapse: separate; border-spacing: 0; table-layout: fixed; font-variant-numeric: tabular-nums; }
.wiki-page .tj-stats th, .wiki-page .tj-stats td { border: 0; border-bottom: 1px solid var(--wiki-line) !important;
    padding: 6px 3px; min-width: 0; font-size: .82rem; line-height: 1.45; text-align: center; overflow-wrap: anywhere; }
.tj-stats th:first-child { width: 31%; text-align: start; }
.tj-stats thead th { background: var(--wiki-soft); }
.tj-stats th:last-child, .tj-stats td:last-child { background: var(--wiki-gold-bg); color: var(--wiki-gold); font-weight: 750; }
.tj-pair { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: 7px; }
.tj-mini, .tj-skill-panel, .tj-effects li { padding: 9px; background: var(--wiki-soft); border-radius: 10px; min-width: 0; }
.tj-mini, .tj-effects li { font-size: .82rem; }
.tj-mini .wiki-chip, .tj-skill-panel .wiki-chip:not(.is-accent) { background: var(--wiki-card); }
.tj-facts { display: grid; grid-template-columns: minmax(0,2fr) minmax(0,3fr); gap: 5px 8px; margin: 8px 0; }
.tj-facts dt { color: var(--wiki-muted); font-size: .9em; }
.tj-facts dd { margin: 0; }
.tj-equip, .tj-skill-head, .tj-skill-metrics { display: flex; align-items: center; gap: 10px; min-width: 0; }
.tj-equip > div, .tj-skill-head > div, .tj-skill-metrics > div, .tj-potential > div { flex: 1; min-width: 0; }
.tj-equip .tj-equip-art { width: 76px; height: 88px; object-fit: contain; background: var(--wiki-soft); flex: none; }
.tj-equip-stat { color: var(--wiki-muted); font-size: .84em; }
.tj-equip-stat strong { color: var(--wiki-text); }
.tj-costume-frame { margin: 0; text-align: center; flex: 0 1 47%; min-width: 0; }
.tj-costume-frame .tj-costume-art { max-height: 320px; width: 100%; object-fit: contain; border-radius: 12px; }
.tj-tier { display: inline-block; border-radius: 8px; padding: 2px 9px; font: 800 1.5rem/1.2 Georgia,serif;
    color: var(--wiki-gold); background: var(--wiki-gold-bg); border: 1px solid var(--wiki-gold); }
.tj-strength { display: block; font-size: .93rem; margin: 8px 0 5px; }
.tj-skill-head .tj-skill-icon { width: 46px; height: 46px; object-fit: contain; flex: none; }
.tj-skill-metrics .tj-range { width: 72px; height: 72px; object-fit: contain; flex: none; }
.tj-percent { color: var(--wiki-gold); font-weight: 800; }
.tj-effects { display: grid; gap: 6px; list-style: none; padding: 0; margin: 0 0 8px; }
.tj-effects li p { margin: 5px 0 0; }
.tj-potential { display: flex; align-items: center; gap: 9px; }
.tj-effects .tj-potential-icon { width: 38px; height: 38px; object-fit: contain; flex: none; }
.wiki-page .tj-eval-card { display: flex; align-items: center; gap: 10px; padding: 9px 12px;
    border: 1px solid var(--wiki-line); border-radius: 12px; background: var(--wiki-soft); color: var(--wiki-link) !important;
    text-decoration: none; }
.tj-eval-card span { flex: 1; min-width: 0; }
.tj-eval-card small, .tj-eval-card strong { display: block; }
.tj-eval-card .tj-eval-art { width: 62px; height: 48px; object-fit: cover; flex: none; }
.tj-lore { font-size: .9em; }
.tj-lore audio { display: block; width: min(100%,260px); height: 36px; margin: 4px 0; }
    """.trimIndent()
}
