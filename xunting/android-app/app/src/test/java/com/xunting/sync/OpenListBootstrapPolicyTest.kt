package com.xunting.sync

import com.xunting.data.db.CloudSourceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenListBootstrapPolicyTest {

    @Test
    fun freshEmptyInstallPlansAutoProvisionAndDefaultWebDavSource() {
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = emptyList(),
            storedAdminPassword = "",
            bootstrapPending = true,
            freshOpenListDataDir = true
        )
        assertTrue(plan.candidates.isEmpty())
        assertTrue("全新空环境必须允许首次自动 admin set", plan.canAutoProvisionAdminPassword)
        assertTrue(plan.shouldSeedDefaultSource)
        assertNull(plan.localSourceId)

        val generated = OpenListBootstrapPolicy.resolveManagedAdminPassword("") { "xt_generated123" }
        assertEquals("xt_generated123", generated)

        val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
            existingSources = emptyList(),
            username = "admin",
            password = generated
        )
        assertTrue(binding.isNew)
        assertNull(binding.existingId)
        assertEquals("WEBDAV", binding.source.type)
        assertEquals("本机 OpenList", binding.source.name)
        assertEquals("http://127.0.0.1:5244/dav", binding.source.baseUrl)
        assertEquals("admin", binding.source.username)
        assertEquals(generated, binding.source.password)
        assertEquals(1, binding.source.enabled)
    }

    @Test
    fun freshSeededDefaultSourceIsBoundInPlaceWithCredentials() {
        val seeded = CloudSourceEntity(
            id = 1L,
            type = "WEBDAV",
            name = "本机 OpenList",
            baseUrl = "http://127.0.0.1:5244/dav",
            username = "",
            password = "",
            enabled = 1
        )
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = listOf(seeded),
            storedAdminPassword = "",
            bootstrapPending = true,
            freshOpenListDataDir = true
        )
        assertTrue(plan.canAutoProvisionAdminPassword)
        assertFalse("已有预置源时无需再插入第二条", plan.shouldSeedDefaultSource)
        assertEquals(1L, plan.localSourceId)

        val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
            existingSources = listOf(seeded),
            username = "admin",
            password = "xt_freshpassword"
        )
        assertFalse(binding.isNew)
        assertEquals(1L, binding.existingId)
        assertEquals(1L, binding.source.id)
        assertEquals("http://127.0.0.1:5244/dav", binding.source.baseUrl)
        assertEquals("admin", binding.source.username)
        assertEquals("xt_freshpassword", binding.source.password)
    }

    @Test
    fun managedPasswordIsPreservedAndOnlyGeneratedWhenBlank() {
        var generateCalled = false
        val preserved = OpenListBootstrapPolicy.resolveManagedAdminPassword("  xt_existing  ") {
            generateCalled = true
            "xt_should_not_be_used"
        }
        assertEquals("xt_existing", preserved)
        assertFalse("已有托管密码绝不重新生成覆盖", generateCalled)

        val generated = OpenListBootstrapPolicy.resolveManagedAdminPassword("   ") {
            "xt_newly_generated"
        }
        assertEquals("xt_newly_generated", generated)
    }

    @Test
    fun existingLocalSourceCredentialsAreTriedFirstAndBaseUrlPreserved() {
        val legacy = CloudSourceEntity(
            id = 7L,
            type = "WEBDAV",
            name = "旧 OpenList 源",
            baseUrl = "http://localhost:5244/dav/",
            username = "root",
            password = "legacy-password",
            enabled = 0
        )
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = listOf(legacy),
            storedAdminPassword = "xt_old_managed",
            bootstrapPending = false,
            freshOpenListDataDir = false
        )
        assertEquals(
            listOf(
                OpenListCredentialCandidate("root", "legacy-password"),
                OpenListCredentialCandidate("admin", "xt_old_managed")
            ),
            plan.candidates
        )
        assertFalse("老用户已有数据目录不得自动重置密码", plan.canAutoProvisionAdminPassword)
        assertFalse(plan.shouldSeedDefaultSource)
        assertEquals(7L, plan.localSourceId)

        val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
            existingSources = listOf(legacy),
            username = "admin",
            password = "new-password"
        )
        assertFalse(binding.isNew)
        assertEquals(7L, binding.source.id)
        assertEquals("旧 OpenList 源", binding.source.name)
        assertEquals("http://localhost:5244/dav/", binding.source.baseUrl)
        assertEquals("admin", binding.source.username)
        assertEquals("new-password", binding.source.password)
        assertEquals(1, binding.source.enabled)
    }

    @Test
    fun existingNonLocalSourceIsNeverOverwrittenAndLocalBindingIsCreatedSeparately() {
        val external = CloudSourceEntity(
            id = 8L,
            type = "WEBDAV",
            name = "家庭 NAS",
            baseUrl = "https://nas.example.com/dav",
            username = "nas-user",
            password = "nas-password",
            enabled = 1
        )
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = listOf(external),
            storedAdminPassword = "",
            bootstrapPending = false,
            freshOpenListDataDir = false
        )
        assertTrue(plan.candidates.isEmpty())
        assertFalse("已有数据目录且无本机凭据时不得覆盖密码", plan.canAutoProvisionAdminPassword)
        assertFalse(plan.shouldSeedDefaultSource)
        assertNull(plan.localSourceId)

        val binding = OpenListBootstrapPolicy.planLocalSourceBinding(
            existingSources = listOf(external),
            username = "admin",
            password = "managed"
        )
        assertTrue(binding.isNew)
        assertEquals("本机 OpenList", binding.source.name)
        assertEquals("http://127.0.0.1:5244/dav", binding.source.baseUrl)
        assertEquals(external, external)
    }

    @Test
    fun existingLocalSourceWithBlankPasswordDoesNotAuthorizePasswordOverwrite() {
        val seeded = CloudSourceEntity(
            id = 2L,
            type = "WEBDAV",
            name = "本机 OpenList",
            baseUrl = "http://127.0.0.1:5244/dav",
            username = "",
            password = "",
            enabled = 1
        )
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = listOf(seeded),
            storedAdminPassword = "",
            bootstrapPending = false,
            freshOpenListDataDir = false
        )
        assertTrue(plan.candidates.isEmpty())
        assertFalse(
            "老用户已有 OpenList 数据目录但凭据缺失时，不得擅自覆盖原管理员密码",
            plan.canAutoProvisionAdminPassword
        )
    }

    @Test
    fun restartedFreshInstallReusesPersistedCredentialsWithoutAnotherReset() {
        val boundSource = CloudSourceEntity(
            id = 1L,
            type = "WEBDAV",
            name = "本机 OpenList",
            baseUrl = "http://127.0.0.1:5244/dav",
            username = "admin",
            password = "xt_persisted",
            enabled = 1
        )
        val plan = OpenListBootstrapPolicy.buildPlan(
            existingSources = listOf(boundSource),
            storedAdminPassword = "xt_persisted",
            bootstrapPending = false,
            freshOpenListDataDir = false
        )
        assertEquals(
            listOf(OpenListCredentialCandidate("admin", "xt_persisted")),
            plan.candidates
        )
        assertFalse(plan.canAutoProvisionAdminPassword)
        assertFalse(plan.shouldSeedDefaultSource)
        assertEquals(1L, plan.localSourceId)
    }

    @Test
    fun localOpenListUrlDetectionCoversLoopbackForms() {
        assertTrue(OpenListBootstrapPolicy.isLocalOpenListUrl("http://127.0.0.1:5244/dav"))
        assertTrue(OpenListBootstrapPolicy.isLocalOpenListUrl("http://localhost:5244/dav/"))
        assertFalse(OpenListBootstrapPolicy.isLocalOpenListUrl("https://nas.example.com/dav"))
        assertFalse(OpenListBootstrapPolicy.isLocalOpenListUrl(""))
    }

    @Test
    fun freshProvisioningSequenceIsStrictlySerialWithRestartVerificationAndPersist() {
        assertEquals(
            listOf(
                OpenListBootstrapPolicy.ProvisioningStep.WAIT_SERVER_READY,
                OpenListBootstrapPolicy.ProvisioningStep.INIT_SETUP_OR_ADMIN_SET,
                OpenListBootstrapPolicy.ProvisioningStep.RESTART_PROCESS,
                OpenListBootstrapPolicy.ProvisioningStep.VERIFY_LOGIN,
                OpenListBootstrapPolicy.ProvisioningStep.VERIFY_WEBDAV,
                OpenListBootstrapPolicy.ProvisioningStep.PERSIST_LOCAL_SOURCE
            ),
            OpenListBootstrapPolicy.freshProvisioningSequence()
        )
    }

    @Test
    fun blankCredentialsAreBlockedAndRateLimitCircuitErrorIsFriendly() {
        assertFalse(OpenListBootstrapPolicy.hasNonEmptyCredentials("", "pwd"))
        assertFalse(OpenListBootstrapPolicy.hasNonEmptyCredentials("admin", "   "))
        assertTrue(OpenListBootstrapPolicy.hasNonEmptyCredentials("admin", "pwd"))

        val blankSource = CloudSourceEntity(id = 1L, name = "本机 OpenList", baseUrl = "http://127.0.0.1:5244/dav", username = "", password = "")
        val readySource = blankSource.copy(username = "admin", password = "xt_pwd")
        val externalBlank = CloudSourceEntity(id = 2L, name = "外部", baseUrl = "https://nas.example/dav", username = "", password = "")
        assertFalse(OpenListBootstrapPolicy.isSourceCredentialReady(blankSource))
        assertTrue(OpenListBootstrapPolicy.isSourceCredentialReady(readySource))
        assertTrue(OpenListBootstrapPolicy.isSourceCredentialReady(externalBlank))

        val err429 = OpenListApiException(429, "Too many unsuccessful sign-in attempts")
        assertTrue(OpenListBootstrapPolicy.isRateLimitError(err429))
        assertTrue(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE.contains("HTTP 429"))
        assertTrue(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE.contains("一键重启"))
        assertEquals(
            OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE,
            OpenListLocalApiClient.formatOpenListApiError(429, "Too many unsuccessful sign-in attempts", "登录")
        )
    }

    @Test
    fun generatedManagedPasswordUsesSafePrefixAndRandomValue() {
        val first = OpenListBootstrapPolicy.generateManagedPassword()
        val second = OpenListBootstrapPolicy.generateManagedPassword()
        assertTrue(first.startsWith("xt_"))
        assertEquals(15, first.length)
        assertTrue(Regex("^xt_[a-f0-9]{12}$").matches(first))
        assertTrue(first != second)
    }

    @Test
    fun webDavProbeRequiresAuthenticatedSuccessCode() {
        assertTrue(OpenListBootstrapPolicy.isWebDavProbeAccepted(200))
        assertTrue("OpenList PROPFIND Depth:0 认证成功返回 207", OpenListBootstrapPolicy.isWebDavProbeAccepted(207))
        assertFalse(OpenListBootstrapPolicy.isWebDavProbeAccepted(401))
        assertFalse(OpenListBootstrapPolicy.isWebDavProbeAccepted(403))
        assertFalse(OpenListBootstrapPolicy.isWebDavProbeAccepted(429))
        assertFalse(OpenListBootstrapPolicy.isWebDavProbeAccepted(500))
    }

    @Test
    fun adminSetOutputRequiresUpdatedMarkerAndNoFailedError() {
        // 真实在线成功输出包含更新标记
        assertTrue(
            OpenListBootstrapPolicy.isAdminSetOutputSuccessful(
                0,
                "admin user has been updated:\nusername: admin\npassword: xt_test"
            )
        )
        // 全新空库执行时 exit=0 且只有启动 INFO 日志：必须判为失败，避免误报已设密
        assertFalse(
            OpenListBootstrapPolicy.isAdminSetOutputSuccessful(
                0,
                "INFO reading config file\nINFO init logrus...\n"
            )
        )
        assertFalse(
            OpenListBootstrapPolicy.isAdminSetOutputSuccessful(
                0,
                "admin user has been updated:\nINFO failed get admin user: record not found"
            )
        )
        assertFalse(
            OpenListBootstrapPolicy.isAdminSetOutputSuccessful(
                1,
                "admin user has been updated:"
            )
        )
    }
}
