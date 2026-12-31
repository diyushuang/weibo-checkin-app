package com.wcm.checkin

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

/**
 * 无设备的 Compose 预览：所有页面都是「输入 UiState、输出回调」的纯渲染，
 * 因此可以直接用示例状态在 Android Studio 的 Preview 里看效果。
 *
 * 后续接入截图测试（Roborazzi / Paparazzi / 官方 Preview Screenshot Testing）时，
 * 也可以复用这里的示例状态，无需真机或模拟器。
 */

@Preview(name = "设置页 · 浅色", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun SettingsScreenPreview() {
    WcmTheme(darkTheme = false) {
        SettingsScreen(
            state = SettingsUiState(
                panelUrl = "http://192.168.1.10:8080",
                panelToken = "demo-token",
                autoOnOpen = true,
                crawlGif = true,
                autoRelogin = true,
                dailyCheckin = true,
                about = "微博签到助手 · 演示版本信息",
            ),
            actions = SettingsActions(
                form = SettingsFormActions(onUrlChange = {}, onTokenChange = {}, onSave = {}),
                toggles = SettingsToggleActions(
                    onAutoOnOpenChange = {},
                    onCrawlGifChange = {},
                    onAutoReloginChange = {},
                    onDailyCheckinChange = {},
                ),
                data = SettingsDataActions(
                    onExportConfig = {},
                    onImportConfig = {},
                    onExportDiagnostics = {},
                ),
            ),
        )
    }
}

@Preview(name = "签到统计 · 浅色", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun CheckinStatsPreview() {
    WcmTheme(darkTheme = false) {
        CheckinStatsScreen(state = sampleStatsState(), onBack = {}, onRefresh = {})
    }
}

@Preview(name = "签到统计 · 深色", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun CheckinStatsPreviewDark() {
    WcmTheme(darkTheme = true) {
        CheckinStatsScreen(state = sampleStatsState(), onBack = {}, onRefresh = {})
    }
}

private fun sampleStatsState(): CheckinStatsUiState {
    val marks = (0 until 30).map { i ->
        val result = when {
            i % 9 == 5 -> CheckinHistory.DayMark.Result.FAILED
            i < 3 -> CheckinHistory.DayMark.Result.NONE
            else -> CheckinHistory.DayMark.Result.SUCCESS
        }
        CheckinHistory.DayMark(day = "2026-12-%02d".format(i + 1), result = result)
    }
    return CheckinStatsUiState(
        loading = false,
        today = "2026-12-30",
        accounts = listOf(
            CheckinHistory.AccountStats(
                uid = "1234567890",
                name = "示例账号",
                streak = 12,
                successDays = 25,
                failedDays = 2,
                checkedDays = 27,
                days = marks,
                lastError = "",
            ),
            CheckinHistory.AccountStats(
                uid = "9876543210",
                name = "另一个账号",
                streak = 0,
                successDays = 18,
                failedDays = 4,
                checkedDays = 22,
                days = marks.mapIndexed { i, m ->
                    if (i > 21) m else m.copy(result = CheckinHistory.DayMark.Result.NONE)
                },
                lastError = "有超话签到失败",
            ),
        ),
    )
}
