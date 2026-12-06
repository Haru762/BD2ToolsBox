package com.bd2toolsbox.data.repository

import com.bd2toolsbox.feature.guides.render.GuideHtmlRenderer
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamekeeRepositoryParseTest {

    @Test
    fun wikiCacheRebuildsPreViewportFitPages() {
        val html = renderWikiDocument("<p>Guide</p>", contentVersion = "42", roles = "catalog-1")
        assertTrue(html.startsWith("<!doctype html>\n<!--renderer:v11|v=42|roles=catalog-1-->"))
        assertEquals("v11_", GamekeeRepository.BATTLE_CACHE_PREFIX)
        assertEquals("catalog-1", GamekeeRepository.catalogRevision(html))
        assertTrue(GamekeeRepository.canReuseArticle(html, "42", "catalog-1"))
        assertFalse(GamekeeRepository.canReuseArticle(html.replace("renderer:v11", "renderer:v10"), "42", "catalog-1"))
    }

    @Test
    fun wikiDocumentUsesFixedAuroraAndBackdropGlass() {
        val html = renderWikiDocument(renderBattleV3(5), contentVersion = "42")
        assertTrue(html.contains("background-image: radial-gradient("))
        assertTrue(html.contains("background-attachment: fixed;"))
        assertTrue(html.contains("-webkit-backdrop-filter: blur(20px) saturate(165%);"))
        assertTrue(html.contains("\n    backdrop-filter: blur(20px) saturate(165%);"))
        assertTrue(html.contains("border-top-color: var(--wiki-glass-specular);"))
        assertTrue(html.contains("border-left-color: var(--wiki-glass-specular);"))
        assertTrue(html.contains(":has(.bv3-modal-toggle:checked) {\n    -webkit-backdrop-filter: none;"))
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
        assertTrue(GuideHtmlRenderer.isWikiAutoFitDocument(html))

        val scriptNonce = requireNotNull(Regex("""<script nonce="([a-f0-9-]+)">""").find(html)).groupValues[1]
        val policy = html.indexOf("script-src 'nonce-$scriptNonce'")
        assertTrue(policy in 0 until html.indexOf("<script"))
    }

    @Test
    fun wikiDocumentFitsNearWidthTablesAndContentOnLayoutChanges() {
        val html = renderWikiDocument("<p>Guide</p>", contentVersion = "42")
        assertTrue(html.contains("font-size: clamp(12.5px, 3.6vw, 15px);"))
        assertTrue(html.contains("padding: 8px clamp(8px, 2.5vw, 14px) 36px;"))
        assertTrue(html.contains("font: 1rem/1.62"))
        assertTrue(html.contains("autoFitNearWidthBlocks"))
        listOf(".table-scroll > *", ".bv3-matrix-wrap > table", ".tj-dossier table", ".wiki-content > *", ".tp > *").forEach {
            assertTrue("Missing fit candidate: $it", html.contains(it))
        }
        assertTrue(html.contains("scrollWidth <= clientWidth + 1"))
        assertTrue(html.contains("scrollWidth <= clientWidth * 1.70"))
        assertTrue(html.contains("Math.max(0.60, (clientWidth - 1) / scrollWidth)"))
        assertTrue(html.contains("new ResizeObserver("))
        assertTrue(html.contains(".observe(page)"))
        assertTrue(html.contains("document.addEventListener('DOMContentLoaded'"))
        assertTrue(html.contains("window.addEventListener('load', scheduleAutoFit)"))
        assertTrue(html.contains("document.addEventListener('change', scheduleAutoFit)"))
        assertTrue(html.contains("if (event.target.tagName === 'IMG') scheduleAutoFit();\n    }, true);"))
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
        assertTrue(html.contains("grid-template-columns: repeat(5, minmax(0, 1fr)); gap: .36rem"))
        assertTrue(html.contains("""class="bv3-matrix-wrap" style="--bv3-round-count:5""""))
        assertTrue(html.contains("table-layout: fixed; border-collapse: collapse; width: 100%"))
        assertTrue(html.contains("--bv3-role-width: 3.85rem; --bv3-round-width: 3.15rem"))
        assertTrue(html.contains("min-width: var(--bv3-round-width)"))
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
