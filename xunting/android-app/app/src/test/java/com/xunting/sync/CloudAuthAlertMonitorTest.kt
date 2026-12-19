package com.xunting.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudAuthAlertMonitorTest {

    private fun storage(
        mountPath: String,
        driver: String,
        status: String,
        disabled: Boolean = false
    ) = OpenListStorageItem(
        mountPath = mountPath,
        driver = driver,
        status = status,
        disabled = disabled
    )

    private fun quarkStorage(status: String) =
        storage("/quark", OpenListLocalApiClient.DRIVER_QUARK, status)

    private fun baiduStorage(status: String) =
        storage("/baidu", OpenListLocalApiClient.DRIVER_BAIDU, status)

    /** 测试夹具：注入可控时钟、OpenList 就绪开关、存储快照与回调记录 */
    private class Harness(scope: CoroutineScope) {
        var nowMs: Long = 1_000_000L
        var openListReady: Boolean = true
        var inspectCalls: Int = 0
        var storagesResult: Result<List<OpenListStorageItem>> = Result.success(emptyList())
        val changedEvents = mutableListOf<List<CloudAuthAlertItem>>()
        val monitor = CloudAuthAlertMonitor(
            scope = scope,
            isOpenListReady = { openListReady },
            inspectStorages = {
                inspectCalls++
                storagesResult
            },
            onAlertsChanged = { changedEvents.add(it) },
            clockMs = { nowMs }
        )
    }

    @Test
    fun singleTransientStream403DoesNotRaiseAlertOrProbe() = runTest {
        // 单次直链 403 仅记录瞬时提示，绝不置位告警，也绝不触发探测
        val h = Harness(this)
        h.monitor.recordTransientStreamAuthHint("/quark/a.mp3", 403)
        advanceUntilIdle()

        assertTrue(h.monitor.alerts.value.isEmpty())
        assertEquals(0, h.inspectCalls)
        assertTrue(h.changedEvents.isEmpty())
    }

    @Test
    fun exhaustedAuthFailureRaisesAlertOnlyWhenOpenListConfirmsCredentialInvalid() = runTest {
        // 1) OpenList 存储状态正常时，重试耗尽核验后不应误报
        val healthy = Harness(this)
        healthy.storagesResult = Result.success(listOf(quarkStorage("work")))
        assertTrue(healthy.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, healthy.inspectCalls)
        assertTrue(healthy.monitor.alerts.value.isEmpty())
        assertTrue(healthy.changedEvents.isEmpty())

        // 2) OpenList 确认 cookie 失效（401）时才置位夸克告警并触发回调
        val expired = Harness(this)
        expired.storagesResult = Result.success(
            listOf(quarkStorage("cookie expired (401)"))
        )
        assertTrue(expired.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))

        val alerts = expired.monitor.alerts.value
        assertEquals(1, alerts.size)
        val item = alerts.first()
        assertEquals("quark", item.providerKey)
        assertEquals("夸克网盘", item.providerLabel)
        assertEquals("/quark", item.mountPath)
        assertTrue(item.reason.contains("cookie"))
        assertTrue(item.reason.length <= 48)

        assertEquals(1, expired.changedEvents.size)
        assertEquals(alerts, expired.changedEvents.last())
    }

    @Test
    fun passiveProbeRespectsCooldownAndSkipsWhenOpenListNotReady() = runTest {
        val h = Harness(this)
        h.storagesResult = Result.success(listOf(quarkStorage("work")))

        // 首次探测成功消耗冷却窗口
        assertTrue(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, h.inspectCalls)

        // 5 分钟冷却期内再次调用不会重复探测
        h.nowMs += 60_000L
        assertFalse(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, h.inspectCalls)

        // 距首次探测 5 分钟差 1ms 仍在冷却期内
        h.nowMs = 1_000_000L + CloudAuthAlertMonitor.DEFAULT_PASSIVE_COOLDOWN_MS - 1L
        assertFalse(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, h.inspectCalls)

        // 时钟前进满 5 分钟后恢复允许探测
        h.nowMs = 1_000_000L + CloudAuthAlertMonitor.DEFAULT_PASSIVE_COOLDOWN_MS
        assertTrue(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(2, h.inspectCalls)

        // OpenList 未就绪时直接跳过，不误报也不消耗探测
        val notReady = Harness(this)
        notReady.openListReady = false
        assertFalse(notReady.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(0, notReady.inspectCalls)
        assertTrue(notReady.monitor.alerts.value.isEmpty())
    }

    @Test
    fun probeFailureDoesNotFabricateAlert() = runTest {
        // inspectStorages 失败（例如 OpenList 临时不可达）不凭空置位告警
        val h = Harness(this)
        h.storagesResult = Result.failure(IllegalStateException("OpenList 临时不可达"))
        assertFalse(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, h.inspectCalls)
        assertTrue(h.monitor.alerts.value.isEmpty())
        assertTrue(h.changedEvents.isEmpty())
    }

    @Test
    fun reloginClearsAlertImmediatelyAndSnapshotRecoveryAutoClears() = runTest {
        val h = Harness(this)
        h.storagesResult = Result.success(listOf(quarkStorage("cookie expired (401)")))
        assertTrue(h.monitor.verifyOnAuthFailureExhausted("/quark/a.mp3", "HTTP 403"))
        assertEquals(1, h.monitor.alerts.value.size)

        // 重新登录成功后立即清空夸克告警并触发回调
        h.monitor.clearProviderAlert("quark")
        assertTrue(h.monitor.alerts.value.isEmpty())
        assertEquals(2, h.changedEvents.size)
        assertTrue(h.changedEvents.last().isEmpty())

        // 再次恢复告警后，通过存储快照变为 work 自动消除告警
        h.monitor.applyStorageSnapshot(listOf(quarkStorage("cookie expired (401)")))
        assertEquals(1, h.monitor.alerts.value.size)
        h.monitor.applyStorageSnapshot(listOf(quarkStorage("work")))
        assertTrue(h.monitor.alerts.value.isEmpty())
        assertTrue(h.changedEvents.last().isEmpty())
    }

    @Test
    fun activeInspectBoundariesAndNetworkTimeoutNotMisreported() = runTest {
        val h = Harness(this)

        // 无网盘源直接跳过
        assertFalse(h.monitor.maybeActiveInspect(hasCloudSources = false))
        assertEquals(0, h.inspectCalls)

        // OpenList 未就绪直接跳过
        h.openListReady = false
        assertFalse(h.monitor.maybeActiveInspect(hasCloudSources = true))
        assertEquals(0, h.inspectCalls)
        h.openListReady = true

        // 纯网络超时文案不误判为凭证失效
        h.storagesResult = Result.success(
            listOf(quarkStorage("context deadline exceeded / timeout"))
        )
        assertTrue(h.monitor.maybeActiveInspect(hasCloudSources = true))
        assertEquals(1, h.inspectCalls)
        assertTrue(h.monitor.alerts.value.isEmpty())

        // 30 分钟冷却期内不重复巡检
        h.nowMs += 10 * 60_000L
        assertFalse(h.monitor.maybeActiveInspect(hasCloudSources = true))
        assertEquals(1, h.inspectCalls)

        // 时钟前进满 30 分钟后恢复巡检
        h.nowMs = 1_000_000L + CloudAuthAlertMonitor.DEFAULT_ACTIVE_COOLDOWN_MS
        assertTrue(h.monitor.maybeActiveInspect(hasCloudSources = true))
        assertEquals(2, h.inspectCalls)
        assertTrue(h.monitor.alerts.value.isEmpty())
    }

    @Test
    fun asyncAuthFailureEntryAndActiveInspectLaunchInScope() = runTest {
        val h = Harness(this)
        h.storagesResult = Result.success(listOf(baiduStorage("access_token expired")))

        h.monitor.onAuthFailureExhausted("/baidu/a.mp3", "HTTP 401")
        advanceUntilIdle()

        assertEquals(1, h.inspectCalls)
        assertEquals(1, h.monitor.alerts.value.size)
        assertEquals("baidu", h.monitor.alerts.value.first().providerKey)
        assertEquals("百度网盘", h.monitor.alerts.value.first().providerLabel)

        // 主动巡检异步入口可正常触发；随后 30 分钟主动冷却窗口内不重复探测
        h.monitor.triggerActiveInspectAsync(hasCloudSources = true)
        advanceUntilIdle()
        assertEquals(2, h.inspectCalls)
        assertFalse(h.monitor.maybeActiveInspect(hasCloudSources = true))
        assertEquals(2, h.inspectCalls)
    }

    @Test
    fun classifierDedupSortingAndReasonTruncation() = runTest {
        val h = Harness(this)
        val longExpiredReason = "cookie expired " + "x".repeat(80)
        h.monitor.applyStorageSnapshot(
            listOf(
                storage("/custom/music", "AliyundriveOpen", "token 过期"),
                baiduStorage("access_token expired"),
                quarkStorage(longExpiredReason),
                // 同一 providerKey 重复项应去重
                storage("/quark2", OpenListLocalApiClient.DRIVER_QUARK, "need login"),
                // 已停用存储即使有鉴权词也不告警
                storage("/disabled", OpenListLocalApiClient.DRIVER_QUARK, "cookie expired", disabled = true),
                // 纯瞬时网络错误不告警
                quarkStorage("connection refused")
            )
        )
        // 若 quark 先插入，重复项被去重，仅保留 quark 一条；这里再校验定制排序
        val alerts = h.monitor.alerts.value
        assertEquals(3, alerts.size)
        assertEquals(listOf("quark", "baidu", "/custom/music"), alerts.map { it.providerKey })
        assertEquals("夸克网盘", alerts[0].providerLabel)
        assertEquals("百度网盘", alerts[1].providerLabel)
        assertEquals("/custom/music", alerts[2].providerLabel)
        assertEquals(48, alerts[0].reason.length)
        assertTrue(alerts[0].reason.length <= 48)

        // 分类器直接校验：瞬时网络关键词与鉴权关键词互斥判断
        assertFalse(CloudAuthErrorClassifier.isStorageCredentialFailure(quarkStorage("work")))
        assertFalse(CloudAuthErrorClassifier.isStorageCredentialFailure(quarkStorage("")))
        assertFalse(
            CloudAuthErrorClassifier.isStorageCredentialFailure(
                quarkStorage("dial tcp: i/o timeout, context canceled")
            )
        )
        assertTrue(
            CloudAuthErrorClassifier.isStorageCredentialFailure(
                quarkStorage("need login: refresh_token invalid")
            )
        )
        assertEquals(401, CloudAuthErrorClassifier.extractHttpStatusCode(
            IllegalStateException("HTTP 401 Unauthorized")
        ))
        assertTrue(CloudAuthErrorClassifier.isAuthHttpCode(403))
        assertFalse(CloudAuthErrorClassifier.isAuthHttpCode(404))
    }
}
