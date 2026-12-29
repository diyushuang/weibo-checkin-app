package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Test

/** [AccountStore.mergeUpsert] 保留 ALC 元数据与签到小结的纯合并单测。 */
class AccountStoreUpsertTest {

    @Test
    fun passwordReloginWithoutAlcDoesNotClearExistingAlcAtOrResult() {
        val existing = Account(
            uid = "10001", name = "测试账号", cookie = "SUB=sms_cookie",
            lastResult = "签到 5/5", lastResultAt = 999L, alcAt = 123_456L,
        )
        // 密码登录这次 cookie 里没有 ALC（alcAt 默认 0）
        val incoming = Account(
            uid = "10001", name = "测试账号", cookie = "SUB=pwd_cookie",
            lastResult = "", lastResultAt = 0L, alcAt = 0L,
        )
        val out = AccountStore.mergeUpsert(listOf(existing), incoming)
        assertEquals(1, out.size)
        assertEquals("SUB=pwd_cookie", out[0].cookie)
        assertEquals(123_456L, out[0].alcAt)
        assertEquals("签到 5/5", out[0].lastResult)
        assertEquals(999L, out[0].lastResultAt)
    }

    @Test
    fun newAlcOverwritesAlcAtAndNewUidAppends() {
        val existing = Account(uid = "1", name = "a", cookie = "SUB=1", alcAt = 10L)
        val replaced = AccountStore.mergeUpsert(
            listOf(existing),
            Account(uid = "1", name = "a", cookie = "SUB=1b", alcAt = 99L),
        )
        assertEquals(99L, replaced[0].alcAt)

        val appended = AccountStore.mergeUpsert(replaced, Account(uid = "2", name = "b", cookie = "SUB=2"))
        assertEquals(2, appended.size)
    }
}
