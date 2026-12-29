package com.wcm.checkin

/**
 * Cookie 有效期估算（与桌面端 `app/cookie_lifecycle.py` 同口径）。
 *
 * 关键修正（相对旧实现）：
 *
 * 1. **寿命只从「真实登录 / 凭证换发」起算**，不是从「同步到面板」起算；
 *    同步、探活成功都只是观察，不能让寿命重新计时。
 * 2. **服务端到期与推算到期分开**：`serverExpiresAt` 来自 `SUB` 显式 Set-Cookie 到期或
 *    cookie 里的 `ALF`（过滤会话 Cookie 的 9999 年伪值与短命名/标记 Cookie）；`estimatedAt`
 *    是按经验寿命推算的。服务端声明到期优先，仅缺失时退回经验推算。
 * 3. 真实登录时间 [View.loginAt] 与同步时间 [View.syncedAt] 分开，互不冒充。
 *
 * 基准优先级：`loginAt`（SSOLoginState / 本次登录时刻）与 `rotatedAt`（微博真换发了
 * SUB 等关键字段）取更晚者，再退回本机首次录入时刻。只有旧版本数据（三者都为 0）
 * 才退化为「同步时刻」估算，并在 [View.fromPanel] 标记出来。
 *
 * 纯计算，不碰 Android / 网络，JVM 单测直接覆盖。
 */
object CookieLife {

    /** 经验 session 寿命（天）。与面板设置项 `cookie_session_ttl_days` 的默认值一致。 */
    const val TTL_DAYS = 7

    /** 临期预警阈值（天）。与面板设置项 `cookie_expiry_warn_days` 的默认值一致。 */
    const val WARN_DAYS = 2

    private const val DAY_MS = 86_400_000L

    /** 服务端声明寿命超过 400 天（或 9999 年伪值）视为脏值，退回 ALF/经验口径。 */
    private const val MAX_SERVER_TTL_MS = 400L * DAY_MS

    /** 到期状态；[UNKNOWN] 表示没有任何可用的时间锚点。 */
    enum class State { OK, EXPIRING, EXPIRED, UNKNOWN }

    data class View(
        val state: State,
        /** 最终判定用的到期时刻（服务端与推算取更早；epoch ms；0 = 无法估算）。 */
        val deadlineAt: Long,
        /** 按经验寿命推算的到期时刻（0 = 无）。 */
        val estimatedAt: Long,
        /** 服务端声明/名义到期（0 = 未知）。 */
        val serverExpiresAt: Long,
        /** 真实登录时刻（0 = 未知）。 */
        val loginAt: Long,
        /** 寿命起算的凭据基准（登录 / 换发 / 首次录入）。 */
        val anchorAt: Long,
        /** 最近一次成功同步到面板的时刻（只用于展示，不参与寿命计算）。 */
        val syncedAt: Long,
        /** 最近一次探活成功时刻（只用于展示）。 */
        val seenAt: Long,
        /** 最近一次关键字段换发时刻（0 = 还没观察到换发）。 */
        val rotateAt: Long,
        val daysLeft: Double?,
        val alfAt: Long,
        /** 估算基准是否退化为「同步时刻」（仅旧数据，界面需要注明）。 */
        val fromPanel: Boolean,
    ) {
        val alert: Boolean get() = state == State.EXPIRING || state == State.EXPIRED
        val known: Boolean get() = state != State.UNKNOWN

        /** 四舍五入后的剩余整天天数：刚登录 29.999 天应显示 30 天，不再被向下截断成 29。 */
        val daysLeftRounded: Int get() = daysLeft?.let { Math.round(it).toInt() } ?: 0
        /**
         * 最终判定是否来自服务端声明。
         *
         * 口径已改为「服务端优先」：只要有服务端到期（ALF / Set-Cookie），
         * 判定就按它走，经验推算只在没有服务端声明时兜底。
         */
        val serverAuthoritative: Boolean get() = serverExpiresAt > 0
    }

    /**
     * 解析 cookie 里的 ALF（account login expire time）→ epoch ms，取不到返回 0。
     */
    fun parseAlf(cookie: String): Long = parseCookieStamp(cookie, "ALF")

    /** 服务端声明/名义到期（当前只有 ALF 这个来源；探活 Set-Cookie 由调用方另传）。 */
    fun serverExpiryOf(cookie: String): Long = parseAlf(cookie)

    /**
     * 真实登录时刻：cookie 里的 `SSOLoginState`（秒/毫秒时间戳）→ epoch ms；0 = 未知。
     */
    fun loginTimeOf(cookie: String): Long = parseCookieStamp(cookie, "SSOLoginState")

    private fun parseCookieStamp(cookie: String, key: String): Long {
        val raw = WeiboHttp.parseCookieString(cookie)[key]?.trim().orEmpty()
        if (raw.isEmpty() || !raw.all { it.isDigit() }) return 0L
        var value = raw.toLongOrNull() ?: return 0L
        if (value > 10_000_000_000L) value /= 1000        // 毫秒时间戳
        if (value < 1_000_000_000L) return 0L             // 2001 年前 → 脏值
        return value * 1000
    }

    /**
     * 估算一个账号的 cookie 有效期。
     *
     * @param loginAt 真实登录时刻（>0 时优先作为寿命基准）
     * @param serverExpiresAt 服务端声明到期（>0 时与推算到期取更早）
     * @param syncedAt 最近一次同步到面板的时刻（**不参与寿命计算**，仅旧数据兜底）
     */
    fun describe(
        cookie: String,
        issuedAt: Long = 0L,
        rotatedAt: Long = 0L,
        seenAt: Long = 0L,
        syncedAt: Long = 0L,
        loginAt: Long = 0L,
        serverExpiresAt: Long = 0L,
        now: Long = System.currentTimeMillis(),
        ttlDays: Int = TTL_DAYS,
        warnDays: Double = WARN_DAYS.toDouble(),
    ): View {
        // 真正的续期凭证：登录时刻 / 关键字段换发时刻 / 首次录入时刻，取最晚者
        val credentialAnchor = listOf(loginAt, rotatedAt, issuedAt)
            .filter { it > 0L }
            .maxOrNull() ?: 0L
        // 只有旧数据（三个锚点全缺失）才退回同步时刻，并明确标记
        val fromPanel = credentialAnchor == 0L && syncedAt > 0L
        val anchor = when {
            credentialAnchor > 0L -> credentialAnchor
            syncedAt > 0L -> syncedAt
            else -> 0L
        }

        val ttl = ttlDays.coerceAtLeast(1) * DAY_MS
        val estimated = if (anchor > 0L) anchor + ttl else 0L

        // ALF 早于基准 = 上一轮登录残留的旧值，忽略；否则视作服务端名义到期
        val alfRaw = parseAlf(cookie)
        val alf = when {
            alfRaw <= 0L -> 0L
            anchor > 0L && alfRaw <= anchor -> 0L
            else -> alfRaw
        }
        // 显式传入的 serverExpiresAt（已由服务端 Set-Cookie / 探活解析过滤）优先于 ALF，
        // 不再取 min 把新换发的 SUB 寿命拉回旧 ALF；过滤 9999 年伪值与离谱超长期限。
        val explicit = serverExpiresAt.takeIf { it ->
            it > 0L && (anchor <= 0L || it > anchor) &&
                SetCookieExpiry.isPlausibleExpiry(it) &&
                (anchor <= 0L || it - anchor <= MAX_SERVER_TTL_MS)
        } ?: 0L
        val server = if (explicit > 0L) explicit else alf

        // 服务端声明优先于经验值。
        //
        // 「登录 + 7 天」只是经验保守值，而 ALF / Set-Cookie 的 Expires 是**服务端给出的
        // 真实有效期**：实测本账号 ALF 是 30 天，按 7 天算会在登录后一周就判临期，
        // 白触发一次重登（若没凭证则直接判死），比真实失效早了 23 天。
        // 经验值只在**没有任何服务端声明**时兜底（旧数据、m 站 cookie 不带 ALF）。
        //
        // 提前失效的风险由保活兜住：每 6 小时探活，探活失败即 markDead → 触发重登。
        val deadline = when {
            server > 0L -> server
            estimated > 0L -> estimated
            else -> 0L
        }
        if (deadline == 0L) {
            return View(
                State.UNKNOWN, 0L, estimated, server, loginAt, anchor,
                syncedAt, seenAt, rotatedAt, null, alf, fromPanel,
            )
        }
        val daysLeft = (deadline - now).toDouble() / DAY_MS
        val state = when {
            daysLeft <= 0.0 -> State.EXPIRED
            daysLeft <= warnDays -> State.EXPIRING
            else -> State.OK
        }
        return View(
            state, deadline, estimated, server, loginAt, anchor,
            syncedAt, seenAt, rotatedAt, daysLeft, alf, fromPanel,
        )
    }

    /** 便捷重载：直接按账号行算（界面与日志共用同一口径）。 */
    fun describe(acc: Account, now: Long = System.currentTimeMillis()): View =
        describe(
            cookie = acc.cookie,
            issuedAt = acc.cookieIssuedAt,
            rotatedAt = acc.cookieRotatedAt,
            seenAt = acc.cookieSeenAt,
            syncedAt = acc.cookieSyncedAt,
            loginAt = acc.cookieLoginAt,
            serverExpiresAt = acc.cookieServerExpiresAt,
            now = now,
        )
}
