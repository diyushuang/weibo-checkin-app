package com.wcm.checkin

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * 设置页：面板地址与令牌、打开即签到、GIF 转换、自动重登总开关。
 *
 * 纯渲染：状态来自 `SettingsViewModel`，每个控件把改动直接发回 ViewModel 落盘
 * （开关是即时生效的，没有「保存」这一步）；只有面板地址与令牌需要显式保存，
 * 保存失败的文案由 ViewModel 回写到 `SettingsUiState` 里，本页只负责显示。
 *
 * ## 表单页的签名（v3.0）
 *
 * 分组标题 **放在卡片外面**（[WcmSectionLabel]）。原来标题写在卡内，
 * 与卡内的字段平级，用户扫视时找不到「从哪开始填」；搬到卡外之后，
 * 卡片本身变成纯粹的「一块可填区域」——这也是用户分辨「这是表单页」的主要线索。
 *
 * 主题不在这里 —— `WcmTheme` 已抽到同包的 `Theme.kt`。
 */
/** 面板表单的回调（地址 / 令牌 / 保存）。 */
class SettingsFormActions(
    val onUrlChange: (String) -> Unit,
    val onTokenChange: (String) -> Unit,
    val onSave: () -> Unit,
)

/** 开关组的回调。 */
class SettingsToggleActions(
    val onAutoOnOpenChange: (Boolean) -> Unit,
    val onCrawlGifChange: (Boolean) -> Unit,
    val onAutoReloginChange: (Boolean) -> Unit,
    val onDailyCheckinChange: (Boolean) -> Unit,
)

/** 数据区的回调（导出配置 / 导入配置 / 导出诊断包）。 */
class SettingsDataActions(
    val onExportConfig: () -> Unit,
    val onImportConfig: () -> Unit,
    val onExportDiagnostics: () -> Unit,
)

/**
 * 设置页的交互回调集合：按区域分成三组（表单 / 开关 / 数据），
 * 每组都 ≤ 4 个 lambda，避免一长串参数（detekt LongParameterList 也不喜欢）。
 */
class SettingsActions(
    val form: SettingsFormActions,
    val toggles: SettingsToggleActions,
    val data: SettingsDataActions,
)

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
) {
    val onUrlChange = actions.form.onUrlChange
    val onTokenChange = actions.form.onTokenChange
    val onSave = actions.form.onSave
    val onAutoOnOpenChange = actions.toggles.onAutoOnOpenChange
    val onCrawlGifChange = actions.toggles.onCrawlGifChange
    val onAutoReloginChange = actions.toggles.onAutoReloginChange
    val onDailyCheckinChange = actions.toggles.onDailyCheckinChange
    val onExportConfig = actions.data.onExportConfig
    val onImportConfig = actions.data.onImportConfig
    val onExportDiagnostics = actions.data.onExportDiagnostics
    val pagePad = dimensionResource(R.dimen.page_padding_horizontal)
    WcmPage(
        title = stringResource(R.string.page_settings_title),
        subtitle = stringResource(R.string.page_settings_subtitle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = pagePad,
                    end = pagePad,
                        bottom = WcmSpace.pageBottom,
                ),
        ) {
            Spacer(Modifier.height(WcmSpace.section))
            // 分组标题在卡外；「可选」这类补充说明跟在标题行右侧，不占卡片首行
            Row(verticalAlignment = Alignment.CenterVertically) {
                WcmSectionLabel(
                    text = stringResource(R.string.settings_panel_title),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.settings_panel_tag),
                    style = MaterialTheme.typography.labelSmall,
                    color = colorResource(R.color.ink_3),
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            PanelCard(state, onUrlChange, onTokenChange, onSave)

            Spacer(Modifier.height(WcmSpace.section))
            WcmSectionLabel(stringResource(R.string.settings_behavior_title))
            WcmCard {
                SwitchRow(
                    title = stringResource(R.string.auto_on_open),
                    desc = stringResource(R.string.settings_auto_on_open_desc),
                    checked = state.autoOnOpen,
                    onCheckedChange = onAutoOnOpenChange,
                )
                WcmDivider()
                // 每日定时签到：默认关闭；只有用户在这里打开后才会排期执行
                SwitchRow(
                    title = stringResource(R.string.settings_daily_checkin),
                    desc = stringResource(R.string.settings_daily_checkin_desc),
                    note = stringResource(R.string.settings_daily_checkin_note),
                    checked = state.dailyCheckin,
                    onCheckedChange = onDailyCheckinChange,
                )
                WcmDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_live_gif),
                    desc = stringResource(R.string.settings_live_gif_desc),
                    checked = state.crawlGif,
                    onCheckedChange = onCrawlGifChange,
                )
                WcmDivider()
                SwitchRow(
                    title = stringResource(R.string.settings_auto_relogin),
                    desc = stringResource(R.string.settings_auto_relogin_desc),
                    note = stringResource(R.string.settings_auto_relogin_note),
                    checked = state.autoRelogin,
                    onCheckedChange = onAutoReloginChange,
                )
            }

            Spacer(Modifier.height(WcmSpace.section))
            WcmSectionLabel(stringResource(R.string.settings_data_title))
            WcmCard {
                Text(
                    text = stringResource(R.string.settings_data_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(R.color.ink_3),
                )
                Spacer(Modifier.height(WcmSpace.cardGap))
                WcmOutlinedButton(onClick = onExportConfig, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_export_config))
                }
                Spacer(Modifier.height(8.dp))
                WcmOutlinedButton(onClick = onImportConfig, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_import_config))
                }
                Spacer(Modifier.height(8.dp))
                WcmOutlinedButton(onClick = onExportDiagnostics, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_export_diag))
                }
            }

            Spacer(Modifier.height(WcmSpace.section))
            WcmSectionLabel(stringResource(R.string.settings_about_title))
            WcmCard {
                Text(
                    text = state.about,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(R.color.ink_2),
                )
                Text(
                    text = stringResource(R.string.settings_appearance_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(R.color.ink_3),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(WcmSpace.cardGap))
        }
    }
}

@Composable
private fun PanelCard(
    state: SettingsUiState,
    onUrlChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onSave: () -> Unit,
) {
    WcmCard {
        val error = state.urlError
        OutlinedTextField(
            value = state.panelUrl,
            onValueChange = onUrlChange,
            label = { Text(stringResource(R.string.settings_panel_url_hint)) },
            singleLine = true,
            isError = error != null,
            supportingText = if (error != null) {
                { Text(error) }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (error == null && state.panelUrl.trim().startsWith("http://", ignoreCase = true)) {
            // 面板地址是 http:// 时，同步请求会把含 SUB 的 Cookie 明文 POST 到局域网；
            // 应用层只允许私网 http，但同网段仍可被嗅探，这里明确告知用户风险。
            Text(
                text = stringResource(R.string.settings_panel_http_warn),
                style = MaterialTheme.typography.bodySmall,
                color = colorResource(R.color.danger_text),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(WcmSpace.cardGap))
        OutlinedTextField(
            value = state.panelToken,
            onValueChange = onTokenChange,
            label = { Text(stringResource(R.string.settings_panel_token_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(WcmSpace.cardGap))
        // 保存：独占一行、紧跟字段，不贴底也不浮动
        WcmButton(onClick = onSave, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_save))
        }
        Text(
            text = stringResource(R.string.settings_panel_note),
            style = MaterialTheme.typography.bodySmall,
            color = colorResource(R.color.ink_3),
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    note: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .wcmFocusRing(WcmRowRingShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = colorResource(R.color.ink),
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = colorResource(R.color.ink_3),
                modifier = Modifier.padding(top = 1.dp),
            )
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorResource(R.color.ink_3),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
