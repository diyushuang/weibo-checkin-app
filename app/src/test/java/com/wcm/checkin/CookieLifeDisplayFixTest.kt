package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CookieLife] 到期字段防脏值 / 优先级修正与剩余天数四舍五入测试。 */
class CookieLifeDisplayFixTest {

    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    @Test
    fun legacyStoredYear9999IsIgnoredInFavorOfAlf() {
        val anchor = now - day
        val alfSec = (now + 29 * day) / 1000L
        val v = CookieLife.describe(
            cookie = "SUB=x; ALF=$alfSec",
            loginAt = anchor,
            serverExpiresAt = 253_402_300_799_999L, // 旧版本可能已落盘的 9999-12-31
            now = now,
        )
        assertEquals(alfSec * 1000L, v.serverExpiresAt)
        assertEquals(CookieLife.State.OK, v.state)
    }

    @Test
    fun explicitServerExpiryIsNotMinDraggedBackByOlderAlf() {
        val anchor = now - day
        val alfSec = (anchor + 30 * day) / 1000L
        val explicitSubExpiry = anchor + 60 * day
        val v = CookieLife.describe(
            cookie = "SUB=x; ALF=$alfSec",
            loginAt = anchor,
            serverExpiresAt = explicitSubExpiry,
            now = now,
        )
        assertEquals(explicitSubExpiry, v.serverExpiresAt)
        assertEquals(explicitSubExpiry, v.deadlineAt)
        assertTrue(v.serverAuthoritative)
    }

    @Test
    fun daysLeftRoundedDoesNotDropJustIssuedThirtyDayCookieTo29() {
        val alfSec = (now + 30 * day - 5_000) / 1000L // 登录后过了几秒，daysLeft=29.999...
        val v = CookieLife.describe(
            cookie = "SUB=x; ALF=$alfSec",
            loginAt = now - 10_000L,
            now = now,
        )
        assertEquals(30, v.daysLeftRounded)

        val v2 = CookieLife.describe(
            cookie = "SUB=x; ALF=${(now + 29 * day + 10 * day / 24) / 1000L}",
            now = now,
        )
        // 29.4167 天 -> 四舍五入为 29
        assertEquals(29, v2.daysLeftRounded)
    }
}
