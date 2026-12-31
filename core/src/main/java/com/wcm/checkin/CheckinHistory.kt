package com.wcm.checkin

import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * 签到历史（追加式 NDJSON）的纯逻辑：编码 / 解码 / 统计。
 *
 * 存在的目的：此前 App 只留「今日快照 + 上次小结」，用户看不到连续签到天数、
 * 近 30 天成功率与漏签日。历史记录写盘在 `:data` 的 `CheckinHistoryStore`，
 * 本文件只做无 Android 依赖的计算，JVM 单测直接覆盖。
 *
 * 一天一个账号只认**最后一条**（用户当天补签后结果覆盖先前小结）。
 */
object CheckinHistory {

    /** 一条签到记录：某天某个账号的签到结果。 */
    data class Entry(
        /** 日期键 `yyyy-MM-dd`（设备时区，与 [EngageSchedule.dayKey] 同一口径）。 */
        val day: String,
        val uid: String,
        val name: String = "",
        /** 当日待签超话数（`pending`）。 */
        val total: Int = 0,
        val ok: Int = 0,
        val fail: Int = 0,
        val error: String = "",
    ) {
        /**
         * 当日成功：没有整体报错、没有超话失败，而且待签的都签完了。
         *
         * `total = 0`（当日无需签到 / 已签完）视为成功；时间预算用尽只签了一部分时
         * `ok < total`，不算成功，界面上会显示成漏签日。
         */
        val success: Boolean get() = error.isEmpty() && fail == 0 && ok >= total
    }

    /** 日历上的单日标记。 */
    data class DayMark(val day: String, val result: Result) {
        enum class Result { SUCCESS, FAILED, NONE }
    }

    /** 单账号的统计结果。 */
    data class AccountStats(
        val uid: String,
        val name: String,
        /** 截至今天的连续成功天数（今天还没签时从昨天起算，不提前打断连续）。 */
        val streak: Int,
        val successDays: Int,
        val failedDays: Int,
        val checkedDays: Int,
        /** 近 windowDays 天，从旧到新；没有记录的日子是 [DayMark.Result.NONE]。 */
        val days: List<DayMark>,
        /** 最近一次失败的原因（没有失败为空串）。 */
        val lastError: String = "",
    )

    fun encode(e: Entry): String = JSONObject()
        .put("d", e.day)
        .put("u", e.uid)
        .put("n", e.name)
        .put("t", e.total)
        .put("o", e.ok)
        .put("f", e.fail)
        .put("e", e.error)
        .toString()

    /** 解析单行；坏行返回 null（调用方跳过，不让一条脏数据毁掉整份历史）。 */
    fun decode(line: String): Entry? = try {
        val o = JSONObject(line)
        val day = o.optString("d", "")
        val uid = o.optString("u", "")
        if (day.isEmpty() || uid.isEmpty()) {
            null
        } else {
            Entry(
                day = day,
                uid = uid,
                name = o.optString("n", ""),
                total = o.optInt("t", 0),
                ok = o.optInt("o", 0),
                fail = o.optInt("f", 0),
                error = o.optString("e", ""),
            )
        }
    } catch (e: Exception) {
        null
    }

    fun decodeAll(text: String): List<Entry> =
        text.lineSequence().mapNotNull { line -> if (line.isBlank()) null else decode(line) }.toList()

    /** 同一 (day, uid) 只保留最后一条（追加式文件的 last-wins 语义）。 */
    fun latestPerDay(entries: List<Entry>): List<Entry> {
        val map = LinkedHashMap<String, Entry>()
        entries.forEach { e -> map["${e.day}|${e.uid}"] = e }
        return map.values.toList()
    }

    fun dayKey(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        EngageSchedule.dayKey(nowMs, zone)

    /**
     * 统计每个账号的连续天数、近 [windowDays] 天成功 / 失败日与逐日标记。
     *
     * @param today 今天的日期键（`yyyy-MM-dd`），与 [Entry.day] 同口径。
     */
    fun stats(
        entries: List<Entry>,
        today: String,
        windowDays: Int = 30,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<AccountStats> {
        if (windowDays <= 0) return emptyList()
        val todayDate = try {
            LocalDate.parse(today)
        } catch (e: Exception) {
            return emptyList()
        }
        val latest = latestPerDay(entries)
        val windowStart = todayDate.minusDays((windowDays - 1).toLong())
        return latest.groupBy { it.uid }.map { (uid, list) ->
            val byDay = list.associateBy { it.day }
            val name = list.lastOrNull { it.name.isNotEmpty() }?.name ?: ""
            // 连续天数：今天已成功就从今天起算；今天还没签到（无记录）就从昨天起算 ——
            // 否则每天 0 点到签到之前连续天数都会显示成 0，看起来像断签；
            // 今天已有记录但失败 / 未完成，则今天就把连续打断了（0 天）。
            val todayEntry = byDay[today]
            var cursor: LocalDate? = when {
                todayEntry == null -> todayDate.minusDays(1)
                todayEntry.success -> todayDate
                else -> null
            }
            var streak = 0
            while (cursor != null) {
                val e = byDay[cursor.toString()] ?: break
                if (!e.success) break
                streak++
                cursor = cursor.minusDays(1)
            }
            val marks = (0 until windowDays).map { i ->
                val day = windowStart.plusDays(i.toLong()).toString()
                val e = byDay[day]
                DayMark(
                    day,
                    when {
                        e == null -> DayMark.Result.NONE
                        e.success -> DayMark.Result.SUCCESS
                        else -> DayMark.Result.FAILED
                    },
                )
            }
            AccountStats(
                uid = uid,
                name = name,
                streak = streak,
                successDays = marks.count { it.result == DayMark.Result.SUCCESS },
                failedDays = marks.count { it.result == DayMark.Result.FAILED },
                checkedDays = marks.count { it.result != DayMark.Result.NONE },
                days = marks,
                lastError = list
                    .filter { !it.success }
                    .maxByOrNull { it.day }
                    ?.let { it.error.ifEmpty { "有超话签到失败" } }
                    .orEmpty(),
            )
        }.sortedWith(
            compareByDescending<AccountStats> { it.streak }
                .thenByDescending { it.successDays }
                .thenBy { it.name },
        )
    }
}
