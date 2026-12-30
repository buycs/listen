package com.xunting.remote

import com.xunting.sync.OpenListDirectoryRefreshPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 远控 LIST_CLOUD_DIR 可选字段 forceRefresh 解析单测（Web v220）
 */
class CloudListDirForceRefreshTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun payload(raw: String): JsonObject =
        json.parseToJsonElement(raw).jsonObject

    @Test
    fun `list cloud dir parses optional force refresh defaulting false`() {
        assertFalse(OpenListDirectoryRefreshPolicy.parseForceRefresh(null))
        assertFalse(OpenListDirectoryRefreshPolicy.parseForceRefresh(payload("""{"remotePath":"/quark"}""")))
        assertFalse(
            OpenListDirectoryRefreshPolicy.parseForceRefresh(
                payload("""{"remotePath":"/quark","forceRefresh":false}""")
            )
        )
        assertTrue(
            OpenListDirectoryRefreshPolicy.parseForceRefresh(
                payload("""{"remotePath":"/quark","forceRefresh":true}""")
            )
        )
        assertFalse(
            OpenListDirectoryRefreshPolicy.parseForceRefresh(
                payload("""{"remotePath":"/quark","forceRefresh":"not-bool"}""")
            )
        )
    }
}
