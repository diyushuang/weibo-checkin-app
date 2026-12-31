package com.wcm.checkin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 签到统计页（二级页）：每个账号一张卡 —— 连续天数、近 30 天成功 / 失败天数、
 * 30 格日历（从旧到新，绿=成功 红=失败 灰=无记录）。
 *
 * 数据来自本地历史文件（`CheckinHistoryStore`），离线可用。
 */
@Composable
fun CheckinStatsScreen(
    state: CheckinStatsUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val pagePad = dimensionResource(R.dimen.page_padding_horizontal)
    WcmPage(
        title = stringResource(R.string.checkin_stats_title),
        subtitle = stringResource(R.string.checkin_stats_subtitle, state.windowDays),
        onBack = onBack,
        actions = {
            WcmTopBarAction(
                icon = R.drawable.ic_refresh,
                description = stringResource(R.string.checkin_stats_refresh),
                onClick = onRefresh,
            )
        },
    ) {
        when {
            state.accounts.isEmpty() && !state.loading -> {
                WcmEmptyState(
                    icon = R.drawable.ic_stats,
                    title = stringResource(R.string.checkin_stats_empty_title),
                    message = stringResource(R.string.checkin_stats_empty_msg),
                )
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = pagePad,
                    end = pagePad,
                    bottom = WcmSpace.pageBottom,
                ),
            ) {
                item(key = "legend") {
                    Row(
                        modifier = Modifier.padding(top = WcmSpace.section, bottom = WcmSpace.cardGap),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LegendDot(R.color.ok_text, stringResource(R.string.checkin_stats_legend_ok))
                        LegendDot(R.color.danger_text, stringResource(R.string.checkin_stats_legend_fail))
                        LegendDot(R.color.line, stringResource(R.string.checkin_stats_legend_none))
                    }
                }
                items(state.accounts, key = { it.uid }) { account ->
                    AccountStatsCard(account)
                    Spacer(Modifier.height(WcmSpace.cardGap))
                }
            }
        }
    }
}

@Composable
private fun LegendDot(colorRes: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(10.dp)
                .background(colorResource(colorRes), CircleShape),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colorResource(R.color.ink_3),
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun AccountStatsCard(account: CheckinHistory.AccountStats) {
    WcmCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.name.ifEmpty { account.uid },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = colorResource(R.color.ink),
                )
                Text(
                    text = stringResource(R.string.checkin_stats_uid_fmt, account.uid),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorResource(R.color.ink_3),
                )
            }
            WcmStatusPill(
                text = stringResource(R.string.checkin_stats_streak_fmt, account.streak),
                tone = if (account.streak > 0) PillTone.OK else PillTone.NEUTRAL,
            )
        }

        Spacer(Modifier.height(WcmSpace.cardGap))
        WcmMetricStrip(
            metrics = listOf(
                WcmMetric(stringResource(R.string.checkin_stats_streak), account.streak.toString(), account.streak > 0),
                WcmMetric(stringResource(R.string.checkin_stats_ok_days), account.successDays.toString()),
                WcmMetric(stringResource(R.string.checkin_stats_fail_days), account.failedDays.toString(), account.failedDays > 0),
            ),
        )

        Spacer(Modifier.height(WcmSpace.cardGap))
        // 30 格日历：每行 10 格，从旧到新；今天在最右下角
        account.days.chunked(10).forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { mark ->
                    val color = when (mark.result) {
                        CheckinHistory.DayMark.Result.SUCCESS -> colorResource(R.color.ok_text)
                        CheckinHistory.DayMark.Result.FAILED -> colorResource(R.color.danger_text)
                        CheckinHistory.DayMark.Result.NONE -> colorResource(R.color.line)
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .height(12.dp)
                            .background(color, WcmShape.chip),
                    )
                }
                // 最后一行不足 10 格时补空位，保持列对齐
                repeat(10 - row.size) {
                    Box(Modifier.weight(1f).height(12.dp))
                }
            }
        }

        if (account.lastError.isNotEmpty()) {
            Text(
                text = stringResource(R.string.checkin_stats_last_error_fmt, account.lastError),
                style = MaterialTheme.typography.bodySmall,
                color = colorResource(R.color.danger_text),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
