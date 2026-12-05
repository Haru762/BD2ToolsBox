package com.bd2toolsbox.data.repository

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** v2 模板的纯 HTML 渲染；不依赖 Android，便于用接口夹具做回归测试。 */
internal object GamekeeBattleV2Renderer {
    fun render(battleId: Long, data: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot = GamekeeBattleRoleCatalog.load()): String {
        val raw = requireNotNull(data["content"]) { "v2 阵容缺少 content" }
        val content = raw as? JsonObject ?: requireNotNull(parseObject(raw.jsonText())) { "v2 阵容 content 不是对象" }
        val roundInfos = requireNotNull(content.array("roundInfos")) { "v2 阵容缺少回合" }
        require(roundInfos.size > 0) { "v2 阵容回合为空" }

        // 魔兽模式的 roundInfos 外面还套着队伍，每队有自己的 roundInfos / spSetting。
        val grouped = roundInfos.any { it is JsonObject && (it).array("roundInfos") != null }
        val groups = if (grouped) roundInfos.map {
            require(it is JsonObject) { "v2 队伍数据异常" }
            it
        } else listOf(content)
        val title = data.text("title").ifBlank { content.text("title") }
            .ifBlank { "阵容组件 #$battleId" }
        val modal = "bv3_m_v2_$battleId"
        val out = StringBuilder("<section class=\"bv3-lineup\">")
        out.append("<input type=\"checkbox\" class=\"bv3-modal-toggle\" id=\"").append(modal).append("\">")
        out.append("<article class=\"bv3-summary battle-v2\"><header class=\"bv3-summary-head\"><div class=\"bv3-heading\">")
            .append("<div class=\"bv3-kicker\">经典阵容 <span> / </span> V2</div><h3>").append(esc(title)).append("</h3></div>")
            .append("<label class=\"bv3-open-btn\" for=\"").append(modal).append("\">查看回合轴 &#x25B8;</label></header>")
        val firstRound = groups.firstOrNull()?.array("roundInfos").objects().firstOrNull()
        val actionPreview = firstRound?.array("ourSortData").objects().filter(::hasActor)
            .ifEmpty { firstRound?.array("ourPositionData").objects().filter(::hasActor) }
        if (actionPreview.isNotEmpty()) {
            out.append("<div class=\"bv3-portraits\">")
            for (actor in actionPreview.take(5)) out.appendPreview(actor, catalog, modal)
            out.append("</div>")
        }
        val remark = content.text("remark").ifBlank { data.text("desc") }
        if (remark.isNotBlank() && remark != "请输入文本") out.append("<p class=\"bv3-excerpt\">").append(wikiText(remark)).append("</p>")
        out.append("</article><div class=\"bv3-modal\" role=\"dialog\" aria-modal=\"true\" aria-label=\"").append(esc(title)).append("\">")
            .append("<label class=\"bv3-backdrop\" for=\"").append(modal).append("\" aria-hidden=\"true\"></label>")
            .append("<div class=\"bv3-dialog\"><header class=\"bv3-nav\"><div class=\"bv3-nav-title\"><small>经典阵容</small><strong>")
            .append(esc(title)).append("</strong></div><label class=\"bv3-close-btn\" for=\"").append(modal)
            .append("\">&#x2715; 关闭</label></header><div class=\"bv3-dialog-content\">")

        var roundOffset = 0
        val groupId = "bv3_v2_teams_$battleId"
        if (groups.size > 1) out.append("<div class=\"tabs\">")
        groups.forEachIndexed { groupIndex, group ->
            val rounds = requireNotNull(group.array("roundInfos")) { "v2 队伍缺少回合" }
            val battleType = group.number("currentTab") ?: content.number("currentTab") ?: 1
            val showEnemy = group.flag("isShowEnemy") ?: content.flag("isShowEnemy") ?: false
            val renderGroup: StringBuilder.() -> Unit = {
                appendSettings(group.obj("spSetting") ?: content.obj("spSetting"))
                rounds.forEachIndexed { roundIndex, round ->
                    require(round is JsonObject) { "v2 回合数据异常" }
                    appendRound(round, roundOffset + roundIndex, roundIndex == 0, battleType, showEnemy,
                        group.obj("unionSetting") ?: content.obj("unionSetting"), catalog)
                }
                if (grouped) appendRemark("队伍备注", group.text("remark"))
            }
            if (groups.size > 1) {
                val label = group.text("title").ifBlank { "${groupIndex + 1}队" }
                out.wikiTab(groupId, "${groupId}_$groupIndex", label, groupIndex == 0, renderGroup)
            } else {
                out.renderGroup()
            }
            roundOffset += rounds.size
        }
        if (groups.size > 1) out.append("</div>")
        require(roundOffset > 0) { "v2 阵容没有可展示的回合" }
        out.appendRemark("阵容备注", remark)
        out.append("</div></div></div></section>")
        return out.toString()
    }

    private fun StringBuilder.appendRound(
        round: JsonObject,
        roundIndex: Int,
        open: Boolean,
        battleType: Int,
        showEnemy: Boolean,
        defaultUnion: JsonObject?,
        catalog: GamekeeBattleRoleCatalog.Snapshot
    ) {
        val positions = round.array("ourPositionData") ?: JsonArray(emptyList())
        val actions = round.array("ourSortData")?.mapNotNull {
            it as? JsonObject
        }?.filter { hasActor(it) }.orEmpty()
        // 官网普通/魔兽为 4 列，联合为 5 列。保留数组里的空位，不能按角色 index 排序。
        val columns = if (battleType == 2) 5 else 4
        append("<details class=\"b-v2-round\"")
        if (open) append(" open")
        append("><summary>回合 ").append(roundIndex * 2 + 1).append("</summary>")
        append("<div class=\"b-team-t\">己方站位 · 面向右侧 · 角标为行动顺序</div>")
        if (positions.isNotEmpty()) appendGrid(positions, columns, actions, catalog)
        else append("<p class=\"b-v2-note\">未提供己方站位数据</p>")

        val enemies = round.array("enemyData")
        if (showEnemy && enemies != null && enemies.size > 0) {
            append("<details class=\"b-v2-enemy\"><summary>敌方站位</summary>")
            appendGrid(enemies, columns, emptyList(), catalog, enemy = true)
            append("</details>")
        }

        append("<div class=\"b-team-t\">行动顺序</div>")
        if (actions.isEmpty()) {
            append("<p class=\"b-v2-note\">未提供行动顺序</p>")
        } else {
            append("<ol class=\"b-v2-actions\">")
            actions.forEach { appendAction(it, catalog) }
            append("</ol>")
        }
        round.number("extraAdd")?.takeIf { it != 0 }?.let {
            append("<div class=\"b-v2-note\">本回合额外 SP：").append(it).append("</div>")
        }
        if (battleType == 2) {
            val union = round.obj("unionSetting") ?: defaultUnion
            if (union != null) {
                val action = if (union.text("actionType") == "dead") "待命" else union.text("skill")
                if (action.isNotBlank()) {
                    append("<div class=\"b-v2-note\">兰斯洛特：").append(esc(action))
                    if (union.text("actionType") != "dead") {
                        union.number("level")?.let { append(" · Lv").append(it) }
                    }
                    append("</div>")
                }
            }
        }
        appendRemark("回合备注", round.text("remark"))
        append("</details>")
    }

    private fun StringBuilder.appendGrid(
        cells: JsonArray,
        columns: Int,
        actions: List<JsonObject>,
        catalog: GamekeeBattleRoleCatalog.Snapshot,
        enemy: Boolean = false
    ) {
        append("<div class=\"table-scroll b-v2-board-scroll\"><div class=\"b-v2-grid")
        if (columns == 5) append(" b-v2-grid-5")
        append("\">")
        cells.forEachIndexed { index, element ->
            val actor = element as? JsonObject
            val occupied = hasActor(actor)
            append("<div class=\"b-v2-cell")
            if (!occupied) append(" b-v2-empty")
            append("\" data-slot=\"").append(index + 1).append("\" title=\"第")
                .append(index / columns + 1).append("行第").append(index % columns + 1).append("列\">")
            if (occupied && actor != null) {
                val attr = actor.text("attr")
                val bgClass = GamekeeBattleAssets.attrBgClass(attr)
                val order = actions.indexOfFirst { sameActor(actor, it) }
                if (order >= 0) {
                    append("<span class=\"b-v2-order\" aria-label=\"行动顺序 ")
                        .append(order + 1).append("\">").append(order + 1).append("</span>")
                }
                appendAvatar(actor, catalog, enemy, bgClass)
                append("<span class=\"b-v2-name\">").append(esc(actorName(actor, enemy))).append("</span>")
            } else {
                append("<span aria-label=\"空位\">·</span>")
            }
            append("</div>")
        }
        append("</div></div>")
    }

    private fun StringBuilder.appendAction(actor: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot) {
        val skin = actor.obj("currentSkin")
        val actionType = actor.text("actionType")
        val actionLabel = when (actionType) {
            "skills" -> "技能"
            "damage" -> "攻击"
            "repel" -> "击退"
            "dead" -> "无法战斗"
            else -> actionType.ifBlank { "动作未注明" }
        }
        append("<li><div class=\"b-v2-action\">")
        appendAvatar(actor, catalog)
        append("<div class=\"b-v2-action-info\"><strong>").append(esc(actorName(actor)))
            .append("</strong>")
        skin?.text("name")?.takeIf { it.isNotBlank() }?.let {
            append("<span class=\"b-v2-skin\"> · ").append(esc(it)).append("</span>")
        }
        append("<div>").append(esc(actionLabel))
        if (actionType == "skills") {
            val skillName = skin?.text("skill_name").orEmpty().ifBlank { actor.text("skill_name") }
            if (skillName.isNotBlank()) append("：").append(esc(skillName))
        }
        append("</div>")
        val details = mutableListOf<String>()
        actor.obj("currentStrengthen")?.text("name")?.takeIf { it.isNotBlank() }?.let { details.add(it) }
        actor.array("currentPotential")?.size?.takeIf { it > 0 }?.let { details.add("潜力 " + it + " 项") }
        if (actionType == "skills") {
            val calc = actor.obj("calcData")
            val sp = calc?.text("sp").orEmpty().ifBlank {
                if (actor.text("type") == "pet") actor.text("sp") else ""
            }
            if (sp.isNotBlank()) details.add("SP " + sp)
            calc?.number("cd")?.takeIf { it > 0 }?.let { details.add("CD " + it) }
        }
        if (details.isNotEmpty()) {
            append("<div class=\"b-v2-note\">").append(esc(details.joinToString(" · "))).append("</div>")
        }
        append("</div></div></li>")
    }

    private fun resolvedSkin(actor: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot): GamekeeBattleRoleCatalog.ResolvedRoleSkin? {
        val skinObj = actor.obj("currentSkin")
        return catalog.skin(skinObj?.text("name_code"))
            ?: (catalog.role(actor.long("content_id")) ?: catalog.roleByIdOrName(actor.number("id"), actor.text("name")))?.let { r ->
                val sName = skinObj?.text("name").orEmpty()
                val sk = r.skins.firstOrNull { it.name == sName } ?: r.skins.firstOrNull()
                if (sk != null) GamekeeBattleRoleCatalog.ResolvedRoleSkin(r, sk) else null
            }
    }

    private fun avatar(actor: JsonObject, catalogSkin: GamekeeBattleRoleCatalog.ResolvedRoleSkin?): String? {
        val skinObj = actor.obj("currentSkin")
        return listOf(
            skinObj?.text("icon").orEmpty(),
            actor.text("cover_url"),
            actor.text("icon"),
            catalogSkin?.skin?.icon.orEmpty(),
            catalogSkin?.role?.icon1.orEmpty()
        ).firstNotNullOfOrNull { wikiUrl(it) }
    }

    private fun StringBuilder.appendPreview(actor: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot, modal: String) {
        val match = resolvedSkin(actor, catalog)
        val name = actorName(actor)
        val attr = actor.text("attr").ifBlank { match?.role?.element.orEmpty() }
        val id = match?.role?.contentId ?: actor.long("content_id")?.takeIf { it > 0 }
        val tag = if (id == null) "label" else "a"
        append('<').append(tag).append(" class=\"bv3-portrait ").append(GamekeeBattleAssets.attrBgClass(attr)).append('"')
        if (id == null) append(" for=\"").append(modal).append('"') else {
            append(" href=\"https://www.gamekee.com/zsca2/tj/").append(id).append(".html")
            match?.skin?.styleTab?.let { append("?style=").append(it) }
            append('"')
        }
        append('>')
        val url = avatar(actor, match)
        if (url == null) append("<span class=\"bv3-placeholder\">").append(esc(name.take(1))).append("</span>")
        else wikiImage(url, "bv3-cover", name)
        wikiImage(match?.role?.elementIcon ?: GamekeeBattleAssets.attrIcon(attr).ifBlank { null }, "bv3-element", attr)
        val rank = actor.obj("currentStrengthen")?.text("name")?.takeIf { it.matches(Regex("\\+[0-5]")) }
        if (rank != null) append("<span class=\"bv3-rank\">").append(rank).append("</span>")
        append("<span class=\"bv3-portrait-name\">").append(esc(name)).append("</span></").append(tag).append('>')
    }

    private fun StringBuilder.appendAvatar(actor: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot, enemy: Boolean = false, bgClass: String = "") {
        val url = avatar(actor, if (enemy) null else resolvedSkin(actor, catalog))
        val cls = if (bgClass.isNotBlank()) "b-v2-avatar $bgClass" else "b-v2-avatar"
        if (url != null) {
            wikiImage(url, cls, actorName(actor, enemy))
        } else {
            append("<span class=\"").append(cls).append(" b-v2-no-avatar\" aria-hidden=\"true\">?</span>")
        }
    }

    private fun StringBuilder.appendSettings(settings: JsonObject?) {
        if (settings == null) return
        val values = mutableListOf<String>()
        settings.number("total")?.let { values.add("初始 SP " + it) }
        settings.number("roundAdd")?.let { values.add("每回合恢复 SP " + it) }
        if (values.isNotEmpty()) {
            append("<div class=\"b-v2-note\">").append(esc(values.joinToString(" · "))).append("</div>")
        }
    }

    private fun StringBuilder.appendRemark(label: String, value: String) {
        val text = value.trim()
        if (text.isEmpty() || text == "请输入文本") return
        append("<div class=\"b-desc\"><strong>").append(esc(label)).append("：</strong><br>")
            .append(esc(text).replace("\n", "<br>")).append("</div>")
    }

    private fun hasActor(actor: JsonObject?): Boolean {
        if (actor == null || actor.text("type") == "0") return false
        return actor.text("type").isNotBlank() || actor.text("name").isNotBlank() || actor.obj("currentSkin") != null
    }

    private fun sameActor(first: JsonObject, second: JsonObject): Boolean {
        val key = first.text("uniqueKey")
        if (key.isNotBlank()) return key == second.text("uniqueKey")
        val id = first.text("id")
        return id.isNotBlank() && id == second.text("id") && first.text("type") == second.text("type")
    }

    private fun actorName(actor: JsonObject, enemy: Boolean = false): String =
        actor.text("name").ifBlank { actor.obj("currentSkin")?.text("role_name").orEmpty() }
            .ifBlank { if (enemy) "敌方" else "未命名角色" }

    private fun JsonObject.text(name: String): String =
        this[name].jsonText().orEmpty()

    private fun JsonObject.number(name: String): Int? = text(name).toIntOrNull()

    private fun JsonObject.flag(name: String): Boolean? = bool(name)
}
