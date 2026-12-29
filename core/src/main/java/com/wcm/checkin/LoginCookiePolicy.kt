package com.wcm.checkin

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/**
 * WebView 登录 Cookie 候选生成、轮询节奏与 ALC 提取的纯策略。
 *
 * 硬约束（不影响现有网页账密 happy path）：
 * - [COOKIE_QUERY_URLS] 前三个 URL 的顺序固定与旧实现一致；
 * - [buildCandidates] 的前两个结果**逐字节等于**旧实现的「m 域优先」与「主站优先」合并串，
 *   因此网页账密登录若原本第一发探活就成功，修改后仍然第一发命中、请求数零增加；
 * - 后面追加的候选全部是**按域隔离**的 Cookie 桶，用来救「同名合并把 A 域 SUB 配 B 域 SUBP」的串扰，
 *   不会再拼出任何浏览器从未发过的跨域混搭串。
 */
object LoginCookiePolicy {

    /** 下标 0/1/2 与旧实现严格对应：0=passport.weibo.com 1=weibo.com 2=m.weibo.cn。 */
    val COOKIE_QUERY_URLS: List<String> = listOf(
        "https://passport.weibo.com",
        "https://weibo.com",
        "https://m.weibo.cn",
        // 以下为补齐的 host-only / 根域查询点（原实现只查前三个会漏这些域上的 host-only Cookie）
        "https://passport.weibo.cn",
        "https://weibo.cn",
    )

    /** ALC 票据单独从这些域提取进 AlcVault（密码登录的 ALC 常落在 login.sina.com.cn 的 host-only Cookie）。 */
    val ALC_COOKIE_URLS: List<String> = listOf(
        "https://login.sina.com.cn",
        "https://passport.weibo.com",
        "https://weibo.com",
    )

    const val MAX_CANDIDATES = 6
    const val POLL_MS = 1_500L
    const val MAIN_FRAME_SETTLE_MS = 1_500L

    /** 同一批 Cookie 连续探活失败几次后，才考虑补同步。 */
    const val RESYNC_AFTER_FAILURES = 2

    /** 主框架在 m 站加载完成后至少空闲这么久才允许补同步。 */
    const val RESYNC_IDLE_MS = 3_000L

    /** 补同步后的首轮轮询间隔（给 SSO 跳转留时间）。 */
    const val RESYNC_POLL_MS = 2_500L

    /** 本地初筛只要求「有会话候选字段」，不再要求 `SUB + SCF/ALF/...` 组合，避免静默漏判。 */
    fun hasSessionCandidate(jar: Map<String, String>): Boolean =
        listOf("SUB", "SUBP", "ALC").any { jar[it].orEmpty().isNotEmpty() }

    /**
     * 生成按优先级排列的 Cookie 候选串。
     *
     * 1/2 旧口径（兼容网页账密）→ 3 纯 `m.weibo.cn` 桶 → 4 纯 `weibo.com` 桶
     * → 5 `.weibo.cn` 域内合并桶（裸域 host-only + 泛域）→ 6 纯 `passport.weibo.cn` 桶。
     * 同串按内容去重，最多 [MAX_CANDIDATES] 条，由 `verify` 逐个探到第一个 `login=true`。
     */
    fun buildCandidates(byUrl: List<Map<String, String>>): List<String> {
        fun mapAt(i: Int): Map<String, String> = byUrl.getOrElse(i) { emptyMap() }
        fun merge(order: List<Int>): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            for (idx in order) {
                for ((k, v) in mapAt(idx)) merged[k] = v
            }
            return merged
        }

        val mapsInPriority = listOf(
            merge(listOf(0, 1, 2)),  // 旧 A：m 域优先
            merge(listOf(0, 2, 1)),  // 旧 B：主站优先
            mapAt(2),               // 纯 m.weibo.cn
            mapAt(1),               // 纯 weibo.com
            merge(listOf(4, 2)),    // .weibo.cn 域内合并（裸 weibo.cn + m.weibo.cn）
            mapAt(3),               // 纯 passport.weibo.cn
        )
        val out = LinkedHashSet<String>()
        for (m in mapsInPriority) {
            if (!hasSessionCandidate(m)) continue
            val s = WeiboHttp.cookieToString(m)
            if (s.isNotBlank()) out.add(s)
            if (out.size >= MAX_CANDIDATES) break
        }
        return out.toList()
    }

    /**
     * 探活失败后的下次轮询间隔：Cookie 快照变了立即快查；同一批失败 Cookie 指数退避封顶 10s，
     * 既不静默死循环也不制造请求风暴。
     */
    fun nextPollDelayMs(failedChecks: Int, snapshotChanged: Boolean): Long = when {
        snapshotChanged || failedChecks <= 0 -> POLL_MS
        failedChecks == 1 -> 2_500L
        failedChecks == 2 -> 4_000L
        failedChecks == 3 -> 6_000L
        else -> 10_000L
    }

    /** 主框架刚发起一次新跳转（1.5s 内）时暂缓发起本轮探活，避免在重定向刚起步时并发乱测。 */
    fun shouldDeferForNavigation(nowMs: Long, lastMainFrameStartedAt: Long): Boolean =
        lastMainFrameStartedAt > 0L &&
            nowMs >= lastMainFrameStartedAt &&
            nowMs - lastMainFrameStartedAt < MAIN_FRAME_SETTLE_MS

    /**
     * 探活抛异常后是否停止尝试后面的候选。
     * 网络异常（超时 / 断连）和 HTTP 5xx、风控码（403/429/432）与具体哪一份 Cookie 无关，
     * 换候选也救不了：继续逐个试只会把等待时间按候选数成倍拉长（6 个候选 × 25s）。
     * 其余 HTTP 错误响应很快，保留「换下一份候选再试」的旧行为。
     */
    fun shouldStopCandidates(error: Throwable): Boolean {
        if (error is IOException) return true
        val code = (error as? WeiboHttp.WeiboException)?.httpCode ?: 0
        return code >= 500 || code == 403 || code == 429 || code == 432
    }

    /**
     * 是否允许做一次 SSO 补同步（重载登录入口，让 SSO 把 `.weibo.cn` 的会话补上）。
     *
     * 0.9.2 的补同步救的是「主站已登录、m 站还是访客」；但它会在**任何**页面状态下重载，
     * 跨域回跳或二次验证还没走完时就把页面打断。这里收紧为同时满足：
     * - 本次登录还没补同步过（每次登录最多一次）；
     * - 同一批 Cookie 已连续失败 [RESYNC_AFTER_FAILURES] 次；
     * - 主框架已经落在 `m.weibo.cn`，且页面加载完成（没有进行中的加载）；
     * - 页面加载完成后又空闲了至少 [RESYNC_IDLE_MS]（跨域回跳确实结束，不是「跳得慢」）。
     */
    fun shouldResyncSso(
        failedChecks: Int,
        alreadyResynced: Boolean,
        mainFrameUrl: String?,
        lastMainFrameStartedAt: Long,
        lastMainFrameFinishedAt: Long,
        nowMs: Long,
    ): Boolean {
        if (alreadyResynced || failedChecks < RESYNC_AFTER_FAILURES) return false
        if (lastMainFrameStartedAt <= 0L || lastMainFrameFinishedAt < lastMainFrameStartedAt) return false
        if (nowMs - lastMainFrameFinishedAt < RESYNC_IDLE_MS) return false
        val host = mainFrameUrl?.let { runCatching { it.toHttpUrlOrNull()?.host }.getOrNull() }
        return host == "m.weibo.cn"
    }

    /** 从多路 Cookie 串（login.sina.com.cn / passport / 已验证合并串）里取第一个非空 ALC。 */
    fun findAlc(cookieStrings: List<String>): String {
        for (raw in cookieStrings) {
            val alc = runCatching { WeiboAlcLogin.alcFromCookie(raw) }.getOrDefault("")
            if (alc.isNotEmpty()) return alc
        }
        return ""
    }
}
