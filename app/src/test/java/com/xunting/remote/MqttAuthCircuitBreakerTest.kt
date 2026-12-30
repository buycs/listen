package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MqttAuthCircuitBreakerTest {

    @Test
    fun detectsAuthFailureByMessage() {
        assertTrue(MqttBridgeService.isAuthFailure(RuntimeException("Connection refused: Not authorized")))
        assertTrue(MqttBridgeService.isAuthFailure(RuntimeException("CONNACK BAD_USER_NAME_OR_PASSWORD")))
        assertTrue(MqttBridgeService.isAuthFailure(RuntimeException("outer", IllegalStateException("Bad username or password"))))
    }

    @Test
    fun ignoresTransientNetworkErrors() {
        assertFalse(MqttBridgeService.isAuthFailure(RuntimeException("Connection timed out")))
        assertFalse(MqttBridgeService.isAuthFailure(RuntimeException("Unable to resolve host")))
        assertFalse(MqttBridgeService.isAuthFailure(null))
    }

    @Test
    fun buildClientIdIsDeterministicWithoutRandomSuffix() {
        val id1 = MqttBridgeService.buildClientId("xt-12345678")
        val id2 = MqttBridgeService.buildClientId("  xt-12345678  ")
        assertEquals("xunting-dev-xt-12345678", id1)
        assertEquals(id1, id2)
    }
}
