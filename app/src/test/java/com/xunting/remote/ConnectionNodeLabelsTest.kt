package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通信节点短标签映射测试：App 远程控制状态与 Web 顶栏共用同一套规则，
 * 只按（模式, 节点 ID）映射、不解析节点文案，公共池故障切换后标签随节点 ID 实时变化。
 */
class ConnectionNodeLabelsTest {

    @Test
    fun `public pool nodes map to precise short labels by node id`() {
        assertEquals("EMQX 国内", ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, "emqx-cn"))
        assertEquals("EMQX 国际", ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, "emqx-global"))
    }

    @Test
    fun `private broker and lan map to fixed labels regardless of node id`() {
        assertEquals("自建节点", ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_PRIVATE, ""))
        // 私有模式下即使残留公共池节点 ID，也必须展示「自建节点」
        assertEquals("自建节点", ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_PRIVATE, "emqx-global"))
        assertEquals("局域网", ConnectionNodeLabels.shortLabel(ConnectionNodeLabels.MODE_LAN, "emqx-cn"))
    }

    @Test
    fun `unknown pool node falls back to generic label and matching ignores case and blanks`() {
        assertEquals(ConnectionNodeLabels.POOL_FALLBACK, ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, ""))
        assertEquals(ConnectionNodeLabels.POOL_FALLBACK, ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, "emqx-retired"))
        assertEquals("EMQX 国内", ConnectionNodeLabels.shortLabel(" POOL ", " EMQX-CN "))
        assertEquals("EMQX 国际", ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, "EMQX-GLOBAL"))
        assertEquals("自建节点", ConnectionNodeLabels.shortLabel(" Private ", ""))
    }

    @Test
    fun `failover switches label together with node id`() {
        val before = ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, MqttNodePool.DEFAULT_NODES[0].id)
        val after = ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, MqttNodePool.DEFAULT_NODES[1].id)
        assertEquals("EMQX 国内", before)
        assertEquals("EMQX 国际", after)
        assertTrue(before != after)
    }

    @Test
    fun `every built-in pool node has a precise label`() {
        MqttNodePool.DEFAULT_NODES.forEach { node ->
            val label = ConnectionNodeLabels.shortLabel(MqttNodePool.MODE_POOL, node.id)
            assertFalse("内置节点 ${node.id} 缺少短标签", label == ConnectionNodeLabels.POOL_FALLBACK)
        }
        // 公共池内置节点顺序与短标签一一对应，新增节点时必须同步补充映射
        assertEquals(2, MqttNodePool.DEFAULT_NODES.size)
    }

    @Test
    fun `app state falls back to lan when remote control is disabled`() {
        // 公网远程未开启时 Web 端只能走局域网直连
        assertEquals(
            "局域网",
            ConnectionNodeLabels.forAppState(
                mqttMode = MqttNodePool.MODE_POOL, activeNodeId = "emqx-cn", remoteEnabled = false
            )
        )
        assertEquals(
            "局域网",
            ConnectionNodeLabels.forAppState(
                mqttMode = MqttNodePool.MODE_PRIVATE, activeNodeId = "private", remoteEnabled = false
            )
        )
        // 远程开启后按实际节点展示
        assertEquals("EMQX 国际", ConnectionNodeLabels.forAppState(MqttNodePool.MODE_POOL, "emqx-global", true))
        assertEquals("自建节点", ConnectionNodeLabels.forAppState(MqttNodePool.MODE_PRIVATE, "", true))
        // 公共池尚未连上具体节点时的兜底
        assertEquals(
            ConnectionNodeLabels.POOL_FALLBACK,
            ConnectionNodeLabels.forAppState(MqttNodePool.MODE_POOL, "", true)
        )
    }

    @Test
    fun `public node chip label distinguishes nodes and connection phases`() {
        assertEquals(
            "未开启",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", false, MqttConnPhase.CONNECTED)
        )
        assertEquals(
            "国内",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.CONNECTED)
        )
        assertEquals(
            "国际",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-global", true, MqttConnPhase.CONNECTED)
        )
        assertEquals(
            "私有",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_PRIVATE, "", true, MqttConnPhase.CONNECTED)
        )
        assertEquals(
            "公网",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "", true, MqttConnPhase.CONNECTED)
        )
        assertEquals(
            "连接中",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.CONNECTING)
        )
        assertEquals(
            "连接中",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.RECONNECTING)
        )
        assertEquals(
            "异常",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.ERROR)
        )
        assertEquals(
            "异常",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.AUTH_FAILED)
        )
        assertEquals(
            "离线",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_POOL, "emqx-cn", true, MqttConnPhase.OFFLINE_IDLE)
        )
        assertEquals(
            "待配置",
            ConnectionNodeLabels.publicNodeChipLabel(MqttNodePool.MODE_PRIVATE, "", true, MqttConnPhase.UNCONFIGURED)
        )
    }
}
