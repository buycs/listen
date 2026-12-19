package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 阶段 2 单元测试：
 * 1. AES-256-GCM 跨端固定测试向量与加解密闭环（与 Node.js crypto.js 使用同一向量互验）
 * 2. 公共 MQTT 节点池 Sticky 切换与短退避
 * 3. URL Hash `#cfg=` 紧凑编解码
 */
class Stage2RemoteSecurityTest {

    companion object {
        // 固定 32B Key (0x00..0x1F) 与 12B IV (0xA0..0xAB)，用于与 Node.js 跨端互解密验证
        val VECTOR_KEY_B64: String = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val VECTOR_IV: ByteArray = ByteArray(12) { (0xA0 + it).toByte() }
        const val VECTOR_PLAINTEXT = """{"action":"SET_VOLUME","payload":{"volume":80,"title":"中文熏听测试·第1集"}}"""
        // Node.js / WebCrypto 同向量加密产物，用于字节级跨端一致性硬断言
        const val WEB_CRYPTO_EXPECTED_ENVELOPE =
            """{"v":1,"iv":"oKGio6Slpqeoqaqr","ct":"nTodTjGibdFAX6WAQi6fiD/gDF3XlW5O7G9f6hDKESPoDWWJwE4mUDq+PvA5VqGNLm8qLUDqOJr58+3II5cDP1EsKYmFLgxPYSBI/yNi/VNWjYnZuFSUzgweX4taz2IYjfgG5Rs="}"""
    }

    @Test
    fun aesGcmRoundTripAndFixedVectorMatchesWebCrypto() {
        val envJson = AesGcmCrypto.encryptEnvelope(VECTOR_PLAINTEXT, VECTOR_KEY_B64, VECTOR_IV)
        // Android 与 WebCrypto 输出完全字节级一致
        assertEquals(WEB_CRYPTO_EXPECTED_ENVELOPE, envJson)
        // Android 成功解密 WebCrypto 产物
        val decrypted = AesGcmCrypto.decryptEnvelope(WEB_CRYPTO_EXPECTED_ENVELOPE, VECTOR_KEY_B64).getOrThrow()
        assertEquals(VECTOR_PLAINTEXT, decrypted)

        // 确定性向量：相同 Key + IV 两次加密产物完全一致
        val envJson2 = AesGcmCrypto.encryptEnvelope(VECTOR_PLAINTEXT, VECTOR_KEY_B64, VECTOR_IV)
        assertEquals(envJson, envJson2)

        // 随机 IV 每次密文不同
        val rand1 = AesGcmCrypto.encryptEnvelope(VECTOR_PLAINTEXT, VECTOR_KEY_B64)
        val rand2 = AesGcmCrypto.encryptEnvelope(VECTOR_PLAINTEXT, VECTOR_KEY_B64)
        assertNotEquals(rand1, rand2)
        assertEquals(VECTOR_PLAINTEXT, AesGcmCrypto.decryptEnvelope(rand1, VECTOR_KEY_B64).getOrThrow())
        assertEquals(VECTOR_PLAINTEXT, AesGcmCrypto.decryptEnvelope(rand2, VECTOR_KEY_B64).getOrThrow())

        // 错误密钥解密失败但不抛未捕获异常
        val wrongKey = AesGcmCrypto.generateKeyBase64()
        assertTrue(AesGcmCrypto.decryptEnvelope(envJson, wrongKey).isFailure)
        // 被篡改的密文校验 Tag 失败
        val tampered = envJson.replaceFirst("\"ct\":\"", "\"ct\":\"AA")
        assertTrue(AesGcmCrypto.decryptEnvelope(tampered, VECTOR_KEY_B64).isFailure)
    }

    @Test
    fun poolFailoverTrackerUsesStickyAndSwitchesAfterFourFailures() {
        val tracker = PoolFailoverTracker()
        assertEquals(2, MqttNodePool.DEFAULT_NODES.size)
        assertEquals(4, MqttNodePool.FAILURES_BEFORE_SWITCH)
        assertEquals("broker-cn.emqx.io", tracker.currentNode().host)

        // 前 3 次失败：保持当前主力节点原地抗抖重试（2s -> 4s -> 8s）
        val d1 = tracker.onFailure()
        assertFalse(d1.switched)
        assertEquals("broker-cn.emqx.io", d1.nextNode.host)
        assertEquals(2_000L, d1.delayMs)

        val d2 = tracker.onFailure()
        assertFalse(d2.switched)
        assertEquals("broker-cn.emqx.io", d2.nextNode.host)
        assertEquals(4_000L, d2.delayMs)

        val d3 = tracker.onFailure()
        assertFalse(d3.switched)
        assertEquals("broker-cn.emqx.io", d3.nextNode.host)
        assertEquals(8_000L, d3.delayMs)

        // 第 4 次连续失败：切换到另一个主力节点 broker.emqx.io
        val d4 = tracker.onFailure()
        assertTrue(d4.switched)
        assertEquals("broker.emqx.io", d4.nextNode.host)
        assertEquals(1_000L, d4.delayMs)

        // 连上后锁定当前节点，再次出现短时抖动（前 3 次失败）不会立即切走
        tracker.onConnected()
        repeat(3) {
            val retry = tracker.onFailure()
            assertFalse(retry.switched)
            assertEquals("broker.emqx.io", retry.nextNode.host)
        }

        // 第 4 次连续失败回绕到首个主力节点 broker-cn.emqx.io
        val dBack = tracker.onFailure()
        assertTrue(dBack.switched)
        assertEquals("broker-cn.emqx.io", dBack.nextNode.host)
    }

    @Test
    fun poolFailoverTrackerAdvanceToNextNodeAndLegacyNodeFallback() {
        assertEquals(listOf("emqx-cn", "emqx-global"), MqttNodePool.DEFAULT_NODES.map { it.id })
        val cn = MqttNodePool.DEFAULT_NODES[0]
        val global = MqttNodePool.DEFAULT_NODES[1]
        assertEquals("broker-cn.emqx.io", cn.host)
        assertEquals(8883, cn.tlsPort)
        assertEquals(8084, cn.wssPort)
        assertEquals("/mqtt", cn.wsPath)
        assertEquals("broker.emqx.io", global.host)
        assertEquals(8883, global.tlsPort)
        assertEquals(8084, global.wssPort)
        assertEquals("/mqtt", global.wsPath)

        // 已移除旧节点 ID 应平滑回退到默认首个节点，不报错
        assertEquals("emqx-cn", MqttNodePool.resolveNodeOrDefault("hivemq").id)
        assertEquals("emqx-cn", MqttNodePool.resolveNodeOrDefault("mosquitto").id)
        assertEquals("emqx-cn", MqttNodePool.resolveNodeOrDefault("").id)
        assertEquals("emqx-global", MqttNodePool.resolveNodeOrDefault("emqx-global").id)

        val tracker = PoolFailoverTracker()
        assertEquals("emqx-cn", tracker.selectNodeOrDefault("hivemq").id)
        assertEquals("emqx-global", tracker.selectNodeOrDefault("emqx-global").id)
        assertEquals("emqx-cn", tracker.selectNodeOrDefault("mosquitto").id)

        // 先制造一次失败，再手动切下一节点应清零失败计数并顺序切到下一节点
        tracker.onFailure()
        assertEquals("emqx-global", tracker.advanceToNextNode().id)
        // 清零后单次失败不应立刻再切节点
        assertFalse(tracker.onFailure().switched)
        // 环绕回到节点 0
        assertEquals("emqx-cn", tracker.advanceToNextNode().id)
    }

    @Test
    fun pairingLinkCodecEncodesAndDecodesUrlHash() {
        val payload = PairingQrPayloadV2(
            v = 2,
            m = MqttNodePool.MODE_POOL,
            d = "xt-12345678",
            k = VECTOR_KEY_B64,
            lan = "http://192.168.1.100:8080",
            pub = "https://listen.example.com",
            pin = "1234"
        )
        val url = PairingLinkCodec.encodeToUrl(payload, payload.pub)
        assertTrue(url.startsWith("https://listen.example.com/#cfg="))

        val decoded = PairingLinkCodec.decodeFromUrlOrHash(url).getOrThrow()
        assertEquals(payload.d, decoded.d)
        assertEquals(payload.k, decoded.k)
        assertEquals(payload.m, decoded.m)
        assertEquals(payload.lan, decoded.lan)
        assertEquals(payload.pub, decoded.pub)

        // 未配置 pub 时退化为 #cfg=...
        val bare = PairingLinkCodec.encodeToUrl(payload.copy(pub = null), "")
        assertTrue(bare.startsWith("#cfg="))
        assertEquals(payload.d, PairingLinkCodec.decodeFromUrlOrHash(bare).getOrThrow().d)
    }
}
