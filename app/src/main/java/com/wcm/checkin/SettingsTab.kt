package com.wcm.checkin

import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 设置 Tab：Compose 页面 + 局域网权限申请/保存事件。 */
@Composable
fun SettingsTab(viewModel: SettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val lanPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        Toast.makeText(
            context,
            if (granted) R.string.settings_lan_granted else R.string.settings_lan_denied,
            Toast.LENGTH_LONG,
        ).show()
    }

    fun requestLanPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 37) return
        val granted = ContextCompat.checkSelfPermission(
            context, PERM_ACCESS_LOCAL_NETWORK,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) lanPermission.launch(PERM_ACCESS_LOCAL_NETWORK)
    }

    // Android 13+ 的通知权限：打开「每日定时签到」时顺手申请一次，
    // 否则后台签到完成了也通知不出来（未授予不影响签到本身）。
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            Toast.makeText(context, R.string.settings_notif_denied, Toast.LENGTH_LONG).show()
        }
    }

    fun requestNotifIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = ContextCompat.checkSelfPermission(
            context, PERM_POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notifPermission.launch(PERM_POST_NOTIFICATIONS)
    }

    // SAF 导出 / 导入：位置由用户选（下载目录 / 网盘 / 文件管理器都可以）
    val createConfigDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri -> uri?.let(viewModel::exportConfig) }
    val openConfigDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::importConfig) }
    val createDiagDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri -> uri?.let(viewModel::exportDiagnostics) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SettingsEvent.Saved -> {
                    Toast.makeText(context, R.string.settings_saved, Toast.LENGTH_SHORT).show()
                    if (event.needsLanPermission) requestLanPermissionIfNeeded()
                }
                is SettingsEvent.Notice -> {
                    Toast.makeText(context, event.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        // 已经配过面板就在进页面时申请一次：升级到 Android 17 后不重新保存也能拿到权限
        if (viewModel.currentNeedsLanPermission()) requestLanPermissionIfNeeded()
    }

    SettingsScreen(
        state = state,
        actions = SettingsActions(
            form = SettingsFormActions(
                onUrlChange = viewModel::updateUrl,
                onTokenChange = viewModel::updateToken,
                onSave = viewModel::save,
            ),
            toggles = SettingsToggleActions(
                onAutoOnOpenChange = viewModel::setAutoOnOpen,
                onCrawlGifChange = viewModel::setCrawlGif,
                onAutoReloginChange = viewModel::setAutoRelogin,
                onDailyCheckinChange = { checked ->
                    viewModel.setDailyCheckin(checked)
                    if (checked) requestNotifIfNeeded()
                },
            ),
            data = SettingsDataActions(
                onExportConfig = { createConfigDoc.launch("wcm-config.json") },
                onImportConfig = { openConfigDoc.launch(arrayOf("application/json", "text/plain")) },
                onExportDiagnostics = { createDiagDoc.launch("wcm-diagnostics.txt") },
            ),
        ),
    )
}

/** API 37 才存在的权限，不能引用 Build.VERSION_CODES 常量（compileSdk 36）。 */
private const val PERM_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** API 33 才存在的通知权限，同理用字符串常量。 */
private const val PERM_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"