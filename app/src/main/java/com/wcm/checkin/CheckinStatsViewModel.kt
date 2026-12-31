package com.wcm.checkin

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class CheckinStatsUiState(
    val loading: Boolean = true,
    val today: String = "",
    val windowDays: Int = 30,
    val accounts: List<CheckinHistory.AccountStats> = emptyList(),
)

/** 签到统计页：从本地历史文件读取并归约成连续天数 / 近 30 天格子。 */
@HiltViewModel
class CheckinStatsViewModel @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(CheckinStatsUiState())
    val state: StateFlow<CheckinStatsUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true)
            val today = CheckinHistory.dayKey(System.currentTimeMillis())
            val stats = withContext(Dispatchers.IO) { CheckinHistoryStore.stats(ctx, today, 30) }
            _state.value = CheckinStatsUiState(loading = false, today = today, accounts = stats)
        }
    }
}
