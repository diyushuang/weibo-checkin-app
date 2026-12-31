package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AccountStore 纯函数单元测试（不触 Android）：序列化往返 / 容错降级 / 合并式写回语义。 */
class AccountStorePureTest {

    private fun acc(
        uid: String,
        name: String = "账号$uid",
        cookie: String = "SUB=$uid",
        lastResult: String = "",
    ) = Account(uid, name, cookie, lastResult)

    // ---------- 序列化往返 ----------

    @Test
    fun serialize_deserialize_roundtrip() {
        val list = listOf(
            acc("1001", name = "小号", cookie = "SUB=a; SUBP=b", lastResult = "签到 3/3 · 12:00:00"),
            acc("1002", name = "", cookie = "SUB=c"),
        )
        val parsed = AccountStore.deserializeAccounts(AccountStore.serializeAccounts(list))
        assertEquals(2, parsed.size)
        assertEquals("1001", parsed[0].uid)
        assertEquals("小号", parsed[0].name)
        assertEquals("SUB=a; SUBP=b", parsed[0].cookie)
        assertEquals("签到 3/3 · 12:00:00", parsed[0].lastResult)
        assertEquals("1002", parsed[1].uid)
        assertEquals("SUB=c", parsed[1].cookie)
    }

    @Test
    fun deserialize_emptyAndMissingFields() {
        assertEquals(emptyList<Account>(), AccountStore.deserializeAccounts("[]"))

        val parsed = AccountStore.deserializeAccounts("""[{"uid":"1001","cookie":"SUB=a"}]""")
        assertEquals(1, parsed.size)
        // 缺 name 落默认值（与旧行为一致），缺 lastResult 落空串
        assertEquals("未命名账号", parsed[0].name)
        assertEquals("", parsed[0].lastResult)
    }

    @Test
    fun deserialize_malformed_fallsBackToEmpty() {
        // 存储损坏时静默降级为空列表，宁可丢账号也不能让 App 起不来
        assertEquals(emptyList<Account>(), AccountStore.deserializeAccounts("not-json"))
        assertEquals(emptyList<Account>(), AccountStore.deserializeAccounts("{}"))
    }

    // ---------- 合并式写回语义（Worker 与前台共用的防丢/防复活逻辑） ----------

    @Test
    fun mergeAccounts_overlaysCookieAndResultForExistingUid() {
        // 快照比库里新（任务期间刷新过 cookie）→ 快照胜出
        val current = listOf(
            acc("1001", cookie = "SUB=old", lastResult = "旧状态").copy(cookieSeenAt = 100L),
            acc("1002", cookie = "SUB=b", lastResult = "未动"),
        )
        val snapshot = listOf(
            acc("1001", cookie = "SUB=new", lastResult = "签到 5/5").copy(cookieSeenAt = 900L)
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals(2, merged.size)
        assertEquals("SUB=new", merged[0].cookie)
        assertEquals("签到 5/5", merged[0].lastResult)
        assertEquals("SUB=b", merged[1].cookie)      // 快照里没有的账号原样保留
        assertEquals("未动", merged[1].lastResult)
    }

    @Test
    fun mergeAccounts_staleSnapshotNeverClobbersNewerCookie() {
        // BUG-007 回归：后台保活 Worker 拿着「任务开始前」的旧快照结束时，
        // 用户可能已经在前台重新扫码登录过。旧实现无条件用快照覆盖 cookie，
        // 用户于是立刻掉登录，界面还显示「刚刚验证」。
        val current = listOf(
            acc("1001", cookie = "SUB=fresh", lastResult = "签到 3/3").copy(cookieSeenAt = 9_000L)
        )
        val snapshot = listOf(
            acc("1001", cookie = "SUB=stale", lastResult = "签到 0/3").copy(cookieSeenAt = 1_000L)
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("SUB=fresh", merged[0].cookie)
        assertEquals("签到 3/3", merged[0].lastResult)
        // 时间锚点仍取更大值（谁的「最近有效」更晚就记谁）
        assertEquals(9_000L, merged[0].cookieSeenAt)
    }

    @Test
    fun mergeAccounts_blankResultTakesSnapshotSummary() {
        // 回归：签到途中 markVerified 把库里的锚点推到了快照之后（snapNewer=false），
        // 此时库里 lastResult 还是空串。旧逻辑一律以库里为准，快照里刚算出的
        // 「签到 7/7」被丢掉 —— 结果就是「已签 7 / 待签 0」的 chip 旁边写着「尚未签到」。
        val current = listOf(
            acc("1001", cookie = "SUB=keep").copy(cookieSeenAt = 9_000L)
        )
        val snapshot = listOf(
            acc("1001", cookie = "SUB=keep", lastResult = "签到 7/7 · 22:02").copy(cookieSeenAt = 1_000L)
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("签到 7/7 · 22:02", merged[0].lastResult)
        // cookie 仍以更晚的锚点为准：兜底只作用于「空 → 非空」，不动合并主线
        assertEquals("SUB=keep", merged[0].cookie)
    }

    @Test
    fun mergeAccounts_noAnchorsFallsBackToCurrent() {
        // 两份都没有时间锚点（老版本数据）时保持库里的那份：宁可不动，也不要写回旧 cookie
        val current = listOf(acc("1001", cookie = "SUB=keep", lastResult = "库里的"))
        val snapshot = listOf(acc("1001", cookie = "SUB=snap", lastResult = "快照的"))

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("SUB=keep", merged[0].cookie)
        assertEquals("库里的", merged[0].lastResult)
    }

    @Test
    fun mergeAccounts_snapshotMembershipIgnored() {
        val current = listOf(acc("1001"))
        // 快照里多出的账号（运行期间用户刚加的，或已删账号的旧快照）不进入结果
        val snapshot = listOf(
            acc("1001", cookie = "SUB=new"),
            acc("9999", name = "刚添加"),
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals(listOf("1001"), merged.map { it.uid })
    }

    @Test
    fun mergeAccounts_nameAndUidNotOverwritten() {
        val current = listOf(acc("1001", name = "面板自定义名"))
        val snapshot = listOf(acc("1001", name = "另一个名字", cookie = "SUB=new"))

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertTrue(merged[0].name == "面板自定义名")
        assertEquals("1001", merged[0].uid)
    }

    @Test
    fun mergeAccounts_blankSnapshotUidNeverMatches() {
        val current = listOf(acc("1001", cookie = "SUB=keep"))
        val snapshot = listOf(acc("", cookie = "SUB=blank"))

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("SUB=keep", merged[0].cookie)
    }

    // ---------- cookie 时间锚点（CookieLife 的输入，落盘不能丢） ----------

    @Test
    fun serialize_deserialize_keepsCookieAnchors() {
        val acc = Account(
            uid = "1001",
            name = "小号",
            cookie = "SUB=a",
            cookieIssuedAt = 1000L,
            cookieRotatedAt = 2000L,
            cookieSeenAt = 3000L,
            cookieSyncedAt = 4000L,
        )
        val parsed = AccountStore.deserializeAccounts(AccountStore.serializeAccounts(listOf(acc)))
        assertEquals(1000L, parsed[0].cookieIssuedAt)
        assertEquals(2000L, parsed[0].cookieRotatedAt)
        assertEquals(3000L, parsed[0].cookieSeenAt)
        assertEquals(4000L, parsed[0].cookieSyncedAt)
    }

    @Test
    fun deserialize_legacyJsonWithoutAnchors_isZero() {
        // 0 = 没有锚点（旧版本账号），界面显示「未同步」而不是瞎猜一个到期时间
        val parsed = AccountStore.deserializeAccounts(
            """[{"uid":"1001","name":"老账号","cookie":"SUB=a","lastResult":""}]"""
        )
        assertEquals(0L, parsed[0].cookieIssuedAt)
        assertEquals(0L, parsed[0].cookieRotatedAt)
        assertEquals(0L, parsed[0].cookieSeenAt)
        assertEquals(0L, parsed[0].cookieSyncedAt)
    }

    // ---------- lastResult 的写入时刻（决定它能不能当「今天」的结论） ----------

    @Test
    fun serialize_deserialize_keepsLastResultAt() {
        val acc = acc("1001", lastResult = "已签 7/7 · 22:04").copy(lastResultAt = 1_700_000_000_000L)
        val parsed = AccountStore.deserializeAccounts(AccountStore.serializeAccounts(listOf(acc)))
        assertEquals("已签 7/7 · 22:04", parsed[0].lastResult)
        assertEquals(1_700_000_000_000L, parsed[0].lastResultAt)
    }

    @Test
    fun deserialize_legacyJsonWithoutLastResultAt_isZero() {
        // 旧版本只存了字符串：时间落 0 = 未知，界面据此标「上次」而不是冒充今天
        val parsed = AccountStore.deserializeAccounts(
            """[{"uid":"1001","cookie":"SUB=a","lastResult":"签到 7/7 · 22:04"}]"""
        )
        assertEquals(0L, parsed[0].lastResultAt)
    }

    @Test
    fun mergeAccounts_takesResultTimestampTogetherWithResult() {
        val current = listOf(acc("1001").copy(cookieSeenAt = 100L))
        val snapshot = listOf(
            acc("1001", lastResult = "签到 7/7 · 22:02")
                .copy(cookieSeenAt = 900L, lastResultAt = 500L)
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("签到 7/7 · 22:02", merged[0].lastResult)
        assertEquals(500L, merged[0].lastResultAt)
    }

    @Test
    fun mergeAccounts_blankSnapshotResultNeverWipesCurrentEntry() {
        // 快照是「任务开始前」的空壳（锚点还更新）：空串不是结论，不能把库里
        // 刚写好的小结连同时间戳一起抹掉
        val current = listOf(
            acc("1001", lastResult = "签到 7/7 · 22:02")
                .copy(cookieSeenAt = 100L, lastResultAt = 500L)
        )
        val snapshot = listOf(acc("1001").copy(cookieSeenAt = 900L))

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("签到 7/7 · 22:02", merged[0].lastResult)
        assertEquals(500L, merged[0].lastResultAt)
    }

    @Test
    fun mergeAccounts_takesLatestAnchors() {
        val current = listOf(
            acc("1001").copy(cookieSeenAt = 500L, cookieSyncedAt = 900L)
        )
        val snapshot = listOf(
            acc("1001").copy(cookieSeenAt = 700L, cookieSyncedAt = 100L)
        )

        val merged = AccountStore.mergeAccounts(current, snapshot)

        // 取更大值：后台保活推进的「最近有效」不能被前台旧快照退回去
        assertEquals(700L, merged[0].cookieSeenAt)
        assertEquals(900L, merged[0].cookieSyncedAt)
    }

    @Test
    fun mergeAccounts_fillsPlaceholderNameFromSnapshot() {
        // 当前是占位名、快照已补到真实昵称 → 采用快照（后台保活补拉的昵称要能落地）
        val current = listOf(acc("1001", name = AccountStore.placeholderName("1001")))
        val snapshot = listOf(acc("1001", name = "真实昵称", cookie = "SUB=new"))

        val merged = AccountStore.mergeAccounts(current, snapshot)

        assertEquals("真实昵称", merged[0].name)
    }

    @Test
    fun cookieDead_persistsAndIsNotTakenFromSnapshot() {
        val dead = acc("1001").copy(cookieDead = true)
        val parsed = AccountStore.deserializeAccounts(AccountStore.serializeAccounts(listOf(dead)))
        assertTrue(parsed[0].cookieDead)

        // 快照里的「活着」不能把库里刚记下的失效抹掉（快照是任务开始前的状态）
        val merged = AccountStore.mergeAccounts(listOf(dead), listOf(acc("1001")))
        assertEquals(true, merged[0].cookieDead)
    }

    // ---------- 单博主抓取范围（v0.9.12） ----------

    private fun targets() = listOf(
        CrawlTarget("1001", "小号"),
        CrawlTarget("1002", "大号"),
        CrawlTarget("1003", ""),
    )

    @Test
    fun selectTargets_emptyMeansAll() {
        // 空集合 = 旧行为「全部抓取」，不能因为「filter 空集合」变成什么都不抓
        assertEquals(targets(), CrawlSettings.selectTargets(targets(), emptySet()))
    }

    @Test
    fun selectTargets_keepsListOrderAndOnlyRequestedUids() {
        val picked = CrawlSettings.selectTargets(targets(), setOf("1003", "1001"))
        assertEquals(listOf("1001", "1003"), picked.map { it.uid })
    }

    @Test
    fun selectTargets_unknownUidIgnored() {
        // 点完菜单到真正开跑之间目标可能被删：静默忽略，不能抛也不能把已删的当成范围
        val picked = CrawlSettings.selectTargets(targets(), setOf("9999"))
        assertTrue(picked.isEmpty())
    }

    // ---------- 加密降级恢复（F-04 回归） ----------

    @Test
    fun needsSealMigration_retriesAfterDegradedPlaintext() {
        assertTrue("从未迁移过要跑", AccountStore.needsSealMigration(sealed = false, degraded = false))
        assertTrue("降级写过明文 → 密钥恢复后必须重封", AccountStore.needsSealMigration(sealed = true, degraded = true))
        org.junit.Assert.assertFalse(
            "已封存且无降级 → 不必每次启动都全表重写",
            AccountStore.needsSealMigration(sealed = true, degraded = false),
        )
    }

    @Test
    fun hasPlaintextCookies_detectsUnsealedRows() {
        val plain = AccountStore.serializeAccounts(
            listOf(acc("1001", cookie = "SUB=plain")),
            sealCookie = { it },
        )
        assertTrue(AccountStore.hasPlaintextCookies(plain))

        val sealed = AccountStore.serializeAccounts(
            listOf(acc("1001", cookie = "SUB=plain")),
            sealCookie = { "v1:aXY=:Y2lwaGVy" },
        )
        org.junit.Assert.assertFalse(AccountStore.hasPlaintextCookies(sealed))
        org.junit.Assert.assertFalse(AccountStore.hasPlaintextCookies("[]"))
    }

    @Test
    fun resealAccountCookies_preservesUnreadableSealedRowAndOtherFields() {
        // 一条明文 + 一条解不开的坏密文：只应改明文那条，坏密文行逐字节保留。
        // 旧实现反序列化时把坏密文读成空串再写回，verifySealedMigration 会判定整表校验失败，
        // 导致明文永远无法重封。
        val raw = """[{"uid":"1001","name":"明文账号","cookie":"SUB=plain","lastResult":"保留"},{"uid":"1002","name":"坏密文账号","cookie":"v1:broken:bad","dead":true}]"""

        val out = AccountStore.resealAccountCookies(raw) { "v1:sealed:$it" }
        assertTrue(out != null)

        val arr = org.json.JSONArray(out)
        assertEquals("v1:sealed:SUB=plain", arr.getJSONObject(0).getString("cookie"))
        assertEquals("保留", arr.getJSONObject(0).getString("lastResult"))
        assertEquals("v1:broken:bad", arr.getJSONObject(1).getString("cookie"))
        assertTrue(arr.getJSONObject(1).getBoolean("dead"))

        val ok = AccountStore.verifySealedMigration(
            before = mapOf("1001" to "SUB=plain", "1002" to "v1:broken:bad"),
            after = mapOf(
                "1001" to arr.getJSONObject(0).getString("cookie"),
                "1002" to arr.getJSONObject(1).getString("cookie"),
            ),
            needsSeal = SecretBox::needsSeal,
            isSealed = SecretBox::isSealed,
            open = { tok -> if (tok == "v1:sealed:SUB=plain") "SUB=plain" else null },
        )
        assertTrue("明文行已封存、坏密文行原样保留时迁移校验必须通过", ok)
    }

    @Test
    fun resealAccountCookies_leavesAlreadySealedRowsByteIdentical_andRejectsBadJson() {
        val raw = """[{"uid":"1001","cookie":"v1:iv:body"},{"uid":"1002","cookie":""}]"""
        val out = AccountStore.resealAccountCookies(raw) { error("已封存的行不应再调用 seal") }
        assertEquals("v1:iv:body", org.json.JSONArray(out).getJSONObject(0).getString("cookie"))
        assertEquals("", org.json.JSONArray(out).getJSONObject(1).getString("cookie"))
        org.junit.Assert.assertNull(AccountStore.resealAccountCookies("not-json") { it })
    }
}
