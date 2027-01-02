package org.schabi.newpipe.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress

class CastSecurityAndUriTest {

    @Test
    fun buildWebSocketUriHandlesIpv4Ipv6ZoneIdsAndRejectsAuthorityInjection() {
        assertEquals(
            "ws://198.51.100.20:8080",
            CastController.buildWebSocketUri("198.51.100.20", 8080).toString(),
        )
        assertEquals(
            "ws://[fd00::1]:8080",
            CastController.buildWebSocketUri("fd00::1", 8080).toString(),
        )
        assertEquals(
            "ws://[fd00::1]:8080",
            CastController.buildWebSocketUri("[fd00::1]", 8080).toString(),
        )
        assertEquals(
            "ws://[fe80::1]:9000",
            CastController.buildWebSocketUri("fe80::1%wlan0", 9000).toString(),
        )

        assertThrows(IllegalArgumentException::class.java) {
            CastController.buildWebSocketUri("198.51.100.20", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CastController.buildWebSocketUri("198.51.100.20", 70000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CastController.buildWebSocketUri("", 8080)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CastController.buildWebSocketUri("198.51.100.20/evil", 8080)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CastController.buildWebSocketUri("user@198.51.100.20", 8080)
        }
    }

    @Test
    fun castReceiverSelectLanBindAddressNeverFallsBackToWildcardZero() {
        // No candidates -> must return null (NEVER 0.0.0.0)
        assertNull(CastReceiver.selectLanBindAddress(emptyList()))

        // Only loopback, public, VPN tunnel, and cellular interfaces -> must return null
        val unsafeOnly = listOf(
            "lo" to InetAddress.getByName("127.0.0.1"),
            "tun0" to InetAddress.getByName("10.8.0.2"),
            "wg0" to InetAddress.getByName("10.66.66.2"),
            "rmnet_data0" to InetAddress.getByName("10.1.2.3"),
            "wlan0" to InetAddress.getByName("198.51.100.10"),
        )
        assertNull(CastReceiver.selectLanBindAddress(unsafeOnly))

        // Valid LAN IPv4 on wlan0 is preferred over eth0 and is never wildcard
        val withWlan = listOf(
            "eth0" to InetAddress.getByName("192.168.10.20"),
            "wlan0" to InetAddress.getByName("192.168.20.30"),
        )
        val boundWlan = CastReceiver.selectLanBindAddress(withWlan)
        assertNotNull(boundWlan)
        assertFalse(boundWlan!!.address.isAnyLocalAddress)
        assertEquals("192.168.20.30", boundWlan.address.hostAddress)

        // Fallback to non-excluded eth0 when wlan0 absent
        val withEth = listOf(
            "tun0" to InetAddress.getByName("10.8.0.2"),
            "eth0" to InetAddress.getByName("172.16.5.4"),
        )
        val boundEth = CastReceiver.selectLanBindAddress(withEth)
        assertNotNull(boundEth)
        assertFalse(boundEth!!.address.isAnyLocalAddress)
        assertEquals("172.16.5.4", boundEth.address.hostAddress)
    }
}
