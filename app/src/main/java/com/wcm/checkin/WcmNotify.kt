package com.wcm.checkin

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * 本地通知（三个渠道：签到结果 / 登录态 / 互动任务）。
 *
 * 为什么要有：后台保活与定时签到跑在没有界面的进程里，用户不看手机就不知道
 * 「今天签没签成」「登录态是不是掉了」「互动任务是不是停了」。同类开源项目
 * （Server酱 / Bark / 企业微信）都靠推送补这一环，这里用系统本地通知达成同样目的，
 * 不引入第三方 SDK、不新增网络出口。
 *
 * 权限：Android 13+ 需要 `POST_NOTIFICATIONS` 运行时权限；没授予时 [canPost] 为 false，
 * 所有通知静默跳过（绝不影响签到主流程）。
 */
object WcmNotify {

    const val CHANNEL_CHECKIN = "wcm_checkin"
    const val CHANNEL_SESSION = "wcm_session"
    const val CHANNEL_ENGAGE = "wcm_engage"

    private const val ID_CHECKIN = 1001
    private const val ID_SESSION = 1002
    private const val ID_ENGAGE = 1003

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CHECKIN,
                ctx.getString(R.string.notify_channel_checkin),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = ctx.getString(R.string.notify_channel_checkin_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SESSION,
                ctx.getString(R.string.notify_channel_session),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = ctx.getString(R.string.notify_channel_session_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ENGAGE,
                ctx.getString(R.string.notify_channel_engage),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = ctx.getString(R.string.notify_channel_engage_desc) },
        )
    }

    /** 签到结束（前台手动 / 自动 / 定时）。标题与摘要由调用方按结果组装。 */
    fun checkinDone(ctx: Context, title: String, text: String, big: String = text) =
        post(ctx, ID_CHECKIN, CHANNEL_CHECKIN, title, text, big)

    /** 登录态需要处理：账号被判定失效、或 Cookie 即将到期。 */
    fun session(ctx: Context, title: String, text: String, big: String = text) =
        post(ctx, ID_SESSION, CHANNEL_SESSION, title, text, big)

    /** 互动任务：被熔断 / 暂停 / 有失败或待确认项。 */
    fun engage(ctx: Context, title: String, text: String, big: String = text) =
        post(ctx, ID_ENGAGE, CHANNEL_ENGAGE, title, text, big)

    @SuppressLint("MissingPermission")
    private fun post(ctx: Context, id: Int, channel: String, title: String, text: String, big: String) {
        if (!canPost(ctx)) return
        ensureChannels(ctx)
        val intent = Intent(ctx, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        val pi = PendingIntent.getActivity(
            ctx,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(id, notification)
        } catch (e: SecurityException) {
            // 权限在检查之后被回收：静默放弃，通知失败不该影响业务
        }
    }

    /**
     * 登录态提醒（同一账号集合情况每天最多一次）。
     *
     * 6 小时保活会反复发现同一个失效账号；不设每日去重的话会每 6 小时打扰一次。
     */
    fun sessionSummaryIfNeeded(ctx: Context, accounts: List<Account>) {
        val today = CheckinHistory.dayKey(System.currentTimeMillis())
        if (AutomationSettings.sessionNotifyDay(ctx) == today) return
        val dead = accounts.count { it.cookieDead }
        val expiring = accounts.count {
            !it.cookieDead && CookieLife.describe(it).state == CookieLife.State.EXPIRING
        }
        if (dead == 0 && expiring == 0) return
        val text = ctx.getString(R.string.notify_session_text, dead, expiring)
        session(ctx, ctx.getString(R.string.notify_session_title), text)
        AutomationSettings.setSessionNotifyDay(ctx, today)
    }
}
