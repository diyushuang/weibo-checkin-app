package com.wcm.checkin

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.wcm.checkin.databinding.ActivityLoginBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 微博登录页：账密 / 验证码全部在微博官方页面完成，本应用只读取登录后的
 * Cookie（CookieManager 持久化，关闭 App 不丢）。
 *
 * 登录态判定：本地只检查是否存在会话候选字段（`SUB`/`SUBP`/`ALC` 之一），
 * 最终一律以 `m.weibo.cn/api/config` 返回 `login=true` 为准（裸访客 SUB 过不了服务端）。
 *
 * Cookie 采集与轮询口径（纯策略见 [LoginCookiePolicy]）：
 * - 前两个候选保持旧版「m 域优先 / 主站优先」顺序不变，网页账密 happy path 零额外请求；
 * - 后续候选使用按域隔离的 Cookie 桶，并补查 passport.weibo.cn、裸 weibo.cn 等查询点，
 *   避免同名 Cookie 跨域混配（A 域 SUB 配 B 域 SUBP）导致永远探活失败；
 * - 探活抛出网络 / 风控异常时不再逐个试剩下的候选（换 Cookie 救不了超时，只会成倍等待）；
 * - 补同步（重载登录入口让 SSO 补上 m 站会话）仍然保留，但只在主框架已落到 `m.weibo.cn`
 *   且页面加载完成并空闲 3 秒后触发，每次登录最多一次 —— 跨域回跳或二次验证进行中绝不重载
 *   （实测回跳单跳可慢 5.6s，旧版在回跳途中重载会把登录流程打断）。
 */
class LoginWebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    private lateinit var webView: WebView
    private lateinit var statusView: TextView
    private val handler = Handler(Looper.getMainLooper())

    /** 已成功入库：此后不再轮询。 */
    private var finished = false

    /** 正在验证 / 保存：重入保护，避免轮询叠加出并发请求。 */
    private var busy = false

    /** 同一 Cookie 快照连续探活失败的次数（Cookie 快照一变化即重置为 1）。 */
    private var failedChecks = 0

    /** 上一轮探活失败时的候选快照摘要：区分「Cookie 没变」与「跨域又落了新 Cookie」。 */
    private var lastFailedSnapshotDigest: String = ""

    /** 最近一次主框架开始加载的时刻（epoch ms）：主框架刚跳转 1.5s 内暂缓本轮探活。 */
    private var lastMainFrameStartedAt = 0L

    /** 最近一次主框架加载完成的时刻与当时的主框架 URL（只用于判断能否补同步，不写日志）。 */
    private var lastMainFrameFinishedAt = 0L
    private var mainFrameUrl: String? = null

    /** 本次登录是否已经补同步过（每次登录最多一次）。 */
    private var resynced = false

    /** 已验证通过但没取到 uid 时的重试次数。 */
    private var uidRetries = 0

    /** 最近一次被导航白名单拦下的主框架目标（只存 host+path，不含 query/ticket）。 */
    private var blockedHost: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 登录页会显示短信验证码 / 账号密码：禁止截屏与最近任务缩略图，
        // 避免验证码通过系统截图或任务切换界面泄露。
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        webView = binding.webView
        statusView = binding.loginStatus

        binding.loginRoot.let { root ->
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                view.updatePadding(
                    top = bars.top,
                    bottom = bars.bottom,
                    left = bars.left,
                    right = bars.right,
                )
                WindowInsetsCompat.CONSUMED
            }
        }

        // 卡住时不用退出重进：点一下状态行立刻重新检测（会把失败退避计数清零）
        statusView.setOnClickListener { retryNow() }

        webView.settings.apply {
            javaScriptEnabled = true          // 登录页必需
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
        }
        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                lastMainFrameStartedAt = System.currentTimeMillis()
                blockedHost = null
            }

            override fun onPageFinished(view: WebView, url: String?) {
                lastMainFrameFinishedAt = System.currentTimeMillis()
                mainFrameUrl = url
            }

            // API 24+
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = blockNavigation(view, request.url)

            /**
             * 子资源（图片 / 脚本 / XHR / iframe 内资源）不走 shouldOverrideUrlLoading，
             * 必须在这里拦：只放行 https + 登录域（微博域与新浪护照域），其余一律空响应。
             * 导航白名单只约束了页面本身，不拦子资源的话第三方域仍能在登录页里被加载。
             */
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val uri = request.url ?: return null
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme != "http" && scheme != "https") return null
                val host = uri.host?.lowercase().orEmpty()
                if (scheme == "https" && WeiboHttp.isLoginHost(host)) return null
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Forbidden",
                    emptyMap(),
                    java.io.ByteArrayInputStream(ByteArray(0)),
                )
            }

            // API 21–23 仍会走这个重载
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                blockNavigation(view, url.toUri())
        }

        // pauseTimers 是进程级开关：onDestroy 里停掉后，下次使用前必须 resumeTimers。
        webView.resumeTimers()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        cm.removeAllCookies {
            runOnUiThread { startLoginFlow() }
        }
    }

    /**
     * 导航白名单：主框架与子框架请求一视同仁，只放行「https + 微博/新浪护照域」。
     *
     * - 登录页会多次 302 跳转，`passport.sina.cn` / `login.sina.com.cn` 这类新浪护照域是
     *   登录链路的必经一跳，白名单口径见 [WeiboHttp.isLoginHost]；
     * - http→https 升级用 post 异步执行 loadUrl，不在回调栈里同步重载打断当前加载；
     * - 日志只打印 host+path，绝不打印可能含 ticket 的完整 URL。
     */
    private fun blockNavigation(view: WebView, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isNotEmpty() && WeiboHttp.isLoginHost(host)) {
            if (scheme == "https") return false
            if (scheme == "http") {
                val httpsUrl = uri.buildUpon().scheme("https").build().toString()
                view.post {
                    if (!isFinishing && !isDestroyed) view.loadUrl(httpsUrl)
                }
                return true
            }
        }
        blockedHost = blockedLabel(uri)
        android.util.Log.w("WcmLogin", "blocked navigation: ${blockedLabel(uri)}")
        setStatus(getString(R.string.login_waiting))
        return true
    }

    /** 状态行上的拦截标识：host + path（不含 query/fragment，避免泄露票据）。 */
    private fun blockedLabel(uri: Uri): String {
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return uri.toString().substringBefore('?').take(70)
        return (host + uri.path.orEmpty()).take(70)
    }

    private fun setStatus(base: String) {
        val blocked = blockedHost
        statusView.text = if (blocked == null) {
            base
        } else {
            base + "\n" + getString(R.string.login_blocked_nav, blocked)
        }
    }

    private fun startLoginFlow() {
        if (isFinishing || isDestroyed) return
        // 保持原有 m 站官方入口（source=wapssowb），账密与短信登录入口不变。
        webView.loadUrl(
            "https://passport.weibo.cn/signin/login?r=" +
                android.net.Uri.encode("https://m.weibo.cn/")
        )
        handler.postDelayed(::pollLogin, POLL_MS)
    }

    /**
     * 候选 Cookie 列表（策略在 [LoginCookiePolicy]）：
     * 前两位与旧版两个合并顺序完全一致；后续是补齐查询域名后的按域桶候选。
     */
    private fun cookieVariants(): List<String> {
        val cm = CookieManager.getInstance()
        val byUrl = LoginCookiePolicy.COOKIE_QUERY_URLS.map { url ->
            WeiboHttp.parseCookieString(cm.getCookie(url).orEmpty())
        }
        return LoginCookiePolicy.buildCandidates(byUrl)
    }

    /** 单独从 ALC 常见域（含 login.sina.com.cn）与已验证串中提取 ALC，不必等它混进会话 Cookie。 */
    private fun probeAlc(fallbackCookie: String): String {
        val cm = CookieManager.getInstance()
        val raws = LoginCookiePolicy.ALC_COOKIE_URLS.map { url -> cm.getCookie(url).orEmpty() } +
            listOf(fallbackCookie)
        return LoginCookiePolicy.findAlc(raws)
    }

    private fun retryNow() {
        if (finished || busy) return
        handler.removeCallbacksAndMessages(null)
        failedChecks = 0
        lastFailedSnapshotDigest = ""
        uidRetries = 0
        setStatus(getString(R.string.login_waiting))
        pollLogin()
    }

    private fun pollLogin() {
        if (finished || busy || isFinishing || isDestroyed) return

        // 主框架刚发起新跳转时稍等片刻，不在重定向刚起步时并发打 OkHttp 探活
        if (LoginCookiePolicy.shouldDeferForNavigation(System.currentTimeMillis(), lastMainFrameStartedAt)) {
            handler.postDelayed(::pollLogin, POLL_MS)
            return
        }

        val candidates = cookieVariants()
        if (candidates.isEmpty()) {
            handler.postDelayed(::pollLogin, POLL_MS)
            return
        }
        val snapshotDigest = WeiboHttp.digest(candidates.joinToString("\n"))
        verifyAsync(candidates, snapshotDigest)
    }

    /**
     * 按优先级逐个候选验证，取第一个服务端 `login=true` 的结果。
     * 前两个候选与旧版一致，因此网页账密 happy path 仍在第一个候选一次命中。
     */
    private fun verifyAsync(candidates: List<String>, snapshotDigest: String) {
        busy = true
        setStatus(getString(R.string.login_found_verifying))
        val notLoggedIn = getString(R.string.login_verify_login_false)

        lifecycleScope.launch {
            val (verified, reason) = withContext(Dispatchers.IO) {
                var ok: WeiboAuthApi.Verify? = null
                var why: String? = null
                for (cookie in candidates) {
                    try {
                        val v = WeiboAuthApi.verify(cookie, force = true)
                        if (v.login) {
                            ok = v
                            break
                        }
                        why = notLoggedIn
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        why = e.message ?: e.javaClass.simpleName
                        // 网络 / 风控类异常与候选无关：不再把剩下的候选各等一个超时
                        if (LoginCookiePolicy.shouldStopCandidates(e)) break
                    }
                }
                ok to why
            }
            busy = false
            if (isFinishing || isDestroyed) return@launch
            if (verified != null) onVerified(verified) else onVerifyFailed(reason, snapshotDigest)
        }
    }

    private fun onVerified(verify: WeiboAuthApi.Verify) {
        if (finished) return
        busy = true
        setStatus(getString(R.string.login_found_verifying))
        CookieManager.getInstance().flush()
        // CookieManager 在主线程读：先把 ALC 候选取出来，再进 IO 做探活与落库。
        // ALC 单独从常见 ALC 域采集（短信的 ALC 常在 .passport.weibo.com，
        // 密码的 ALC 常在 login.sina.com.cn）；已有 ALC 时不覆盖（手动填的可能更新）。
        val alc = runCatching { probeAlc(verify.cookie) }.getOrDefault("")

        lifecycleScope.launch {
            // 资料拉取 + 账号落库全部在 IO：upsert / saveReloginState / setAlcAt 会做
            // Keystore 加解密与 prefs 写盘，留在主线程会在登录成功瞬间掉帧（StrictMode 违规）。
            val saved = withContext(Dispatchers.IO) {
                val profile = WeiboAuthApi.fetchProfile(verify.cookie, verify.uid)
                val uid = profile.second.ifEmpty { verify.uid }
                var savedName = ""
                if (uid.isNotEmpty()) {
                    val name = profile.first.ifEmpty { AccountStore.placeholderName(uid) }
                    val now = System.currentTimeMillis()
                    val loginAt = verify.loginAt.takeIf { it > 0L } ?: now
                    val serverExpires = verify.serverExpiresAt.takeIf { it > 0L }
                        ?: CookieLife.serverExpiryOf(verify.cookie)
                    AccountStore.upsert(
                        this@LoginWebViewActivity,
                        Account(
                            uid = uid,
                            name = name,
                            cookie = verify.cookie,
                            cookieIssuedAt = now,
                            cookieRotatedAt = now,
                            cookieLoginAt = loginAt,
                            cookieSeenAt = now,
                            cookieServerExpiresAt = serverExpires,
                            cookieRotateKeys = "login",
                        )
                    )
                    AccountStore.saveReloginState(this@LoginWebViewActivity, uid, ReloginPolicy.State())
                    savedName = name
                    if (alc.isNotEmpty() && !AlcVault.has(this@LoginWebViewActivity, uid)) {
                        runCatching {
                            AlcVault.save(this@LoginWebViewActivity, uid, alc)
                            AccountStore.setAlcAt(this@LoginWebViewActivity, uid, now)
                        }
                    }
                }
                uid to savedName
            }
            val (uid, name) = saved
            busy = false
            if (isFinishing || isDestroyed) return@launch
            when {
                uid.isNotEmpty() -> {
                    finished = true
                    Toast.makeText(
                        this@LoginWebViewActivity,
                        getString(R.string.login_added_fmt, name.ifEmpty { AccountStore.placeholderName(uid) }),
                        Toast.LENGTH_SHORT,
                    ).show()
                    // 会话已复制进账号表，WebView 明文 cookie 库立刻清理。
                    CookieManager.getInstance().removeAllCookies {
                        CookieManager.getInstance().flush()
                    }
                    finish()
                }
                uidRetries < UID_RETRIES -> {
                    uidRetries++
                    setStatus(getString(R.string.login_uid_pending))
                    handler.postDelayed(::pollLogin, POLL_MS)
                }
                else -> {
                    setStatus(getString(R.string.login_uid_missing_retry))
                }
            }
        }
    }

    /**
     * 探活失败：默认只按 Cookie 快照变化做退避重试，不打断页面。
     *
     * 唯一的例外是补同步：同一批 Cookie 连续失败两次，且主框架已经停在 `m.weibo.cn`、
     * 页面加载完成并空闲了一段时间，说明不是「回跳慢」而是「主站已登录、m 站还是访客」。
     * 这时重载一次登录入口，让 SSO 把 `.weibo.cn` 的会话补上（不会重新要账号密码）。
     */
    private fun onVerifyFailed(reason: String?, snapshotDigest: String) {
        if (finished) return
        val snapshotChanged = snapshotDigest != lastFailedSnapshotDigest
        failedChecks = if (snapshotChanged) 1 else failedChecks + 1
        lastFailedSnapshotDigest = snapshotDigest

        if (LoginCookiePolicy.shouldResyncSso(
                failedChecks, resynced, mainFrameUrl,
                lastMainFrameStartedAt, lastMainFrameFinishedAt, System.currentTimeMillis(),
            )
        ) {
            resynced = true
            setStatus(getString(R.string.login_sync_sso))
            resyncSso()
            handler.postDelayed(::pollLogin, LoginCookiePolicy.RESYNC_POLL_MS)
            return
        }

        val detail = reason?.trim()?.take(MAX_REASON_CHARS).orEmpty()
        setStatus(
            if (detail.isEmpty()) {
                getString(R.string.login_found_waiting)
            } else {
                getString(R.string.login_verify_failed_fmt, detail)
            }
        )
        handler.postDelayed(
            ::pollLogin,
            LoginCookiePolicy.nextPollDelayMs(failedChecks, snapshotChanged),
        )
    }

    /**
     * 让 SSO 把已有登录态再分发一次。调用前必须先过 [LoginCookiePolicy.shouldResyncSso]：
     * 页面停在回跳或二次验证途中时调用它，会把还没走完的登录流程直接打断。
     */
    private fun resyncSso() {
        if (isFinishing || isDestroyed) return
        webView.loadUrl(
            "https://passport.weibo.cn/signin/login?r=" +
                android.net.Uri.encode("https://m.weibo.cn/")
        )
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.pauseTimers()
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
        super.onDestroy()
    }

    private companion object {
        /** 常规本地轮询间隔（无网络探活或退避之外的兜底间隔）。 */
        const val POLL_MS = LoginCookiePolicy.POLL_MS

        /** 登录态已确认但 uid 缺失时的轮询次数。 */
        const val UID_RETRIES = 3

        /** 状态行里显示的错误原因长度上限。 */
        const val MAX_REASON_CHARS = 60
    }
}
