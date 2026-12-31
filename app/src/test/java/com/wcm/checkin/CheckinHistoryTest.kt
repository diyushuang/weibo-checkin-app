package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 签到历史：编解码往返、坏行容错、last-wins、连续天数与 30 天窗口。 */
class CheckinHistoryTest {

    private fun entry(
        day: String,
        uid: String = "u1",
        name: String = "账号",
        total: Int = 5,
        ok: Int = 5,
        fail: Int = 0,
        error: String = "",
    ) = CheckinHistory.Entry(day, uid, name, total, ok, fail, error)

    @Test
    fun encodeDecode_roundTrip() {
        val e = entry("2026-12-31", name = "昵称", total = 7, ok = 6, fail = 1)
        assertEquals(e, CheckinHistory.decode(CheckinHistory.encode(e)))
    }

    @Test
    fun decode_badLinesAreSkipped() {
        val text = listOf(
            CheckinHistory.encode(entry("2026-12-30")),
            "not json",
            """{"d":"","u":"x"}""",
            CheckinHistory.encode(entry("2026-12-31")),
        ).joinToString("\n")
        val all = CheckinHistory.decodeAll(text)
        assertEquals(2, all.size)
        assertNull(CheckinHistory.decode("{broken"))
    }

    @Test
    fun latestPerDay_lastWriteWins() {
        val entries = listOf(
            entry("2026-12-31", total = 5, ok = 2, fail = 3),
            entry("2026-12-31", total = 5, ok = 5, fail = 0),
            entry("2026-12-30", ok = 5),
        )
        val latest = CheckinHistory.latestPerDay(entries)
        assertEquals(2, latest.size)
        val today = latest.first { it.day == "2026-12-31" }
        assertTrue(today.success)
        assertEquals(5, today.ok)
    }

    @Test
    fun success_requiresNoErrorNoFailAndAllPendingSigned() {
        assertTrue(entry("2026-12-31", total = 5, ok = 5).success)
        assertTrue(entry("2026-12-31", total = 0, ok = 0).success)
        assertFalse(entry("2026-12-31", total = 5, ok = 4).success)
        assertFalse(entry("2026-12-31", total = 5, ok = 5, error = "探活失败").success)
        assertFalse(entry("2026-12-31", total = 5, ok = 4, fail = 1).success)
    }

    @Test
    fun stats_streakCountsTodayAndWalksBack() {
        val entries = listOf(
            entry("2026-12-29"),
            entry("2026-12-30"),
            entry("2026-12-31"),
            entry("2026-12-27"),
            // 12-28 缺失 → 连续在 12-27 中断
        )
        val stats = CheckinHistory.stats(entries, "2026-12-31", windowDays = 7).single()
        assertEquals(3, stats.streak)
        assertEquals(4, stats.successDays)
        assertEquals(0, stats.failedDays)
    }

    @Test
    fun stats_todayNotYetSigned_keepsStreakFromYesterday() {
        val entries = listOf(entry("2026-12-29"), entry("2026-12-30"))
        val stats = CheckinHistory.stats(entries, "2026-12-31", windowDays = 7).single()
        assertEquals(2, stats.streak)
        assertEquals(0, stats.failedDays)
        assertEquals(CheckinHistory.DayMark.Result.NONE, stats.days.last().result)
    }

    @Test
    fun stats_failedDayBreaksStreakAndRecordsError() {
        val entries = listOf(
            entry("2026-12-30"),
            entry("2026-12-31", total = 5, ok = 3, fail = 2),
        )
        val stats = CheckinHistory.stats(entries, "2026-12-31", windowDays = 7).single()
        assertEquals(0, stats.streak)
        assertEquals(1, stats.failedDays)
        assertEquals(1, stats.successDays)
        assertEquals(2, stats.checkedDays)
        assertEquals("有超话签到失败", stats.lastError)

        val errored = listOf(entry("2026-12-31", error = "Cookie 失效"))
        assertEquals("Cookie 失效", CheckinHistory.stats(errored, "2026-12-31", 7).single().lastError)
    }

    @Test
    fun stats_windowHasOldestToNewestMarksAndSortsByStreak() {
        val entries = listOf(
            entry("2026-12-31", uid = "b", name = "乙"),
            entry("2026-12-31", uid = "a", name = "甲"),
            entry("2026-12-30", uid = "a", name = "甲"),
        )
        val stats = CheckinHistory.stats(entries, "2026-12-31", windowDays = 30)
        assertEquals(listOf("a", "b"), stats.map { it.uid })
        assertEquals("2026-12-02", stats.first().days.first().day)
        assertEquals("2026-12-31", stats.first().days.last().day)
        assertEquals(CheckinHistory.DayMark.Result.NONE, stats.first().days.first().result)
        assertEquals(2, stats.first().streak)
    }

    @Test
    fun stats_invalidTodayReturnsEmpty() {
        assertTrue(CheckinHistory.stats(listOf(entry("2026-12-31")), "not-a-day").isEmpty())
        assertTrue(CheckinHistory.stats(emptyList(), "2026-12-31").isEmpty())
    }
}
