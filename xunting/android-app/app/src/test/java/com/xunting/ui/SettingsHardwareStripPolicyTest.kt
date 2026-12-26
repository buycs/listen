package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 设置页硬件条第三行副文案：与 Web 控制台 health-grid 口径严格对齐 */
class SettingsHardwareStripPolicyTest {

    @Test
    fun `storage total formatting mirrors web formatStorageTotalGb`() {
        assertEquals("128", formatHardwareStorageTotalGb(128.0))
        assertEquals("128", formatHardwareStorageTotalGb(127.96))
        assertEquals("23.5", formatHardwareStorageTotalGb(23.46))
        assertEquals("59.9", formatHardwareStorageTotalGb(59.94))
        assertEquals("60", formatHardwareStorageTotalGb(60.04))
        assertEquals("0", formatHardwareStorageTotalGb(0.0))
        assertEquals("0", formatHardwareStorageTotalGb(-5.0))
    }

    @Test
    fun `storage sub line shows total when known and falls back otherwise`() {
        assertEquals("共 128 GB", hardwareStorageSubText(128.0))
        assertEquals("共 23.5 GB", hardwareStorageSubText(23.46))
        assertEquals("本机可用", hardwareStorageSubText(0.0))
        assertEquals("本机可用", hardwareStorageSubText(-1.0))
    }

    @Test
    fun `open list sub line is the fixed web wording`() {
        assertEquals("OpenList 5244", HARDWARE_OPEN_LIST_SUB_TEXT)
    }
}
