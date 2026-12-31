package com.wcm.checkin

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SettingsUiState(
    val panelUrl: String = "",
    val panelToken: String = "",
    val autoOnOpen: Boolean = true,
    val crawlGif: Boolean = true,
    val autoRelogin: Boolean = true,
    /** 每日定时签到：默认关闭，只有用户主动打开后才会排期执行。 */
    val dailyCheckin: Boolean = false,
    val urlError: String? = null,
    val about: String = "",
)

sealed interface SettingsEvent {
    /** 保存成功；[needsLanPermission] 表示当前面板是局域网地址。 */
    data class Saved(val needsLanPermission: Boolean) : SettingsEvent

    /** 一次性提示（导出 / 导入结果、排期失败等），展示后由界面清空。 */
    data class Notice(val message: String) : SettingsEvent
}

/**
 * 设置项包括面板地址与令牌、打开即签到、GIF 转换、自动重登总开关。
 *
 * 公网地址必须是 https，私有网段才允许 http（口径在 `PanelUrl`）。保存失败要把原因
 * 回写到状态里给页面显示，不能静默吞掉。
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val ctx: Context,
) : ViewModel() {

    private val _state = MutableStateFlow(load())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SettingsEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<SettingsEvent> = _events.asSharedFlow()

    private fun load(): SettingsUiState {
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        return SettingsUiState(
            panelUrl = PanelSettings.panelUrl(ctx),
            panelToken = PanelSettings.panelToken(ctx),
            autoOnOpen = PanelSettings.autoOnOpen(ctx),
            crawlGif = CrawlSettings.crawlGif(ctx),
            autoRelogin = AccountStore.autoReloginEnabled(ctx),
            dailyCheckin = AutomationSettings.dailyCheckinEnabled(ctx),
            about = ctx.getString(R.string.settings_about_body, version),
        )
    }

    /**
     * 每日定时签到开关：立即落盘并按新值同步 WorkManager 排期。
     * 开关默认关闭；这里没有读取其它条件 —— 只有这一个入口能把它打开。
     */
    fun setDailyCheckin(value: Boolean) {
        AutomationSettings.setDailyCheckinEnabled(ctx, value)
        _state.update { it.copy(dailyCheckin = value) }
        AppScope.launch {
            runCatching { DailyCheckinScheduler.sync(ctx, value) }
                .onFailure { e ->
                    _events.tryEmit(
                        SettingsEvent.Notice(
                            ctx.getString(R.string.settings_daily_checkin_failed, e.message ?: e.javaClass.simpleName),
                        ),
                    )
                }
        }
    }

    /** 导出非敏感配置（不含账号、Cookie、密码、面板令牌）。 */
    fun exportConfig(uri: Uri) = runIo {
        writeText(uri, ConfigBackupStore.export(ctx, appVersion()))
        ctx.getString(R.string.settings_export_ok)
    }

    /** 导入配置：只写白名单键，完成后刷新界面并重排定时签到。 */
    fun importConfig(uri: Uri) = runIo {
        val text = readText(uri) ?: throw IllegalArgumentException(ctx.getString(R.string.settings_import_read_failed))
        val count = ConfigBackupStore.import(ctx, text)
        _state.value = load()
        AppScope.launch { runCatching { DailyCheckinScheduler.sync(ctx) } }
        ctx.getString(R.string.settings_import_ok, count)
    }

    /** 导出脱敏诊断包（不含任何凭据）。 */
    fun exportDiagnostics(uri: Uri) = runIo {
        writeText(uri, Diagnostics.build(ctx))
        ctx.getString(R.string.settings_diag_ok)
    }

    private fun appVersion(): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun runIo(block: () -> String) {
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                runCatching(block).getOrElse { e ->
                    ctx.getString(R.string.settings_io_failed, e.message ?: e.javaClass.simpleName)
                }
            }
            _events.tryEmit(SettingsEvent.Notice(message))
        }
    }

    private fun readText(uri: Uri): String? =
        ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }

    private fun writeText(uri: Uri, text: String) {
        val out = ctx.contentResolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException(ctx.getString(R.string.settings_import_read_failed))
        out.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
    }

    fun updateUrl(value: String) =
        _state.update { it.copy(panelUrl = value, urlError = null) }

    fun updateToken(value: String) = _state.update { it.copy(panelToken = value) }

    fun setAutoOnOpen(value: Boolean) {
        PanelSettings.setAutoOnOpen(ctx, value)
        _state.update { it.copy(autoOnOpen = value) }
    }

    fun setCrawlGif(value: Boolean) {
        CrawlSettings.setCrawlGif(ctx, value)
        _state.update { it.copy(crawlGif = value) }
    }

    fun setAutoRelogin(value: Boolean) {
        AccountStore.setAutoReloginEnabled(ctx, value)
        _state.update { it.copy(autoRelogin = value) }
    }

    /** 当前面板地址是否需要 Android 17 的局域网权限（解析失败按不需要处理）。 */
    fun currentNeedsLanPermission(): Boolean =
        runCatching { PanelUrl.parse(_state.value.panelUrl) }.getOrNull()?.isPrivateHost == true

    fun save() {
        val current = _state.value
        val raw = current.panelUrl.trim()
        // token 也要 trim：从剪贴板粘贴常带尾部换行，原样存进去每次同步都 401
        val token = current.panelToken.trim()
        if (raw.isEmpty()) {
            // 留空 = 关闭面板同步
            PanelSettings.savePanel(ctx, "", token)
            _state.update { it.copy(panelUrl = "", panelToken = token, urlError = null) }
            _events.tryEmit(SettingsEvent.Saved(false))
            return
        }
        val parsed = try {
            PanelUrl.parse(raw)
        } catch (e: Exception) {
            // 公网明文、非法 scheme 等在这里就被挡下，不会等到同步时才失败
            _state.update { it.copy(urlError = e.message) }
            return
        }
        PanelSettings.savePanel(ctx, parsed.base, token)
        // 回填规范化后的值：用户输入 "https://host/" 会被解析成 base
        _state.update { it.copy(panelUrl = parsed.base, panelToken = token, urlError = null) }
        _events.tryEmit(SettingsEvent.Saved(parsed.isPrivateHost))
    }
}
