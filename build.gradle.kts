plugins {
    // 版本统一在 gradle/libs.versions.toml 维护。
    // AGP 8.13 是官方支持矩阵里最高能编译到 API 36.1 的 8.x 版本；
    // 再往上（API 37 / Android 17）需要 AGP 9.1+ + Gradle 9 + Kotlin 2.4，属独立迁移。
    // 当前：compileSdk/targetSdk 36 —— 满足 Google Play 自 2026-08-31 起的强制要求。
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
    // detekt：只盯结构复杂度（超长函数 / 超大类 / 超长参数表），三条规则见
    // core/config/detekt/detekt.yml。为什么现在才上：LongMethod 的门槛只有在
    // runInternal 拆分（605 → 46 行）落地之后才有意义，否则存量违规一次性
    // 全部爆红，门槛本身就成了噪音。
    alias(libs.plugins.detekt) apply false
}
