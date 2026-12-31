package com.wcm.checkin

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 首页 Cookie 有效期卡的状态构建器（从 `HomeViewModel` 拆出）。
 *
 * 它只做「账号列表 + CookieLife 视图 → CookieCardUi」的映射与排序，不碰网络、
 * 不写盘、不持有 ViewModel 状态；`HomeViewModel.render()` 里只留一行调用。
 * 抽出的目的：把这块 ~130 行的纯展示逻辑从 1000+ 行的 `HomeViewModel` 里分离，
 * 后续可以独立调整文案/排序而不穿过整个 ViewModel。
 */
internal object HomeCookiePresenter {

    // 与 HomeViewModel 同一口径：北京时间（见 CstTime）
    private val stampFmt: ThreadLocal<SimpleDateFormat> =
        ThreadLocal.withInitial { CstTime.newFormat("M月d日 HH:mm") }

    private fun formatStamp(at: Long): String = stampFmt.get()!!.format(Date(at))

    private fun displayName(ctx: Context, acc: Account): String =
        if (AccountStore.needsNameResolve(acc)) ctx.getString(R.string.home_name_unknown)
        else acc.name

    fun build(
        ctx: Context,
        accounts: List<Account>,
        panelReady: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): CookieCardUi {
        val hint = ctx.getString(
            if (panelReady) R.string.sync_card_hint else R.string.sync_card_hint_off,
        )
        if (accounts.isEmpty()) {
            return CookieCardUi(
                pillText = ctx.getString(R.string.sync_pill_unknown),
                pillTone = PillTone.NEUTRAL,
                hint = hint,
                showConfig = !panelReady,
                emptyText = ctx.getString(R.string.sync_empty),
                rows = emptyList(),
            )
        }

        val rows = accounts
            .map { it to CookieLife.describe(it, nowMs) }
            .sortedBy { (acc, life) ->
                when {
                    acc.cookieDead -> 0
                    life.state == CookieLife.State.EXPIRED -> 1
                    life.state == CookieLife.State.EXPIRING -> 2
                    !life.known -> 3
                    else -> 4
                }
            }
        val dead = rows.count { it.first.cookieDead }
        val expired = rows.count { !it.first.cookieDead && it.second.state == CookieLife.State.EXPIRED }
        val expiring = rows.count { !it.first.cookieDead && it.second.state == CookieLife.State.EXPIRING }
        val unsynced = rows.count { !it.first.cookieDead && !it.second.known }

        val (pillText, pillTone) = when {
            !panelReady -> ctx.getString(R.string.sync_pill_off) to PillTone.NEUTRAL
            dead > 0 -> ctx.getString(R.string.sync_pill_dead_fmt, dead) to PillTone.DANGER
            expired > 0 -> ctx.getString(R.string.sync_pill_expired_fmt, expired) to PillTone.DANGER
            expiring > 0 -> ctx.getString(R.string.sync_pill_warn_fmt, expiring) to PillTone.DANGER
            unsynced == accounts.size -> ctx.getString(R.string.sync_pill_unknown) to PillTone.NEUTRAL
            unsynced > 0 -> ctx.getString(R.string.sync_pill_unsynced_fmt, unsynced) to PillTone.WARN
            else -> ctx.getString(R.string.sync_pill_ok) to PillTone.OK
        }

        return CookieCardUi(
            pillText = pillText,
            pillTone = pillTone,
            hint = hint,
            showConfig = !panelReady,
            emptyText = "",
            rows = rows.map { (acc, life) ->
                val danger = acc.cookieDead || life.alert
                val expiryText = if (acc.cookieDead) {
                    ctx.getString(R.string.cookie_dead_hint)
                } else {
                    val base = expiryLine(ctx, life, panelReady)
                    if (acc.cookieLastError.isNotEmpty()) {
                        base + "\n" + ctx.getString(R.string.cookie_last_error_fmt, acc.cookieLastError)
                    } else {
                        base
                    }
                }
                val (label, tone) = when {
                    acc.cookieDead -> ctx.getString(R.string.cookie_dead_pill) to PillTone.DANGER
                    life.state == CookieLife.State.EXPIRED ->
                        ctx.getString(R.string.cookie_expired) to PillTone.DANGER
                    life.state == CookieLife.State.EXPIRING ->
                        cookieLeftLabel(ctx, life) to PillTone.DANGER
                    life.state == CookieLife.State.OK -> cookieLeftLabel(ctx, life) to PillTone.OK
                    else -> ctx.getString(R.string.cookie_unsynced) to PillTone.NEUTRAL
                }
                CookieRowUi(
                    name = displayName(ctx, acc),
                    danger = danger,
                    expiryText = expiryText,
                    pillText = label,
                    pillTone = tone,
                )
            },
        )
    }

    private fun cookieLeftLabel(ctx: Context, life: CookieLife.View): String {
        val days = life.daysLeft ?: return ctx.getString(R.string.cookie_unsynced)
        return when {
            days <= -1 -> ctx.getString(R.string.cookie_expired_days_fmt, -days.toInt())
            days <= 0 -> ctx.getString(R.string.cookie_expired)
            days < 1 -> ctx.getString(R.string.cookie_left_today)
            else -> ctx.getString(R.string.cookie_left_days_fmt, life.daysLeftRounded)
        }
    }

    private fun expiryLine(ctx: Context, life: CookieLife.View, panelReady: Boolean): String {
        if (!life.known) {
            return ctx.getString(
                if (panelReady) R.string.cookie_unknown_hint else R.string.cookie_unknown_hint_off,
            )
        }
        val login = if (life.loginAt > 0L) {
            ctx.getString(R.string.cookie_issued_at_fmt, formatStamp(life.loginAt))
        } else {
            ctx.getString(R.string.cookie_login_unknown)
        }
        val sync = if (life.syncedAt > 0L) {
            ctx.getString(R.string.cookie_synced_at_fmt, formatStamp(life.syncedAt))
        } else {
            ctx.getString(R.string.cookie_never_synced)
        }
        val server = if (life.serverExpiresAt > 0L) {
            ctx.getString(R.string.cookie_server_expiry_fmt, formatStamp(life.serverExpiresAt))
        } else {
            ctx.getString(R.string.cookie_server_expiry_unknown)
        }
        // 判定口径已改为「服务端声明优先」，此时再并列显示经验推算值会自相矛盾
        // （剩余 30 天，却写「推算到期 11/24」）。只在服务端到期未知时才展示推算值。
        val estimated = if (life.serverExpiresAt > 0L) {
            ""
        } else {
            " · " + ctx.getString(R.string.cookie_estimated_expiry_fmt, formatStamp(life.estimatedAt))
        }
        val legacy = if (life.fromPanel) "\n" + ctx.getString(R.string.cookie_legacy_anchor_note) else ""
        val base = "$login · $sync\n$server$estimated$legacy"
        return if (life.alert) base + "\n" + ctx.getString(R.string.cookie_renew_hint) else base
    }
}
