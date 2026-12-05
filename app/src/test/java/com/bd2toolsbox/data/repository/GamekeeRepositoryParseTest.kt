package com.bd2toolsbox.data.repository

import com.bd2toolsbox.feature.guides.render.GuideHtmlRenderer
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamekeeRepositoryParseTest {

    @Test
    fun wikiCacheRebuildsPreMobileLayoutPages() {
        val html = renderWikiDocument("<p>Guide</p>", contentVersion = "42", roles = "catalog-1")
        assertTrue(html.startsWith("<!doctype html>\n<!--renderer:v9|v=42|roles=catalog-1-->"))
        assertEquals("v9_", GamekeeRepository.BATTLE_CACHE_PREFIX)
        assertEquals("catalog-1", GamekeeRepository.catalogRevision(html))
        assertTrue(GamekeeRepository.canReuseArticle(html, "42", "catalog-1"))
        assertFalse(GamekeeRepository.canReuseArticle(html.replace("renderer:v9", "renderer:v8"), "42", "catalog-1"))
    }

    @Test
    fun slateTablesEmitCompactRulesAndLocalAutoFit() {
        val blocks = parseJson("""
            [{"type":"table","children":[{"type":"table-row","children":[
                {"type":"table-cell","children":[{"type":"paragraph","children":[{"text":"Damage"}]}]}
            ]}]}]
        """.trimIndent()) as JsonArray
        val body = GamekeeArticleRenderer.renderSlate(blocks, articleId = 1, cards = emptyMap())
        val html = renderWikiDocument(body, contentVersion = "42")

        assertTrue(html.contains("""<div class="table-scroll"><table class="gktable">"""))
        assertFalse(html.contains("min-width: 108px"))
        assertTrue(html.contains("min-width: 0; padding: 6px 6px; font-size: .82rem"))
        assertTrue(html.contains("autoFitNearWidthBlocks"))
        assertTrue(html.contains("scroll <= width * 1.28"))
        assertTrue(GuideHtmlRenderer.isWikiAutoFitDocument(html))

        val scriptNonce = requireNotNull(Regex("""<script nonce="([a-f0-9-]+)">""").find(html)).groupValues[1]
        val policy = html.indexOf("script-src 'nonce-$scriptNonce'")
        assertTrue(policy in 0 until html.indexOf("<script"))
        assertTrue(html.contains("addEventListener('change'"))
    }

    @Test
    fun battleDocumentEmitsFiveMemberRostersAndCompactMatrix() {
        val v3 = renderBattleV3(5)
        val v2Members = (1..10).joinToString(",") { """{"name":"V2 actor $it"}""" }
        val v2 = GamekeeBattleV2Renderer.render(
            2,
            requireNotNull(parseObject("""{"content":{"roundInfos":[{"ourSortData":[$v2Members]}]}}""")),
            emptyCatalog()
        )
        val html = renderWikiDocument(v3 + v2, contentVersion = "42")

        assertEquals(5, portraitCount(v3, "bv3-roster"))
        assertEquals(10, portraitCount(v2, "bv2-roster"))
        assertTrue(html.contains(".bv3-roster, .bv2-roster"))
        assertTrue(html.contains("grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 5px"))
        assertTrue(html.contains("""class="bv3-matrix-wrap" style="--bv3-round-count:5""""))
        assertTrue(html.contains("table-layout: fixed; border-collapse: collapse; width: 100%"))
        assertTrue(html.contains("--bv3-role-width: 54px"))
        assertTrue(html.contains("padding: 4px 3px; min-width: 44px"))
        assertTrue(renderBattleV3(9).contains("""class="bv3-matrix-wrap is-wide""""))
    }

    private fun portraitCount(html: String, rosterClass: String): Int {
        val roster = html.substringAfter("""<div class="$rosterClass">""", "").substringBefore("</div>")
        return Regex("""class="bv3-portrait """).findAll(roster).count()
    }

    private fun renderBattleV3(roundCount: Int): String {
        val members = (1..5).joinToString(",") {
            """{"uniqueKey":"actor-$it","name":"Member $it","memberPosition":$it}"""
        }
        val rounds = List(roundCount) { """{"member":[$members],"spRemaining":12}""" }.joinToString(",")
        val data = requireNotNull(parseObject("""{"content":[{"memberRoundInfos":[$rounds]}]}"""))
        return GamekeeBattleV3Renderer.render(1, data, emptyCatalog())
    }

    private fun emptyCatalog() = GamekeeBattleRoleCatalog.Snapshot(
        "fixture", emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap()
    )
}
