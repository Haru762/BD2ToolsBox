package com.bd2toolsbox.core.model

import com.bd2toolsbox.core.i18n.I18n

/** Localized asset bundles that share one logical wallpaper or event atlas. */
object LocalizedBundleSiblings {
    val LOCAL_PACK_TITLE = listOf(
        "32299504ae004449fef2559a11f47d12", // JP
        "37800ef6dc4a49f7c19d6bdf7200e560", // TW
        "40094fcd40478cdd642b76a1514375db", // CN
        "b2079afd5dbe2e40c29225144e058b1c", // EN
        "e0dd9a1f0c1be9a8301ee9fddee1c38c", // KR
    )

    val LOCAL_ETC = listOf(
        "40a92750f8a804f7b3fad95db21853cd", // KR
        "51b702d4b7016a34455e4525233415ce", // TW
        "540bd86e6f3cc4e6fb50e8db5c32a392", // JP
        "859298e1654330f00b171ab05796a2d1", // EN
        "a4a6ad1646e69e54618734ef9a3615f0", // CN
    )

    private val groups = listOf(LOCAL_PACK_TITLE, LOCAL_ETC)
    private val languageByHash = mapOf(
        "32299504ae004449fef2559a11f47d12" to "JP",
        "37800ef6dc4a49f7c19d6bdf7200e560" to "TW",
        "40094fcd40478cdd642b76a1514375db" to "CN",
        "b2079afd5dbe2e40c29225144e058b1c" to "EN",
        "e0dd9a1f0c1be9a8301ee9fddee1c38c" to "KR",
        "40a92750f8a804f7b3fad95db21853cd" to "KR",
        "51b702d4b7016a34455e4525233415ce" to "TW",
        "540bd86e6f3cc4e6fb50e8db5c32a392" to "JP",
        "859298e1654330f00b171ab05796a2d1" to "EN",
        "a4a6ad1646e69e54618734ef9a3615f0" to "CN",
    )

    fun groupOf(bundleHash: String?): List<String>? {
        val normalized = bundleHash?.lowercase() ?: return null
        return groups.firstOrNull { group -> group.any { it == normalized } }
    }

    fun groupOrSelf(bundleHash: String): List<String> = groupOf(bundleHash) ?: listOf(bundleHash)

    fun canonicalPrimary(bundleHash: String): String = groupOf(bundleHash)?.first() ?: bundleHash

    fun sameGroup(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        if (a.equals(b, ignoreCase = true)) return true
        val aGroup = groupOf(a) ?: return false
        return aGroup === groupOf(b) || aGroup == groupOf(b)
    }

    fun languageTag(bundleHash: String): String? = languageByHash[bundleHash.lowercase()]

    fun localizedLanguageLabel(bundleHash: String): String? = when (languageTag(bundleHash)) {
        "JP" -> I18n.tr("日文", "JP")
        "TW" -> I18n.tr("繁中", "TW")
        "CN" -> I18n.tr("简中", "CN")
        "EN" -> I18n.tr("英文", "EN")
        "KR" -> I18n.tr("韩文", "KR")
        else -> null
    }

    fun targetsFor(
        primaryHash: String,
        localGameBundles: Set<String> = emptySet(),
        catalogBundles: Set<String> = emptySet(),
    ): List<String> {
        val group = groupOf(primaryHash) ?: return listOf(primaryHash)
        val catalogNorm = catalogBundles.mapTo(HashSet(catalogBundles.size)) { it.lowercase() }
        val localNorm = localGameBundles.mapTo(HashSet(localGameBundles.size)) { it.lowercase() }
        val catalogGroup = if (catalogNorm.isNotEmpty()) {
            group.filter { it in catalogNorm }
                .ifEmpty { group }
        } else group
        val available = if (localNorm.isNotEmpty()) {
            catalogGroup.filter { it in localNorm }.ifEmpty { catalogGroup }
        } else catalogGroup
        return preferredFirst(available, primaryHash)
    }

    /**
     * Choose localized restore targets from scan facts without importing data-layer state.
     * With no clean scan, preserve the normal fan-out behavior used by offline/manual flows.
     */
    fun restoreTargetsFor(
        hashedName: String,
        modifiedBundles: Set<String> = emptySet(),
        localGameBundles: Set<String> = emptySet(),
        catalogBundles: Set<String> = emptySet(),
        hasCleanStates: Boolean = false,
    ): List<String> {
        val group = groupOf(hashedName) ?: return listOf(hashedName)
        val modifiedNorm = modifiedBundles.mapTo(HashSet(modifiedBundles.size)) { it.lowercase() }
        val localNorm = localGameBundles.mapTo(HashSet(localGameBundles.size)) { it.lowercase() }
        val requestedNorm = hashedName.lowercase()
        if (modifiedNorm.isNotEmpty()) {
            val modified = group.filter { it in modifiedNorm }
            val includeRequested = localNorm.isEmpty() ||
                requestedNorm in localNorm ||
                requestedNorm in modifiedNorm
            val targets = buildList {
                if (includeRequested) add(group.first { it == requestedNorm })
                addAll(modified)
            }.distinct()
            if (targets.isNotEmpty()) return preferredFirst(targets, hashedName)
            return targetsFor(hashedName, localGameBundles, catalogBundles)
        }
        if (hasCleanStates && localNorm.isNotEmpty()) {
            val existing = group.filter { it in localNorm }
            return if (requestedNorm in existing) listOf(group.first { it == requestedNorm })
            else existing.take(1).ifEmpty { listOf(group.first { it == requestedNorm }) }
        }
        return targetsFor(hashedName, localGameBundles, catalogBundles)
    }

    private fun preferredFirst(targets: List<String>, primaryHash: String): List<String> {
        val preferred = targets.firstOrNull { it.equals(primaryHash, ignoreCase = true) }
        return if (preferred == null) targets else listOf(preferred) + targets.filterNot { it == preferred }
    }
}
