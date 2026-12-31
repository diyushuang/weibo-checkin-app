package com.wcm.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 面板同步签名：确定性、恒定时间校验、任何一项变化都必须校验失败。 */
class PanelSignatureTest {

    @Test
    fun sign_isDeterministicHex() {
        val a = PanelSignature.sign("token-123", 1700000000L, """{"uid":"1"}""")
        val b = PanelSignature.sign("token-123", 1700000000L, """{"uid":"1"}""")
        assertEquals(a, b)
        assertEquals(64, a.length)
        assertTrue(a.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun sign_changesWithTokenTimestampOrBody() {
        val base = PanelSignature.sign("token", 100L, "body")
        assertFalse(base == PanelSignature.sign("token2", 100L, "body"))
        assertFalse(base == PanelSignature.sign("token", 101L, "body"))
        assertFalse(base == PanelSignature.sign("token", 100L, "body2"))
    }

    @Test
    fun verify_acceptsValidAndRejectsTampered() {
        val body = """{"cookie":"SUB=xxx","uid":"42"}"""
        val ts = 1700000000L
        val sig = PanelSignature.sign("t0ken", ts, body)
        assertTrue(PanelSignature.verify("t0ken", ts, body, sig))
        assertTrue(PanelSignature.verify("t0ken", ts, body, sig.uppercase()))
        assertFalse(PanelSignature.verify("t0ken", ts + 1, body, sig))
        assertFalse(PanelSignature.verify("t0ken", ts, body + " ", sig))
        assertFalse(PanelSignature.verify("other", ts, body, sig))
    }

    @Test
    fun sign_matchesKnownVector() {
        // 固定向量：实现被改坏（例如换了分隔符或编码）时这条会立刻失败
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec("k".toByteArray(), "HmacSHA256"))
        val expected = mac.doFinal("1700000000\n{}".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, PanelSignature.sign("k", 1700000000L, "{}"))
        // 间接确认 JSONObject 依赖不会改变原始 body 字节（签名基于原文，不基于重新序列化）
        val body = JSONObject().put("a", 1).toString()
        assertTrue(PanelSignature.verify("k", 1L, body, PanelSignature.sign("k", 1L, body)))
    }
}
