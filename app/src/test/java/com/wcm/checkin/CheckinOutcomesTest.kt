package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 签到结果 → 历史记录的映射（:app 胶水层）。 */
class CheckinOutcomesTest {

    @Test
    fun toEntries_mapsCountsNameAndError() {
        val accounts = listOf(
            Account(uid = "u1", name = "甲", cookie = "c1"),
            Account(uid = "u2", name = "", cookie = "c2"),
        )
        val outcomes = listOf(
            CheckinService.AccountOutcome(uid = "u1", ok = 5, failed = 1, pending = 7),
            CheckinService.AccountOutcome(uid = "u2", error = "Cookie 已失效"),
        )
        val entries = CheckinOutcomes.toEntries("2026-12-31", accounts, outcomes)
        assertEquals(2, entries.size)

        val a = entries[0]
        assertEquals("2026-12-31", a.day)
        assertEquals("甲", a.name)
        assertEquals(7, a.total)
        assertEquals(5, a.ok)
        assertEquals(1, a.fail)
        assertTrue(a.error.isEmpty())
        assertEquals(false, a.success)

        val b = entries[1]
        assertEquals("", b.name)
        assertEquals("Cookie 已失效", b.error)
        assertEquals(false, b.success)
    }

    @Test
    fun fullSuccessIsMarkedSuccess() {
        val accounts = listOf(Account(uid = "u1", name = "甲", cookie = "c"))
        val entries = CheckinOutcomes.toEntries(
            "2026-12-31",
            accounts,
            listOf(CheckinService.AccountOutcome(uid = "u1", ok = 7, failed = 0, pending = 7)),
        )
        assertTrue(entries.single().success)
    }

    @Test
    fun summarize_allDoneOnlyWhenEveryAccountHasOutcome() {
        val accounts = listOf(
            Account(uid = "u1", name = "甲", cookie = "c1"),
            Account(uid = "u2", name = "乙", cookie = "c2"),
        )
        val partial = CheckinOutcomes.summarize(
            "2026-12-31", accounts,
            listOf(CheckinService.AccountOutcome(uid = "u1", ok = 2, failed = 1, pending = 4)),
        )
        assertEquals(false, partial.allDone)
        assertEquals(2, partial.okTopics)
        assertEquals(1, partial.failed)
        assertEquals(1, partial.entries.size)
    }

    @Test
    fun summarize_countsErrorAccountsAsFailed_andEmptyOutcomesNotDone() {
        val accounts = listOf(Account(uid = "u1", name = "甲", cookie = "c1"))
        val err = CheckinOutcomes.summarize(
            "2026-12-31", accounts,
            listOf(CheckinService.AccountOutcome(uid = "u1", error = "Cookie 已失效")),
        )
        assertEquals(true, err.allDone)
        assertEquals(1, err.failed)
        assertEquals(0, err.okTopics)

        val none = CheckinOutcomes.summarize("2026-12-31", accounts, emptyList())
        assertEquals(false, none.allDone)
        assertEquals(0, none.failed)
    }
}
