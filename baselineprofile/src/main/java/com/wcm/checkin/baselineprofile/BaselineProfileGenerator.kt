package com.wcm.checkin.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 采集 App 启动路径的 Baseline Profile（Gradle 插件负责合并，并随 release 打包）。
 *
 * 在已连接的 API 28+ 设备 / 模拟器上运行：
 *   ./gradlew :app:generateReleaseBaselineProfile
 *
 * 拆成两条用例：
 *  - [startupProfile] 只走「冷启动 → 首页首帧 → 首页稳定展示」，规则进入
 *    startup-prof.txt（系统在开机后对启动路径做 AOT 编译）；
 *  - [interactionProfile] 额外切到「任务 / 图片 / 超话」几个 Tab，只进
 *    baseline-prof.txt，不占启动 profile（低频页面不值得拖慢启动编译）。
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startupProfile() {
        rule.collect(
            packageName = "com.wcm.checkin",
            includeInStartupProfile = true,
            outputFilePrefix = "startup",
        ) {
            pressHome()
            startActivityAndWait()
            // 等首页根节点出现，再停留片刻让首屏组合 / 首帧统计完成
            device.wait(Until.hasObject(By.pkg("com.wcm.checkin").depth(0)), 5_000)
            Thread.sleep(1_000)
        }
    }

    @Test
    fun interactionProfile() {
        rule.collect(
            packageName = "com.wcm.checkin",
            outputFilePrefix = "interactions",
        ) {
            pressHome()
            startActivityAndWait()
            device.wait(Until.hasObject(By.pkg("com.wcm.checkin").depth(0)), 5_000)
            Thread.sleep(500)
            // 底部导航首次切页：让任务页 / 图片页的首次组合也进 baseline（不进 startup）
            device.findObject(By.text("任务"))?.click()
            Thread.sleep(500)
            device.findObject(By.text("图片"))?.click()
            Thread.sleep(500)
            device.findObject(By.text("超话"))?.click()
            Thread.sleep(500)
            device.findObject(By.text("首页"))?.click()
            Thread.sleep(500)
        }
    }
}
