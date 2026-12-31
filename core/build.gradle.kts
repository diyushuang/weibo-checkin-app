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
    namespace = "com.wcm.checkin.core"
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
    coreLibraryDesugaring(libs.desugar)

    implementation(libs.kotlinx.coroutines.android)

    // 微博客户端（WeiboHttp / Weibo*Api）随模型一起沉到 core：
    // 它们是「无状态、不碰 prefs 的纯网络与解析」，属于共享内核，
    // 让 :domain 只依赖 :core 就能发请求，不必为每个接口再造一层端口。
    implementation(libs.okhttp)
    // GuestSession / LivePhotoConverter 用了 core-ktx 的 edit{} 与 scale()
    implementation(libs.androidx.core.ktx)
    // core-ktx 会传递 lifecycle-runtime 2.6.2，本地缓存只有 2.8.7（与其他模块对齐）
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // 同理：core-ktx 传递 profileinstaller 1.3.1，与 data/domain 的 1.4.0 对齐
    implementation(libs.androidx.profileinstaller)
}
