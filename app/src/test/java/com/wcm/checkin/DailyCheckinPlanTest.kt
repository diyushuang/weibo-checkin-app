package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** 定时签到的排期计算：今天 8 点前 → 今天 8 点；8 点后 → 明天 8 点；恒 > 0。 */
class DailyCheckinPlanTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** 2026-12-31 07:30:00 +08:00 */
    private fun at(hour: Int, minute: Int, second: Int, dayOffset: Long = 0): Long {
        val base = java.time.ZonedDateTime.of(2026, 12, 31, hour, minute, second, 0, zone)
        return base.plusDays(dayOffset).toInstant().toEpochMilli()
    }

    @Test
    fun beforeHour_returnsSameDayDelay() {
        // 07:30 → 30 分钟
        assertEquals(30 * 60_000L, DailyCheckinPlan.initialDelayMs(at(7, 30, 0), 8, zone))
    }

    @Test
    fun exactlyAtHour_rollsToNextDay() {
        // 08:00:00 已到点：顺延到明天，避免入队即跑
        assertEquals(24 * 3600_000L, DailyCheckinPlan.initialDelayMs(at(8, 0, 0), 8, zone))
    }

    @Test
    fun afterHour_returnsNextDayDelay() {
        // 23:00 → 9 小时后（明天 08:00）
        assertEquals(9 * 3600_000L, DailyCheckinPlan.initialDelayMs(at(23, 0, 0), 8, zone))
    }

    @Test
    fun customHourIsRespectedAndDelayIsAlwaysPositive() {
        // 00:00 整，目标 0 点 → 已过 → 明天 0 点
        val delay = DailyCheckinPlan.initialDelayMs(at(0, 0, 0), 0, zone)
        assertTrue(delay > 0)
        assertEquals(24 * 3600_000L, delay)
        // 任意时刻的延迟都在 (0, 24h]
        listOf(at(0, 0, 1), at(7, 59, 59), at(8, 0, 1), at(12, 0, 0), at(23, 59, 59)).forEach { now ->
            val d = DailyCheckinPlan.initialDelayMs(now, 8, zone)
            assertTrue("delay=$d", d in 1..(24 * 3600_000L))
        }
    }
}
