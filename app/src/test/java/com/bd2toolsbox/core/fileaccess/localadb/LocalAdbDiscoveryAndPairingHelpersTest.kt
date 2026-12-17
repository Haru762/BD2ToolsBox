package com.bd2toolsbox.core.fileaccess.localadb

import android.app.NotificationManager
import android.content.Context
import com.bd2toolsbox.service.LocalAdbPairService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class LocalAdbDiscoveryAndPairingHelpersTest {

    @Test
    fun selectLatestEndpointPrefersMostRecentOverHigherPort() {
        val staleHigherPort = LocalAdbDiscovery.Endpoint(
            serviceName = "adb-old",
            host = "192.168.1.10",
            port = 44821,
            updatedAtMs = 1_000L,
        )
        val freshLowerPort = LocalAdbDiscovery.Endpoint(
            serviceName = "adb-new",
            host = "192.168.1.10",
            port = 33109,
            updatedAtMs = 2_000L,
        )
        val picked = LocalAdbDiscovery.selectLatestEndpoint(listOf(staleHigherPort, freshLowerPort))
        assertEquals(33109, picked?.port)
        assertEquals("adb-new", picked?.serviceName)
    }

    @Test
    fun selectLatestEndpointHandlesEmptyCollection() {
        assertNull(LocalAdbDiscovery.selectLatestEndpoint(emptyList()))
    }

    @Test
    fun matchLocalHostFiltersForeignDevicesAndPrefersLocalIpv4() {
        val localIps = setOf("127.0.0.1", "192.168.1.25", "fe80::1234")
        val hosts = listOf(
            InetAddress.getByName("192.168.1.99"),
            InetAddress.getByName("fe80::1234"),
            InetAddress.getByName("192.168.1.25"),
        )
        assertEquals("192.168.1.25", LocalAdbDiscovery.matchLocalHost(hosts, localIps))

        val foreignOnly = listOf(InetAddress.getByName("192.168.1.99"))
        assertNull(LocalAdbDiscovery.matchLocalHost(foreignOnly, localIps))
        assertEquals("fe80::abcd", LocalAdbDiscovery.normalizeHostAddress("fe80::abcd%wlan0"))
    }

    @Test
    fun parseManualPortAndCodeHandlesCommonFormatsAndRejectsInvalid() {
        assertEquals(37281 to "123456", LocalAdbPairService.parseManualPortAndCode("37281 123456"))
        assertEquals(37281 to "123456", LocalAdbPairService.parseManualPortAndCode("37281:123456"))
        assertEquals(37281 to "123456", LocalAdbPairService.parseManualPortAndCode("123456 37281"))
        assertEquals(41002 to "004912", LocalAdbPairService.parseManualPortAndCode("port 41002 / 004912"))

        assertNull(LocalAdbPairService.parseManualPortAndCode("123456"))
        assertNull(LocalAdbPairService.parseManualPortAndCode("0 123456"))
        assertNull(LocalAdbPairService.parseManualPortAndCode("70000 123456"))
        assertNull(LocalAdbPairService.parseManualPortAndCode("37281 12345"))
        assertNull(LocalAdbPairService.parseManualPortAndCode("37281 1234567"))
    }

    @Test
    fun clearOngoingNotificationsCancelsBothForegroundAndInputIds() {
        val nm = mockk<NotificationManager>(relaxed = true)
        val appCtx = mockk<Context>(relaxed = true)
        every { appCtx.applicationContext } returns appCtx
        every { appCtx.getSystemService(NotificationManager::class.java) } returns nm

        LocalAdbPairService.clearOngoingNotifications(appCtx)

        verify(exactly = 1) { nm.cancel(4031) }
        verify(exactly = 1) { nm.cancel(4033) }
    }
}
