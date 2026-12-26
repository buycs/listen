package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.TargetType
import com.xunting.data.model.LibrarySource
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.domain.compiler.PendingEbbinghausAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 艾宾浩斯「内存预演 + 达标提交」纯策略单测（口径 1-A / 2-A）。
 */
class EbbinghausCommitPolicyTest {

    private fun plan(
        name: String = "英语艾宾浩斯",
        source: String = LibrarySource.LOCAL,
        sourceUri: String = "English/Unit1",
        playMode: String = PlaybackMode.EBBINGHAUS,
        targetType: String = TargetType.FOLDER,
        rangeStart: Int? = null,
        rangeEnd: Int? = null,
        trackIdsJson: String? = null,
        modeParamsJson: String? = """{"dailyNew":2,"intervals":[1,2,4],"reviewRepeat":1,"newRepeat":1}""",
        updatedAt: Long = 100L
    ) = ListeningPlanEntity(
        id = 10L,
        name = name,
        source = source,
        sourceUri = sourceUri,
        playMode = playMode,
        targetType = targetType,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        trackIdsJson = trackIdsJson,
        modeParamsJson = modeParamsJson,
        updatedAt = updatedAt
    )

    private fun unit(trackId: Long, durationMs: Long = 60_000L) = CompiledPlayUnit(
        trackId = trackId,
        folderId = 1L,
        title = "T$trackId",
        folderName = "English/Unit1",
        source = LibrarySource.LOCAL,
        localPath = "/sdcard/Xunting/t$trackId.mp3",
        remotePath = null,
        durationMs = durationMs,
        speed = 1.0f,
        stopType = "BY_ROUNDS",
        stopValue = 1
    )

    @Test
    fun `progress threshold requires full 35s and compiled track membership`() {
        val trackSet = setOf(1L, 2L, 3L)
        assertFalse(EbbinghausCommitPolicy.shouldCommitOnProgress(0L, 1L, trackSet))
        assertFalse(EbbinghausCommitPolicy.shouldCommitOnProgress(5_000L, 1L, trackSet))
        assertFalse(EbbinghausCommitPolicy.shouldCommitOnProgress(34_999L, 1L, trackSet))

        // 满 35 秒（包含跨曲目累计 20s + 15s）且归属当前编译集合 -> 提交
        assertTrue(EbbinghausCommitPolicy.shouldCommitOnProgress(35_000L, 2L, trackSet))
        assertTrue(EbbinghausCommitPolicy.shouldCommitOnProgress(42_000L, 3L, trackSet))

        // 非本步编译曲目 -> 拒绝串味提交
        assertFalse(EbbinghausCommitPolicy.shouldCommitOnProgress(40_000L, 999L, trackSet))
        assertFalse(EbbinghausCommitPolicy.shouldCommitOnProgress(40_000L, null, trackSet))
    }

    @Test
    fun `natural step end exempts short audio only on last unit after READY`() {
        val tracks = setOf(10L, 11L)

        // 多首短音频（口径 2-A）：第 1 首 20s 播完还不是整步最后一首 -> 不提交
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 20_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 40_000L,
                isLastUnitOfStep = false,
                finishedTrackId = 10L,
                compiledTrackIds = tracks
            )
        )

        // 单首 20s 短音频自然播完（经历 READY 且真实播放 >= 16s） -> 豁免达标
        assertTrue(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 16_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 20_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )

        // 20s 短音频播放 1s 就拖尾 seek 到末尾 -> 拒绝假完播
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 1_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 20_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )

        // 极短音频（2s < 3s）只要 READY 且真实播放 > 0ms -> 豁免达标
        assertTrue(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 1_500L,
                stepReachedReady = true,
                knownStepWallDurationMs = 2_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 0L,
                stepReachedReady = true,
                knownStepWallDurationMs = 2_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )

        // 3 分钟长音频播放 2s 手动拖到末尾 -> 未满 35s 且未达下限 -> 拒绝假完播
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 2_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 180_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 34_999L,
                stepReachedReady = true,
                knownStepWallDurationMs = 180_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )
        assertTrue(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 35_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 180_000L,
                isLastUnitOfStep = true,
                finishedTrackId = 10L,
                compiledTrackIds = setOf(10L)
            )
        )
    }

    @Test
    fun `unknown step duration falls back to READY plus 3s minimum`() {
        val tracks = setOf(20L)
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 10_000L,
                stepReachedReady = false,
                knownStepWallDurationMs = 0L,
                isLastUnitOfStep = true,
                finishedTrackId = 20L,
                compiledTrackIds = tracks
            )
        )
        assertFalse(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 1_500L,
                stepReachedReady = true,
                knownStepWallDurationMs = 0L,
                isLastUnitOfStep = true,
                finishedTrackId = 20L,
                compiledTrackIds = tracks
            )
        )
        assertTrue(
            EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                stepPlayElapsedMs = 3_000L,
                stepReachedReady = true,
                knownStepWallDurationMs = 0L,
                isLastUnitOfStep = true,
                finishedTrackId = 20L,
                compiledTrackIds = tracks
            )
        )
    }

    @Test
    fun `config fingerprint ignores name and updatedAt but tracks mode source selection and params`() {
        val base = plan()
        val fpBase = EbbinghausCommitPolicy.computeConfigFingerprint(base)

        // 仅改计划名称或更新时间 -> 指纹不变，不误杀正常打卡
        assertEquals(fpBase, EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(name = "新名称", updatedAt = 999L)))
        // 首尾斜杠/大小写与参数顺序规范化 -> 指纹一致
        assertEquals(
            fpBase,
            EbbinghausCommitPolicy.computeConfigFingerprint(
                base.copy(
                    source = "local",
                    sourceUri = "/English/Unit1/",
                    modeParamsJson = """{"dailyNew":2,"intervals":[4,1,2,2],"reviewRepeat":1,"newRepeat":1}"""
                )
            )
        )

        // 改模式 / 目录 / 来源 / 选曲 / 算法参数 -> 指纹全部变化
        assertNotEquals(fpBase, EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(playMode = PlaybackMode.SEQ_RESUME)))
        assertNotEquals(fpBase, EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(sourceUri = "English/Unit2")))
        assertNotEquals(fpBase, EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(source = LibrarySource.NETDISK)))
        assertNotEquals(
            fpBase,
            EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(targetType = TargetType.TRACK_RANGE, rangeStart = 1, rangeEnd = 10))
        )
        assertNotEquals(
            fpBase,
            EbbinghausCommitPolicy.computeConfigFingerprint(base.copy(targetType = TargetType.SPECIFIC_TRACKS, trackIdsJson = "[1,2]"))
        )
        assertNotEquals(
            fpBase,
            EbbinghausCommitPolicy.computeConfigFingerprint(
                base.copy(modeParamsJson = """{"dailyNew":3,"intervals":[1,2,4],"reviewRepeat":1,"newRepeat":1}""")
            )
        )
        assertNotEquals(
            fpBase,
            EbbinghausCommitPolicy.computeConfigFingerprint(
                base.copy(modeParamsJson = """{"dailyNew":2,"intervals":[1,2,7],"reviewRepeat":1,"newRepeat":1}""")
            )
        )
    }

    @Test
    fun `canAttachRestoredPending rejects cross-day or mismatched track snapshots`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val sameDayMs = LocalDate.of(2026, 12, 26).atTime(8, 30).atZone(zone).toInstant().toEpochMilli()
        val prevDayMs = LocalDate.of(2026, 12, 25).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
        val pending = PendingEbbinghausAdvance(
            planId = 10L,
            targetCursorIndex = 2,
            targetDayIndex = 1,
            targetLastAdvanceDate = "2026-12-26",
            targetHistoryJson = """{"1":"0","2":"1"}""",
            compiledTodayIso = "2026-12-26",
            compiledTrackIds = setOf(1L, 2L)
        )
        assertTrue(
            EbbinghausCommitPolicy.canAttachRestoredPending(
                pending = pending,
                restoredStepUnits = listOf(unit(1L), unit(2L)),
                snapshotSavedAtMs = sameDayMs,
                nowTodayIso = "2026-12-26",
                zone = zone
            )
        )
        assertFalse(
            EbbinghausCommitPolicy.canAttachRestoredPending(
                pending = pending,
                restoredStepUnits = listOf(unit(1L), unit(2L)),
                snapshotSavedAtMs = prevDayMs,
                nowTodayIso = "2026-12-26",
                zone = zone
            )
        )
        assertFalse(
            EbbinghausCommitPolicy.canAttachRestoredPending(
                pending = pending,
                restoredStepUnits = listOf(unit(1L), unit(99L)),
                snapshotSavedAtMs = sameDayMs,
                nowTodayIso = "2026-12-26",
                zone = zone
            )
        )
    }
}
