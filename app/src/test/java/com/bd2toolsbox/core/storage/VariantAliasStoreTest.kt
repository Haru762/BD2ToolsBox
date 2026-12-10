package com.bd2toolsbox.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VariantAliasStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun persistsCustomVariantAliasesBySignatureAndSupportsResetToDefault() {
        val file = File(tempFolder.newFolder("aliases"), VariantAliasStore.FILENAME)
        val store = VariantAliasStore(file)

        val key1 = VariantAliasStore.bindingKey("sha256_pack_a", "1", "content://mods/pack.zip#bd2variant=1")
        val key2 = VariantAliasStore.bindingKey("sha256_pack_a", "2", "content://mods/pack.zip#bd2variant=2")

        store.setAlias(key1, "  原版  ")
        store.setAlias(key2, "破损")

        assertEquals("原版", store.getAlias(key1))
        assertEquals("破损", store.getAlias(key2))

        // 重新构造实例验证磁盘持久化与跨扫描绑定键稳定性
        val reloaded = VariantAliasStore(file)
        val movedUriKey1 = VariantAliasStore.bindingKey("sha256_pack_a", "1", "content://mods/renamed_pack.zip#bd2variant=1")
        assertEquals("原版", reloaded.getAlias(movedUriKey1))

        // 传入空串或 null 重置默认名称
        reloaded.setAlias(key2, "")
        assertNull(reloaded.getAlias(key2))
        assertEquals(mapOf(key1 to "原版"), reloaded.loadAll())
    }
}
