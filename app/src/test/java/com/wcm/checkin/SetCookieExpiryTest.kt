package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** [SetCookieExpiry] 与 [WeiboHttp.serverExpiryFromHeaders] 的失真根因回归测试。 */
class SetCookieExpiryTest {

    private val now = 1_800_000_000_000L

    @Test
    fun sessionCookieWithoutExpiryNeverBecomesYear9999() {
        val h = "SUB=token; Path=/; Domain=.weibo.cn; HttpOnly"
        assertEquals(0L, SetCookieExpiry.explicitExpiryOf(h, now))
        val merged = "SUB=token; ALF=1900000000"
        val exps = SetCookieExpiry.collectHeaderExpiries(listOf(h), now)
        assertEquals(0L, exps.size.toLong())
        // 回到 ALF（2030 年左右的真实戳），绝不返回 253402300799999
        assertEquals(1_900_000_000_000L, WeiboHttp.serverExpiryFromHeaders(exps, merged))
    }

    @Test
    fun domainWeiboComCookieIsNotRejectedByRequestHostMismatch() {
        val expStr = ZonedDateTime.parse("2031-01-01T00:00:00Z")
            .format(DateTimeFormatter.RFC_1123_DATE_TIME)
        val h = "SUB=abc; Domain=.weibo.com; Path=/; Expires=$expStr; HttpOnly"
        val expected = ZonedDateTime.parse("2031-01-01T00:00:00Z").toInstant().toEpochMilli()
        assertEquals(expected, SetCookieExpiry.explicitExpiryOf(h, now))
    }

    @Test
    fun maxAgeTakesPriorityOverExpiresAndPastDateExpiresReturnsZero() {
        val h = "SUB=abc; Max-Age=3600; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.weibo.com"
        assertEquals(now + 3_600_000L, SetCookieExpiry.explicitExpiryOf(h, now))

        val expired = "SUB=abc; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.weibo.com"
        assertEquals(0L, SetCookieExpiry.explicitExpiryOf(expired, now))
    }

    @Test
    fun deletionHeaderRemovesKeyInsteadOfWritingValue() {
        val base = linkedMapOf("XSRF-TOKEN" to "old", "SUB" to "keep")
        assertTrue(SetCookieExpiry.isDeletion("XSRF-TOKEN=nonempty123; Max-Age=0; Domain=.weibo.cn"))
        SetCookieExpiry.mergeSetCookieInto(base, "XSRF-TOKEN=nonempty123; Max-Age=0; Domain=.weibo.cn")
        assertFalse(base.containsKey("XSRF-TOKEN"))
        assertEquals("keep", base["SUB"])

        SetCookieExpiry.mergeSetCookieInto(base, "SUB=newval; Path=/")
        assertEquals("newval", base["SUB"])
    }

    @Test
    fun shortSsologinStateCookieDoesNotShorten30DayAlf() {
        val alSeconds = (now + 30L * 86_400_000L) / 1000L
        val headers = listOf(
            "SSOLoginState=1798548796; Max-Age=7200; Domain=.weibo.com",
            "SCF=scfv; Max-Age=600; Domain=.weibo.cn",
            "ALF=$alSeconds; Max-Age=2592000; Domain=.weibo.cn",
        )
        val exps = SetCookieExpiry.collectHeaderExpiries(headers, now)
        // 手造 map 里也塞进短命 SSOLoginState，serverExpiryFromHeaders 同样不认
        val manual = mapOf("SSOLoginState" to now + 7_200_000L, "SCF" to now + 600_000L)
        val merged = "SUB=x; ALF=$alSeconds"
        assertEquals(alSeconds * 1000L, WeiboHttp.serverExpiryFromHeaders(exps, merged))
        assertEquals(alSeconds * 1000L, WeiboHttp.serverExpiryFromHeaders(manual, merged))
    }

    @Test
    fun explicitSubExpiryWinsOverAlfAndYear9999Ignored() {
        val alSeconds = (now + 30L * 86_400_000L) / 1000L
        val merged = "SUB=x; ALF=$alSeconds"
        val subExp = now + 90L * 86_400_000L
        assertEquals(subExp, WeiboHttp.serverExpiryFromHeaders(mapOf("SUB" to subExp), merged))
        // 调用方若塞入 OkHttp 会话默认伪值（9999 年），必须忽略并退回 ALF
        val sentinel = 253_402_300_799_999L
        assertEquals(alSeconds * 1000L, WeiboHttp.serverExpiryFromHeaders(mapOf("SUB" to sentinel), merged))
    }
}
