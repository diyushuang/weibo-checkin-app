package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LoginCookiePolicy] 纯函数单测：账密候选兼容不变量 + 短信分域桶兜底 + 退避/ALC 策略。 */
class LoginCookiePolicyTest {

    @Test
    fun legacyFirstTwoCandidatesAreByteIdenticalToOldOrders() {
        val byUrl = listOf(
            mapOf("SUB" to "p_sub", "ALC" to "p_alc", "X-CSRF-TOKEN" to "t1"),
            mapOf("SUB" to "web_sub", "ALF" to "123", "SRF" to "srf1"),
            mapOf("SUB" to "m_sub", "SUBP" to "m_subp", "ALF" to "456"),
            mapOf("WEIBOCN_FROM" to "w1"),
            emptyMap(),
            emptyMap(),
            mapOf("LT" to "lt1"),
        )
        val candidates = LoginCookiePolicy.buildCandidates(byUrl)
        // 旧 A：[0,1,2]，后写的覆盖同名键（m 域最后覆盖）
        val legacyA = LinkedHashMap<String, String>().apply {
            putAll(byUrl[0]); putAll(byUrl[1]); putAll(byUrl[2])
        }
        val legacyB = LinkedHashMap<String, String>().apply {
            putAll(byUrl[0]); putAll(byUrl[2]); putAll(byUrl[1])
        }
        assertEquals(WeiboHttp.cookieToString(legacyA), candidates[0])
        assertEquals(WeiboHttp.cookieToString(legacyB), candidates[1])
    }

    @Test
    fun passwordOnlyLegacyCookieProducesSingleCandidate() {
        // 网页账密典型场景：.weibo.com 一套完整 SUB/SUBP/ALF，m 域暂时没有
        val byUrl = listOf(
            mapOf("X-CSRF-TOKEN" to "t"),
            mapOf("SUB" to "real", "SUBP" to "p", "ALF" to "1900000000"),
            emptyMap(),
        )
        val c = LoginCookiePolicy.buildCandidates(byUrl)
        // 第一位仍是旧合并串（含 passport 的 X-CSRF-TOKEN），账密 happy path 第一发即命中
        val legacyA = WeiboHttp.cookieToString(
            linkedMapOf("X-CSRF-TOKEN" to "t", "SUB" to "real", "SUBP" to "p", "ALF" to "1900000000")
        )
        assertEquals(legacyA, c[0])
        // 其后追加纯 weibo.com 域桶作为兜底候选
        val pureWeb = c.drop(1).firstOrNull { WeiboHttp.parseCookieString(it).size == 3 }
        assertTrue(pureWeb != null)
        val jar = WeiboHttp.parseCookieString(pureWeb!!)
        assertEquals("real", jar["SUB"])
        assertEquals("p", jar["SUBP"])
    }

    @Test
    fun domainBucketCandidatesAvoidCrossDomainSubPpairing() {
        // 模拟跨域串扰风险：m 域只剩访客 SUB，主站有真实 SUB + SUBP；另有裸 weibo.cn host-only 字段
        val byUrl = listOf(
            mapOf("X-CSRF-TOKEN" to "t"),
            mapOf("SUB" to "web_real", "SUBP" to "web_subp", "ALF" to "1900000000"),
            mapOf("SUB" to "m_guest"),
            mapOf("SUB" to "passport_only"),
            mapOf("EXTRA_BARE" to "b1", "ALF" to "1900000000"),
            mapOf("SID" to "s1"),
            mapOf("ALC" to "login_alc"),
        )
        val c = LoginCookiePolicy.buildCandidates(byUrl)
        assertTrue(c.size <= LoginCookiePolicy.MAX_CANDIDATES)
        assertEquals(c.size, c.distinct().size)

        // 纯 m.weibo.cn 桶原样保留（key 集合只有 m 域字段，不串入主站 SUBP）
        val pureM = c.firstOrNull {
            val j = WeiboHttp.parseCookieString(it)
            j["SUB"] == "m_guest" && !j.containsKey("SUBP") && j.size == 1
        }
        assertTrue("pure m candidate missing", pureM != null)
        assertFalse(WeiboHttp.parseCookieString(pureM!!).containsKey("SUBP"))

        // .weibo.cn 域内合并桶：m 域覆盖裸域同名 SUB，同时保留裸域 EXTRA_BARE
        val cnBucket = c.firstOrNull { WeiboHttp.parseCookieString(it)["EXTRA_BARE"] == "b1" }
        assertTrue(cnBucket != null)
        val cnJar = WeiboHttp.parseCookieString(cnBucket!!)
        assertEquals("m_guest", cnJar["SUB"])
        assertEquals("1900000000", cnJar["ALF"])
    }

    @Test
    fun hasSessionCandidate_doesNotRequireScfOrAlf() {
        assertTrue(LoginCookiePolicy.hasSessionCandidate(mapOf("SUB" to "a", "SUBP" to "b")))
        assertTrue(LoginCookiePolicy.hasSessionCandidate(mapOf("SUBP" to "b")))
        assertTrue(LoginCookiePolicy.hasSessionCandidate(mapOf("ALC" to "c")))
        assertFalse(LoginCookiePolicy.hasSessionCandidate(mapOf("X-CSRF-TOKEN" to "t")))
        assertFalse(LoginCookiePolicy.hasSessionCandidate(mapOf("SUB" to "")))
    }

    @Test
    fun nextPollDelay_backoffOnlyWhenSnapshotUnchanged() {
        assertEquals(1500L, LoginCookiePolicy.nextPollDelayMs(failedChecks = 1, snapshotChanged = true))
        assertEquals(2500L, LoginCookiePolicy.nextPollDelayMs(failedChecks = 1, snapshotChanged = false))
        assertEquals(4000L, LoginCookiePolicy.nextPollDelayMs(failedChecks = 2, snapshotChanged = false))
        assertEquals(6000L, LoginCookiePolicy.nextPollDelayMs(failedChecks = 3, snapshotChanged = false))
        assertEquals(10_000L, LoginCookiePolicy.nextPollDelayMs(failedChecks = 99, snapshotChanged = false))
    }

    @Test
    fun shouldDeferForNavigation_onlyDuringInitialSettleWindow() {
        val t0 = 1_000_000L
        assertFalse(LoginCookiePolicy.shouldDeferForNavigation(t0 + 100, 0L))
        assertTrue(LoginCookiePolicy.shouldDeferForNavigation(t0 + 1_000, t0))
        assertFalse(LoginCookiePolicy.shouldDeferForNavigation(t0 + 1_500, t0))
        // 时钟回拨时不卡死轮询
        assertFalse(LoginCookiePolicy.shouldDeferForNavigation(t0 - 10, t0))
    }

    @Test
    fun findAlc_readsPasswordLoginDomainFirst() {
        val alc = LoginCookiePolicy.findAlc(
            listOf(
                "SUB=x; ALF=123",
                "ALC=AbC123; LT=lt_value",
                "ALC=other",
            )
        )
        assertEquals("AbC123", alc)
        assertEquals("", LoginCookiePolicy.findAlc(listOf("", "SUB=x")))
    }

    @Test
    fun queryUrls_onlyKeepUrlsThatProduceCandidates() {
        // 每轮轮询都会读一遍这些 URL：只保留候选生成真正用到的 5 个查询点
        assertEquals(
            listOf(
                "https://passport.weibo.com",
                "https://weibo.com",
                "https://m.weibo.cn",
                "https://passport.weibo.cn",
                "https://weibo.cn",
            ),
            LoginCookiePolicy.COOKIE_QUERY_URLS,
        )
    }

    @Test
    fun shouldStopCandidates_stopsOnNetworkAndRiskControlErrorsOnly() {
        assertTrue(LoginCookiePolicy.shouldStopCandidates(java.io.IOException("timeout")))
        assertTrue(LoginCookiePolicy.shouldStopCandidates(java.net.SocketTimeoutException("timeout")))
        for (code in listOf(403, 429, 432, 500, 502, 503)) {
            assertTrue(
                "HTTP $code 应停止尝试后续候选",
                LoginCookiePolicy.shouldStopCandidates(httpError(code)),
            )
        }
        // 很快返回的错误响应：换下一份候选可能就对了，保留旧行为
        for (code in listOf(0, 400, 404, 414)) {
            assertFalse(
                "HTTP $code 不应停止",
                LoginCookiePolicy.shouldStopCandidates(httpError(code)),
            )
        }
        assertFalse(LoginCookiePolicy.shouldStopCandidates(IllegalStateException("not json")))
    }

    private fun httpError(code: Int) =
        WeiboHttp.WeiboException("探活 请求失败：HTTP $code", httpCode = code)

    @Test
    fun shouldResyncSso_requiresTwoFailuresOnSettledMWeiboPageAndRunsOnce() {
        val t0 = 10_000_000L
        fun check(
            failed: Int = 2,
            resynced: Boolean = false,
            url: String? = "https://m.weibo.cn/",
            started: Long = t0,
            finished: Long = t0 + 1_000,
            now: Long = t0 + 5_000,
        ) = LoginCookiePolicy.shouldResyncSso(failed, resynced, url, started, finished, now)

        // 主框架已在 m 站落地、加载完成并空闲 3 秒以上 → 允许补同步
        assertTrue(check())
        // 还没连续失败两次 / 已经补同步过 → 不补
        assertFalse(check(failed = 1))
        assertFalse(check(resynced = true))
        assertFalse(check(failed = 3, resynced = true))

        // 回跳途中：主框架不在 m 站（这些是实测出现的回跳与二次验证页）→ 绝不重载
        for (url in listOf(
            "https://passport.weibo.com/sso/signin?entry=wapsso",
            "https://login.sina.com.cn/sso/login.php?ticket=x",
            "https://passport.sina.cn/sso/crossdomain?entry=mweibo",
            "https://passport.weibo.cn/verify/checkcode",
            "https://security.weibo.com/captcha/yidun",
            "https://weibo.com/",
            null,
        )) {
            assertFalse("不应在 $url 重载", check(url = url))
        }

        // 页面还在加载（onPageStarted 晚于上一次 onPageFinished）→ 不补
        assertFalse(check(started = t0 + 2_000, finished = t0 + 1_000))
        // 从未开始过主框架加载 → 不补
        assertFalse(check(started = 0L))
        // 刚加载完还没空闲够 3 秒 → 先等，等后续轮次再补
        assertFalse(check(now = t0 + 1_000 + 2_999))
        assertTrue(check(now = t0 + 1_000 + 3_000))
        // 从未加载完成过 → 不补
        assertFalse(check(finished = 0L))
    }
}
