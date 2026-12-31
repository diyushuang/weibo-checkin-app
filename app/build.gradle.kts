import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    // Kotlin 2.x 起 Compose 编译器随 Kotlin 发布，必须显式应用该插件；
    // 旧写法 composeOptions.kotlinCompilerExtensionVersion 已移除。
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    // 结构复杂度门禁：与 :core/:data/:domain 共享同一份配置；
    // 存量超限（大 ViewModel / 长非 Composable 函数）圈进独立 baseline，
    // 新增违规会被 CI 拦下。
    alias(libs.plugins.detekt)
    // Baseline Profile 生成（:baselineprofile 模块 + 真机/模拟器跑 Macrobenchmark）
    alias(libs.plugins.androidx.baselineprofile)
    jacoco
}

detekt {
    config.setFrom(files("$rootDir/core/config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    baseline = file("$rootDir/core/config/detekt/baseline-app.xml")
}

// 稳定签名 keystore（PKCS12，别名 wcmsign）：本地放 app/keystore/（已 gitignore），
// CI 由 Secret WCM_KEYSTORE_B64 解出到同一路径。Android 只允许同签名 APK 覆盖安装，
// 缺失该文件时回退默认 debug 密钥，覆盖旧版会报「签名冲突」。
// 口令同样不进仓库：环境变量 WCM_KEYSTORE_PASSWORD（CI）优先，其次 local.properties
// 的 wcm.keystore.password（本地，已 gitignore）。keystore 存在但两处都没配时直接
// 构建失败，避免静默错签。
val wcmKeystore = file("keystore/wcm-release.p12").takeIf { it.exists() }
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }
        ?.inputStream()?.use { load(it) }
}
val wcmStorePassword: String? = System.getenv("WCM_KEYSTORE_PASSWORD")
    ?.takeIf { it.isNotBlank() }
    ?: localProps.getProperty("wcm.keystore.password")?.takeIf { it.isNotBlank() }
    ?: if (wcmKeystore != null) {
        throw GradleException(
            "检测到 app/keystore/wcm-release.p12 但未配置签名口令：请在 local.properties 写 " +
                "wcm.keystore.password=<口令>，或设置环境变量 WCM_KEYSTORE_PASSWORD"
        )
    } else null

android {
    namespace = "com.wcm.checkin"

    // 36 = Android 16。Google Play 自 2026-08-31 起要求新应用/更新 target ≥ 36。
    compileSdk = 36

    defaultConfig {
        applicationId = "com.wcm.checkin"
        // 23 = Android 6.0：向下多覆盖 6.0/7.x。java.time 由 core library desugaring 兜底，
        // java.nio.file 等 26+ API 已在代码里换成低版本等价实现。
        minSdk = 23
        targetSdk = 36
        // 版本演进（每个版本的完整条目见 CHANGELOG.md，这里只留现行口径）：
        // · 0.9.x  —— 功能铺开：超话面板、游客态相册抓取、浏览/选图、全量扫描、
        //             账密自动重登、Cookie 有效期口径。目标一直是「不用户重新登录」。
        // · 0.10.x —— 工程重构：4 模块 + Hilt + 全量 Compose + R8。**无新增功能、
        //             数据格式零迁移**，可直接覆盖安装 0.9.18（版本号跳过 0.9.19 是
        //             为了区分「行为等价但结构已变」这条线）。
        // · 0.11.x —— 持久登录加固：cookie/ALC 加密落盘、登录墙判死、ALC 免密码重签。
        // · 0.12.x —— 超话互动任务：发帖/评论/转发/点赞，含写前预占与三态收敛。
        // · 0.13.0 —— 互动任务可用性：执行节奏可调（默认从 6 分钟压到 2 分钟）、
        //             动作三态（关闭/仅手动/自动）、单项执行、执行过程可视化。
        // 发版时这里只改 versionCode/versionName 两个数字，历史不要往这里堆。
        versionCode = 50
        versionName = "0.18.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (wcmKeystore != null) {
            create("wcm") {
                storeFile = wcmKeystore
                storeType = "PKCS12"
                storePassword = wcmStorePassword
                keyAlias = "wcmsign"
                keyPassword = wcmStorePassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("wcm")?.let { signingConfig = it }
        }
        release {
            // R8 + 资源收缩自 0.10.0 起开启并稳定出包（APK 6.55MB → 3.63MB）。
            // 当前依赖（OkHttp / WorkManager / AndroidX / Hilt / Compose）均自带 consumer rules，
            // 项目无反射、无 getIdentifier、无动态资源查找；只额外钉了 Worker 类名，
            // 原因见 proguard-rules.pro。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfigs.findByName("wcm")?.let { signingConfig = it }
        }
    }
    buildFeatures {
        // ViewBinding 只剩登录页在用（LoginWebViewActivity ← activity_login.xml）；
        // 其余页面全部 Compose，组件树里的 View 由 ComposeView 托管。
        viewBinding = true
        buildConfig = true
        compose = true
    }
    compileOptions {
        // java.time（LocalDate/Instant/ZoneOffset）在 API < 26 上由 desugar 提供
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
    testOptions {
        unitTests {
            // 本地单测跑在 JVM 上，android.jar 里的方法（Log、TextUtils…）都是抛
            // RuntimeException("not mocked") 的桩。:domain 的 EngageService 会用
            // android.util.Log 打链路日志，不开这个开关单测直接炸。
            isReturnDefaultValues = true
        }
    }
    lint {
        // 测试源码也纳入 lint（0.18.0 起）：此前因 AGP 8.13 + Kotlin 2.2 分析 androidTest 触发
        // Analysis API 内部异常而关闭；2026-12-31 实测该异常已不再复现（app 单测 / 仪器测试
        // 分析均通过），重新打开以免测试代码里的真实缺陷被漏掉。
        checkTestSources = true
        // NewApi 是硬错误：一旦有人用了高于 minSdk 的 API，构建期就拦下，
        // 避免低版本设备运行时 NoSuchMethodError。
        error += "NewApi"

        // 「有更新版本可用」类提示不是代码缺陷，且**不能**顺手升级：
        //  - okhttp 4.12 → 5.x 是破坏性主版本（拦截器/响应 API 都变了），
        //    属于需要单独评估 + 回归的迁移，不是改个版本号的事；
        //  - coroutines / Gradle 升级要联网拉包，CI 与本地都是离线构建。
        // 这几条留在这里只会长期制造噪音，给它们一个明确的处置结论：
        disable += "NewerVersionAvailable"
        disable += "AndroidGradlePluginVersion"
        // 真正触发提示的是这条：只在上面关掉 NewerVersionAvailable 会漏掉它。
        disable += "GradleDependency"
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":domain"))
    // 启动路径的 Baseline Profile 采集模块（:baselineprofile，test 专用）
    baselineProfile(project(":baselineprofile"))

    coreLibraryDesugaring(libs.desugar)

    implementation(libs.androidx.core.ktx)
    // 登录页仍是 XML + ViewBinding + AppCompatActivity（Compose 之外唯一的页面），
    // appcompat 只为它保留。material 还被 WcmApp 的 DynamicColors 用到。
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.material)
    // 下面三个不是"源码用到"，而是**版本钉**：material 与 appcompat 的 POM 里
    // 声明的是很老的 recyclerview / viewpager2 / fragment。删掉这三行，它们仍会
    // 以传递依赖进 APK，只是版本退回老版 —— 所以这里显式声明并抬到与其余
    // AndroidX 对齐的版本。**不要因为"搜不到引用"就删掉它们**。
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    // collectAsStateWithLifecycle：页面进入后台（切登录 WebView / 按 Home）后停止收集，
    // 否则 AppScope 里的签到进度、首页每秒计时器会在后台继续驱动重组。
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    // @Preview 注解（只含注解，不打进 release）；调试时由 debugImplementation 的 tooling 渲染
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.hilt.navigation.compose)
    ksp(libs.androidx.hilt.compiler)
    testImplementation(libs.junit)
    // 编排服务测试需要两样单测拿不到的东西：一个 Context 实例（android.jar 里全是
    // Stub!）、以及把 `WeiboXxx` 这类 object 换成假响应。mockk 两件都做得到
    // （final class / object 均可 mock），且不需要 Robolectric 那套 Android 运行时。
    testImplementation(libs.mockk)
    // 本地单测跑在 JVM，android.jar 里的 org.json 是抛 Stub! 的桩，换真实实现
    testImplementation(libs.org.json)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.uiautomator)
}

// ---- 覆盖率（JaCoCo）----
// Kover 0.8.x 的 JVM agent 在 Windows 中文路径下会把 `-javaagent` 里的 settings 路径
// 变成 `E://???//...`，导致 `testDebugUnitTest` 起不来；JaCoCo 的 agent 直接给
// destfile，不受该问题影响。
jacoco {
    toolVersion = "0.8.12"
}

tasks.withType<Test>().configureEach {
    configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

/**
 * 单测覆盖率报告（含 :core / :data / :domain）。
 *
 * 存在的意义不是追百分比，而是回答一个具体问题：**domain 的编排服务有没有被任何
 * 测试碰过**。此前这个答案不可测（没有 kover / jacoco），于是「7 个编排服务零测试」
 * 这件事在连续三个版本里都没人看见。
 *
 *   ./gradlew :app:jacocoTestReport      # 报告在 app/build/reports/jacoco/
 *
 * 为什么不用 Kover：Kover 0.8.x 的 JVM agent 会把 `-javaagent` 里的 settings 路径
 * 按平台编码写进参数，本机仓库路径含中文（`E:/<中文目录>/...`）时变成 `E://???//...`，
 * `testDebugUnitTest` 直接起不来。JaCoCo 的 agent 只传 destfile，不受影响。
 */
val jacocoTestReport by tasks.registering(JacocoReport::class) {
    group = "verification"
    description = "JVM 单测覆盖率（聚合 :core/:data/:domain/:app）"
    dependsOn("testDebugUnitTest")

    reports {
        xml.required.set(true)
        html.required.set(true)
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/html"))
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/jacocoTestReport.xml"))
    }

    val excludes = listOf(
        // 生成代码：不是被测对象
        "**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
        "**/databinding/**", "**/dagger/**",
        "**/*_HiltComponents*.*", "**/Hilt_*.*", "**/hilt_aggregated_deps/**",
        "**/*_Factory*.*", "**/*_MembersInjector*.*", "**/*_GeneratedInjector*.*",
        "**/*_HiltModules*.*",
    )
    val classRoots = files(
        layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
        project(":core").layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
        project(":data").layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
        project(":domain").layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
    )
    classDirectories.setFrom(classRoots.map { root -> fileTree(root) { exclude(excludes) } })
    sourceDirectories.setFrom(
        files(
            "src/main/java",
            project(":core").file("src/main/java"),
            project(":data").file("src/main/java"),
            project(":domain").file("src/main/java"),
        ),
    )
    executionData.setFrom(layout.buildDirectory.file("jacoco/testDebugUnitTest.exec"))
}

// ---- 覆盖率底线门禁（:domain + 关键类）----
// 1) :domain 行覆盖率不得低于 40%（2026-12-31 实测 40.4%，目标 60%，随 Crawler/Saver 补测逐步抬高）。
// 2) 关键纯逻辑/存储类（配置备份、签到历史、面板地址/签名、重登策略等）聚合行覆盖率不得低于 90%：
//    它们承载「凭据策略 / 数据落盘 / 防重放」。0.18.0 的配置备份缺陷（cfg_v1 读错 prefs 文件）
//    就是只测纯编解码、没测 Store 归属才漏检的，所以 Store 类也必须进这道门禁。
// 本地：./gradlew :app:coverageGate（会复用已生成的 jacocoTestReport.xml）
val coverageGate by tasks.registering {
    group = "verification"
    description = ":domain 行覆盖率 ≥ 40%，关键类聚合行覆盖率 ≥ 90%"
    dependsOn(jacocoTestReport)
    doLast {
        val xml = layout.buildDirectory.file("reports/jacoco/jacocoTestReport.xml").get().asFile
        if (!xml.exists()) throw GradleException("缺少覆盖率报告：$xml")
        // JaCoCo 的 XML 带 DOCTYPE（report.dtd）：关掉外部 DTD 加载，离线也能解析
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val doc = factory.newDocumentBuilder().parse(xml)
        val domainClasses = setOf(
            "CheckinService", "AccountMaintenanceService", "AutoRelogin", "CrawlEngine",
            "CrawlPlanner", "CrawlProgress", "CrawlSaver", "CrawlService",
            "EngageRunExecution", "EngageService", "PostAssets", "TimelineCrawler", "AlbumCrawler",
        )
        val keyClasses = setOf(
            "ConfigBackup", "ConfigBackupStore", "CheckinHistory", "CheckinHistoryStore",
            "CheckinOutcomes", "PanelUrl", "PanelSignature", "LoginCookiePolicy",
            "ReloginPolicy", "EngageCodec", "EngagePlanner", "EngageGuard",
            "CrawlCursor", "AssetName", "GifEncoder",
        )
        var domainCovered = 0L
        var domainTotal = 0L
        var keyCovered = 0L
        var keyTotal = 0L
        val classes = doc.getElementsByTagName("class")
        for (i in 0 until classes.length) {
            val el = classes.item(i) as org.w3c.dom.Element
            val base = el.getAttribute("name").substringAfterLast('/').substringBefore('$')
            val bucket = when {
                base in domainClasses -> 0
                base in keyClasses -> 1
                else -> continue
            }
            val counters = el.getElementsByTagName("counter")
            for (j in 0 until counters.length) {
                val c = counters.item(j) as org.w3c.dom.Element
                if (c.getAttribute("type") == "LINE") {
                    val covered = c.getAttribute("covered").toLong()
                    val total = covered + c.getAttribute("missed").toLong()
                    if (bucket == 0) {
                        domainCovered += covered
                        domainTotal += total
                    } else {
                        keyCovered += covered
                        keyTotal += total
                    }
                }
            }
        }
        val domainPct = if (domainTotal == 0L) 0.0 else domainCovered * 100.0 / domainTotal
        val keyPct = if (keyTotal == 0L) 0.0 else keyCovered * 100.0 / keyTotal
        println("domain line coverage: $domainCovered/$domainTotal = ${"%.1f".format(domainPct)}% (gate >= 40.0%)")
        println("key classes line coverage: $keyCovered/$keyTotal = ${"%.1f".format(keyPct)}% (gate >= 90.0%)")
        if (domainPct < 40.0) {
            throw GradleException(":domain 行覆盖率 ${"%.1f".format(domainPct)}% 低于底线 40.0%：请给改动补测试")
        }
        if (keyPct < 90.0) {
            throw GradleException("关键类聚合行覆盖率 ${"%.1f".format(keyPct)}% 低于底线 90.0%：请给改动补测试")
        }
    }
}
