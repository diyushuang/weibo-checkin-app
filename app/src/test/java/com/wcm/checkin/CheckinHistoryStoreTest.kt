package com.wcm.checkin

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 签到历史落盘（[CheckinHistoryStore]）单测：追加式 NDJSON、last-wins、坏行容错、超限压缩。
 *
 * 这些路径此前 0 覆盖：历史是纯增值数据，但「写坏一行把整份历史读空」会让统计页
 * 直接显示 0 天，用户会以为签到记录丢了。
 */
class CheckinHistoryStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var ctx: Context
    private lateinit var file: File

    @Before
    fun setUp() {
        ctx = mockk<Context>(relaxed = true)
        every { ctx.filesDir } returns tmp.root
        file = File(tmp.root, "checkin_history.ndjson")
    }

    private fun entry(day: String, uid: String = "u1", ok: Int = 3, total: Int = 3) =
        CheckinHistory.Entry(day = day, uid = uid, name = "甲", total = total, ok = ok, fail = 0)

    @Test
    fun recordAndEntries_lastRecordForSameDayWins() {
        CheckinHistoryStore.record(ctx, listOf(entry("2026-12-30", ok = 1, total = 3)))
        CheckinHistoryStore.record(ctx, listOf(entry("2026-12-30", ok = 3, total = 3)))
        CheckinHistoryStore.record(ctx, listOf(entry("2026-12-31", uid = "u2")))

        val all = CheckinHistoryStore.entries(ctx)
        assertEquals(2, all.size)
        val d30 = all.first { it.day == "2026-12-30" }
        assertEquals("同一天补签后的结果覆盖先前小结", 3, d30.ok)
        assertTrue(d30.success)
        assertTrue(file.readText().lines().filter { it.isNotBlank() }.size == 3)
    }

    @Test
    fun entries_skipsCorruptLinesWithoutLosingOthers() {
        file.writeText(
            "not-json\n" +
                CheckinHistory.encode(entry("2026-12-30")) + "\n" +
                "{\"d\":\"\"}\n" +
                CheckinHistory.encode(entry("2026-12-31", uid = "u2")) + "\n",
        )
        val all = CheckinHistoryStore.entries(ctx)
        assertEquals(2, all.size)
        assertEquals(setOf("u1", "u2"), all.map { it.uid }.toSet())
    }

    @Test
    fun record_compactsFileWhenItGrowsPastLimit() {
        // 6000 条同一天同一账号 → 超过 512KB 阈值触发压缩，只保留 last-wins 的一条
        val entries = (0 until 9000).map { entry("2026-12-31", ok = it % 10, total = 10) }
        CheckinHistoryStore.record(ctx, entries)

        assertTrue("压缩后文件应明显变小", file.length() < 100_000)
        val all = CheckinHistoryStore.entries(ctx)
        assertEquals(1, all.size)
        assertEquals("最后一条胜出", 9, all.single().ok)
    }

    @Test
    fun stats_usesRecordedHistory() {
        CheckinHistoryStore.record(ctx, listOf(entry("2026-12-31")))
        val stats = CheckinHistoryStore.stats(ctx, today = "2026-12-31", windowDays = 30)
        assertEquals(1, stats.size)
        assertEquals(1, stats.single().streak)
        assertEquals(1, stats.single().successDays)
    }
}
