package com.bd2toolsbox.data.repository

import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamekeeBattleV3RendererTest {
    @Test fun drawerAndNestedTabsHaveUniqueControlsEvenWhenTheEmbedRepeats() {
        val card = GamekeeBattleV3Renderer.render(858, battle, catalog)
        val blocks = parseJson("""[
            {"type":"tabs","children":[{"title":"甲","children":[{"type":"battle-array","data":{"version":3,"tempId":858}}]},
            {"title":"乙","children":[{"type":"battle-array","data":{"version":"3","tempId":null,"battleIds":"858"}}]}]}
        ]""") as JsonArray
        val html = GamekeeArticleRenderer.renderSlate(blocks, 733349, mapOf(BattleRef(3, 858) to card))

        assertTrue(html.contains("class=\"bv3-modal-toggle\" id=\"bv3_m_858_e0\""))
        assertTrue(html.contains("class=\"bv3-modal-toggle\" id=\"bv3_m_858_e1\""))
        assertEquals(2, Regex("class=\"bv3-open-btn\"").findAll(html).count())
        assertEquals(2, Regex("class=\"bv3-close-btn\"").findAll(html).count())
        val ids = Regex("""\bid="([^"]+)"""").findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(ids.toSet().size, ids.size)
        Regex("""\bfor="([^"]+)"""").findAll(html).forEach { assertTrue(it.groupValues[1] in ids) }
        val radioGroups = Regex("""<input[^>]*type="radio"[^>]*>""").findAll(html).groupBy {
            requireNotNull(Regex("""name="([^"]+)"""").find(it.value)).groupValues[1]
        }
        radioGroups.values.forEach { assertEquals(1, it.count { input -> input.value.contains(" checked>") }) }
        assertTrue(html.contains("2队"))
        assertFalse(html.contains("onclick", ignoreCase = true))
        assertFalse(html.contains("<script", ignoreCase = true))
    }

    @Test fun modesUseRealSlotsSkillArtAndTeamLocalEquipment() {
        val html = GamekeeBattleV3Renderer.render(858, battle, catalog)
        assertTrue(html.contains("https://www.gamekee.com/zsca2/tj/999002.html?style=2"))
        assertTrue(html.contains("class=\"bv3-roster\""))
        assertTrue(html.contains("站位与出手"))
        assertTrue(html.contains("全回合服装轴"))
        assertTrue(html.contains("练度与配装"))
        val tactics = html.substringAfter("class=\"bv3-tactics\"").substringBefore("fold bv3-skill-notes")
        assertTrue(tactics.indexOf("bv3-action-column") in 1 until tactics.indexOf("bv3-board-column"))
        assertTrue(tactics.indexOf("圣剑附魔") < tactics.indexOf("普通攻击"))
        assertTrue(tactics.contains(Regex("data-slot=\"5\" title=\"新角色\"")))
        assertEquals((1..12).toList(), Regex("data-slot=\"(\\d+)\"").findAll(tactics).map { it.groupValues[1].toInt() }.toList())
        assertTrue(tactics.contains("class=\"bv3-board-range\" src=\"https://example.invalid/range.png\""))
        assertTrue(tactics.contains("剩余 0 SP"))
        assertTrue(tactics.contains("技能消耗 4 SP"))
        assertTrue(tactics.contains("首回合备注 &lt;试炼&gt;"))
        assertTrue(html.contains("第3回合") && html.contains("第5回合"))
        assertTrue(html.contains("调站位") && html.contains("调顺序"))

        val matrix = html.substringAfter("<table class=\"bv3-matrix\">", "").substringBefore("</table>")
        assertTrue(matrix.contains("scope=\"row\" class=\"bv3-matrix-role\""))
        assertTrue(matrix.contains("https://example.invalid/skill.png"))
        assertTrue(matrix.contains("bv3-action-tile is-burst"))
        assertTrue(matrix.contains("BURST 3") && matrix.contains("+5"))
        assertTrue(matrix.contains("连携 2") && matrix.contains("待机"))
        assertTrue(html.contains("刻印 9/10"))
        assertTrue(html.contains("专武 · 暴伤+80%") && html.contains("精炼武器"))
        assertEquals(1, Regex("精炼武器").findAll(html).count())
        assertFalse(Regex("\\bnull\\b").containsMatchIn(html))
    }

    @Test fun missingRoundSkinCanUseRosterButUnknownOwnedCostumesDoNotGuessATab() {
        val payload = requireNotNull(parseObject("""{
            "team":[[{"name_code":"999002-2","level":5}]],
            "content":[{"memberRoundInfos":[{"member":[
                {"content_id":999002,"currentSkin":{"name_code":null},"actionType":"skills","choose_burst":1}
            ]}]}],
            "panel":{"999002":{"costumeList":[
                {"id":15,"nameCn":"暂未收录的服装"}, {"id":16,"name_code":"999002-8","nameCn":"有编号的新服装"}
            ]}}
        }"""))
        val html = GamekeeBattleV3Renderer.render(858, payload, catalog)
        val openingRound = html.substringAfter("class=\"bv3-actions\"").substringBefore("</ol>")
        assertTrue(openingRound.contains("https://example.invalid/skill.png"))
        assertTrue(openingRound.contains("999002.html?style=2"))
        assertTrue(openingRound.contains("BURST 1"))
        val loadouts = html.substringAfter("class=\"bv3-loadouts\"")
        assertTrue(loadouts.contains("class=\"bv3-costume\" href=\"https://www.gamekee.com/zsca2/tj/999002.html\"><span>暂未收录的服装"))
        assertTrue(loadouts.contains("class=\"bv3-costume\" href=\"https://www.gamekee.com/zsca2/tj/999002.html?style=8\"><span>有编号的新服装"))
        assertFalse(loadouts.contains("?style=1"))
    }

    @Test fun guildUsesAllTwentyFiveCellsAndCssDoesNotPushTabsPastTheirPanels() {
        val guild = battle.toMutableMap().apply { put("type", requireNotNull(parseJson("3"))) }
        val html = GamekeeBattleV3Renderer.render(858, kotlinx.serialization.json.JsonObject(guild), catalog)
        assertTrue(html.contains("bv3-board-5"))
        assertTrue(html.contains("data-slot=\"25\""))
        val css = GamekeeBattleAssets.css
        assertTrue(css.contains("position: fixed; inset: 0; z-index: 9999; overflow-y: auto"))
        assertTrue(css.contains(".bv3-modal-toggle:checked ~ .bv3-modal"))
        assertTrue(css.contains("position: sticky; top: 0"))
        assertTrue(css.contains("grid-template-columns: clamp(3.8rem,16vw,5.4rem) minmax(0, 1fr);"))
        assertTrue(css.contains("grid-template-columns: repeat(5, minmax(0, 1fr))"))
        assertTrue(css.contains("aspect-ratio: 3/4"))
        assertTrue(css.contains("position: sticky; left: 0; z-index: 3"))
    }

    private val catalog = requireNotNull(GamekeeBattleRoleCatalog.parse("""{
        "role":[{"star":"5星","children":[null,{"id":201,"content_id":999002,"name":"新角色","attr":null,
        "icon":"//example.invalid/base.png","skin":[{"name":"圣剑附魔","name_code":"999002-2","icon":"//example.invalid/role.png",
        "skill_icon":"//example.invalid/skill.png","skill_cast_icon":null,"skills":{"strengthen":[null,
        {"name":"+5","sp":"4","cd":"1","desc":"造成300%伤害","image":"//example.invalid/range.png"}]}}]}]}],
        "pet":null
    }"""))

    private val battle = requireNotNull(parseObject("""{
        "type":2,"title":"魔兽标准轴","desc":"保留备注","user":{"username":"作者","avatar":null},
        "team":[[{"name_code":"999002-2","level":"5","avatar":null},{"name":"连携助手","content_id":999010}],
                [{"name":"第二队角色","content_id":999011,"avatar":"//example.invalid/other.png"}]],
        "panel":{"999002":{"charInfo":{"level":100},"awakeInfo":{"isAwake":true,"imprintSlot1Level":9,"imprintSlot2Level":10},
        "costumeList":[{"id":1,"nameCn":"圣剑附魔","level":5,"skillPotentialNum":3}],
        "equipmentList":[{"name":"精炼武器","privateOption":[{"charStatType":6,"charStatValue":0.8,"charStatIsPercent":true}]}]}},
        "content":[{"roundTotal":2,"memberRoundInfos":[
          {"spRemaining":0,"remark":"首回合备注 <试炼>","member":[
             {"content_id":999010,"uniqueKey":null,"memberIndex":1,"memberPosition":0,"actionType":"damage"},
             {"content_id":999002,"currentSkin":{"name_code":"999002-2"},"currentLevel":5,"memberIndex":0,"memberPosition":4,
              "actionType":"skills","choose_burst":3,"firstRoundEnabled":true}]},
          {"member":[{"content_id":999002,"currentSkin":{"name_code":"999002-2"},"memberIndex":1,"memberPosition":10,
                      "actionType":"chain","chainCount":2},
                     {"content_id":999010,"memberIndex":0,"memberPosition":0,"actionType":"not"}]}]},
          {"memberRoundInfos":[{"member":[{"content_id":999011,"memberIndex":0,"memberPosition":1,"actionType":"not"}]}]}]
    }"""))

    @Test fun bundledV240ResolvesCostumeNamesByCodeNotPanelOrder() {
        val bundled = GamekeeBattleRoleCatalog.load()
        val skin = bundled.skin("626508-2")
        assertNotNull(skin)
        assertEquals("纯白圣诞", skin?.skin?.name)
        assertEquals(2, skin?.skin?.styleTab)
    }
}
