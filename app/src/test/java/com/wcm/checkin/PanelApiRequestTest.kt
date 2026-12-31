package com.wcm.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板同步请求构造（[PanelApi.buildSyncRequest]）单测。
 *
 * 面板地址走公网 https 或内网 http 都可能被中间层看到，防重放签名与令牌头是
 * 唯一的完整性保护；这里钉住 URL / 请求体 / 三个头，任何一项被改动都会让面板侧 401。
 */
class PanelApiRequestTest {

    private val base = "https://panel.example.com"
    private val token = "panel-token-123"
    private val cookie = "SUB=abc; SUBP=def"
    private val ts = 1_700_000_000L

    @Test
    fun request_hasSyncPathTokenAndSignatureHeaders() {
        val req = PanelApi.buildSyncRequest(base, token, cookie, "42", "小明", ts)

        assertEquals("$base/api/mobile/sync", req.url.toString())
        assertEquals("POST", req.method)
        assertEquals(token, req.header("X-Panel-Token"))
        assertEquals(ts.toString(), req.header(PanelSignature.HEADER_TIMESTAMP))
        val sig = req.header(PanelSignature.HEADER_SIGNATURE).orEmpty()
        assertTrue("签名必须是 64 位十六进制", sig.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun signature_coversExactBodyThatIsSent() {
        val req = PanelApi.buildSyncRequest(base, token, cookie, "42", "小明", ts)
        val body = req.body!!.let { okio.Buffer().also { b -> it.writeTo(b) }.readUtf8() }

        val json = JSONObject(body)
        assertEquals(cookie, json.getString("cookie"))
        assertEquals("42", json.getString("uid"))
        assertEquals("小明", json.getString("name"))

        val sig = req.header(PanelSignature.HEADER_SIGNATURE).orEmpty()
        assertTrue("签名必须与真正发送的请求体一致", PanelSignature.verify(token, ts, body, sig))
        assertFalse("换一个令牌必须验不过", PanelSignature.verify("other-token", ts, body, sig))
    }

    @Test
    fun request_doesNotLeakCookieIntoUrlOrTokenHeader() {
        val req = PanelApi.buildSyncRequest(base, token, cookie, "42", "", ts)
        assertFalse(req.url.toString().contains("SUB"))
        assertEquals(token, req.header("X-Panel-Token"))
        assertEquals("application/json; charset=utf-8", req.body?.contentType().toString())
    }
}
