plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    // 结构复杂度门禁：只跑三条规则，配置共享见 core/config/detekt/detekt.yml
    alias(libs.plugins.detekt)
}

detekt {
    // 三条结构规则全仓共享一份配置，口径一致才谈得上门槛
    config.setFrom(files("$rootDir/core/config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    // 存量违规圈进 baseline（抓取链路的 6 个 9~11 参函数：AlbumCrawler×2 /
    // CrawlSaver×3 / TimelineCrawler×1，都在 :domain，对应 docs/testing.md §5
    // 「先补测试再重构」的区域）；新违规照样拦。重构完记得重新生成并收敛 baseline。
    baseline = file("$rootDir/core/config/detekt/baseline.xml")
}

android {
    namespace = "com.wcm.checkin.domain"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // KGP 2.2：kotlinOptions 已废弃，统一迁到 compilerOptions DSL
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    lint {
        // NewApi 是硬错误：用了高于 minSdk 的 API 一律构建期拦下。
        error += "NewApi"
        // 「有更新版本可用」不是代码缺陷，且不能顺手升级（升级要联网拉包，
        // 本地与 CI 都是离线构建）。三条规则都要关：真正触发提示的是
        // GradleDependency，只关 NewerVersionAvailable 会漏掉它。
        disable += "NewerVersionAvailable"
        disable += "AndroidGradlePluginVersion"
        disable += "GradleDependency"
    }
}

dependencies {
    implementation(project(":core"))
    // 注意：这里不能再出现对 :data 的 project 依赖。
    // domain 只认 :core 里的模型与端口（AccountPort / CrawlSettingsPort / ...），
    // 实现由 :data 提供、在 :app 的 DomainModule 里注入。
    // 一旦有人把那条依赖加回来，依赖倒置就等于没做 —— CI 里有一道 grep 门禁盯着
    // （门禁匹配的是「对 :data 的 project 声明」，所以本注释刻意不写出那串字面量）。
    coreLibraryDesugaring(libs.desugar)

    implementation(libs.androidx.core.ktx)
    // 版本钉：core-ktx 会传递 lifecycle-runtime 2.6.2 / profileinstaller 1.3.1，
    // 显式声明把它们抬到与 app 对齐的版本（2.8.7 / 1.4.0）。删掉后仍会以传递依赖
    // 进 APK，只是版本退回老版 —— 不要因为「搜不到引用」就删。
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
}
