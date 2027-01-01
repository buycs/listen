package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放端网络环境判定纯策略测试
 */
class DeviceEnvironmentPolicyTest {

    private val home = HomeNetworkFingerprint(
        ssid = "MyHomeWiFi",
        bssid = "AA:BB:CC:DD:EE:FF",
        gatewayIp = "192.168.124.1",
        subnetPrefix = "192.168.124.x"
    )

    @Test
    fun `ssid match with quotes cleaned resolves HOME_WIFI`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = true,
                ssid = "\"MyHomeWiFi\"",
                bssid = "11:22:33:44:55:66"
            ),
            home = home
        )
        assertEquals(DeviceEnv.HOME_WIFI, snapshot.env)
        assertEquals("居家 Wi-Fi", snapshot.label)
        assertEquals("MyHomeWiFi", snapshot.currentWifiSsid)
        assertTrue(snapshot.isHomeNetworkConfigured)
    }

    @Test
    fun `bssid match is case insensitive and resolves HOME_WIFI`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = true,
                ssid = "SomeOtherName",
                bssid = "aa:bb:cc:dd:ee:ff"
            ),
            home = home.copy(ssid = "")
        )
        assertEquals(DeviceEnv.HOME_WIFI, snapshot.env)
        assertEquals("居家 Wi-Fi", snapshot.label)
    }

    @Test
    fun `unknown ssid and placeholder bssid fall back to gateway plus subnet match`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = true,
                ssid = "<unknown ssid>",
                bssid = "02:00:00:00:00:00",
                gatewayIp = "192.168.124.1",
                subnetPrefix = "192.168.124.77"
            ),
            home = home
        )
        assertEquals(DeviceEnv.HOME_WIFI, snapshot.env)
        assertEquals("居家 Wi-Fi", snapshot.label)
        assertEquals("", snapshot.currentWifiSsid)
        assertEquals("192.168.124.x", snapshot.currentSubnet)
    }

    @Test
    fun `other wifi mismatching ssid bssid gateway and subnet resolves OUTSIDE_WIFI`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = true,
                ssid = "CoffeeShopWiFi",
                bssid = "11:22:33:44:55:66",
                gatewayIp = "10.0.0.1",
                subnetPrefix = "10.0.0.x"
            ),
            home = home
        )
        assertEquals(DeviceEnv.OUTSIDE_WIFI, snapshot.env)
        assertEquals("外出 Wi-Fi", snapshot.label)
        assertEquals("CoffeeShopWiFi", snapshot.currentWifiSsid)
        assertEquals("10.0.0.x", snapshot.currentSubnet)
        assertTrue(snapshot.isHomeNetworkConfigured)
    }

    @Test
    fun `cellular transport resolves CELLULAR`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = false,
                isCellular = true
            ),
            home = home
        )
        assertEquals(DeviceEnv.CELLULAR, snapshot.env)
        assertEquals("移动网络", snapshot.label)
        assertEquals("", snapshot.currentWifiSsid)
        assertEquals("", snapshot.currentSubnet)
    }

    @Test
    fun `wifi without configured home fingerprint resolves WIFI_UNSET`() {
        val snapshot = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(
                hasActiveNetwork = true,
                isWifi = true,
                ssid = "AnyWiFi",
                bssid = "11:22:33:44:55:66"
            ),
            home = HomeNetworkFingerprint()
        )
        assertEquals(DeviceEnv.WIFI_UNSET, snapshot.env)
        assertEquals("Wi-Fi（未设居家）", snapshot.label)
        assertFalse(snapshot.isHomeNetworkConfigured)
        assertEquals("AnyWiFi", snapshot.currentWifiSsid)
    }

    @Test
    fun `no active network resolves OFFLINE`() {
        val noNetwork = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(hasActiveNetwork = false),
            home = home
        )
        assertEquals(DeviceEnv.OFFLINE, noNetwork.env)
        assertEquals("未联网", noNetwork.label)

        val otherTransport = DeviceEnvironmentPolicy.evaluate(
            observation = NetworkObservation(hasActiveNetwork = true, isWifi = false, isCellular = false),
            home = home
        )
        assertEquals(DeviceEnv.OFFLINE, otherTransport.env)
        assertEquals("未联网", otherTransport.label)
    }

    @Test
    fun `sanitize helpers normalize ssid bssid gateway and subnet prefix`() {
        assertEquals("MyHomeWiFi", DeviceEnvironmentPolicy.sanitizeSsid("\"MyHomeWiFi\""))
        assertEquals("", DeviceEnvironmentPolicy.sanitizeSsid("<unknown ssid>"))
        assertEquals("", DeviceEnvironmentPolicy.sanitizeSsid("0x1234abcd"))
        assertEquals("", DeviceEnvironmentPolicy.sanitizeSsid("   "))
        assertEquals("", DeviceEnvironmentPolicy.sanitizeBssid("02:00:00:00:00:00"))
        assertEquals("AA:BB:CC:DD:EE:FF", DeviceEnvironmentPolicy.sanitizeBssid("aa:bb:cc:dd:ee:ff"))
        assertEquals("192.168.124.x", DeviceEnvironmentPolicy.normalizeSubnetPrefix("192.168.124."))
        assertEquals("192.168.124.x", DeviceEnvironmentPolicy.normalizeSubnetPrefix("192.168.124.0/24"))
        assertEquals("192.168.124.x", DeviceEnvironmentPolicy.normalizeSubnetPrefix("192.168.124.55"))
        assertTrue(
            DeviceEnvironmentPolicy.isHomeNetworkConfigured(
                HomeNetworkFingerprint(gatewayIp = "192.168.124.1")
            )
        )
        assertFalse(
            DeviceEnvironmentPolicy.isHomeNetworkConfigured(
                HomeNetworkFingerprint(ssid = "<unknown ssid>", bssid = "02:00:00:00:00:00")
            )
        )
    }
}
