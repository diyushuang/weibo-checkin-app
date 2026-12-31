package com.wcm.checkin

import android.content.Context
import android.os.Build

/**
 * 诊断包：用户遇到问题时一键导出的脱敏文本。
 *
 * 原则：**绝不包含 Cookie、ALC、账号密码、面板令牌**；账号只给 uid / 昵称 /
 * 登录态结论 / 最近小结。用于替代第三方崩溃收集 SDK（凭据敏感的 App 不适合
 * 把设备数据交给外部服务）。
 */
object Diagnostics {

    fun build(ctx: Context): String = buildString {
        appendLine("wcm-checkin 诊断包（不含 Cookie / 令牌 / 密码）")
        appendLine("注意：包含账号昵称、UID 与最近崩溃栈，分享前请自行评估。")
        appendLine("生成时间: ${CstTime.format("yyyy-MM-dd HH:mm:ss", System.currentTimeMillis())}")
        appendLine("版本: ${versionName(ctx)}")
        appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")

        val accounts = AccountStore.load(ctx)
        appendLine()
        appendLine("## 账号（${accounts.size}）")
        accounts.forEach { a ->
            val life = runCatching { CookieLife.describe(a) }.getOrNull()
            appendLine(
                "- uid=${a.uid} name=${a.name.ifEmpty { "(空)" }} dead=${a.cookieDead} " +
                    "cookie=${life?.state ?: "?"} 剩余天数=${life?.daysLeftRounded ?: "?"} " +
                    "lastResult=${a.lastResult.ifEmpty { "(无)" }}",
            )
        }

        appendLine()
        appendLine("## 自动化")
        appendLine("定时签到: ${AutomationSettings.dailyCheckinEnabled(ctx)} / 最近完成日=${AutomationSettings.dailyCheckinLastDay(ctx)}")
        appendLine("定时签到时间: 每天 ${DailyCheckinPlan.HOUR}:00 左右")
        appendLine("登录态通知最近推送日: ${AutomationSettings.sessionNotifyDay(ctx)}")
        appendLine("打开即签到: ${PanelSettings.autoOnOpen(ctx)}")
        appendLine("自动重登总开关: ${AccountStore.autoReloginEnabled(ctx)}")

        appendLine()
        appendLine("## 面板与抓取")
        appendLine("面板地址: ${if (PanelSettings.panelUrl(ctx).isNotEmpty()) "已配置" else "未配置"}")
        appendLine("面板令牌: ${if (PanelSettings.panelToken(ctx).isNotEmpty()) "已配置" else "未配置"}")
        appendLine("抓取目标: ${CrawlSettings.crawlTargets(ctx).size} 个")
        appendLine("抓取模式: ${CrawlSettings.crawlMode(ctx)} · GIF 转换: ${CrawlSettings.crawlGif(ctx)}")

        val history = CheckinHistoryStore.entries(ctx)
        appendLine()
        appendLine("## 签到历史（共 ${history.size} 条，最近 15 条）")
        history.sortedByDescending { it.day }.take(15).forEach { e ->
            appendLine("- ${e.day} ${e.name.ifEmpty { e.uid }} 签到 ${e.ok}/${e.total} 失败 ${e.fail} ${e.error}")
        }

        // 崩溃留痕：只落本地、已脱敏，最多 3 条（见 CrashRecorder）
        val crashes = CrashRecorder.recent(ctx)
        if (crashes.isNotEmpty()) {
            appendLine()
            appendLine("## 最近崩溃（${crashes.size} 条，已脱敏）")
            crashes.forEach { appendLine(it) }
        }
    }

    private fun versionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}
