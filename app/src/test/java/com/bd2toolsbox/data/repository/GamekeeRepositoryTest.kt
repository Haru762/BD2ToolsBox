package com.bd2toolsbox.data.repository

import android.content.Context
import com.bd2toolsbox.data.cache.GuideCacheStore
import com.bd2toolsbox.data.model.GuideArticle
import com.bd2toolsbox.data.remote.GamekeeApi
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GamekeeRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun tableEditorUsesTheLiveCmsRowsWithoutExposingTheirTemplate() {
        val html = GamekeeDossierRenderer.render(characterFixture())
        listOf(
            "<header class=\"tj-overview\"", "神圣悠丝缇亚", "Sacred Justia", "★★★★★", "后方一格",
            "id=\"tj_style_0\" checked>", "id=\"tj_style_1\">", "id=\"tj_style_2\">", "纯白圣诞",
            "满刻印觉醒", "2364", "米斯特汀", "攻击力45%", "天赋示例", "觉醒", "光属性伤害",
            "https://cdn.invalid/full-art.png", "T0", "毕业 +4", "必抽", "通用高爆发c", "最亲民",
            "信实之剑", "+4 ★", "id=\"tj_skill_1_2\" checked>", "SP 消耗 5", "CD 1 回合",
            "<strong class=\"tj-percent\">300%</strong>", "w_98/h_98/max.png", "BURST 1", "潜力3", "potential-range.png",
            "共享能力值", "绑定能力值", "神UT服装测评", "class=\"tj-eval-card\" href=\"https://www.gamekee.com/zsca2/626509.html\"",
            "角色背景档案与语音台词", "我不会再逃避", "最后的女武神后裔"
        ).forEach { assertTrue("missing $it", html.contains(it)) }
        listOf("服装梯度（4字符）", "强度标签1（3字符）", "SP数据抓取", "live2D文件", "cdn.invalid/preview.png", "href=\"11111", ">null<").forEach {
            assertFalse("template leaked into dossier: $it", html.contains(it))
        }
        assertTrue(html.indexOf("tj-overview") < html.indexOf("tj_style_0"))
        assertFalse(html.contains("checked>\n<label", ignoreCase = true))
    }

    @Test fun contentEditorTypeCanComeFromTheCdnAndDossierDeepLinkDoesNotChangeCachedDefault() = runBlocking {
        val context = context()
        val store = GuideCacheStore(context)
        val api = mockk<GamekeeApi>(relaxed = true)
        val cdn = "https://cdn.invalid/content.json?v=626508"
        every { api.getJson("https://www.gamekee.com/v1/content/detail/626508") } returns
            """{"data":{"title":"神圣悠丝缇亚","editor_type":null,"content_cdn":"$cdn","comment_count":0}}"""
        every { api.getJson(cdn, true) } returns buildJsonObject {
            put("editor_type", 3)
            put("content", characterFixture())
        }.toString()
        val repository = GamekeeRepository(context, api, store)
        val article = GuideArticle(626508, "旧标题", "", null, 0, 0, preferredStyleTab = 2)
        val linked = repository.loadArticleDetail(article)
        assertTrue(linked.html.contains("id=\"tj_style_2\" checked>"))
        assertFalse(linked.html.contains("id=\"tj_style_0\" checked>"))
        val cached = repository.loadArticleDetail(article.copy(preferredStyleTab = 0))
        assertTrue(cached.html.contains("id=\"tj_style_0\" checked>"))
        assertTrue(cached.fromCache)
        assertEquals("神圣悠丝缇亚", cached.article.title)
        verify(exactly = 1) { api.getJson(cdn, true) }
    }

    @Test fun ordinaryCmsAndSlateTablesAreScrollableAndNullIsNotAValue() {
        val plain = GamekeeDossierRenderer.render("""{"baseData":[null,[$T, {"type":"image","value":null},{"type":"text","value":"<内容>"}]], "styleData":null}""")
        assertTrue(plain.startsWith("<div class=\"table-scroll\"><table class=\"gktable\">"))
        assertTrue(plain.contains("&lt;内容&gt;"))
        assertFalse(plain.contains("<img"))
        val raw = parseJson("""[null,{"type":"table","children":[{"type":"table-row","children":[{"type":"table-cell","children":[
            {"type":"paragraph","children":[null,{"text":null,"bold":null},{"type":"image","src":null},
            {"text":"表格正文","color":null}, {"type":"mention-doc","content":null,"url":"/zsca2/626509.html","children":[{"text":"相关测评"}]}]}
        ]}]}]}]""") as JsonArray
        val html = GamekeeArticleRenderer.renderSlate(raw, 42, emptyMap())
        assertTrue(html.contains("<div class=\"table-scroll\"><table class=\"gktable\"><tbody><tr><td>"))
        assertTrue(html.contains("class=\"mention-doc\" href=\"https://www.gamekee.com/zsca2/626509.html\""))
        assertTrue(html.contains("表格正文"))
        assertFalse(html.contains("null"))
        assertFalse(html.contains("<img"))
    }

    @Test fun versionElevenChecksTheCacheHeaderNotAnAccidentalMatchInBody() {
        val context = context()
        val repo = GamekeeRepository(context, mockk(), GuideCacheStore(context))
        val html = repo.renderArticleDocument("正文", 0, emptyList(), "123", "catalog-a", emptyMap())
        assertTrue(html.contains("<!--renderer:v11|v=123|roles=catalog-a-->"))
        assertTrue(GamekeeRepository.canReuseArticle(html, "123", "catalog-a"))
        assertFalse(GamekeeRepository.canReuseArticle(html, "12", "catalog-a"))
        assertFalse(GamekeeRepository.canReuseArticle(html, "123", "catalog-b"))
        assertFalse(GamekeeRepository.canReuseArticle(html.replace("renderer:v11", "renderer:v10")))
        assertFalse(GamekeeRepository.canReuseArticle("<p>$html</p>"))
        assertFalse(GamekeeRepository.canReuseArticle(html + GamekeeRepository.BATTLE_UNAVAILABLE_STAMP, "123", "catalog-a"))
        assertTrue(GamekeeRepository.canReuseArticle(html + GamekeeRepository.BATTLE_UNAVAILABLE_STAMP))
        assertEquals("v11_", GamekeeRepository.BATTLE_CACHE_PREFIX)
        assertTrue(html.contains(".tabs { display: flex; flex-wrap: wrap;"))
        assertTrue(html.contains(".tabs > .tr { display: none; }"))
        assertTrue(html.contains("order: 1; display: inline-flex"))
        assertTrue(html.contains(".tabs > .tp { display: none; order: 2; width: 100%; flex-basis: 100%; min-width: 0;"))
        assertTrue(html.contains(".tabs > .tr:checked + .tl + .tp { display: block; }"))
        assertTrue(html.contains("[style*=\"background\" i]:not(.gk-semantic)"))
    }

    @Test fun clearingArticlesAlsoDropsLineupFragmentsButKeepsNavigation() {
        val context = context()
        val cache = GuideCacheStore(context)
        assertTrue(cache.writeAtomic(cache.articleFile(7), "cached article"))
        assertTrue(cache.writeAtomic(cache.battleFile("v10_3_8"), "legacy"))
        assertTrue(cache.writeAtomic(cache.battleFile("v11_3_8"), "cached embed"))
        assertTrue(cache.writeAtomic(cache.treeFile, "categories"))
        GamekeeRepository(context, mockk(), cache).clearArticleCache()
        assertFalse(cache.articleDir.exists())
        assertFalse(cache.battleDir.exists())
        assertTrue(cache.treeFile.isFile)
    }

    @Test fun searchHasMoreUsesTheRawPageSizeAndCdkIgnoresBlankCodes() {
        val emptyRows = List(GamekeeRepository.PAGE_SIZE - 1) { "null" }
        val result = GamekeeRepository.parseSearchPage("""{"data":[${emptyRows.joinToString()},
            {"id":"5","title":"可读标题","summary":null,"thumb":null,"updated_at":"bad","comment_count":null}]}""")
        assertEquals(1, result.articles.size)
        assertTrue(result.hasMore)
        assertNull(result.articles.single().thumb)
        assertEquals("", result.articles.single().summary)
        assertEquals(0L, result.articles.single().updatedAt)
        assertFalse(GamekeeRepository.parseSearchPage("""{"data":[{"id":1,"title":null}]}""").hasMore)

        val items = GamekeeRepository.parseCdk("""{"data":[null,{"code":null},{"code":"   "},{"code":"NULL"},
            {"code":"last","content":"expired","end_at":10},{"code":" A  ","content":null,"end_at":null},
            {"code":"first","end_at":"50"},{"code":"a"}]}""", now = 11)
        assertEquals(listOf("FIRST", "A", "LAST"), items.map { it.code })
        assertEquals("", items[1].reward)
        assertEquals(listOf(false, false, true), items.map { it.expired })
    }

    @Test fun roleCatalogRefreshUsesRefererAndWritesAnAtomicSnapshotWithBundleFallback() = runBlocking {
        val context = context()
        val bundled = GamekeeBattleRoleCatalog.load()
        val cache = File(context.cacheDir, GamekeeBattleRoleCatalog.ONLINE_CACHE_PATH)
        val api = mockk<GamekeeApi>()
        val fresh = """{"role":[{"children":[{"content_id":990099,"name":"在线新角色","skin":[{"name_code":"990099-1","name":"新服装","icon":null}]}]}]}"""
        try {
            GamekeeBattleRoleCatalog.clearOnlineCache(context)
            cache.parentFile!!.mkdirs()
            cache.writeText("{broken")
            assertEquals(bundled.revision, GamekeeBattleRoleCatalog.load(context).revision)
            every { api.getJson(GamekeeBattleRoleCatalog.ONLINE_URL, true) } returns fresh
            GamekeeBattleRoleCatalog.refreshInBackground(context, api)
            val online = withTimeout(5000) {
                var snapshot = GamekeeBattleRoleCatalog.load(context)
                while (snapshot.role(990099) == null) {
                    delay(10)
                    snapshot = GamekeeBattleRoleCatalog.load(context)
                }
                snapshot
            }
            assertNotEquals(bundled.revision, online.revision)
            assertEquals("新服装", online.skin("990099-1")?.skin?.name)
            assertNull(online.skin("990099-1")?.skin?.icon)
            assertEquals("神圣悠丝缇亚", online.role(626508)?.name)
            assertEquals(fresh, cache.readText())
            verify(exactly = 1) { api.getJson(GamekeeBattleRoleCatalog.ONLINE_URL, true) }
        } finally {
            GamekeeBattleRoleCatalog.clearOnlineCache(context)
        }
    }

    private fun context(): Context = mockk<Context>().also {
        every { it.cacheDir } returns temp.root
        every { it.externalCacheDir } returns null
    }

    private fun characterFixture(): String {
        val base = rows(
            row("角色名称", "神圣悠丝缇亚", "Sacred Justia", null), row("角色头像", image("avatar.png")),
            row("星级", "5星"), row("元素属性", "光", image("light.png")), row("攻击属性", "物理", image("physical.png")),
            row("攻击目标", "最前方", image("target.png")), row("击退", "后方一格", image("repel.png")), row("角色定位", "输出"),
            row("面板", "1级", "100级", "满刻印觉醒"), row("生命力", "121", "2121", "2364"), row("光属性伤害", "50%", "50%", "60%"), row(""),
            row("装备名称", "米斯特汀"), row("装备图案", image("weapon.png")), row("穿戴位置", "武器"), row("专用能力", "攻击力45%"),
            row("基本能力1", "攻击力37"), row("基本能力2", "致命伤害50%"), row("天赋名称", "天赋示例"), row("高手", "获得加成"),
            row("刻印", "", "觉醒"), row("攻击力", "34", "光属性伤害", "10%")
        )
        val first = rows(
            row("服装名称", "找回的命运"), row("服装类别", null, "", "", "原皮"),
            row("服装立绘", image("preview.png")), row("服装完整立绘", image("full-art.png")), row("", "live2D文件"),
            row("服装简介", "不再犹豫"), row("年龄", "16岁"), row("所属/职位", "最后的女武神后裔"), row("传闻1", "天使在眼前"),
            row("技能名称", "信实之剑"), row("技能图标", image("skill.png")), row("目标", image("target.png")), row("击退", image("repel.png")),
            row("技能效果", "技能范围", "SP消耗", "CD", "效果"),
            row("+0", image("w_98/h_98/zero.png"), "6", "3", "造成150%物理伤害"), row("+4", null, "5", "1", "造成300%物理伤害"),
            row("满破满潜力", image("w_98/h_98/max.png"), "5", "1", "造成300%伤害，额外增加150%"),
            row("爆发", "消耗SP", "爆发效果"), row("爆发1", "2", "额外伤害量+80%"), row("爆发2", null, null),
            row("共享能力值", "攻击力：5.2%"), row("绑定能力值", "生命力：17%；攻击力：52%"),
            row("语音1", "我不会再逃避", media("audio", "line.mp3")),
            row("技能潜力", "潜力描述", "SP数据抓取", "", "", "潜力描述（图片）", "潜力图标（图片）"),
            row("潜力3", null, null, null, null, image("potential-range.png"), image("potential.png")),
            row("角色评测", "https://www.gamekee.com/zsca2/626509.html", "神UT服装测评", image("eval.png")),
            row("服装毕业破度", "+4"), row("服装梯度（4字符）", "强度描述（7字符）", "强度标签1（3字符）", "强度标签2（3字符）", "强度标签3（3字符）", "抽取建议（3字符）"),
            row("T0", "通用高爆发c", "全环境", "大范围", "最亲民", "必抽")
        )
        val second = rows(row("服装名称", "纯白圣诞"), row("服装评测", "11111", "占位用"))
        return buildJsonObject {
            put("baseData", base)
            put("styleData", JsonArray(listOf(buildJsonObject { put("data", first) }, buildJsonObject { put("data", second) })))
        }.toString()
    }

    private fun rows(vararg row: JsonArray) = JsonArray(row.toList())
    private fun row(vararg values: Any?) = JsonArray(values.map { value -> when (value) {
        null -> JsonNull
        is JsonElement -> value
        else -> buildJsonObject { put("type", "text"); put("value", value.toString()) }
    } })
    private fun image(file: String) = media("image", file)
    private fun media(kind: String, file: String) = buildJsonObject { put("type", kind); put("value", "//cdn.invalid/$file") }

    private companion object { const val T = """{"type":"text","value":"普通栏"}""" }
}
