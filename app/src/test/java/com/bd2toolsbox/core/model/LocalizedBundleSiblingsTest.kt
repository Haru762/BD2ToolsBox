package com.bd2toolsbox.core.model

import com.bd2toolsbox.core.i18n.AppLanguage
import com.bd2toolsbox.core.i18n.EffectiveLanguage
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.RepackJob
import com.bd2toolsbox.data.model.readableTitle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizedBundleSiblingsTest {
    private val jp = "32299504ae004449fef2559a11f47d12"
    private val tw = "37800ef6dc4a49f7c19d6bdf7200e560"
    private val cn = "40094fcd40478cdd642b76a1514375db"
    private val en = "b2079afd5dbe2e40c29225144e058b1c"
    private val kr = "e0dd9a1f0c1be9a8301ee9fddee1c38c"
    private val unrelated = "11111111111111111111111111111111"

    @After
    fun resetLanguage() {
        I18n.setUserLanguage(AppLanguage.SYSTEM)
        I18n.setSystemLanguageForTest(EffectiveLanguage.ZH)
    }

    @Test
    fun identifiesGroupsAndCanonicalPrimary() {
        assertEquals(listOf(jp, tw, cn, en, kr), LocalizedBundleSiblings.groupOf(cn))
        assertEquals(listOf(jp, tw, cn, en, kr), LocalizedBundleSiblings.LOCAL_PACK_TITLE)
        assertEquals(listOf(
            "40a92750f8a804f7b3fad95db21853cd",
            "51b702d4b7016a34455e4525233415ce",
            "540bd86e6f3cc4e6fb50e8db5c32a392",
            "859298e1654330f00b171ab05796a2d1",
            "a4a6ad1646e69e54618734ef9a3615f0",
        ), LocalizedBundleSiblings.LOCAL_ETC)
        assertNull(LocalizedBundleSiblings.groupOf(null))
        assertEquals(unrelated, LocalizedBundleSiblings.canonicalPrimary(unrelated))
        assertEquals(jp, LocalizedBundleSiblings.canonicalPrimary(cn))
        assertTrue(LocalizedBundleSiblings.sameGroup(jp, cn))
        assertFalse(LocalizedBundleSiblings.sameGroup(jp, unrelated))
        assertFalse(LocalizedBundleSiblings.sameGroup(null, jp))
    }

    @Test
    fun targetsRespectCatalogAndLocalPresenceAndManualFallback() {
        assertEquals(listOf(cn, jp, tw, en, kr), LocalizedBundleSiblings.targetsFor(cn))
        assertEquals(listOf(jp, tw, cn, en, kr), LocalizedBundleSiblings.targetsFor(jp))
        assertEquals(listOf(cn), LocalizedBundleSiblings.targetsFor(cn, setOf(cn)))
        assertEquals(
            listOf(cn, jp, tw, en, kr),
            LocalizedBundleSiblings.targetsFor(cn, setOf(unrelated)),
        )
        assertEquals(
            listOf(cn, jp),
            LocalizedBundleSiblings.targetsFor(cn, setOf(jp, cn), setOf(jp, cn)),
        )
        assertEquals(listOf(unrelated), LocalizedBundleSiblings.targetsFor(unrelated, setOf(unrelated)))
    }

    @Test
    fun restoreTargetsCoverModifiedSiblingsWithoutTouchingPristineGroup() {
        assertEquals(
            listOf(cn, jp, tw),
            LocalizedBundleSiblings.restoreTargetsFor(cn, setOf(jp, tw), setOf(jp, tw, cn)),
        )
        assertEquals(
            listOf(cn),
            LocalizedBundleSiblings.restoreTargetsFor(
                cn,
                localGameBundles = setOf(jp, tw, cn),
                hasCleanStates = true,
            ),
        )
        assertEquals(
            listOf(cn, jp, tw, en, kr),
            LocalizedBundleSiblings.restoreTargetsFor(
                cn,
                localGameBundles = emptySet(),
                hasCleanStates = false,
            ),
        )
    }

    @Test
    fun labelsFollowConfiguredLanguageAndTitlesIncludeLanguage() {
        I18n.setUserLanguage(AppLanguage.ZH)
        assertEquals("简中", LocalizedBundleSiblings.localizedLanguageLabel(cn))
        assertEquals("繁中", LocalizedBundleSiblings.localizedLanguageLabel(tw))
        assertEquals("日文", LocalizedBundleSiblings.localizedLanguageLabel(jp))
        I18n.setUserLanguage(AppLanguage.EN)
        assertEquals("KR", LocalizedBundleSiblings.localizedLanguageLabel(kr))
        assertEquals("CN", LocalizedBundleSiblings.languageTag(cn))
        assertNull(LocalizedBundleSiblings.localizedLanguageLabel(unrelated))

        I18n.setUserLanguage(AppLanguage.ZH)
        assertTrue(InstallJob(RepackJob(cn, emptyList())).readableTitle().endsWith("[简中]"))
        assertTrue(InstallJob(RepackJob(cn, emptyList())).readableTitle().startsWith("原版还原"))
    }
}
