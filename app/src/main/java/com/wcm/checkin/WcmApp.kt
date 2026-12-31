package com.wcm.checkin

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.google.android.material.color.DynamicColors
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * 仅对残留的 XML 页面（登录 WebView）套用 Material You 动态取色；
 * Compose 页面由 `WcmTheme` 按 `values/colors.xml` 固定映射（不跟随系统取色）。
 */
@HiltAndroidApp
class WcmApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    /** 内置预设文案的注入要用到存储；只在首次启动读一次 116KB 资产。 */
    @Inject lateinit var engageStore: EngageStore

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        // 崩溃留痕（只落本地、脱敏、进诊断包；不联网不上报）
        CrashRecorder.install(this)
        DynamicColors.applyToActivitiesIfAvailable(this)
        // 游客身份要把 cookie 缓存到磁盘，必须先拿到 applicationContext
        GuestSession.init(this)
        // 远端缩略图磁盘缓存（cacheDir/remote_thumbs，48MB LRU）
        RemoteThumb.init(this)
        // 升级后首次启动：把存量明文 cookie 一次性改写成 Keystore 密文。
        // AppScope 本身就是 Dispatchers.IO，不阻塞启动；迁移前读到明文也能正常工作
        // （SecretBox.open 兼容明文），迁移由 AccountStore 内部持锁完成，不会和首次读账号表打架。
        // 迁移后紧接着预热 load 的解析缓存：已封存时 migrateToSealed 只读一个布尔就返回，
        // 不会填充缓存；否则首页 onShown → render → AccountStore.load 会在首帧主线程
        // 逐账号做 Keystore 解密。和 TopicStore 的 warm 同一思路。
        AppScope.launch {
            AccountStore.migrateToSealed(this@WcmApp)
            // 凭据封存兜底：账号表之外，ALC 票据（wcm_credentials）、游客 cookie（wcm_guest）
            // 与面板令牌（wcm）在旧版本里可能是明文，也可能在 sealOrPlain 降级时被写成明文。
            // 三处都重封一遍（没有明文时是空操作），全部成功才清掉「本机加密不可用」标记；
            // 任一处仍失败就保留提示，下次启动再试。
            val alcOk = runCatching { AlcVault.resealIfNeeded(this@WcmApp) }.getOrDefault(false)
            val guestOk = runCatching { GuestSession.resealIfNeeded(this@WcmApp) }.getOrDefault(false)
            val panelOk = runCatching { PanelSettings.resealIfNeeded(this@WcmApp) }.getOrDefault(false)
            if (SecretHealth.isDegraded(this@WcmApp) && alcOk && guestOk && panelOk &&
                !AccountStore.hasPlaintextCookies(this@WcmApp)
            ) {
                SecretHealth.clear(this@WcmApp)
            }
            AccountStore.load(this@WcmApp)
        }
        // 启动即把超话快照读进内存：ensureLoaded 会遍历 wcm_topics 的 prefs.all，
        // 留在首页 onViewCreated（主线程）里做就是一次同步磁盘 IO，冷启动会掉帧。
        AppScope.launch { TopicStore.warm(this@WcmApp) }
        // 内置预设文案：先判标记（读一个布尔），没注入过才去解析 116KB 资产。
        // 不做成「进文案页才注入」——用户可能先看预览、先建任务，那时文案库空着会误判成「没素材」。
        AppScope.launch {
            if (!engageStore.presetSeeded()) {
                engageStore.seedPreset(PresetLibrary.items(this@WcmApp), force = false)
            }
        }
        // 每日定时签到：开关默认关闭，只有用户打开过才会排期。这里在启动时把
        // WorkManager 里的排期与开关对齐（升级 / 恢复备份 / 清理数据后的兜底）。
        AppScope.launch {
            runCatching { DailyCheckinScheduler.sync(this@WcmApp) }
        }
    }
}
