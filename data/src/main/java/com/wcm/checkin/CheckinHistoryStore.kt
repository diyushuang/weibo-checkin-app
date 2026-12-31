package com.wcm.checkin

import android.content.Context
import java.io.File

/**
 * 签到历史的落盘（追加式 NDJSON，`filesDir/checkin_history.ndjson`）。
 *
 * 编码 / 解析 / 统计全在 `:core` 的 [CheckinHistory]，本类只负责文件读写。
 * 写失败静默：历史是增值数据，不能让「记历史」把签到主流程拖垮。
 */
object CheckinHistoryStore {

    private const val FILE_NAME = "checkin_history.ndjson"

    /** 文件超过这个字节数就压缩一次（按 (day, uid) 去重，只留最后一条）。 */
    private const val COMPACT_AT_BYTES = 512 * 1024L

    private val LOCK = Any()

    private fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)

    fun record(ctx: Context, entries: List<CheckinHistory.Entry>) {
        if (entries.isEmpty()) return
        synchronized(LOCK) {
            try {
                val f = file(ctx)
                if (f.parentFile?.exists() == false) f.parentFile?.mkdirs()
                f.appendText(entries.joinToString(separator = "") { CheckinHistory.encode(it) + "\n" })
                if (f.length() > COMPACT_AT_BYTES) compactLocked(f)
            } catch (e: Exception) {
                // 历史写失败不影响签到主流程（磁盘满 / 只读目录等）
            }
        }
    }

    /** 全部历史（已按 (day, uid) 取最后一条），损坏的行自动跳过。 */
    fun entries(ctx: Context): List<CheckinHistory.Entry> = synchronized(LOCK) {
        try {
            val f = file(ctx)
            if (!f.exists()) return emptyList()
            CheckinHistory.latestPerDay(CheckinHistory.decodeAll(f.readText()))
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun stats(
        ctx: Context,
        today: String,
        windowDays: Int = 30,
    ): List<CheckinHistory.AccountStats> =
        CheckinHistory.stats(entries(ctx), today, windowDays)

    private fun compactLocked(f: File) {
        val latest = CheckinHistory.latestPerDay(CheckinHistory.decodeAll(f.readText()))
        val tmp = File(f.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(latest.joinToString(separator = "") { CheckinHistory.encode(it) + "\n" })
        if (!tmp.renameTo(f)) {
            // 重命名失败（Windows 上偶发）：退回直接覆盖写，最坏结果是回到未压缩状态
            f.writeText(tmp.readText())
            tmp.delete()
        }
    }
}
