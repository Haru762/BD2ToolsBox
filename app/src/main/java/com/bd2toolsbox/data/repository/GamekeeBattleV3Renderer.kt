package com.bd2toolsbox.data.repository

import com.bd2toolsbox.data.remote.GamekeeApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/** Restores the compact v3 payload, then renders a script-free lineup and tactical drawer. */
internal object GamekeeBattleV3Renderer {
    private data class Portrait(
        val contentId: Long?, val style: Int?, val name: String, val costume: String,
        val element: String, val elementIcon: String?, val art: String?, val level: Int?, val stars: Int?
    ) {
        val href: String? get() = contentId?.let { roleHref(it, style) }
    }

    private data class Action(
        val key: String, val actor: Portrait, val slot: Int?, val order: Int, val type: String, val isPet: Boolean, val firstStrike: Boolean,
        val burst: Int?, val chain: Int?, val castArt: String?, val icon: String?, val range: String?, val skillName: String,
        val description: String, val sp: Int?, val recovery: Int?, val cd: Int?
    ) {
        val acts get() = type !in setOf("not", "standby", "wait", "dead", "")
        val label: String get() = when (type) {
            "skills" -> actor.costume.ifBlank { skillName.ifBlank { "技能" } }
            "damage", "attack" -> "普通攻击"
            "repel" -> "击退"
            "chain", "link", "combo", "assist" -> "连携"
            "dead" -> "无法战斗"
            else -> "待机"
        }
    }

    private data class Round(
        val actors: List<Action>, val leftSp: Int?, val usedSp: Int?, val note: String, val bossAction: String
    )

    private data class Team(val portraits: List<Portrait>, val rounds: List<Round>, val roundTotal: Int)

    private data class Costume(
        val id: Int?, val nameCode: String?, val name: String, val level: Int?, val potential: Int?, val icon: String?
    )

    private data class Panel(
        val name: String, val level: Int?, val awakened: Boolean, val imprint: List<Int>, val stats: List<Pair<String, String>>,
        val costumes: List<Costume>, val equipment: List<Equipment>, val note: String
    )

    private data class Equipment(val name: String, val level: Int?, val options: List<Pair<String, String>>)

    fun render(battleId: Long, data: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot = GamekeeBattleRoleCatalog.load()): String {
        val panels = parsePanels(data.obj("panel"))
        val teams = restoreTeams(data, catalog, panels)
        require(teams.isNotEmpty()) { "v3 阵容缺少队伍数据" }
        val title = data.text("title").orEmpty().ifBlank { "阵容组件 #$battleId" }
        val description = data.text("desc").orEmpty()
        val kind = data.int("type") ?: 2
        val typeName = when (kind) {
            1 -> "通用阵容"
            2 -> "魔兽阵容"
            3 -> "公会战阵容"
            else -> "推荐阵容"
        }
        val boss = data.obj("boss")
        val bossName = boss?.text("name").orEmpty()
        val bossLabel = listOfNotNull(
            bossName.takeIf(String::isNotBlank),
            boss?.text("attr")?.takeIf { it.isNotBlank() && !bossName.contains(it) }
        ).joinToString(" · ")
        val author = data.obj("user") ?: data.obj("author")
        val userName = (author?.text("username") ?: author?.text("name")).orEmpty()
        val modal = "bv3_m_$battleId"
        val teamGroup = "bv3_team_$battleId"

        return buildString {
            append("<section class=\"bv3-lineup\">")
            append("<input type=\"checkbox\" class=\"bv3-modal-toggle\" id=\"").append(modal).append("\">")
            if (teams.size > 1) {
                teams.indices.forEach { index ->
                    append("<input type=\"radio\" class=\"bv3-team-toggle\" name=\"").append(teamGroup)
                        .append("\" id=\"").append(teamGroup).append('_').append(index).append("\" data-team=\"").append(index).append('"')
                    if (index == 0) append(" checked")
                    append('>')
                }
                append(teamCss(teams.size))
            }
            append("<article class=\"bv3-summary bv3-card\"><header class=\"bv3-summary-head\"><div class=\"bv3-heading\">")
            append("<div class=\"bv3-kicker\">").append(typeName).append(" <span> / </span> LINEUP</div><h3>")
                .append(esc(title)).append("</h3>")
            if (userName.isNotBlank() || bossLabel.isNotBlank()) {
                append("<div class=\"bv3-byline\">")
                wikiImage(wikiUrl(author?.text("avatar")), "bv3-author")
                append(esc(listOf(userName, bossLabel).filter(String::isNotBlank).joinToString(" · "))).append("</div>")
            }
            append("</div><label for=\"").append(modal).append("\" class=\"bv3-open-btn\">查看回合轴 &#x25B8;</label></header>")
            appendTeamLabels(teams.size, teamGroup)
            teams.forEachIndexed { index, team ->
                teamPanel(teams.size, index) {
                    appendPortraits(team.portraits, modal)
                    val first = team.rounds.firstOrNull()
                    if (first != null) {
                        append("<div class=\"bv3-summary-meta\">").append(team.rounds.size).append(" 个行动回合")
                        first.leftSp?.let { append(" · 首回合余 ").append(it).append(" SP") }
                        append("</div>")
                    }
                }
            }
            if (description.isNotBlank()) append("<p class=\"bv3-excerpt\">").append(wikiText(description)).append("</p>")
            append("</article>")
            append("<div class=\"bv3-modal\" role=\"dialog\" aria-modal=\"true\" aria-label=\"").append(esc(title)).append("\">")
            append("<label class=\"bv3-backdrop\" for=\"").append(modal).append("\" aria-hidden=\"true\"></label>")
            append("<div class=\"bv3-dialog\"><header class=\"bv3-nav\">")
            wikiImage(wikiUrl(boss?.text("icon")), "bv3-boss-icon")
            append("<div class=\"bv3-nav-title\"><small>").append(esc(bossLabel.ifBlank { typeName })).append("</small><strong>")
                .append(esc(title)).append("</strong></div><label for=\"").append(modal)
                .append("\" class=\"bv3-close-btn\">&#x2715; 关闭</label></header><div class=\"bv3-dialog-content\">")
            appendTeamLabels(teams.size, teamGroup)
            var priorRounds = 0
            teams.forEachIndexed { index, team ->
                teamPanel(teams.size, index) {
                    val group = "bv3_mode_${battleId}_$index"
                    append("<div class=\"tabs bv3-modes\">")
                    wikiTab(group, "${group}_1", "站位与出手", true) {
                        appendRoundTabs(team.rounds, "bv3_round_${battleId}_$index", kind, priorRounds)
                    }
                    wikiTab(group, "${group}_2", "全回合服装轴", false) { appendMatrix(team.rounds, priorRounds) }
                    wikiTab(group, "${group}_3", "练度与配装", false) { appendPanels(team, panels, catalog) }
                    append("</div>")
                }
                priorRounds += team.roundTotal
            }
            if (description.isNotBlank()) {
                append("<aside class=\"bv3-notes\"><strong>阵容备注</strong><p>").append(wikiText(description)).append("</p></aside>")
            }
            append("</div></div></div></section>")
        }
    }

    // A cached fragment can be embedded more than once. Namespace control attributes, not user text.
    private val controlAttribute = Regex("""(\s(?:name|id|for)="bv3_[\w-]+)"""")
    fun forEmbed(html: String, index: Int): String = controlAttribute.replace(html) { "${it.groupValues[1]}_e$index\"" }

    private fun teamCss(count: Int): String = buildString {
        append("<style>")
        // The same team radio owns both the summary and drawer, so opening starts on the selected team.
        for (index in 0 until count) {
            val active = ".bv3-lineup > .bv3-team-toggle[data-team='$index']:checked ~ :is(.bv3-summary,.bv3-modal)"
            append("$active .bv3-team-panel[data-team='$index']{display:block;}")
            append("$active .bv3-team-label[data-team='$index']{background:var(--wiki-accent)!important;" +
                "color:var(--wiki-on-accent)!important;border-color:var(--wiki-accent);font-weight:750;}")
        }
        append("</style>")
    }

    private fun StringBuilder.appendTeamLabels(count: Int, group: String) {
        if (count <= 1) return
        append("<div class=\"bv3-team-pills\">")
        for (index in 0 until count) {
            append("<label class=\"bv3-team-label\" for=\"").append(group).append('_').append(index)
                .append("\" data-team=\"").append(index).append("\">").append(index + 1).append("队</label>")
        }
        append("</div>")
    }

    private fun StringBuilder.teamPanel(count: Int, index: Int, render: StringBuilder.() -> Unit) {
        if (count > 1) append("<div class=\"bv3-team-panel\" data-team=\"").append(index).append("\">")
        render()
        if (count > 1) append("</div>")
    }

    private fun StringBuilder.appendPortraits(portraits: List<Portrait>, modal: String) {
        if (portraits.isEmpty()) {
            append("<p class=\"tp-e\">未提供角色列表</p>")
            return
        }
        append("<div class=\"bv3-roster\">")
        for (portrait in portraits) {
            val href = portrait.href
            val tag = if (href != null) "a" else "label"
            append('<').append(tag).append(" class=\"bv3-portrait ").append(GamekeeBattleAssets.attrBgClass(portrait.element)).append('"')
            if (href != null) append(" href=\"").append(esc(href)).append('"') else append(" for=\"").append(modal).append('"')
            append(" title=\"").append(esc(portrait.name)).append("\">")
            portraitArt(portrait, "bv3-cover")
            wikiImage(portrait.elementIcon, "bv3-element", portrait.element)
            if (portrait.level != null) append("<span class=\"bv3-rank\">+").append(portrait.level).append("</span>")
            else if (portrait.stars != null) append("<span class=\"bv3-rank\">★").append(portrait.stars).append("</span>")
            append("<span class=\"bv3-portrait-name\">").append(esc(portrait.name)).append("</span></").append(tag).append('>')
        }
        append("</div>")
    }

    private fun StringBuilder.appendRoundTabs(rounds: List<Round>, group: String, kind: Int, prior: Int) {
        if (rounds.isEmpty()) {
            append("<p class=\"tp-e\">暂无回合轴</p>")
            return
        }
        append("<div class=\"tabs bv3-round-tabs\">")
        rounds.forEachIndexed { index, round ->
            wikiTab(group, "${group}_$index", "第${turn(prior, index)}回合", index == 0) {
                appendRound(round, rounds.getOrNull(index - 1), kind)
            }
        }
        append("</div>")
    }

    private fun StringBuilder.appendRound(round: Round, previous: Round?, kind: Int) {
        val active = round.actors.filter(Action::acts).sortedBy(Action::order)
        val orderByKey = active.mapIndexed { index, action -> action.key to index + 1 }.toMap()
        val wide = kind == 3 || round.actors.any { (it.slot ?: -1) in 12..24 }
        val cells = if (wide) 25 else 12
        val actorsBySlot = round.actors.associateBy(Action::slot)
        append("<div class=\"bv3-tactics\"><div class=\"bv3-action-column\"><h4>出手顺序</h4><ol class=\"bv3-actions\">")
        for ((index, action) in active.withIndex()) {
            append("<li>")
            actionTile(action, index + 1)
            append("</li>")
        }
        if (active.isEmpty()) append("<li class=\"tp-e\">无出手记录</li>")
        append("</ol></div><div class=\"bv3-board-column\"><h4>战术站位 <small>面向右侧 &rarr;</small></h4>")
        append("<div class=\"bv3-board").append(if (wide) " bv3-board-5" else "").append("\">")
        repeat(cells) { slot ->
            val action = actorsBySlot[slot]
            val element = action?.actor?.element.orEmpty()
            append("<div class=\"bv3-tile ").append(if (action == null) "is-empty" else GamekeeBattleAssets.attrBgClass(element))
                .append("\" data-slot=\"").append(slot + 1).append('"')
            if (action != null) append(" title=\"").append(esc(action.actor.name)).append('"')
            append('>')
            if (action != null) {
                portraitArt(action.actor, "bv3-tile-art")
                wikiImage(action.range, "bv3-board-range", "技能范围")
                append("<span class=\"bv3-plinth\" aria-hidden=\"true\"></span>")
                orderByKey[action.key]?.let { append("<span class=\"bv3-order\">").append(it).append("</span>") }
            } else append("<span class=\"bv3-slot\" aria-label=\"空位\">").append(slot + 1).append("</span>")
            append("</div>")
        }
        append("</div>")
        val oldByKey = previous?.actors?.associateBy(Action::key).orEmpty()
        val spent = round.usedSp ?: active.filter { it.type == "skills" }.takeIf { skills -> skills.isNotEmpty() && skills.all { it.sp != null } }
            ?.sumOf { requireNotNull(it.sp) }
        append("<div class=\"bv3-round-info\">")
        round.leftSp?.let { chip("剩余 $it SP", "is-accent") }
        spent?.let { chip("技能消耗 $it SP") }
        if (round.actors.any(Action::firstStrike)) chip("先发制人")
        if (round.actors.any { it.isPet && it.key !in oldByKey }) chip("召唤物")
        if (round.actors.any { actor -> oldByKey[actor.key]?.let { it.slot != actor.slot } == true }) chip("调站位")
        if (round.actors.any { actor -> oldByKey[actor.key]?.let { it.order != actor.order } == true }) chip("调顺序")
        append("</div>")
        if (round.bossAction.isNotBlank()) append("<p class=\"bv3-note\">首领行动 · ").append(esc(round.bossAction)).append("</p>")
        if (round.note.isNotBlank()) append("<p class=\"bv3-note\">").append(wikiText(round.note)).append("</p>")
        append("</div></div>")
        appendSkillNotes(active)
    }

    private fun StringBuilder.appendSkillNotes(actions: List<Action>) {
        val skills = actions.filter { it.type == "skills" && (it.description.isNotBlank() || it.range != null) }
        if (skills.isEmpty()) return
        append("<details class=\"fold bv3-skill-notes\"><summary>技能范围与效果</summary>")
        for (action in skills) {
            append("<div class=\"bv3-skill-note\">")
            wikiImage(action.range, "bv3-range", "技能范围")
            append("<div><strong>").append(esc(action.skillName.ifBlank { action.label })).append("</strong><div class=\"bv3-round-info\">")
            action.sp?.let { chip("SP $it") }
            action.recovery?.takeIf { it > 0 }?.let { chip("回复 $it SP") }
            action.cd?.let { chip("CD ${it}T") }
            append("</div><p>").append(wikiText(action.description)).append("</p></div></div>")
        }
        append("</details>")
    }

    private fun StringBuilder.actionTile(action: Action, order: Int? = null) {
        val isBurst = action.burst != null && action.type == "skills"
        val label = action.label
        val href = action.actor.href?.takeIf { order != null }
        val tag = if (href != null) "a" else "div"
        append('<').append(tag).append(" class=\"bv3-action-tile")
        if (isBurst) append(" is-burst")
        if (action.type == "skills" || order != null) append(' ').append(GamekeeBattleAssets.attrBgClass(action.actor.element))
        append("\" title=\"").append(esc("${action.actor.name} · $label")).append('"')
        if (href != null) append(" href=\"").append(esc(href)).append('"')
        append('>')
        if (order != null || action.type == "skills") {
            val art = if (order == null) action.icon ?: action.castArt ?: action.actor.art else action.castArt ?: action.actor.art
            if (art != null) wikiImage(art, "bv3-action-art")
            else append("<span class=\"bv3-action-fallback\">?").append("</span>")
        }
        if (order != null) {
            append("<span class=\"bv3-order\">").append(order).append("</span>")
            wikiImage(action.icon, "bv3-action-icon")
        }
        if (action.type == "skills") action.actor.level?.let { append("<span class=\"bv3-rank\">+").append(it).append("</span>") }
        if (isBurst) append("<span class=\"bv3-burst-pill\">BURST ").append(action.burst).append("</span>")
        if (action.chain != null && action.chain > 0) append("<span class=\"bv3-chain\">连携 ").append(action.chain).append("</span>")
        append("<span class=\"bv3-action-caption\">").append(esc(label)).append("</span></").append(tag).append('>')
    }

    private fun StringBuilder.appendMatrix(rounds: List<Round>, prior: Int) {
        if (rounds.isEmpty()) {
            append("<p class=\"tp-e\">暂无全回合服装记录</p>")
            return
        }
        val byRound = rounds.map { it.actors.associateBy(Action::key) }
        val actors = rounds.flatMap { it.actors.sortedBy(Action::order) }.distinctBy(Action::key)
        val wide = rounds.size > 5
        append("<div class=\"bv3-matrix-wrap")
        if (wide) append(" is-wide")
        append("\" style=\"--bv3-round-count:").append(rounds.size).append("\"")
        if (wide) append(" role=\"region\" tabindex=\"0\" aria-label=\"全回合服装轴\"")
        append("><table class=\"bv3-matrix\"><thead><tr>")
        append("<th scope=\"col\" class=\"bv3-matrix-role\">角色</th>")
        rounds.forEachIndexed { index, round ->
            append("<th scope=\"col\">第").append(turn(prior, index)).append("回合")
            round.leftSp?.let { append("<small>余 ").append(it).append(" SP</small>") }
            append("</th>")
        }
        append("</tr></thead><tbody>")
        for (action in actors) {
            val actor = action.actor
            append("<tr><th scope=\"row\" class=\"bv3-matrix-role\" title=\"").append(esc(actor.name)).append("\">")
            portraitArt(actor, "bv3-matrix-avatar")
            append("<span>").append(esc(actor.name)).append("</span></th>")
            for (map in byRound) {
                append("<td>")
                val entry = map[action.key]
                if (entry?.acts == true) actionTile(entry)
                else append("<span class=\"bv3-wait\">").append(if (entry?.type == "dead") "无法战斗" else "待机").append("</span>")
                append("</td>")
            }
            append("</tr>")
        }
        append("</tbody></table></div>")
    }

    private fun StringBuilder.appendPanels(team: Team, panels: Map<Long, Panel>, catalog: GamekeeBattleRoleCatalog.Snapshot) {
        if (team.portraits.isEmpty()) {
            append("<p class=\"tp-e\">暂无练度与配装</p>")
            return
        }
        append("<div class=\"bv3-loadouts\">")
        for (portrait in team.portraits.distinctBy { it.contentId ?: it.name }) {
            val id = portrait.contentId
            val info = panels[id]
            val role = catalog.role(id)
            append("<article class=\"bv3-loadout\"><header>")
            val art = role?.icon ?: portrait.art
            wikiImage(art, "bv3-panel-avatar", portrait.name)
            append("<div><h4>")
            val name = role?.name ?: info?.name?.takeIf(String::isNotBlank) ?: portrait.name
            if (id != null) append("<a href=\"").append(roleHref(id)).append("\">").append(esc(name)).append("</a>")
            else append(esc(name))
            append("</h4><div class=\"bv3-round-info\">")
            info?.level?.let { chip("Lv. $it") }
            if (info?.awakened == true) chip("已觉醒", "is-gold")
            info?.imprint?.takeIf { it.isNotEmpty() }?.let { chip("刻印 ${it.joinToString("/")}") }
            append("</div></div></header>")
            if (info != null && info.stats.isNotEmpty()) {
                append("<dl class=\"bv3-stats\">")
                for ((label, value) in info.stats) append("<div><dt>").append(label).append("</dt><dd>").append(value).append("</dd></div>")
                append("</dl>")
            }
            if (info != null && info.costumes.isNotEmpty()) {
                append("<h5>服装破度与潜能</h5><div class=\"bv3-costumes\">")
                for (costume in info.costumes) {
                    val skin = catalog.skin(costume.nameCode)?.takeIf { it.role.contentId == id }?.skin
                        ?: role?.skins?.firstOrNull { it.name == costume.name }
                    // Owned outfits can be a subset, in an order unrelated to the dossier tabs.
                    val style = skin?.styleTab ?: costume.nameCode?.takeIf { it.substringBefore('-').toLongOrNull() == id }
                        ?.let(::styleTab)
                    val href = id?.let { roleHref(it, style) }
                    val tag = if (href == null) "div" else "a"
                    append('<').append(tag).append(" class=\"bv3-costume\"")
                    if (href != null) append(" href=\"").append(href).append('"')
                    append('>')
                    wikiImage(costume.icon ?: skin?.icon, "bv3-costume-icon")
                    append("<span>").append(esc(costume.name)).append("</span>")
                    costume.level?.let { chip("+$it", "is-gold") }
                    costume.potential?.let { chip("潜能 $it") }
                    append("</").append(tag).append('>')
                }
                append("</div>")
            } else if (portrait.level != null || portrait.costume.isNotBlank()) {
                append("<div class=\"bv3-round-info\">")
                chip(listOfNotNull(portrait.costume.takeIf(String::isNotBlank), portrait.level?.let { "+$it" }).joinToString(" · "))
                append("</div>")
            }
            if (info != null && info.equipment.isNotEmpty()) {
                append("<h5>装备词条</h5><div class=\"bv3-equip-list\">")
                for (gear in info.equipment) {
                    append("<div class=\"bv3-equip\"><strong>").append(esc(gear.name))
                    gear.level?.takeIf { it > 0 }?.let { append(" +").append(it) }
                    append("</strong><div class=\"bv3-round-info\">")
                    gear.options.forEach { (tone, option) -> chip(option, tone) }
                    append("</div></div>")
                }
                append("</div>")
            } else append("<p class=\"tp-e\">作者未提供装备数据</p>")
            info?.note?.takeIf(String::isNotBlank)?.let { append("<p class=\"bv3-note\">").append(wikiText(it)).append("</p>") }
            append("</article>")
        }
        append("</div>")
    }

    private fun restoreTeams(data: JsonObject, catalog: GamekeeBattleRoleCatalog.Snapshot, panels: Map<Long, Panel>): List<Team> {
        val rawTeams = data.array("team").orEmpty()
        val content = data["content"].let { value -> value.jsonText()?.let(::parseJson) ?: value }
        val sequence = when (content) {
            is JsonArray -> content
            is JsonObject -> content.array("teams") ?: content.array("team") ?: JsonArray(listOf(content))
            else -> null
        }.orEmpty()
        return (0 until maxOf(rawTeams.size, sequence.size)).mapNotNull { index ->
            val raw = rawTeams.getOrNull(index)
            val baseMembers = ((raw as? JsonObject)?.array("member") ?: (raw as? JsonArray)).objects()
                .filter { it.text("type") != "pet" && it.text("star") != "pet" }
            val byCode = baseMembers.mapNotNull { member -> member.text("name_code")?.let { it to member } }.toMap()
            val byContent = baseMembers.mapNotNull { member -> contentId(member, member.text("name_code"))?.let { it to member } }.toMap()
            val team = sequence.getOrNull(index) as? JsonObject
            val rounds = team?.array("memberRoundInfos").objects().map { row ->
                val actors = row.array("member").objects().mapIndexed { fallbackOrder, member ->
                    val code = member.obj("currentSkin")?.text("name_code")?.takeIf(String::isNotBlank)
                        ?: member.text("name_code")?.takeIf(String::isNotBlank)
                    val fallback = byCode[code] ?: byContent[contentId(member, code)]
                    restoreAction(member, code ?: fallback?.text("name_code"), fallback, fallbackOrder, catalog, panels)
                }
                Round(actors, row.int("spRemaining") ?: row.int("sp_remaining"), row.int("spUsed") ?: row.int("sp_used"),
                    row.note(), (row.text("bossAction") ?: row.text("boss_action")).orEmpty())
            }
            val portraits = baseMembers.map { resolvePortrait(it, it.text("name_code"), null, catalog, panels) }.ifEmpty {
                rounds.flatMap { it.actors.sortedBy(Action::order) }.filterNot(Action::isPet)
                    .distinctBy { it.actor.contentId ?: it.key }.map(Action::actor)
            }
            if (portraits.isEmpty() && rounds.isEmpty()) null else Team(portraits, rounds, maxOf(team?.int("roundTotal") ?: 0, rounds.size))
        }
    }

    private fun restoreAction(raw: JsonObject, code: String?, fallback: JsonObject?, order: Int, catalog: GamekeeBattleRoleCatalog.Snapshot, panels: Map<Long, Panel>): Action {
        val type = raw.text("actionType")?.takeIf(String::isNotBlank) ?: "skills"
        val skills = type == "skills"
        val isPet = raw.text("type") == "pet"
        val pet = if (isPet) catalog.pet(raw.text("id"), raw.text("name")) else null
        val portrait = if (isPet) {
            Portrait(null, null, pet?.name ?: raw.text("name").orEmpty().ifBlank { "召唤物" }, pet?.skillName.orEmpty(),
                "", null, wikiUrl(raw.text("icon")) ?: pet?.icon, null, null)
        } else resolvePortrait(raw, code, fallback, catalog, panels)
        val role = catalog.role(portrait.contentId)
        val skin = catalog.skin(code)?.skin ?: role?.skins?.firstOrNull { it.styleTab == portrait.style }
        val potential = raw.int("currentPotential") ?: raw.array("currentPotential")?.size ?: 0
        val strengthen = skin?.strengthen(portrait.level, potential)
        val currentSkin = raw.obj("currentSkin")
        val damageIcon = skin?.damageTypeIcon ?: role?.damageTypeIcon ?: pet?.damageTypeIcon
            ?: GamekeeBattleAssets.damageIcon(role?.damage ?: fallback?.text("damage").orEmpty()).ifEmpty { null }
        val icon = when (type) {
            "skills" -> skin?.skillIcon ?: wikiUrl(currentSkin?.text("skill_icon")) ?: pet?.skillImage
            "damage", "attack" -> damageIcon
            "repel" -> skin?.repel ?: pet?.repel
            else -> null
        }
        val slot = raw.int("memberPosition")
        val calc = raw.obj("calcData")
        return Action(
            raw.text("uniqueKey")?.takeIf(String::isNotBlank) ?: portrait.contentId?.toString() ?: raw.text("id") ?: "${portrait.name}-$order",
            portrait, slot, raw.int("memberIndex") ?: order, type, isPet, raw.bool("firstRoundEnabled") == true,
            (raw.int("choose_burst") ?: raw.int("chooseBurst"))?.takeIf { it in 1..3 },
            raw.int("chainCount") ?: raw.int("chain"),
            if (skills) skin?.skillCastIcon ?: wikiUrl(currentSkin?.text("skill_cast_icon")) else null,
            icon, if (skills) skin?.rangeImage(portrait.level, potential) ?: pet?.skillImage else null,
            skin?.skillName ?: pet?.skillName ?: currentSkin?.text("skill_name").orEmpty(),
            strengthen?.description ?: pet?.skillDesc.orEmpty(),
            if (skills) calc?.int("sp") ?: raw.int("sp") ?: strengthen?.sp ?: pet?.sp else null,
            if (skills) calc?.int("sp_recover") ?: strengthen?.recover else null,
            if (skills) calc?.int("cd") ?: strengthen?.cd ?: pet?.cd else null
        )
    }

    private fun resolvePortrait(raw: JsonObject, code: String?, fallback: JsonObject?, catalog: GamekeeBattleRoleCatalog.Snapshot, panels: Map<Long, Panel>): Portrait {
        val exact = catalog.skin(code)
        val id = exact?.role?.contentId ?: contentId(raw, code) ?: fallback?.let { contentId(it, it.text("name_code")) }
        val role = exact?.role ?: catalog.role(id) ?: catalog.roleByIdOrName(raw.int("id"), raw.text("name"))
        val currentSkin = raw.obj("currentSkin")
        val style = exact?.skin?.styleTab ?: code?.let(::styleTab)
        val skin = exact?.skin ?: role?.skins?.firstOrNull { style != null && it.styleTab == style }
            ?: if (style == null) role?.skins?.firstOrNull { it.name == currentSkin?.text("name") }
                ?: role?.skins?.singleOrNull() else null
        val panel = panels[id]
        val panelCostume = panel?.costumes?.firstOrNull { (code != null && it.nameCode == code) || it.name == skin?.name }
            ?: if (skin == null && style != null) panel?.costumes?.getOrNull(style - 1) else null
        val element = role?.element?.takeIf(String::isNotBlank) ?: raw.text("attr") ?: fallback?.text("attr").orEmpty()
        val name = role?.name ?: listOfNotNull(panel?.name, raw.text("role_name"), currentSkin?.text("role_name"), raw.text("name"), fallback?.text("name"))
            .firstOrNull(String::isNotBlank) ?: if (id == null) "未知角色" else "角色 #$id"
        return Portrait(id ?: role?.contentId, skin?.styleTab ?: style, name,
            skin?.name?.takeIf(String::isNotBlank) ?: currentSkin?.text("name") ?: raw.text("skin_name") ?: panelCostume?.name.orEmpty(),
            element, role?.elementIcon ?: GamekeeBattleAssets.attrIcon(element).ifEmpty { null },
            skin?.icon ?: wikiUrl(raw.text("avatar")) ?: wikiUrl(currentSkin?.text("icon")) ?: panelCostume?.icon ?:
                wikiUrl(fallback?.text("avatar")) ?: role?.icon1 ?: role?.icon,
            (raw.int("currentLevel") ?: raw.int("level") ?: panelCostume?.level ?: fallback?.int("level"))?.takeIf { it in 0..5 },
            role?.stars ?: raw.text("star")?.filter(Char::isDigit)?.toIntOrNull()?.takeIf { it in 1..6 })
    }

    private fun contentId(raw: JsonObject, code: String?): Long? =
        raw.long("content_id")?.takeIf { it > 0 } ?: code?.substringBefore('-')?.toLongOrNull()?.takeIf { it > 0 }

    private fun styleTab(code: String): Int? =
        code.substringAfter('-', "").toIntOrNull()?.takeIf { it > 0 }

    private fun parsePanels(root: JsonObject?): Map<Long, Panel> = buildMap {
        for ((key, value) in root.orEmpty()) {
            val id = key.toLongOrNull()?.takeIf { it > 0 } ?: continue
            val obj = value as? JsonObject ?: parseObject(value.jsonText()) ?: continue
            val char = obj.obj("charInfo")
            val awake = obj.obj("awakeInfo")
            val stats = STAT_FIELDS.mapNotNull { (field, label, percent) ->
                obj.double(field)?.let { label to metric(it, percent) }
            }
            val costumes = obj.array("costumeList").objects().mapNotNull { costume ->
                val name = costume.text("nameCn")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                Costume(costume.int("id"), costume.text("name_code"), name, costume.int("level"),
                    costume.int("skillPotentialNum") ?: costume.int("potentialNum"), wikiUrl(costume.text("icon")))
            }.sortedBy { it.id ?: Int.MAX_VALUE }
            val equipment = obj.array("equipmentList").objects().sortedBy { it.int("slotType") ?: Int.MAX_VALUE }.mapNotNull { gear ->
                val name = gear.text("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val options = listOf("privateOption" to "is-gold", "mainOption" to "is-accent", "subOption" to "").flatMap { (field, tone) ->
                    gear.array(field).objects().mapNotNull option@{ opt ->
                        val amount = opt.double("charStatValue") ?: return@option null
                        val label = EQUIP_STATS[opt.int("charStatType")] ?: "属性"
                        val prefix = if (field == "privateOption") "专武 · " else ""
                        tone to "$prefix$label${if (amount >= 0) "+" else ""}${metric(amount, opt.bool("charStatIsPercent") == true)}"
                    }
                }
                Equipment(name, gear.int("level"), options)
            }
            put(id, Panel(char?.text("name").orEmpty(), char?.int("level"), awake?.bool("isAwake") == true,
                (1..3).mapNotNull { awake?.int("imprintSlot${it}Level") }, stats, costumes, equipment, obj.note()))
        }
    }

    private fun JsonObject.note() = listOf("remark", "note", "desc").firstNotNullOfOrNull { key -> text(key)?.takeIf(String::isNotBlank) }.orEmpty()
    private fun metric(number: Double, percent: Boolean): String =
        String.format(Locale.US, "%.1f", if (percent) number * 100.0 else number).removeSuffix(".0") + if (percent) "%" else ""
    private fun turn(prior: Int, index: Int): Long = (prior.toLong() + index) * 2 + 1
    private fun roleHref(id: Long, style: Int? = null) =
        "${GamekeeApi.BASE_URL}/${GamekeeApi.GAME_ALIAS}/tj/$id.html" + (style?.let { "?style=$it" } ?: "")

    private fun StringBuilder.portraitArt(actor: Portrait, cls: String) {
        if (actor.art != null) wikiImage(actor.art, cls, actor.name)
        else append("<span class=\"bv3-placeholder\">").append(esc(actor.name.take(1))).append("</span>")
    }

    private fun StringBuilder.chip(label: String, tone: String = "") {
        append("<span class=\"wiki-chip ").append(tone).append("\">").append(esc(label)).append("</span>")
    }

    private val STAT_FIELDS = listOf(
        Triple("health", "生命力", false), Triple("physicalDamage", "攻击力", false), Triple("magicDamage", "魔法力", false),
        Triple("criticalChance", "暴击率", true), Triple("criticalDamage", "暴击伤害", true), Triple("elementDamage", "属性伤害", true),
        Triple("physicalDefense", "防御力", true), Triple("magicDefense", "魔法抵抗", true), Triple("elementResistance", "属性抵抗", true)
    )
    private val EQUIP_STATS = mapOf(0 to "生命", 1 to "攻击", 2 to "魔攻", 3 to "防御", 4 to "魔抗", 5 to "暴击", 6 to "暴伤")
}
