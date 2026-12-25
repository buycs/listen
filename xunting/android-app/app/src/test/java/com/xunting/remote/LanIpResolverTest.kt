package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 局域网 IPv4 过滤与优先级选择单元测试。
 */
class LanIpResolverTest {

    @Test
    fun `prefers real wifi interface over vpn and cellular interfaces`() {
        val candidates = listOf(
            LanInterfaceCandidate(name = "tun0", ipv4Addresses = listOf("198.18.0.1", "10.0.0.2")),
            LanInterfaceCandidate(name = "utun0", ipv4Addresses = listOf("192.168.99.2")),
            LanInterfaceCandidate(name = "wg0", ipv4Addresses = listOf("10.8.0.2")),
            LanInterfaceCandidate(name = "ppp0", ipv4Addresses = listOf("172.16.0.9")),
            LanInterfaceCandidate(name = "tap0", ipv4Addresses = listOf("192.168.50.2")),
            LanInterfaceCandidate(name = "rmnet_data0", ipv4Addresses = listOf("10.12.34.56")),
            LanInterfaceCandidate(name = "ccmni0", ipv4Addresses = listOf("100.64.1.2")),
            LanInterfaceCandidate(name = "pdp0", ipv4Addresses = listOf("10.20.30.40")),
            LanInterfaceCandidate(name = "wlan0", ipv4Addresses = listOf("192.168.1.23"))
        )
        assertEquals("192.168.1.23", LanIpResolver.selectBestLanIpv4(candidates))
    }

    @Test
    fun `returns null when only vpn and cellular interfaces exist`() {
        val candidates = listOf(
            LanInterfaceCandidate(name = "tun0", ipv4Addresses = listOf("198.18.0.1", "10.0.0.2")),
            LanInterfaceCandidate(name = "rmnet_data0", ipv4Addresses = listOf("10.12.34.56")),
            LanInterfaceCandidate(name = "ccmni0", ipv4Addresses = listOf("100.64.1.2")),
            LanInterfaceCandidate(name = "pdp0", ipv4Addresses = listOf("172.16.1.5"))
        )
        assertNull(LanIpResolver.selectBestLanIpv4(candidates))
    }

    @Test
    fun `accepts ethernet and prefers wifi over ethernet`() {
        val ethOnly = listOf(
            LanInterfaceCandidate(name = "eth0", ipv4Addresses = listOf("172.16.0.8"))
        )
        assertEquals("172.16.0.8", LanIpResolver.selectBestLanIpv4(ethOnly))

        val both = listOf(
            LanInterfaceCandidate(name = "eth0", ipv4Addresses = listOf("192.168.0.10")),
            LanInterfaceCandidate(name = "wlan0", ipv4Addresses = listOf("10.0.0.8"))
        )
        assertEquals("10.0.0.8", LanIpResolver.selectBestLanIpv4(both))
    }

    @Test
    fun `filters out loopback link-local cgnat fakeip multicast and public ipv4`() {
        assertFalse(LanIpResolver.isValidLanIpv4("127.0.0.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("169.254.10.2"))
        assertFalse(LanIpResolver.isValidLanIpv4("100.64.0.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("100.127.255.254"))
        assertFalse(LanIpResolver.isValidLanIpv4("198.18.0.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("198.19.255.254"))
        assertFalse(LanIpResolver.isValidLanIpv4("224.0.0.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("8.8.8.8"))
        assertFalse(LanIpResolver.isValidLanIpv4("172.32.0.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("192.169.1.1"))
        assertFalse(LanIpResolver.isValidLanIpv4("invalid"))

        assertTrue(LanIpResolver.isValidLanIpv4("192.168.1.10"))
        assertTrue(LanIpResolver.isValidLanIpv4("172.16.0.1"))
        assertTrue(LanIpResolver.isValidLanIpv4("172.31.255.254"))
        assertTrue(LanIpResolver.isValidLanIpv4("10.0.0.1"))
    }

    @Test
    fun `ignores down virtual loopback and point-to-point interfaces`() {
        val candidates = listOf(
            LanInterfaceCandidate(name = "wlan0", isUp = false, ipv4Addresses = listOf("192.168.1.2")),
            LanInterfaceCandidate(name = "wlan1", isVirtual = true, ipv4Addresses = listOf("192.168.1.3")),
            LanInterfaceCandidate(name = "wlan2", isPointToPoint = true, ipv4Addresses = listOf("192.168.1.4")),
            LanInterfaceCandidate(name = "wlan3", isLoopback = true, ipv4Addresses = listOf("192.168.1.5")),
            LanInterfaceCandidate(name = "eth0", ipv4Addresses = listOf("192.168.1.88"))
        )
        assertEquals("192.168.1.88", LanIpResolver.selectBestLanIpv4(candidates))
    }

    @Test
    fun `prefers 192-168 over 172-16 and 10 on same interface`() {
        val candidates = listOf(
            LanInterfaceCandidate(
                name = "wlan0",
                ipv4Addresses = listOf("10.0.0.5", "172.16.1.5", "192.168.31.5")
            )
        )
        assertEquals("192.168.31.5", LanIpResolver.selectBestLanIpv4(candidates))
    }
}
