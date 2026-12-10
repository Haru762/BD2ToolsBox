package com.bd2toolsbox.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VariantAliasStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsCustomVariantAliasesAndUserDefinedTagCapsulesWithoutBuiltInPresets() {
        val file = File(tempFolder.newFolder("aliases"), VariantAliasStore.FILENAME)
        val store = VariantAliasStore(file)

        // 初始无任何内置硬编码预设标签
        assertTrue(store.loadCustomTags().isEmpty())

        val key1 = VariantAliasStore.bindingKey("sha256_pack_a", "1", "content://mods/pack.zip#bd2variant=1")
        val key2 = VariantAliasStore.bindingKey("sha256_pack_a", "2", "content://mods/pack.zip#bd2variant=2")

        store.setAlias(key1, "  常服  ")
        store.setAlias(key2, "战损")
        store.addCustomTag("脱外套")
        store.addCustomTag("战损") // 重复添加不产生副本

        assertEquals("常服", store.getAlias(key1))
        assertEquals("战损", store.getAlias(key2))
        assertEquals(listOf("常服", "战损", "脱外套"), store.loadCustomTags())

        // 移除某个自定义标签胶囊不影响已绑定的形态备注，且跨实例持久化一致
        store.removeCustomTag("常服")

        val reloaded = VariantAliasStore(file)
        val movedUriKey1 = VariantAliasStore.bindingKey("sha256_pack_a", "1", "content://mods/renamed_pack.zip#bd2variant=1")
        assertEquals("常服", reloaded.getAlias(movedUriKey1))
        assertEquals(listOf("战损", "脱外套"), reloaded.loadCustomTags())

        // 传入空串重置默认名称
        reloaded.setAlias(key2, "")
        assertNull(reloaded.getAlias(key2))
        assertEquals(mapOf(key1 to "常服"), reloaded.loadAll())
    }
}
