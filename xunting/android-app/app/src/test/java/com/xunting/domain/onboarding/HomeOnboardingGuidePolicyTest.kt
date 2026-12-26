package com.xunting.domain.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页顶部 3 步单条接力上手向导纯策略单测（JVM）。
 */
class HomeOnboardingGuidePolicyTest {

    private fun input(
        loaded: Boolean = true,
        completed: Boolean = false,
        permissionsOk: Boolean = false,
        hasLocal: Boolean = false,
        hasCloud: Boolean = false,
        hasPlans: Boolean = false,
        hasEffectiveSlot: Boolean = false
    ) = HomeOnboardingInput(
        stateLoaded = loaded,
        onboardingCompleted = completed,
        requiredPermissionsAllGranted = permissionsOk,
        hasLocalAudioResources = hasLocal,
        hasCloudMounts = hasCloud,
        hasExistingPlans = hasPlans,
        hasEffectiveScheduleSlotWithSteps = hasEffectiveSlot
    )

    @Test
    fun `cold start before state loaded always returns NONE without flicker or completion`() {
        val d = HomeOnboardingGuidePolicy.evaluate(input(loaded = false, permissionsOk = false))
        assertEquals(HomeOnboardingStep.NONE, d.step)
        assertNull(d.banner)
        assertFalse(d.shouldMarkCompleted)
        assertFalse(d.suppressPermissionAlertBanner)
    }

    @Test
    fun `relay progresses cleanly through step 1, 2, 3 and marks completed once schedule exists`() {
        val step1 = HomeOnboardingGuidePolicy.evaluate(input(permissionsOk = false))
        assertEquals(HomeOnboardingStep.PERMISSIONS, step1.step)
        assertNotNull(step1.banner)
        assertTrue(step1.banner!!.text.contains("1/3"))
        assertEquals("去设置", step1.banner!!.actionLabel)
        assertTrue("Step 1 应抑制重复权限告警横幅", step1.suppressPermissionAlertBanner)
        assertFalse(step1.shouldMarkCompleted)

        val step2 = HomeOnboardingGuidePolicy.evaluate(input(permissionsOk = true))
        assertEquals(HomeOnboardingStep.RESOURCES, step2.step)
        assertTrue(step2.banner!!.text.contains("2/3"))
        assertEquals("去添加", step2.banner!!.actionLabel)
        assertFalse(step2.suppressPermissionAlertBanner)

        val step3 = HomeOnboardingGuidePolicy.evaluate(input(permissionsOk = true, hasLocal = true))
        assertEquals(HomeOnboardingStep.SCHEDULE, step3.step)
        assertTrue(step3.banner!!.text.contains("3/3"))
        assertEquals("去排课", step3.banner!!.actionLabel)
        assertFalse(step3.shouldMarkCompleted)

        val done = HomeOnboardingGuidePolicy.evaluate(
            input(permissionsOk = true, hasLocal = true, hasEffectiveSlot = true)
        )
        assertEquals(HomeOnboardingStep.NONE, done.step)
        assertNull(done.banner)
        assertTrue("完成后应落库完成标记", done.shouldMarkCompleted)
        assertFalse(done.suppressPermissionAlertBanner)
    }

    @Test
    fun `skipping step 2 works via cloud mount or existing plan fallback`() {
        val viaCloud = HomeOnboardingGuidePolicy.evaluate(input(permissionsOk = true, hasCloud = true))
        assertEquals(HomeOnboardingStep.SCHEDULE, viaCloud.step)

        val viaPlan = HomeOnboardingGuidePolicy.evaluate(input(permissionsOk = true, hasPlans = true))
        assertEquals(HomeOnboardingStep.SCHEDULE, viaPlan.step)
    }

    @Test
    fun `existing user with effective slot or completed flag is silently exempted`() {
        val upgrade = HomeOnboardingGuidePolicy.evaluate(
            input(completed = false, permissionsOk = false, hasEffectiveSlot = true)
        )
        assertEquals(HomeOnboardingStep.NONE, upgrade.step)
        assertTrue("老用户升级存在有效排期时应自动置位完成标记", upgrade.shouldMarkCompleted)
        assertFalse("老用户不抑制原有权限告警", upgrade.suppressPermissionAlertBanner)

        val alreadyCompleted = HomeOnboardingGuidePolicy.evaluate(
            input(completed = true, permissionsOk = false, hasEffectiveSlot = false)
        )
        assertEquals(HomeOnboardingStep.NONE, alreadyCompleted.step)
        assertFalse(alreadyCompleted.shouldMarkCompleted)
        assertFalse(alreadyCompleted.suppressPermissionAlertBanner)
    }
}
