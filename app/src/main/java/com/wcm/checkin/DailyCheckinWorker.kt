package com.wcm.checkin

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * 每日定时签到的排期（开关默认关闭，只有用户主动打开才会排期）。
 *
 * 与 [CheckInWorker]（6 小时保活）共用同一套 WorkManager 教训：
 * **不加 `NetworkType.CONNECTED` 约束** —— 国内网络下 `isValidated` 恒为 false，
 * 加了约束等于任务永远不跑。低电约束保留。
 */
object DailyCheckinScheduler {

    const val WORK_NAME = "wcm-daily-checkin"

    /**
     * 按当前开关同步排期：打开 → 入队（已存在则更新），关闭 → 取消。
     *
     * 在三个地方调用：设置页切换开关时（立即生效）、App 启动时（升级 / 备份恢复后
     * 让排期与开关对齐）。Worker 自身还会再读一次开关兜底。
     */
    fun sync(ctx: Context, enabled: Boolean = AutomationSettings.dailyCheckinEnabled(ctx)) {
        val wm = WorkManager.getInstance(ctx)
        if (!enabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<DailyCheckinWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(
                DailyCheckinPlan.initialDelayMs(System.currentTimeMillis()),
                TimeUnit.MILLISECONDS,
            )
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

/** 定时签到时间计算的纯函数（单独拆出便于 JVM 单测）。 */
object DailyCheckinPlan {

    /** 每天的执行小时（设备本地时间，与日期键 `EngageSchedule.dayKey` 同一时区口径）。 */
    const val HOUR = 8

    /**
     * 距离下一次 [hour]:00 的毫秒数；今天这个点已过则顺延到明天。
     * 返回值恒 > 0，避免 `setInitialDelay(0)` 入队后立刻跑一次。
     */
    fun initialDelayMs(nowMs: Long, hour: Int = HOUR, zone: ZoneId = ZoneId.systemDefault()): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        var next = now.toLocalDate().atTime(hour.coerceIn(0, 23), 0).atZone(zone)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next).toMillis().coerceAtLeast(1L)
    }
}

/**
 * 每日定时签到 Worker。
 *
 * 只有用户在设置页打开「每日定时签到」后才会被排期；未打开时即使队列里残留
 * 这条 work 也会立刻成功退出（不签到、不发通知）。
 *
 * 单轮预算 8 分钟：`CoroutineWorker` 有 10 分钟硬限制，到点会被系统直接掐掉、
 * 留下半截状态。这里把截止时刻传给 [CheckinService.runAll]，到点就不再开新账号，
 * 剩余账号由用户下次打开 App 的「打开 App 即自动签到」接着完成。
 */
@HiltWorker
class DailyCheckinWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val checkinService: CheckinService,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext
        // 双保险：开关是唯一入口，默认关闭
        if (!AutomationSettings.dailyCheckinEnabled(app)) {
            Log.i(TAG, "未打开定时签到开关，跳过")
            return Result.success()
        }
        val today = CheckinHistory.dayKey(System.currentTimeMillis())
        if (AutomationSettings.dailyCheckinLastDay(app) == today) {
            Log.i(TAG, "今天已签到过，跳过")
            return Result.success()
        }
        val accounts = withContext(Dispatchers.IO) { AccountStore.load(app) }
        if (accounts.isEmpty()) return Result.success()

        return withContext(Dispatchers.IO) {
            val logs = StringBuilder()
            val deadline = System.currentTimeMillis() + WORKER_BUDGET_MS
            val outcomes = try {
                checkinService.runAll(
                    ctx = app,
                    accounts = accounts,
                    log = { line -> logs.appendLine(line) },
                    cookieDeadText = app.getString(R.string.home_cookie_dead),
                    deadlineAt = deadline,
                )
            } catch (e: CancellationException) {
                // 取消必须原样上抛，且不写「已成功」的 lastDay：系统中断的下一轮还能补
                throw e
            } catch (e: Exception) {
                logs.appendLine("定时签到异常：${e.message ?: e.javaClass.simpleName}")
                emptyList()
            } finally {
                runCatching { AccountStore.mergeSave(app, accounts) }
            }

            val summary = CheckinOutcomes.summarize(today, accounts, outcomes)
            CheckinHistoryStore.record(app, summary.entries)

            if (summary.allDone) AutomationSettings.setDailyCheckinLastDay(app, today)

            if (outcomes.isNotEmpty()) {
                val title = if (summary.failed == 0 && summary.allDone) app.getString(R.string.notify_checkin_ok_title)
                else app.getString(R.string.notify_checkin_fail_title)
                val text = app.getString(
                    R.string.notify_checkin_summary, outcomes.size, summary.okTopics, summary.failed,
                )
                val big = buildString {
                    appendLine(text)
                    appendLine()
                    append(logs)
                }.trim()
                WcmNotify.checkinDone(app, title, text, big)
            }

            // 登录态（失效 / 临期）每天最多提醒一次
            WcmNotify.sessionSummaryIfNeeded(app, AccountStore.load(app))

            Log.i(TAG, "定时签到结束 accounts=${outcomes.size}/${accounts.size} logs=${logs.length}")
            Result.success()
        }
    }

    private companion object {
        const val TAG = "WcmDailyCheckin"

        /** 单轮预算：CoroutineWorker 10 分钟硬限制，留 2 分钟收尾（落盘 / 通知 / 合并写回）。 */
        const val WORKER_BUDGET_MS = 8 * 60_000L
    }
}
