package com.wcm.checkin

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * 重定向安全策略（[WeiboHttp.execute]）单测。
 *
 * 回归点：`WeiboHttp.client` 曾自动跟随重定向，而 OkHttp 跨 host 重定向只剥离
 * `Authorization`、不剥离手工设置的 `Cookie` 头 —— 302 到白名单外会把整串登录态带出去。
 * 这里用 OkHttp 拦截器伪造响应，不发真实网络请求。
 */
class WeiboHttpRedirectTest {

    private class FakeServer(private val handler: (Request) -> Response) {
        val seen: MutableList<Request> = Collections.synchronizedList(ArrayList())
        val client: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request()
                seen.add(req)
                handler(req)
            }
            .build()
    }

    private fun response(req: Request, code: Int, location: String? = null, body: String = ""): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fake")
            .apply { if (location != null) header("Location", location) }
            .body(body.toResponseBody("text/plain".toMediaType()))
            .build()

    private fun request(url: String, cookie: String = "SUB=secret; SUBP=secretp"): Request =
        Request.Builder().url(url).header("Cookie", cookie).build()

    @Test
    fun sameHostRedirect_isFollowed_andKeepsCookie() {
        val server = FakeServer { req ->
            if (req.url.encodedPath == "/start") response(req, 302, "/next") else response(req, 200, body = "ok")
        }
        val resp = WeiboHttp.execute(server.client, request("https://m.weibo.cn/start"))
        resp.use {
            assertEquals(200, it.code)
            assertEquals("https://m.weibo.cn/next", it.request.url.toString())
        }
        assertEquals(2, server.seen.size)
        assertEquals("SUB=secret; SUBP=secretp", server.seen[1].header("Cookie"))
    }

    @Test
    fun crossHostRedirectWithinWhitelist_isFollowed_withoutCookie() {
        val server = FakeServer { req ->
            if (req.url.host == "m.weibo.cn") response(req, 302, "https://weibo.com/landing")
            else response(req, 200, body = "ok")
        }
        WeiboHttp.execute(server.client, request("https://m.weibo.cn/start")).use {
            assertEquals(200, it.code)
            assertEquals("weibo.com", it.request.url.host)
        }
        assertEquals(2, server.seen.size)
        assertNotNull("首跳带 Cookie", server.seen[0].header("Cookie"))
        assertNull("跨 host 跳转必须移除 Cookie", server.seen[1].header("Cookie"))
    }

    @Test
    fun redirectToNonWhitelistedHost_isRejected_andNotSent() {
        val server = FakeServer { req -> response(req, 302, "https://evil.example.com/steal") }
        val e = assertThrows(WeiboHttp.WeiboException::class.java) {
            WeiboHttp.execute(server.client, request("https://m.weibo.cn/start")).close()
        }
        assertTrue(e.message.orEmpty().contains("白名单"))
        assertEquals("白名单外的目标一次都不能发", 1, server.seen.size)
    }

    @Test
    fun redirectDowngradeToHttp_isRejected() {
        val server = FakeServer { req -> response(req, 302, "http://m.weibo.cn/next") }
        val e = assertThrows(WeiboHttp.WeiboException::class.java) {
            WeiboHttp.execute(server.client, request("https://m.weibo.cn/start")).close()
        }
        assertTrue(e.message.orEmpty().contains("白名单"))
        assertEquals(1, server.seen.size)
    }

    @Test
    fun redirectLoop_isCapped() {
        val server = FakeServer { req -> response(req, 302, "/loop") }
        val e = assertThrows(WeiboHttp.WeiboException::class.java) {
            WeiboHttp.execute(server.client, request("https://m.weibo.cn/loop"), maxRedirects = 2).close()
        }
        assertTrue(e.message.orEmpty().contains("重定向次数过多"))
        assertEquals(3, server.seen.size)
    }

    @Test
    fun post302_isConvertedToGetWithoutBody() {
        val server = FakeServer { req ->
            if (req.method == "POST") response(req, 302, "https://m.weibo.cn/result")
            else response(req, 200, body = "done")
        }
        val post = Request.Builder()
            .url("https://m.weibo.cn/submit")
            .header("Cookie", "SUB=secret")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .post("a=1".toByteArray().toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        WeiboHttp.execute(server.client, post).use { assertEquals(200, it.code) }
        assertEquals(2, server.seen.size)
        assertEquals("GET", server.seen[1].method)
        assertNull("POST 被重定向后请求体必须丢弃", server.seen[1].body)
        assertNull(server.seen[1].header("Content-Type"))
    }

    @Test
    fun session_absorbsSetCookieFromEachHop() {
        val server = FakeServer { req ->
            if (req.url.encodedPath == "/start") {
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(302).message("fake")
                    .header("Location", "/next")
                    .header("Set-Cookie", "SUB=rotated; Path=/")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            } else {
                response(req, 200, body = "ok")
            }
        }
        val session = WeiboHttp.WeiboSession.of("SUB=old; SUBP=p")
        WeiboHttp.execute(server.client, request("https://m.weibo.cn/start"), session).use { assertEquals(200, it.code) }
        assertEquals("rotated", session.value("SUB"))
        assertEquals("p", session.value("SUBP"))
        assertEquals(
            "同源跳转的下一跳必须带上 302 轮换后的 Cookie",
            "SUB=rotated; SUBP=p",
            server.seen[1].header("Cookie"),
        )
    }

    @Test
    fun sameHostRedirect_removesCookieWhenSetCookieDeletesIt() {
        val server = FakeServer { req ->
            if (req.url.encodedPath == "/start") {
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(302).message("fake")
                    .header("Location", "/next")
                    .header("Set-Cookie", "SUB=deleted; Max-Age=0; Path=/")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            } else {
                response(req, 200, body = "ok")
            }
        }
        val session = WeiboHttp.WeiboSession.of("SUB=old; SUBP=p")
        WeiboHttp.execute(server.client, request("https://m.weibo.cn/start"), session).use { assertEquals(200, it.code) }
        assertEquals("SUB 被删除后下一跳不能再携带旧 Cookie", "SUBP=p", server.seen[1].header("Cookie"))
    }

    @Test
    fun crossHostRedirect_stripsXsrfAndAuthorizationHeaders() {
        val server = FakeServer { req ->
            if (req.url.host == "m.weibo.cn") response(req, 302, "https://weibo.com/landing")
            else response(req, 200, body = "ok")
        }
        val req = Request.Builder()
            .url("https://m.weibo.cn/start")
            .header("Cookie", "SUB=secret")
            .header("X-XSRF-TOKEN", "xsrf-secret")
            .header("Authorization", "Bearer secret")
            .build()
        WeiboHttp.execute(server.client, req).use { assertEquals(200, it.code) }
        assertEquals(2, server.seen.size)
        assertNull("跨 origin 必须移除 Cookie", server.seen[1].header("Cookie"))
        assertNull("跨 origin 必须移除 X-XSRF-TOKEN", server.seen[1].header("X-XSRF-TOKEN"))
        assertNull("跨 origin 必须移除 Authorization", server.seen[1].header("Authorization"))
    }
}
