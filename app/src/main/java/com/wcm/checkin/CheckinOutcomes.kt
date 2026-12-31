package com.wcm.checkin

/**
 * 把签到编排的结果映射成历史记录与汇总（纯函数，便于测试）。
 *
 * `:data` 的 `CheckinHistoryStore` 只认 `:core` 的 `CheckinHistory.Entry`，
 * 不能反向依赖 `:domain` 的 `CheckinService.AccountOutcome`，映射放在 `:app` 胶水层。
 */
object CheckinOutcomes {

    /**
     * 一轮签到的汇总（前台「立即签到」与定时签到 Worker 共用同一口径）。
     *
     * [allDone] 只看「每个账号都产出了结果」：预算用尽被跳过的账号不在 outcomes 里，
     * 此时不能算全部完成（定时任务据此决定是否写「今日已跑」标记）。
     */
    data class Summary(
        val entries: List<CheckinHistory.Entry>,
        val allDone: Boolean,
        val okTopics: Int,
        val failed: Int,
    )

    fun toEntries(
        day: String,
        accounts: List<Account>,
        outcomes: List<CheckinService.AccountOutcome>,
    ): List<CheckinHistory.Entry> {
        val names = accounts.associate { it.uid to it.name }
        return outcomes.map { o ->
            CheckinHistory.Entry(
                day = day,
                uid = o.uid,
                name = names[o.uid].orEmpty(),
                total = o.pending,
                ok = o.ok,
                fail = o.failed,
                error = o.error,
            )
        }
    }

    /** 汇总一轮结果：历史条目 + 是否全部账号都跑过 + 成功/失败计数（失败含整体报错的账号）。 */
    fun summarize(
        day: String,
        accounts: List<Account>,
        outcomes: List<CheckinService.AccountOutcome>,
    ): Summary {
        val entries = toEntries(day, accounts, outcomes)
        val failed = outcomes.sumOf { it.failed } + outcomes.count { it.error.isNotEmpty() }
        return Summary(
            entries = entries,
            allDone = outcomes.size == accounts.size,
            okTopics = outcomes.sumOf { it.ok },
            failed = failed,
        )
    }
}
