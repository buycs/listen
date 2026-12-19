package com.xunting.domain.scheduler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset

/**
 * 唤醒链路 5 段诊断日志与延迟归因单元测试
 */
class WakeupDiagnosticsLoggerTest {

    @Test
    fun `formatLine contains millisecond timestamp, traceId, stage and driftMs`() {
        val targetMs = 1_765_843_500_000L
        val firedMs = targetMs + 250L
        val line = WakeupDiagnosticsLogger.formatLine(
            WakeupTraceRecord(
                traceId = "slot-1-$targetMs",
                stage = WakeupStage.RECEIVER_FIRED,
                timestampMs = firedMs,
                targetAtMs = targetMs,
                detail = "slot=1"
            ),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(line.contains("epochMs=$firedMs"))
        assertTrue(line.contains("trace=slot-1-$targetMs"))
        assertTrue(line.contains("RECEIVER_FIRED"))
        assertTrue(line.contains("driftMs=250"))
        assertTrue(line.contains("slot=1"))
    }

    @Test
    fun `diagnose accurately distinguishes on-time, OS alarm delay and service stall`() {
        val targetMs = 1_765_843_500_000L
        val traceId = WakeupDiagnosticsLogger.buildSlotTraceId(1L, targetMs)

        // 1. 全链路准点（8:05:00 触发，1.2 秒内出声）
        val onTimeRecords = listOf(
            WakeupTraceRecord(traceId, WakeupStage.ALARM_SCHEDULED, targetMs - 60_000L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.RECEIVER_FIRED, targetMs + 120L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.SERVICE_STARTED, targetMs + 260L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.PLAYER_PREPARED, targetMs + 900L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.AUDIO_PLAYING, targetMs + 1_200L, targetMs)
        )
        assertEquals(WakeupDiagnosis.ON_TIME, WakeupDiagnosticsLogger.diagnose(onTimeRecords))

        // 2. 系统未准点发广播（8:05 目标，8:07 亮屏后广播才到）
        val osDelayedRecords = listOf(
            WakeupTraceRecord(traceId, WakeupStage.ALARM_SCHEDULED, targetMs - 60_000L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.RECEIVER_FIRED, targetMs + 120_000L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.SERVICE_STARTED, targetMs + 120_100L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.PLAYER_PREPARED, targetMs + 120_500L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.AUDIO_PLAYING, targetMs + 120_700L, targetMs)
        )
        assertEquals(WakeupDiagnosis.ALARM_DELAYED_BY_OS, WakeupDiagnosticsLogger.diagnose(osDelayedRecords))

        // 3. 广播 8:05 准点到达，但黑屏下服务/播放器被挂起 2 分钟才出声
        val stalledRecords = listOf(
            WakeupTraceRecord(traceId, WakeupStage.ALARM_SCHEDULED, targetMs - 60_000L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.RECEIVER_FIRED, targetMs + 100L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.SERVICE_STARTED, targetMs + 250L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.PLAYER_PREPARED, targetMs + 120_000L, targetMs),
            WakeupTraceRecord(traceId, WakeupStage.AUDIO_PLAYING, targetMs + 120_300L, targetMs)
        )
        assertEquals(WakeupDiagnosis.SERVICE_OR_PLAYER_STALLED, WakeupDiagnosticsLogger.diagnose(stalledRecords))
    }

    @Test
    fun `appendLineToFile rotates old lines cleanly within maxLines`() {
        val tmp = File.createTempFile("wakeup_trace_test", ".log")
        try {
            repeat(5) { idx ->
                WakeupDiagnosticsLogger.appendLineToFile(tmp, "line-$idx", maxLines = 3)
            }
            val lines = tmp.readLines(Charsets.UTF_8)
            assertEquals(listOf("line-2", "line-3", "line-4"), lines)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `formatSafeLine anonymizes track title and masks sensitive fields before persistence`() {
        val targetMs = 1_765_843_500_000L
        val line = WakeupDiagnosticsLogger.formatSafeLine(
            WakeupTraceRecord(
                traceId = "slot-1-$targetMs",
                stage = WakeupStage.PLAYER_PREPARED,
                timestampMs = targetMs + 120L,
                targetAtMs = targetMs,
                detail = "track=《秘密花园》 mode=setAlarmClock error=AUTH_FAILED " +
                    "password=supersecret ip=192.168.1.50 path=/sdcard/Xunting/秘密.mp3"
            ),
            zoneId = ZoneOffset.UTC
        )
        assertTrue(line.contains("epochMs=${targetMs + 120L}"))
        assertTrue(line.contains("trace=slot-1-$targetMs"))
        assertTrue(line.contains("PLAYER_PREPARED"))
        assertTrue(line.contains("driftMs=120"))
        assertTrue(line.contains("mode=setAlarmClock"))
        assertTrue(line.contains("error=AUTH_FAILED"))
        assertTrue(line.contains("track=#"))
        assertTrue(line.contains("192.168.*.*"))
        assertTrue(line.contains("<local-path>"))
        assertFalse(line.contains("秘密花园"))
        assertFalse(line.contains("秘密.mp3"))
        assertFalse(line.contains("supersecret"))
        assertFalse(line.contains("192.168.1.50"))
        assertFalse(line.contains("/sdcard/"))
    }

    @Test
    fun `sanitized record appended to file never contains raw track title`() {
        val tmp = File.createTempFile("wakeup_safe_test", ".log")
        try {
            val record = WakeupTraceRecord(
                traceId = "slot-1-1",
                stage = WakeupStage.AUDIO_PLAYING,
                timestampMs = 1_765_843_501_200L,
                targetAtMs = 1_765_843_500_000L,
                detail = "track=秘密书名"
            )
            val line = WakeupDiagnosticsLogger.formatSafeLine(record, ZoneOffset.UTC)
            WakeupDiagnosticsLogger.appendLineToFile(tmp, line, maxLines = 10)
            val content = tmp.readText(Charsets.UTF_8)
            assertTrue(content.contains("AUDIO_PLAYING"))
            assertTrue(content.contains("track=#"))
            assertFalse(content.contains("秘密书名"))
            assertEquals(listOf(line), WakeupDiagnosticsLogger.readRecentLinesFromFile(tmp, 10))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `readRecentLinesFromFile returns tail lines and sanitizes legacy content`() {
        val tmp = File.createTempFile("wakeup_recent_test", ".log")
        try {
            val legacySensitiveLine =
                "2026-12-19 08:05:00.120 | trace=slot-1-1 | PLAYER_PREPARED track=秘密书名 " +
                    "password=secret ip=192.168.1.50"
            val rawLines = (0 until 5).map { "line-$it" } + legacySensitiveLine
            tmp.writeText(rawLines.joinToString("\n") + "\n", Charsets.UTF_8)

            val tail = WakeupDiagnosticsLogger.readRecentLinesFromFile(tmp, maxLines = 3)
            assertEquals(3, tail.size)
            assertTrue(tail.last().contains("PLAYER_PREPARED"))
            assertTrue(tail.last().contains("track=#"))
            assertFalse(tail.last().contains("秘密书名"))
            assertFalse(tail.last().contains("password=secret"))
            assertFalse(tail.last().contains("192.168.1.50"))

            val missing = File(tmp.parentFile ?: File("."), "wakeup_missing_${System.nanoTime()}.log")
            assertTrue(WakeupDiagnosticsLogger.readRecentLinesFromFile(missing, 10).isEmpty())
            assertTrue(WakeupDiagnosticsLogger.readRecentLinesFromFile(tmp, 0).isEmpty())
        } finally {
            tmp.delete()
        }
    }
}
