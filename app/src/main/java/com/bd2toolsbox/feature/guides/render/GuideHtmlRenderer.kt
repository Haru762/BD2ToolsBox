package com.bd2toolsbox.feature.guides.render

/**
 * 攻略正文的主题和移动端布局包装（T47）。
 *
 * 正文 HTML 由 [com.bd2toolsbox.data.repository.GamekeeRepository] 生成并**缓存到磁盘**，
 * 里面写死的是浅色配色（`color:#222`、`#ccc` 边框、`#fef…` 卡片底）。
 * 深色主题下直接把这份 HTML 塞进 WebView 就是「深色页面里的白底正文 / 透明文字」。
 *
 * 这里在**加载时**注入一层主题覆盖，因此：
 * - **旧缓存不用删**：缓存里仍是原文，主题在渲染时套用；
 * - **不改 Wiki 内容**：只追加 `<style>`，不动正文结构与数据；
 * - **幂等**：重复渲染不会叠加多份样式（按 [STYLE_ID] 替换）。
 *
 * 纯函数，可在 JVM 上直接测。
 */
object GuideHtmlRenderer {

    const val STYLE_ID = "bd2-theme-override"

    // Match GamekeeRepository's initial head, before any untrusted article markup.
    private val WIKI_AUTO_FIT_PREFIX = Regex(
        """\A<!doctype html>\n<!--renderer:v[0-9]+\|v=[\w.-]*(?:\|roles=[\w.-]+)?-->\n""" +
            """<html lang="zh-cn">\n<head>\n<meta charset="utf-8">\n""" +
            """<meta id="bd2-wiki-auto-fit-policy" http-equiv="Content-Security-Policy" """ +
            """content="default-src 'none'; script-src 'nonce-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}'; """ +
            """style-src 'unsafe-inline'; img-src https: data:; media-src https:; frame-src 'none'; """ +
            """form-action 'none'; base-uri 'none'">"""
    )

    internal fun isWikiAutoFitDocument(rawHtml: String): Boolean =
        WIKI_AUTO_FIT_PREFIX.containsMatchIn(rawHtml)

    // Constrain the page, not the wide Wiki components that manage their own scrolling.
    private val PAGE_CSS = """
        *, *::before, *::after {
            box-sizing: border-box;
        }
        html, body {
            width: 100%;
            min-width: 0;
            max-width: 100%;
            overflow-x: hidden;
            overflow-x: clip;
            margin: 0;
            padding: 0;
            -webkit-text-size-adjust: 100%;
            text-size-adjust: 100%;
        }
    """.trimIndent()

    /** 深色覆盖：与 app 的深色主题语义色对齐。 */
    private val DARK_CSS = """
        :root {
            color-scheme: dark;
            --wiki-page: transparent;
            --wiki-text: #E6E1E5;
            --wiki-card: #1C272E;
            --wiki-soft: #26363E;
            --wiki-line: #42555E;
            --wiki-muted: #A8BDC4;
            --wiki-link: #A8C7FA;
            --wiki-accent: #A7E4DB;
            --wiki-on-accent: #102B2D;
            --wiki-gold: #F4CC79;
            --wiki-gold-bg: #3F3423;
            --wiki-board: #25353E;
            --wiki-modal: #192229;
            --wiki-ink-dark: #C6E1E8;
            --wiki-glass-fill: rgba(34,48,58,.78);
            --wiki-glass-highlight: rgba(171,235,231,.10);
            --wiki-glass-rim: rgba(255,255,255,0.14);
            --wiki-glass-wash: rgba(54,109,117,.28);
        }
    """.trimIndent()

    private val LEGACY_DARK_CSS = """
        body { color:#E6E1E5 !important; background:transparent !important; }
        a { color:#A8C7FA !important; }
        hr { border-top-color:#49454F !important; }
        td, th, .gktable td { border-color:#49454F !important; }
        .gktable td[style], td[style], th[style] { background-color:transparent !important; }
        .hl { border-color:#4A4458 !important; }
        .fold { border-color:#49454F !important; }
        .mention { background:#2B2930 !important; color:#A8C7FA !important; }
        .array-card { background:#2B2930 !important; border-color:#8E7B4F !important;
                      color:#E8C88A !important; }
        .battle { background:#1D1B20 !important; border-color:#6B5F3E !important; }
        .battle.user-lineup-card { background:#1E1D24 !important; border-color:#383642 !important; }
        .gk-card-title-row .b-title, .user-lineup-card .b-title { color:#F1F5F9 !important; }
        .gk-boss-chip { background:#2A2833 !important; border-color:#444152 !important; color:#E2E8F0 !important; }
        .gk-dmg-chip { background:#3B2316 !important; border-color:#7C2D12 !important; color:#FDBA74 !important; }
        .gk-arrange-badge { background:#2A2833 !important; color:#94A3B8 !important; }
        .gk-arrange-badge.is-arranged { background:#172E46 !important; color:#7DD3FC !important; }
        .user-lineup-card .desc { background:#26242E !important; color:#E2E8F0 !important; border-left-color:#60A5FA !important; }
        .bottom-line .left-bottom .name { color:#E2E8F0 !important; }
        .bottom-line .right-like { color:#94A3B8 !important; }
        .b-v3-summary { background:#1D2D44 !important; border-color:#2E4A70 !important; color:#93C5FD !important; }
        .gk-detail-wrap { background:#16151B !important; border-color:#33313D !important; }
        .gk-collapse-bottom { background:#26242E !important; color:#CBD5E1 !important; }
        .gk-round-tabs > .tl.gk-round-tab { background:#23212B !important; border-color:#383642 !important; color:#CBD5E1 !important; }
        .gk-round-tabs > .tr:checked + .tl.gk-round-tab { background:#1D2D44 !important; border-color:#60A5FA !important; color:#93C5FD !important; }
        .gk-board-head .sp-info { color:#E2E8F0 !important; }
        .gk-board-head .sp-num { color:#F87171 !important; }
        .view-battle-box .right-wrap .grid-item { background:#23212B !important; border-color:#3D3A4A !important; }
        .view-battle-box .right-wrap .boss-action-info { background:#23212B !important; color:#E2E8F0 !important; }
        .gk-action-card, .gk-pcard-header, .gk-stat-box, .gk-costume-chip, .gk-equip-card, .gk-tippy-desc {
            background:#23212B !important; border-color:#383642 !important; color:#E2E8F0 !important; }
        .gk-stat-box.is-hl { background:#2E2618 !important; border-color:#78531A !important; }
        .gk-stat-box.is-hl .gk-stat-val { color:#FBBF24 !important; }
        .gk-act-name, .gk-pcard-name, .gk-stat-val, .gk-equip-name, .gk-matrix-role-name { color:#F1F5F9 !important; }
        .gk-matrix-table-wrap { background:#1A1920 !important; border-color:#383642 !important; }
        .gk-matrix-thead, .gk-matrix-sticky-col { background:#23212B !important; border-color:#383642 !important; }
        .gk-matrix-tr, .gk-matrix-td { border-color:#2D2B36 !important; }
        .gk-matrix-th, .gk-round-actions-title, .gk-sub-title { color:#CBD5E1 !important; }
        .b-desc { background:#2B2930 !important; color:#CAC4D0 !important; }
        .b-v2-cell { background:#2B2930 !important; border-color:#49454F !important; color:#E6E1E5 !important; }
        .b-v2-empty { background:transparent !important; color:#938F99 !important; }
        .b-v3-cname, .b-v2-round > summary, .b-v2-enemy > summary { color:#E6E1E5 !important; }
        .b-v3-sname, .b-v2-note, .b-v2-skin, .b-team-t { color:#CAC4D0 !important; }
        .b-v3-summary { color:#A8C7FA !important; }
        .b-v3-detail { border-top-color:#49454F !important; }
        .tabs .tl { background:#2B2930 !important; color:#CAC4D0 !important; }
        .tabs .tr:checked + .tl { background:#D0BCFF !important; color:#381E72 !important; }
        .tabs .tp { border-color:#49454F !important; }
        .tp-e { color:#D0BCFF !important; }
        .battle .b-head, .battle .b-name { color:#E6E1E5 !important; }
        blockquote { border-left-color:#49454F !important; color:#CAC4D0 !important; }
        code, pre { background:#2B2930 !important; color:#E6E1E5 !important; }
    """.trimIndent()

    /** 浅色：声明 `color-scheme` 和主题变量，不覆盖旧缓存的正文颜色。 */
    private val LIGHT_CSS = """
        :root {
            color-scheme: light;
            --wiki-page: transparent;
            --wiki-text: #1B292D;
            --wiki-card: #FFFFFF;
            --wiki-soft: #EAF1EF;
            --wiki-line: #CBDAD7;
            --wiki-muted: #536970;
            --wiki-link: #125C69;
            --wiki-accent: #165C62;
            --wiki-on-accent: #FFFFFF;
            --wiki-gold: #815014;
            --wiki-gold-bg: #FFF2D7;
            --wiki-board: #E4EDEB;
            --wiki-modal: #F5F9F7;
            --wiki-glass-fill: rgba(248,255,253,.7);
            --wiki-glass-highlight: rgba(255,255,255,.88);
            --wiki-glass-rim: rgba(255,255,255,0.75);
            --wiki-glass-wash: rgba(147,220,200,.29);
        }
    """.trimIndent()

    /**
     * 把 [rawHtml] 包成当前主题下可读的文档。
     *
     * @param dark 当前是否为深色主题。
     */
    fun render(rawHtml: String, dark: Boolean): String {
        val themeCss = if (dark) DARK_CSS else LIGHT_CSS
        val legacyCss = if (dark && !isWikiAutoFitDocument(rawHtml)) "\n$LEGACY_DARK_CSS" else ""
        val style = "<style id=\"$STYLE_ID\">\n$PAGE_CSS\n$themeCss$legacyCss\n</style>"
        val withoutOld = removeExistingStyle(rawHtml)
        return injectBeforeHeadEnd(withoutOld, style)
    }

    /** 幂等：先摘掉上一次注入的样式块。 */
    private fun removeExistingStyle(html: String): String {
        val start = html.indexOf("<style id=\"$STYLE_ID\">")
        if (start < 0) return html
        val end = html.indexOf("</style>", start)
        if (end < 0) return html
        return html.removeRange(start, end + "</style>".length)
    }

    /** 注入到 `</head>` 之前；没有 head 就补一个；再没有就前置。 */
    private fun injectBeforeHeadEnd(html: String, style: String): String {
        val headEnd = html.indexOf("</head>", ignoreCase = true)
        if (headEnd >= 0) return html.substring(0, headEnd) + style + "\n" + html.substring(headEnd)

        val headStart = html.indexOf("<head", ignoreCase = true)
        if (headStart >= 0) {
            val headTagEnd = html.indexOf('>', headStart)
            if (headTagEnd >= 0) {
                return html.substring(0, headTagEnd + 1) + "\n" + style + html.substring(headTagEnd + 1)
            }
        }

        val htmlStart = html.indexOf("<html", ignoreCase = true)
        if (htmlStart >= 0) {
            val htmlTagEnd = html.indexOf('>', htmlStart)
            if (htmlTagEnd >= 0) {
                return html.substring(0, htmlTagEnd + 1) +
                    "\n<head>" + style + "</head>\n" +
                    html.substring(htmlTagEnd + 1)
            }
        }
        return style + "\n" + html
    }
}
