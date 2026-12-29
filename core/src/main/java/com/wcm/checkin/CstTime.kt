package com.wcm.checkin

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 界面上给用户看的时间统一按北京时间显示。
 *
 * 微博的登录 / 到期 / 签到时间戳来自服务端；设备不在东八区时，按设备时区显示会和微博
 * 自己页面上看到的时间对不上（实测 GMT 时区的设备把 20:45 的登录显示成 12:45，
 * 看起来像「到期时间不对」）。
 *
 * 只影响**展示**。签到 / 互动调度用的「今天」等日期键仍按设备时区计算（见 [EngageSchedule]），
 * 那属于「什么时候执行」，改时区会改变执行时刻，不在本类范围。
 */
object CstTime {

    val ZONE: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    /** 新建一个按北京时间格式化的 [SimpleDateFormat]（SimpleDateFormat 非线程安全，调用方自行复用）。 */
    fun newFormat(pattern: String): SimpleDateFormat =
        SimpleDateFormat(pattern, Locale.CHINA).apply { timeZone = ZONE }

    fun format(pattern: String, epochMs: Long): String =
        newFormat(pattern).format(Date(epochMs))

    /** 北京时间的小时数（0–23），用于按时段问候。 */
    fun hourOfDay(epochMs: Long = System.currentTimeMillis()): Int =
        Calendar.getInstance(ZONE).apply { timeInMillis = epochMs }.get(Calendar.HOUR_OF_DAY)
}
