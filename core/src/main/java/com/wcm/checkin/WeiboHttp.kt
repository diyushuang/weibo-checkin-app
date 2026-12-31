package com.wcm.checkin

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 微博 HTTP 基础设施：client、Cookie 工具、域名白名单与 URL 安全策略。
 *
 * 从原 `WeiboApi` 拆出：所有业务接口（身份 / 超话 / 抓图 / 图片地址）共用这一层，
 * 但不再把「怎么发请求」和「怎么解析业务」搅在一个 1100 行的对象里。
 */
object WeiboHttp {

    class WeiboException(
        message: String,
        /** HTTP 状态码；非 HTTP 层错误为 0。 */
        val httpCode: Int = 0,
        /**
         * 这次失败是否「像身份问题」（风控 432/403/429、`ok=-100`、返回的不是 JSON）。
         *
         * 只有这种失败才值得换一份游客 cookie 重试一次；接口结构变了、参数错了
         * 换身份也没用，重试只会多打一次请求。
         */
        val identitySuspect: Boolean = false,
        /**
         * 是否命中「登录墙」：响应不是业务数据，而是登录页 / 访客页 / 302 到 signin。
         *
         * 与 [identitySuspect] 的区别是**强度**：`identitySuspect` 只说明"可能像身份问题"
         * （风控、限流也会命中），而 `loginWall` 是「服务端明确要你重新登录」。
         * 前者一律不能判死（`markCheckError`），后者才是除 `login=false` 之外
         * 唯一允许判死的信号（见 docs/research/weibo-persistent-login.md §8 S11）。
         */
        val loginWall: Boolean = false,
    ) : Exception(message)

    const val BASE = "https://m.weibo.cn"

    /** Web 端（weibo.com 下的 ajax 接口族）的基址：游客身份只在这一侧成立。 */
    const val WEB_BASE = "https://weibo.com"

    /** m 站 UA。GuestSession 复用同一份，保持两处请求口径一致。 */
    const val UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"

    /** Web 端 UA：ajax 接口按桌面浏览器口径下发数据，用移动 UA 会被当异常客户端。 */
    const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    private val WEIBO_HOSTS = listOf("weibo.cn", "weibo.com", "weibocdn.com", "sinaimg.cn")

    /** 登录页额外放行的新浪域（护照 / SSO / 跨域分发都在这些域下）。 */
    private val LOGIN_SINA_HOSTS = listOf("sina.com.cn", "sina.cn", "sina.com")

    /**
     * 公共 client：**不自动跟随重定向**。
     *
     * OkHttp 跨 host 重定向时只剥离 `Authorization`，不会剥离调用方手工设置的
     * `Cookie` 头（本文件 [request]/[desktopRequest]/[ajaxRequest]/[formRequest]
     * 都是直接写 `Cookie` 头）。自动跟随会把整串登录态（含 SUB）带到白名单之外的
     * 地址。所有请求统一走 [execute]，由它逐跳校验目标是否仍在 [weiboUrl] 白名单内。
     */
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** 单次请求最多跟随几跳重定向。 */
    private const val MAX_REDIRECTS = 5

    /**
     * 发请求并手动跟随重定向：每一跳都必须重新通过 [weiboUrl]（https + 微博域名白名单）。
     *
     * - 目标不在白名单 / 非 https：抛 [WeiboException]，不发出这一跳；
     * - 跨 origin（scheme / host / port 任一变化）跳转：移除 `Cookie`、`X-XSRF-TOKEN`、
     *   `Authorization`（登录墙跳 `passport.*` 不需要带凭据；CSRF token 同样来自 Cookie）；
     * - 同 origin 跳转且带 [session]：把上一跳 Set-Cookie 吸收后的最新 Cookie 写进下一跳请求头；
     * - 301/302/303 对 POST 按浏览器语义改为 GET 并丢弃请求体；
     * - 每一跳的响应都会并入 [session] 的 Set-Cookie（若有）。
     *
     * 不跟随重定向的调用方（如 `PanelApi`）仍可直接用 `client.newCall(...)`。
     */
    fun execute(
        client: OkHttpClient,
        request: Request,
        session: WeiboSession? = null,
        maxRedirects: Int = MAX_REDIRECTS,
    ): Response {
        var req = request
        var hops = 0
        while (true) {
            val resp = client.newCall(req).execute()
            session?.absorb(resp)
            if (!resp.isRedirect) return resp
            val code = resp.code
            val location = resp.header("Location")
            resp.close()
            if (location.isNullOrBlank()) {
                throw WeiboException("请求被重定向（HTTP $code）但缺少 Location", httpCode = code)
            }
            val resolved = req.url.resolve(location)?.toString()
                ?: throw WeiboException("重定向地址非法（HTTP $code）", httpCode = code)
            val safe = try {
                weiboUrl(resolved)
            } catch (e: WeiboException) {
                // 只报 host，不带完整 URL（可能含 ticket / 查询参数）
                val target = resolved.substringAfter("://", resolved).substringBefore('/').substringBefore('?')
                throw WeiboException("重定向目标不在微博白名单内（HTTP $code → $target）", httpCode = code)
            }
            hops++
            if (hops > maxRedirects) {
                throw WeiboException("重定向次数过多（超过 $maxRedirects 跳）", httpCode = code)
            }
            val nextUrl = safe.toHttpUrlOrNull()
                ?: throw WeiboException("重定向地址非法（HTTP $code）", httpCode = code)
            val builder = req.newBuilder().url(nextUrl)
            val sameOrigin = req.url.scheme == nextUrl.scheme &&
                req.url.host.equals(nextUrl.host, ignoreCase = true) &&
                req.url.port == nextUrl.port
            if (!sameOrigin) {
                builder.removeHeader("Cookie")
                builder.removeHeader("X-XSRF-TOKEN")
                builder.removeHeader("Authorization")
            } else if (session != null) {
                // 上一跳 Set-Cookie 已并入 session：同源跳转必须用最新 Cookie 发下一跳，
                // 否则 302 里轮换/删除的登录凭据要到再下一次请求才生效（或永远丢掉）。
                val cookie = session.cookie
                if (cookie.isEmpty()) builder.removeHeader("Cookie") else builder.header("Cookie", cookie)
            }
            if (req.method == "POST" && (code == 301 || code == 302 || code == 303)) {
                builder.get().removeHeader("Content-Type")
            }
            req = builder.build()
        }
    }

    /**
     * 拼进 URL 的 id 一律过一遍编码。
     *
     * uid / bid 目前都是上游校验过的数字或 base62，但抓取目标与「单帖浏览」的
     * bid 来自用户输入：一个带 & 或 # 的输入就能把 query 拆坏（参数注入到别的接口
     * 参数上）。这一层成本是零，收益是「永不因为脏输入构造出错误请求」。
     */
    internal fun q(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    internal fun request(url: String, cookie: String): Request =
        Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Referer", "$BASE/")
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("X-Requested-With", "XMLHttpRequest")
            // 面板侧（app/weibo_client.py 的 HEADERS）长期带这个头：m 站按 PWA 口径
            // 下发卡片，`buttons` 才是「签到 / 已签」的按钮语义。少了它拿到的是另一套
            // 卡片结构，超话列表里的签到状态就会对不上。
            .header("MWeibo-Pwa", "1")
            .header("Cookie", cookie)
            .build()

    /**
     * JSON 解析失败统一标记：访客拦截页 / 风控页都是 HTML 或空串，正常接口不会走到这里。
     *
     * 同时判定是否是**登录墙**：`looksLikeLoginWall` 命中时调用方可以据此判死，
     * 否则只能当成"这次没成功"（见 [WeiboException.loginWall]）。
     */
    internal fun parseJson(body: String, what: String): JSONObject =
        try {
            JSONObject(body)
        } catch (e: Exception) {
            throw WeiboException(
                "$what 响应不是 JSON（前 60 字：${body.trim().take(60)}）",
                identitySuspect = true,
                loginWall = looksLikeLoginWall(body),
            )
        }

    /** HTTP 层失败的统一出口：432/403/429 归为身份可疑（风控）。 */
    internal fun httpFailure(what: String, code: Int): WeiboException = WeiboException(
        "$what 请求失败：HTTP $code" + httpHint(code),
        httpCode = code,
        identitySuspect = code == 432 || code == 403 || code == 429,
    )

    internal fun httpHint(code: Int): String = when (code) {
        429, 432 -> "（微博风控拦截，稍等再试）"
        403 -> "（请求被拒绝）"
        else -> ""
    }

    /**
     * 是否是微博自家域名（含子域）。出站白名单与 WebView 导航白名单复用同一份口径。
     */
    fun isWeiboHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return h.isNotEmpty() && WEIBO_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /**
     * 登录页导航白名单 = 微博自家域 + 新浪护照/SSO 域（`sina.com.cn` 与 `sina.cn` 全量）。
     *
     * 登录链路有两处必须放行的「非微博域」：
     * - `.cn` 护照：`passport.weibo.cn/signin/login` 302 到 `passport.weibo.com/sso/signin`，
     *   登录成功后前端再跳到服务端下发的 `location`（新浪 SSO 跨域分发）；
     * - **`passport.sina.cn`**：sinawap 通道的跨域桥，负责把会话写回 `.weibo.cn`。
     *   实测漏掉它会直接卡在「已拦截跳转：passport.sina.cn」。
     *
     * 为什么整域放行：新浪与微博同属一家，护照域散落在 `passport./login./sso./visitor.`
     * 等多个子域、且会随活动调整；本 WebView 不带 JS 桥、不开 file:// / content://，
     * 微博的会话 Cookie 又受域限制、不会发往 sina 域名，放行它们不扩大凭据暴露面。
     * 面板侧登录域白名单同样是「微博域 + sina.com.cn」（`微博签到/app/security.py`），
     * 这里按同一口径再加 `.cn`。
     *
     * 只给登录页用；所有出站接口请求仍走 [isWeiboHost] 的严格口径。
     */
    fun isLoginHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (isWeiboHost(h)) return true
        return LOGIN_SINA_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    fun weiboUrl(raw: String): String {
        val url = raw.trim()
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: ""
        // 只放行 https：明文 http 可被中间人替换整张图片/整段接口响应。
        // 微博全站（含 sinaimg CDN）都支持 https，没有任何保留 http 的理由。
        if (scheme != "https") {
            throw WeiboException("仅允许 https 链接（收到：${scheme.ifEmpty { "无 scheme" }}）")
        }
        val host = (uri.host ?: "").lowercase().trimEnd('.')
        if (!isWeiboHost(host)) {
            throw WeiboException("链接域名不在微博白名单内：$host")
        }
        return url
    }

    // ---------- cookie 工具 ----------

    fun parseCookieString(raw: String): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        raw.split(";").forEach { part ->
            val kv = part.trim()
            if (kv.isEmpty()) return@forEach
            val key = kv.substringBefore("=").trim()
            val value = kv.substringAfter("=", "").trim()
            if (key.isNotEmpty() && value.isNotEmpty()) map[key] = value
        }
        return map
    }

    fun cookieToString(map: Map<String, String>): String =
        map.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** 合并响应里的 Set-Cookie（登录态轮换：换发的新 SUB 就在这里进来；Max-Age=0 删除型不再误写回）。 */
    internal fun mergeSetCookies(base: LinkedHashMap<String, String>, response: Response) {
        for (header in response.headers("set-cookie")) {
            SetCookieExpiry.mergeSetCookieInto(base, header)
        }
    }

    /**
     * 主会话到期解析：优先看 `SUB` 的显式 Set-Cookie 到期，没有再退回 Cookie 里的 `ALF` 时间戳，
     * 最后才退到 `SUBP`/`ALF` 的显式属性；过滤 9999 年会话 Cookie 假值，不再跨字段取最小值。
     */
    fun serverExpiryFromHeaders(expiries: Map<String, Long>, mergedCookie: String): Long {
        val sub = expiries["SUB"]?.takeIf { SetCookieExpiry.isPlausibleExpiry(it) } ?: 0L
        if (sub > 0L) {
            // 这条路径还没有真实样本（实测探活接口不下发 SUB 的到期）：只记时间、不记 Cookie 值，
            // 等线上出现第一条样本后据此确认「SUB 显式到期优先于 ALF」是否可靠。
            val alf = CookieLife.serverExpiryOf(mergedCookie)
            Log.i(
                TAG,
                "server expiry from SUB Set-Cookie: sub=${CstTime.format("yyyy-MM-dd HH:mm:ss", sub)}" +
                    " alf=${if (alf > 0L) CstTime.format("yyyy-MM-dd HH:mm:ss", alf) else "none"}" +
                    " diffHours=${if (alf > 0L) (sub - alf) / 3_600_000L else -1}",
            )
            return sub
        }
        val alf = CookieLife.serverExpiryOf(mergedCookie)
        if (alf > 0L) return alf
        for (v in listOf(expiries["SUBP"], expiries["ALF"])) {
            if (v != null && SetCookieExpiry.isPlausibleExpiry(v)) return v
        }
        return 0L
    }

    // ---------- 登录墙识别（S11 信号）----------

    /**
     * 登录墙的特征串：命中任意一条即可判定「服务端要你重新登录」。
     *
     * 为什么不能只靠 HTTP 状态码：微博掉登录时最常见的两种表现是
     * **200 + 访客页 HTML**、**200 + 空 body**，401 反而是少数。
     * 只看状态码就会出现"假在线"（cookie 已死，本地还显示正常）。
     */
    private val LOGIN_WALL_MARKS = listOf(
        "sina visitor system",          // 访客页标题
        "passport.weibo.com/sso/signin", // 主站登录入口
        "passport.weibo.cn/signin/login",// m 站登录入口
        "/sso/v2/login",                 // 新版登录页
    )

    /**
     * 判据保守化：只在「不是 JSON 且带登录特征」时命中，避免把正常文本误判成登录墙
     * （误判死的代价比漏判死高，见 docs/research/weibo-persistent-login.md §2.3）。
     */
    fun looksLikeLoginWall(body: String): Boolean {
        val text = body.trim()
        if (text.isEmpty() || text.startsWith("{") || text.startsWith("[")) return false
        val lower = text.take(4000).lowercase()
        if (LOGIN_WALL_MARKS.any { lower.contains(it) }) return true
        // 整段 HTML 且带登录语义也算：登录页不会带业务 JSON。
        // 中文关键词只对 HTML 生效——纯文本接口回复（如"签到成功"）不受影响。
        return lower.startsWith("<") &&
            (lower.contains("visitor") || lower.contains("passport") ||
                lower.contains("signin") || lower.contains("请登录") ||
                lower.contains("登录后"))
    }

    /** 请求最终落到登录页（OkHttp 默认跟随 302，所以要看最终 URL 而不是响应头）。 */
    fun isLoginLanding(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("/signin") || u.contains("/sso/v2/login") || u.contains("visitor.passport")
    }

    /**
     * cookie 的短摘要，用作缓存键。
     *
     * 用途：探活结果缓存不能拿明文 cookie 当键，否则静态变量里长期躺着一串凭据
     * （内存 dump 就能拿走）。摘要只用于"这份 cookie 是否还是刚才那份"。
     */
    fun digest(raw: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(32)
    }

    // ---------- 会话（吸收每次响应的 Set-Cookie）----------

    /**
     * 一个账号在一次任务内的 cookie 会话。
     *
     * **为什么需要它**：现状是「每个请求手工拼一次 Cookie 头」，只有探活
     * （[WeiboAuthApi.verify]）会把响应里的 `Set-Cookie` 合并回来。于是业务请求
     * （超话列表、签到、时间线）里微博换发的新 cookie 被直接丢掉——服务端以为
     * "你收到了却没记"，下一轮就可能判你过期。
     *
     * 用法：任务开始时 `val s = WeiboSession.of(acc.cookie)`，每个请求用
     * `WeiboHttp.call(url, s)`，任务结束时把 `s.cookie` 写回账号。
     *
     * **刻意不做域过滤**：学习到的 Domain 只作诊断记录（[domainHints]）。原因很实际——
     * m 站实测接受 `.weibo.com` 那份 SUB，按域裁剪反而会把当前可用的 cookie 裁掉，
     * 属于"为了正确性引入回归"。等 §7.3 的域路由矩阵有实测结论再开。
     */
    class WeiboSession internal constructor(
        private val jar: LinkedHashMap<String, String>,
        private val domains: MutableMap<String, String>,
    ) {
        /** 当前最新整串 cookie（可直接落库）。 */
        val cookie: String get() = cookieToString(jar)

        /** 学到的 (name → domain) 映射，形如 `SUB=weibo.cn;SUBP=weibo.cn`；仅作诊断。 */
        val domainHints: String
            get() = domains.entries.joinToString(";") { "${it.key}=${it.value}" }

        val isLoggedInShaped: Boolean get() = jar.containsKey("SUB")

        fun value(name: String): String = jar[name].orEmpty()

        /** 把外部（例如探活返回的合并串）并进会话；同名覆盖。 */
        fun merge(cookie: String) {
            parseCookieString(cookie).forEach { (k, v) -> jar[k] = v }
        }

        internal fun absorb(response: Response) {
            for (header in response.headers("set-cookie")) {
                val kv = header.substringBefore(';')
                val key = kv.substringBefore('=').trim()
                if (key.isEmpty()) continue
                // Max-Age=0 是服务端在删这个 Cookie（登出 / 作废），不能当新值写回
                if (SetCookieExpiry.isDeletion(header)) {
                    jar.remove(key)
                    domains.remove(key)
                    continue
                }
                val value = kv.substringAfter('=', "").trim()
                if (value.isEmpty()) continue
                jar[key] = value
                // Domain 属性只记不用于过滤（见类注释）
                val domain = header.split(';')
                    .map { it.trim() }
                    .firstOrNull { it.lowercase().startsWith("domain=") }
                    ?.substringAfter('=')
                    ?.trim()
                    ?.removePrefix(".")
                    ?.lowercase()
                if (!domain.isNullOrEmpty()) domains[key] = domain
            }
        }

        companion object {
            fun of(cookie: String, hints: String = ""): WeiboSession =
                WeiboSession(parseCookieString(cookie), decodeHints(hints))

            internal fun decodeHints(raw: String): MutableMap<String, String> {
                val map = LinkedHashMap<String, String>()
                raw.split(";").forEach { part ->
                    val kv = part.trim()
                    if (kv.isEmpty()) return@forEach
                    val k = kv.substringBefore('=').trim()
                    val v = kv.substringAfter('=', "").trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
                }
                return map
            }
        }
    }

    /** 发请求并让会话吸收响应里的 Set-Cookie（业务接口统一走这个入口）。 */
    internal fun call(url: String, session: WeiboSession, desktop: Boolean = false): Response {
        val req = if (desktop) desktopRequest(url, session.cookie) else request(url, session.cookie)
        return execute(client, req, session)
    }

    /** 桌面 UA 的请求（Web 端 ajax 接口用）。 */
    internal fun desktopRequest(url: String, cookie: String): Request =
        Request.Builder().url(url)
            .header("User-Agent", WEB_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Cookie", cookie)
            .build()

    /**
     * `weibo.com` 侧 ajax **只读**请求。
     *
     * 与 [desktopRequest] 的区别只有一套浏览器同域 ajax 头：`Origin` / `Referer` /
     * `X-XSRF-TOKEN`。看着像可有可无，实测缺了就是 **HTTP 403**——
     * `ajax_proxy/chaohua/page`（超话帖子流）在真机上用 desktopRequest 拿到的正是 403，
     * 而同一时刻同 cookie 的写接口（走 [formRequest]）是通的。
     *
     * 浏览器抓包时这几个头是浏览器自动带的，所以「只要 X-Requested-With」这个结论
     * 只在浏览器环境成立；从 OkHttp 发就必须自己补齐。
     */
    internal fun ajaxRequest(url: String, cookie: String, referer: String, xsrf: String): Request =
        Request.Builder().url(url)
            .header("User-Agent", WEB_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", BASE_WEB_ORIGIN)
            .header("Referer", referer)
            .apply { if (xsrf.isNotEmpty()) header("X-XSRF-TOKEN", xsrf) }
            .header("Cookie", cookie)
            .build()

    // ---------- 写请求（weibo.com ajax 族）----------

    /**
     * 从 cookie 串里取 `XSRF-TOKEN` 并解码。
     *
     * 写接口必需这个头——实测缺它直接 403。cookie 里的值是 URL 编码过的
     * （例如 `xxx%3D`），必须解码后再放进 `X-XSRF-TOKEN`，否则服务端不认。
     * 没有该 cookie 时返回空串，由调用方决定是否放弃请求。
     */
    fun xsrfOf(cookie: String): String {
        val raw = parseCookieString(cookie)["XSRF-TOKEN"] ?: return ""
        return try {
            java.net.URLDecoder.decode(raw, "UTF-8")
        } catch (e: Exception) {
            raw
        }
    }

    /**
     * 表单 POST 请求（weibo.com 写接口统一形态）。
     *
     * 刻意**不**复用 [request]：m 站口径（iPhone UA + m 站 Referer + MWeibo-Pwa）
     * 与 Web ajax 口径不同，混用会把只读链路的请求头改坏。两条路径各自独立。
     */
    internal fun formRequest(
        url: String,
        cookie: String,
        form: String,
        referer: String,
        xsrf: String,
    ): Request = Request.Builder().url(url)
        .header("User-Agent", WEB_UA)
        .header("Accept", "application/json, text/plain, */*")
        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        .header("X-Requested-With", "XMLHttpRequest")
        .header("Origin", BASE_WEB_ORIGIN)
        .header("Referer", referer)
        .apply { if (xsrf.isNotEmpty()) header("X-XSRF-TOKEN", xsrf) }
        .header("Content-Type", FORM_CONTENT_TYPE)
        .header("Cookie", cookie)
        .post(form.toByteArray(Charsets.UTF_8).toRequestBody(FORM_MEDIA_TYPE))
        .build()

    /** 发一次表单 POST，并让会话吸收响应里的 `Set-Cookie`（换发回收）。 */
    internal fun postForm(
        url: String,
        session: WeiboSession,
        form: String,
        referer: String,
        xsrf: String,
    ): Response {
        val req = formRequest(url, session.cookie, form, referer, xsrf)
        return execute(client, req, session)
    }

    /**
     * 把一段响应体压成能进日志/记录的摘要。
     *
     * 硬要求（架构文档不变量 5）：日志与错误信息不得包含凭据。这里除了截断，
     * 还做一次凭据特征检测——宁可丢掉整段响应，也不让 `SUB=` 落进任何持久化结构。
     */
    fun safeBodyExcerpt(body: String, limit: Int = 120): String {
        val text = body.trim()
        if (text.isEmpty()) return ""
        val credentialMarks = listOf("SUB=", "SUBP=", "SCF=", "ALF=", "SSOLoginState=", "XSRF-TOKEN=")
        if (credentialMarks.any { text.contains(it) }) return "[响应含凭据片段，已省略]"
        return if (text.length <= limit) text else text.take(limit) + "…"
    }

    private const val BASE_WEB_ORIGIN = "https://weibo.com"
    private const val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded"
    private const val TAG = "WcmAuth"
    private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded".toMediaType()
}
