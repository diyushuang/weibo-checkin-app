package com.wcm.checkin

import android.content.Context
import androidx.core.content.edit

/**
 * 自动化与通知的开关 / 状态（与面板设置同库 `wcm`）。
 *
 * 放在独立文件而不是塞进 `PanelSettings`：后者是「面板地址/令牌」的语义，
 * 定时签到与登录态通知属于自动化，混在一起会让新读代码的人找错地方。
 */
object AutomationSettings {

    private const val KEY_DAILY_CHECKIN = "daily_checkin_enabled"
    private const val KEY_DAILY_LAST_DAY = "daily_checkin_last_day"
    private const val KEY_SESSION_NOTIFY_DAY = "session_notify_day"

    /**
     * 每日定时签到开关，**默认关闭**。
     *
     * 只有用户主动在设置页打开后才会排期执行；未打开时 Worker 即使在队列里
     * 也会立刻退出（双保险：关开关会 cancel，但升级/异常残留的排期不会偷偷跑）。
     */
    fun dailyCheckinEnabled(ctx: Context): Boolean =
        SafePrefs.bool(StorePrefs.get(ctx), KEY_DAILY_CHECKIN, false)

    fun setDailyCheckinEnabled(ctx: Context, value: Boolean) {
        StorePrefs.get(ctx).edit { putBoolean(KEY_DAILY_CHECKIN, value) }
    }

    /** 最近一次全天签到跑完的日期键（`yyyy-MM-dd`）；定时任务据此避免同一天重复签到。 */
    fun dailyCheckinLastDay(ctx: Context): String =
        SafePrefs.string(StorePrefs.get(ctx), KEY_DAILY_LAST_DAY)

    fun setDailyCheckinLastDay(ctx: Context, day: String) {
        StorePrefs.get(ctx).edit { putString(KEY_DAILY_LAST_DAY, day) }
    }

    /** 登录态提醒最近一次推送的日期键：同一天只提醒一次，避免 6 小时保活反复打扰。 */
    fun sessionNotifyDay(ctx: Context): String =
        SafePrefs.string(StorePrefs.get(ctx), KEY_SESSION_NOTIFY_DAY)

    fun setSessionNotifyDay(ctx: Context, day: String) {
        StorePrefs.get(ctx).edit { putString(KEY_SESSION_NOTIFY_DAY, day) }
    }
}
