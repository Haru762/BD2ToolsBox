package com.bd2toolsbox.core.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class I18nTest {

    @Before
    fun setUp() {
        I18n.setUserLanguage(AppLanguage.SYSTEM)
        I18n.setSystemLanguageForTest(EffectiveLanguage.ZH)
    }

    @After
    fun tearDown() {
        I18n.setUserLanguage(AppLanguage.SYSTEM)
        I18n.setSystemLanguageForTest(EffectiveLanguage.ZH)
    }

    @Test
    fun `default pure JVM state stays ZH for legacy unit test determinism`() {
        assertEquals(AppLanguage.SYSTEM, I18n.userLanguage())
        assertEquals(EffectiveLanguage.ZH, I18n.effective())
        assertFalse(I18n.isEn())
        assertEquals("中文文案", I18n.tr("中文文案", "English Text"))
    }

    @Test
    fun `system locale updates effective language when user preference is SYSTEM`() {
        I18n.updateSystemLocale(Locale.US)
        assertEquals(EffectiveLanguage.EN, I18n.effective())
        assertTrue(I18n.isEn())
        assertEquals("English Text", I18n.tr("中文文案", "English Text"))

        I18n.updateSystemLocale(Locale.SIMPLIFIED_CHINESE)
        assertEquals(EffectiveLanguage.ZH, I18n.effective())
        assertFalse(I18n.isEn())
        assertEquals("中文文案", I18n.tr("中文文案", "English Text"))
    }

    @Test
    fun `explicit user language overrides system locale without restart`() {
        I18n.updateSystemLocale(Locale.SIMPLIFIED_CHINESE)
        I18n.setUserLanguage(AppLanguage.EN)
        assertEquals(EffectiveLanguage.EN, I18n.effective())
        assertEquals("Install", I18n.tr("装入", "Install"))

        I18n.updateSystemLocale(Locale.US)
        I18n.setUserLanguage(AppLanguage.ZH)
        assertEquals(EffectiveLanguage.ZH, I18n.effective())
        assertEquals("装入", I18n.tr("装入", "Install"))
    }

    @Test
    fun `AppLanguage fromName parses case-insensitively and falls back to SYSTEM`() {
        assertEquals(AppLanguage.EN, AppLanguage.fromName("en"))
        assertEquals(AppLanguage.ZH, AppLanguage.fromName("ZH"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromName("system"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromName("unknown"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromName(null))
    }

    @Test
    fun `localizeVariantLabel translates auto-numbered variants while keeping custom names`() {
        assertEquals("Variant 1", I18n.localizeVariantLabel("形态 1", EffectiveLanguage.EN))
        assertEquals("Variant 12", I18n.localizeVariantLabel("形态12", EffectiveLanguage.EN))
        assertEquals("形态 3", I18n.localizeVariantLabel("Variant 3", EffectiveLanguage.ZH))
        assertEquals("Base", I18n.localizeVariantLabel("默认原版", EffectiveLanguage.EN))
        assertEquals("Base", I18n.localizeVariantLabel("原始 (Base)", EffectiveLanguage.EN))
        assertEquals("Default", I18n.localizeVariantLabel("", EffectiveLanguage.EN))

        // Meaningful author or user custom aliases remain intact
        assertEquals("兔女郎破衣版", I18n.localizeVariantLabel("兔女郎破衣版", EffectiveLanguage.EN))
        assertEquals("No Cape", I18n.localizeVariantLabel("No Cape", EffectiveLanguage.ZH))

        // Composite flat-list mod display names localize their trailing auto-variant token
        assertEquals(
            "Loen_BunnyIdle_DiffPatch · Base",
            I18n.localizeModDisplayName("Loen_BunnyIdle_DiffPatch · 默认原版", EffectiveLanguage.EN)
        )
        assertEquals(
            "Justia_Archive · Variant 2",
            I18n.localizeModDisplayName("Justia_Archive · 形态 2", EffectiveLanguage.EN)
        )
        assertEquals(
            "Conversion cancelled",
            I18n.localizeRuntimeNonNull("转换已取消", EffectiveLanguage.EN)
        )
        assertEquals(
            "Install ledger was unreadable; preserved original as installed.json.corrupt-1 and initialized a clean ledger. Game files were untouched.",
            I18n.localizeRuntimeNonNull(
                "装入记账时发现装入记录无法读取，已将原文件保留为 installed.json.corrupt-1，并重建了一份新记录。游戏里的文件没有动。",
                EffectiveLanguage.EN
            )
        )
        assertEquals(
            "Previous install may not have finalized its ledger (2 bundle(s): abc123, def456 etc.). Tap \"Reconcile & Repair\" instead of reinstalling.",
            I18n.localizeRuntimeNonNull(
                "上次装入可能没有完整收尾：游戏里的文件已经换成新的，但装入记录没来得及更新（涉及 2 个资源包：abc123, def456 等）。请用「核对并修复记录」按目标内容补账，不要重新安装。",
                EffectiveLanguage.EN
            )
        )
        assertEquals(
            "Export path escapes output directory; refused: '../evil' (output dir '/out')",
            I18n.localizeRuntimeNonNull(
                "导出路径越出输出目录，拒绝: '../evil'（输出目录 '/out'）",
                EffectiveLanguage.EN
            )
        )
    }

    @Test
    fun `localizeRuntimeText translates Python engine, task center and defect messages in EN`() {
        assertNull(I18n.localizeRuntimeText(null, EffectiveLanguage.EN))
        assertEquals(
            "正在重打包资源...",
            I18n.localizeRuntimeNonNull("正在重打包资源...", EffectiveLanguage.ZH)
        )
        assertEquals(
            "Repacking bundle...",
            I18n.localizeRuntimeNonNull("正在重打包资源...", EffectiveLanguage.EN)
        )
        assertEquals(
            "⚡ Variant cache hit — instant switching...",
            I18n.localizeRuntimeNonNull("⚡ 已命中形态缓存，免重打包秒切中...", EffectiveLanguage.EN)
        )
        assertEquals(
            "Incomplete Mod assets: atlas 'char000101.atlas' references missing texture char000101.png. Please re-extract the full Mod archive.",
            I18n.localizeRuntimeNonNull(
                "Mod 素材不完整：图集 'char000101.atlas' 引用了贴图 char000101.png，但包内缺失该文件，强行装入会导致人物贴图错位花屏；请重新完整解压原 Mod 压缩包",
                EffectiveLanguage.EN
            )
        )
        assertEquals(
            "Indexing complete: 42 succeeded, 0 failed.",
            I18n.localizeRuntimeNonNull("扫描完成：成功 42 个，失败 0 个。", EffectiveLanguage.EN)
        )
        assertEquals(
            "[PC Exclusive] Justia · Blood Glutton (Skill Cutscene)",
            I18n.localizeRuntimeNonNull("[PC独占] Justia · Blood Glutton（技能过场演出）", EffectiveLanguage.EN)
        )
        assertEquals(
            "Found skeleton (.skel/.json), atlas (.atlas), but missing texture (.png) required for a complete Spine animation",
            I18n.localizeRuntimeNonNull(
                "检测到 骨骼（.skel/.json）、图集（.atlas），但缺少配套的 贴图（.png），无法构成完整 Spine 动画",
                EffectiveLanguage.EN
            )
        )
        assertEquals(
            "All applicable PC-exclusive assets are already active",
            I18n.localizeRuntimeNonNull(
                "所有可应用的 PC 独占资源均已生效，无需重复装入",
                EffectiveLanguage.EN
            )
        )
    }
}
