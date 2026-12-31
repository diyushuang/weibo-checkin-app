package com.wcm.checkin

import androidx.compose.runtime.Immutable

/**
 * 超话页的 UI 状态模型（筛选、排序、账号 chip、行、整页状态）。
 *
 * 筛选口径是「待签 / 已签 / Lv7+」，排序是「待签优先 / 等级 / 名称」，
 * 这些枚举与 `TopicViewModel` 的过滤实现必须一一对应。
 */
enum class TopicFilter { ALL, PENDING, DONE, LEVEL7 }

enum class TopicSort { PENDING_FIRST, LEVEL_DESC, NAME }

@Immutable
data class TopicPillUi(val uid: String, val label: String, val selected: Boolean)

@Immutable
data class TopicFilterUi(val filter: TopicFilter, val label: String, val selected: Boolean)

@Immutable
data class TopicRowUi(
    val uid: String,
    val key: String,
    val name: String,
    val levelLabel: String,
    val levelTier: Int,
    val meta: String,
    val done: Boolean,
    val expanded: Boolean,
    val intro: String = "",
    val stats: String = "",
    val detailHint: String = "",
    val detailLoading: Boolean = false,
)

@Immutable
data class TopicUiState(
    val pills: List<TopicPillUi> = emptyList(),
    val filters: List<TopicFilterUi> = emptyList(),
    val sort: TopicSort = TopicSort.PENDING_FIRST,
    val metricTotal: String = "—",
    val metricDone: String = "—",
    val metricPending: String = "—",
    val progress: Float = 0f,
    val loading: Boolean = false,
    val subtitle: String = "",
    val status: String = "",
    val rows: List<TopicRowUi> = emptyList(),
    val showError: Boolean = false,
    val errorText: String = "",
    val showEmpty: Boolean = false,
    val emptyText: String = "",
    val emptyActionVisible: Boolean = false,
)