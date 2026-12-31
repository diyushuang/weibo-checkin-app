package com.wcm.checkin

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

/**
 * 互动任务的执行入口（由「打开 App 时补跑」触发）。
 *
 * 只做一件事：读配置 → 跑一轮。所有业务逻辑都在 [EngageService] 里，
 * 这样「手动补跑」与「自动执行」走的是同一条代码路径，不会出现两套行为。
 *
 * 失败语义：这里**从不返回 retry()**。自动加重试会在短时间内连续重发，
 * 而本功能的失败大多是「被限流 / 需人工」，再试一次只会更糟；
 * 真正的重试交给用户手动补跑（下次打开 App 也会自然再试）。
 */
@HiltWorker
class EngageWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val service: EngageService,
    private val configPort: EngageConfigPort,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val config = configPort.loadConfig()
        if (!config.enabled || config.validate() != null) {
            Log.i(TAG, "跳过：未开启或配置不完整（${config.validate() ?: "未开启"}）")
            return Result.success()
        }

        Log.i(TAG, "后台补跑开始 uid=${config.accountUid} topic=${config.topicId}")
        // 任何异常都不该让应用崩溃，也不能让排期状态卡住；但不能静默——
        // 原来这里只有 runCatching 没有日志，出问题时界面上什么都看不到。
        //
        // 预算压到 9 分钟：配置里允许开到 20 分钟（手动执行用），但 CoroutineWorker
        // 超过 10 分钟会被系统直接停掉，那种停法不写运行记录、不回写换发 cookie。
        try {
            val outcome = service.run(background = true, budgetCapMs = WORKER_BUDGET_MS)
            Log.i(TAG, "后台补跑结束 blocked=${outcome.blockedReason} records=${outcome.run?.records?.size}")
            notifyIfNeeded(outcome)
        } catch (e: CancellationException) {
            // 取消（例如用户关闭任务触发 EngageScheduler.cancel）原样上抛，不能记成异常
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "后台补跑异常", e)
        }
        return Result.success()
    }

    /**
     * 只在「用户需要知道」时通知：整轮没跑起来（熔断 / 待确认锁死等），
     * 或者本轮有失败 / 结果未知 / 待人工确认的条目。全成功不打扰。
     */
    private fun notifyIfNeeded(outcome: EngageOutcome) {
        val blocked = outcome.blockedReason
        val records = outcome.run?.records.orEmpty()
        val failed = records.count { it.state == ActionState.FAILED }
        val uncertain = records.count { it.state == ActionState.UNCERTAIN }
        val awaiting = records.count { it.state == ActionState.AWAITING_CONFIRM }
        if (blocked.isEmpty() && failed + uncertain + awaiting == 0) return
        val app = applicationContext
        val title = app.getString(R.string.notify_engage_title)
        val text = if (blocked.isNotEmpty()) {
            app.getString(R.string.notify_engage_blocked_fmt, blocked)
        } else {
            app.getString(R.string.notify_engage_result_fmt, records.count { it.state == ActionState.OK }, failed, uncertain, awaiting)
        }
        val big = buildString {
            appendLine(text)
            records.filter { it.state != ActionState.OK }.take(8).forEach { r ->
                appendLine("· ${r.action.label} ${r.state.label}${if (r.message.isNotEmpty()) "：${r.message}" else ""}")
            }
        }.trim()
        WcmNotify.engage(app, title, text, big)
    }

    private companion object {
        const val TAG = "WcmEngage"

        /** 后台单轮预算上限：系统对 `CoroutineWorker` 的 10 分钟硬限制，留 1 分钟收尾余量。 */
        const val WORKER_BUDGET_MS = 9 * 60_000L
    }
}
