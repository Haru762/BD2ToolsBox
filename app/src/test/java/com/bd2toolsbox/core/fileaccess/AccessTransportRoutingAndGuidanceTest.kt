package com.bd2toolsbox.core.fileaccess

import com.bd2toolsbox.core.model.AccessTransportMode
import com.bd2toolsbox.core.model.ActiveAccessBackend
import com.bd2toolsbox.core.model.resolveOemPairGuidance
import com.bd2toolsbox.core.storage.SettingsRepository
import com.bd2toolsbox.core.storage.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessTransportRoutingAndGuidanceTest {

    @Test
    fun selectActiveBackendRespectsModeAndAvailability() {
        assertEquals(ActiveAccessBackend.NONE, selectActiveBackend(AccessTransportMode.AUTO, shizukuAvailable = false, localAdbAvailable = false))
        assertEquals(ActiveAccessBackend.SHIZUKU, selectActiveBackend(AccessTransportMode.AUTO, shizukuAvailable = true, localAdbAvailable = false))
        assertEquals(ActiveAccessBackend.LOCAL_ADB, selectActiveBackend(AccessTransportMode.AUTO, shizukuAvailable = false, localAdbAvailable = true))
        assertEquals(ActiveAccessBackend.LOCAL_ADB, selectActiveBackend(AccessTransportMode.AUTO, shizukuAvailable = true, localAdbAvailable = true))

        assertEquals(ActiveAccessBackend.SHIZUKU, selectActiveBackend(AccessTransportMode.SHIZUKU, shizukuAvailable = true, localAdbAvailable = true))
        assertEquals(ActiveAccessBackend.NONE, selectActiveBackend(AccessTransportMode.SHIZUKU, shizukuAvailable = false, localAdbAvailable = true))

        assertEquals(ActiveAccessBackend.LOCAL_ADB, selectActiveBackend(AccessTransportMode.LOCAL_ADB, shizukuAvailable = true, localAdbAvailable = true))
        assertEquals(ActiveAccessBackend.NONE, selectActiveBackend(AccessTransportMode.LOCAL_ADB, shizukuAvailable = true, localAdbAvailable = false))
    }

    @Test
    fun resolveOemPairGuidanceCoversMajorManufacturers() {
        assertEquals("xiaomi", resolveOemPairGuidance("Xiaomi", "Redmi", "24090RA29C").vendorKey)
        assertEquals("oplus", resolveOemPairGuidance("OnePlus", "OnePlus", "PJZ110").vendorKey)
        assertEquals("oplus", resolveOemPairGuidance("OPPO", "realme", "RMX3888").vendorKey)
        assertEquals("vivo", resolveOemPairGuidance("vivo", "iQOO", "V2307A").vendorKey)
        assertEquals("samsung", resolveOemPairGuidance("samsung", "samsung", "SM-S9280").vendorKey)
        assertEquals("huawei_honor", resolveOemPairGuidance("HONOR", "HONOR", "PGT-AN10").vendorKey)
        assertEquals("generic", resolveOemPairGuidance("Google", "google", "Pixel 9").vendorKey)
    }

    @Test
    fun settingsRepositoryRoundTripsAccessTransportModeWithFallback() {
        val backing = HashMap<String, Any?>()
        val store = object : SettingsStore {
            override fun all(): Map<String, Any?> = backing.toMap()
            override fun put(updates: Map<String, Any?>): Boolean {
                for ((k, v) in updates) if (v == null) backing.remove(k) else backing[k] = v
                return true
            }
        }
        val repo = SettingsRepository(store)
        assertEquals(AccessTransportMode.AUTO, repo.accessTransportMode())
        assertTrue(repo.setAccessTransportMode(AccessTransportMode.LOCAL_ADB))
        assertEquals(AccessTransportMode.LOCAL_ADB, repo.accessTransportMode())
        backing[SettingsRepository.KEY_ACCESS_TRANSPORT_MODE] = "BOGUS"
        assertEquals(AccessTransportMode.AUTO, repo.accessTransportMode())
    }
}
