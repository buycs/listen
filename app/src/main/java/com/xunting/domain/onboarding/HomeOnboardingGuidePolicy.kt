package com.xunting.domain.onboarding

/**
 * 首页顶部「单条接力」3 步上手引导步骤。
 */
enum class HomeOnboardingStep {
    /** 1/3：4 项必查权限未全绿 */
    PERMISSIONS,

    /** 2/3：无本地音频资源、无网盘挂载且无已有计划 */
    RESOURCES,

    /** 3/3：尚无包含音频步骤的有效排期时段 */
    SCHEDULE,

    /** 隐藏向导（未加载 / 已完成 / 老用户豁免） */
    NONE
}

data class HomeOnboardingBannerSpec(
    val step: HomeOnboardingStep,
    val stepLabel: String,
    val body: String,
    val text: String,
    val actionLabel: String
)

data class HomeOnboardingInput(
    val stateLoaded: Boolean,
    val onboardingCompleted: Boolean,
    val requiredPermissionsAllGranted: Boolean,
    val hasLocalAudioResources: Boolean,
    val hasCloudMounts: Boolean,
    val hasExistingPlans: Boolean,
    val hasEffectiveScheduleSlotWithSteps: Boolean
)

data class HomeOnboardingDecision(
    val step: HomeOnboardingStep,
    val banner: HomeOnboardingBannerSpec?,
    val shouldMarkCompleted: Boolean,
    val suppressPermissionAlertBanner: Boolean
)

/**
 * 首页顶部 3 步单条接力上手引导纯策略（JVM 可单测）：
 * - 冷启动未就绪一律返回 NONE，杜绝首帧闪黄条；
 * - 已完成或老用户已建有有效排期时段 → NONE 并落库完成标记，不打扰老用户；
 * - Step 1（权限）展示期间抑制 HomeAlertBanners 中重复的权限/闹钟条，防止顶部叠罗汉。
 */
object HomeOnboardingGuidePolicy {
    private val STEP_PERMISSIONS = HomeOnboardingBannerSpec(
        step = HomeOnboardingStep.PERMISSIONS,
        stepLabel = "1/3",
        body = "开启定时与后台权限",
        text = "上手 1/3 · 开启定时与后台权限",
        actionLabel = "去设置"
    )
    private val STEP_RESOURCES = HomeOnboardingBannerSpec(
        step = HomeOnboardingStep.RESOURCES,
        stepLabel = "2/3",
        body = "添加本地音频或绑定网盘",
        text = "上手 2/3 · 添加本地音频或绑定网盘",
        actionLabel = "去添加"
    )
    private val STEP_SCHEDULE = HomeOnboardingBannerSpec(
        step = HomeOnboardingStep.SCHEDULE,
        stepLabel = "3/3",
        body = "建一条自动播放课表",
        text = "上手 3/3 · 建一条自动播放课表",
        actionLabel = "去排课"
    )

    private val HIDDEN = HomeOnboardingDecision(
        step = HomeOnboardingStep.NONE,
        banner = null,
        shouldMarkCompleted = false,
        suppressPermissionAlertBanner = false
    )

    fun evaluate(input: HomeOnboardingInput): HomeOnboardingDecision {
        if (!input.stateLoaded) return HIDDEN
        if (input.onboardingCompleted) return HIDDEN
        if (input.hasEffectiveScheduleSlotWithSteps) {
            return HomeOnboardingDecision(
                step = HomeOnboardingStep.NONE,
                banner = null,
                shouldMarkCompleted = true,
                suppressPermissionAlertBanner = false
            )
        }
        if (!input.requiredPermissionsAllGranted) {
            return HomeOnboardingDecision(
                step = HomeOnboardingStep.PERMISSIONS,
                banner = STEP_PERMISSIONS,
                shouldMarkCompleted = false,
                suppressPermissionAlertBanner = true
            )
        }
        val hasResources = input.hasLocalAudioResources || input.hasCloudMounts || input.hasExistingPlans
        if (!hasResources) {
            return HomeOnboardingDecision(
                step = HomeOnboardingStep.RESOURCES,
                banner = STEP_RESOURCES,
                shouldMarkCompleted = false,
                suppressPermissionAlertBanner = false
            )
        }
        return HomeOnboardingDecision(
            step = HomeOnboardingStep.SCHEDULE,
            banner = STEP_SCHEDULE,
            shouldMarkCompleted = false,
            suppressPermissionAlertBanner = false
        )
    }
}
