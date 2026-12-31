# 架构说明

> 适用版本：`0.18.0`（versionCode 50）
> 规模数字由 `docs/testing.md` 的覆盖率报告与 `find` 统计得出，改代码后请一并更新。
> 本文描述**当前真实结构**。迁移过程中的取舍与历史包袱不在这里叙述，见
> [`docs/review/refactor-audit-2026-11-15.md`](review/refactor-audit-2026-11-15.md)；
> 构建结果、运行时验证与待执行的端到端清单见 [`docs/verification.md`](verification.md)；
> 测试分布、覆盖率的现状与补测优先级见 [`docs/testing.md`](testing.md)。

## 1. 模块划分

五个 Gradle 模块，包名全部是 `com.wcm.checkin`（`:baselineprofile` 是 Macrobenchmark 采集用的 test 模块，不进 APK）。

| 模块 | 规模 | 职责一句话 |
| --- | --- | --- |
| `:core` | 51 文件 / 9,866 行 | 共享内核：模型、端口接口、纯算法、微博客户端、文件与媒体原语 |
| `:data` | 13 文件 / 2,533 行 | 需要 `Context` 的本地状态：账号表、抓取设置、超话缓存、凭证库、端口适配器 |
| `:domain` | 13 文件 / 4,375 行 | 服务编排：签到、保活、抓取、自动重登。只认端口，不认实现 |
| `:app` | 71 文件 / 16,605 行 | Compose UI、Navigation 壳、WorkManager、Hilt 组合根 |
| `:baselineprofile` | 1 文件 | `com.android.test` 模块：启动 / 切 Tab 的 Baseline Profile 采集，不进 APK |

```
:app
 ├── :domain ──▶ :core
 ├── :data   ──▶ :core
 └── :core
```

### 1.1 依赖规则（CI 有门禁）

| 规则 | 检查方式 |
| --- | --- |
| `:domain` 不得依赖 `:data` | `grep 'project(":data")' domain/build.gradle.kts` 必须零命中 |
| `:core` 不依赖任何上层模块 | `core/build.gradle.kts` 只允许 AndroidX 基础库 |
| `:domain` 不引用 Android UI | 无 `androidx.compose.*` / `android.app.Activity` |
| `:data` 不引用 UI 与 `:domain` | `data/build.gradle.kts` 无 `project(":app")` / `project(":domain")` |

依赖倒置的落法：**端口接口在 `:core`**（`Ports.kt`），实现在 `:data` 的 `PortAdapters.kt`，
由 `:app` 的 `DomainModule` 装配。`:domain` 只 import 接口。

> 包名仍是同一个 `com.wcm.checkin`，这是迁移期刻意的选择——零 import 改动。
> 因此**模块边界靠 Gradle 强制，不靠 package 强制**，读代码时不要以为同名包就是同模块。
> 拆包是一次独立的机械迁移，收益是工具能自动告警越界，成本是全仓 import 重排。

## 2. 各模块放什么、不放什么

### `:core` — 共享内核

| 类别 | 内容 |
| --- | --- |
| 模型 | `Account`、`CrawlTarget`、`CrawlIndex` 记录、`AccountStatusHead` |
| 端口 | `AccountPort`（账号表读写）／`CrawlSettingsPort`／`TopicCachePort`／`PanelPort`／`CredentialPort`／`ProbePort`（探活，签到链路专用） |
| 纯算法 | `AssetName`、`Hashing`、`CrawlCursor`、`ReloginPolicy`、`CookieLife`、`PanelUrl`、`LoginCookiePolicy`（网页登录的 Cookie 候选 / 轮询 / 补同步判定）、`SetCookieExpiry`（Set-Cookie 到期解析）、`CstTime`（界面时间统一按北京时间展示）、`CheckinHistory`（签到历史编解码 + 连续天数 / 30 天窗口统计）、`PanelSignature`（面板同步 HMAC-SHA256 签名）、`ConfigBackup`（配置备份白名单编解码） |
| 微博客户端 | `WeiboHttp`（出站基座 + 域名白名单）、`WeiboAuthApi`、`WeiboTopicApi`、`WeiboPostApi`、`WeiboImageUrl`、`WeiboThrottle`、`WebAjax`、`GuestSession`、`WeiboPasswordLogin`、`WeiboAlcLogin` |
| 超话互动任务 | `EngageModels`（模型）、`EngageTextPool`（文案与正文组装）、`EngagePlanner`（规划）、`EngageGuard`（熔断）、`EngageSchedule`（日期与排期）、`EngageCodec`（序列化）、`EngagePorts`（两个窄端口）、`WeiboWriteApi`（四动作+删除）、`WeiboFeedApi`（帖子流） |
| 文件与媒体 | `CrawlIndex`、`SafTreeStore`、`GalleryFiles`、`Takeover`、`RemoteBytes`、`GifEncoder`、`LivePhotoConverter` |
| 本地加密 | `SecretBox`（Keystore AES-GCM 字段级加密：账号 cookie / ALC / 游客 cookie 共用） |
| 进程级资源 | `AppScope`（应用级协程作用域） |

不放：需要 `Context` 持久化的状态、任何 Android UI 依赖。

### `:data` — 本地状态实现

`AccountStore`、`CrawlSettings`、`PanelSettings`、`TopicStore`、`CrawlMarks`、`SafAccess`、
`StorePrefs`、`SecretHealth`（「本机加密不可用」的持久化标记；`SecretBox` 已下沉到 `:core`，游客 cookie 与账号 cookie 共用）、
`CredentialVault`（Keystore 凭证库）、
`PortAdapters.kt`（5 个端口 32 个方法的转发）、`EngageStore`（互动任务：独立 prefs `wcm_engage`）、
`AutomationSettings`（定时签到开关 / 最近完成日 / 通知去重日）、`CheckinHistoryStore`（`checkin_history.ndjson` 读写与压缩）、`ConfigBackupStore`（配置备份读写）。

不放：View、网络客户端与纯算法（已在 `:core`）。

### `:domain` — 服务编排

| 服务 | 职责 |
| --- | --- |
| `CheckinService` | 账号循环 → 探活（`ProbePort`）→ 列超话 → 逐条签到（3–8s 随机间隔）→ 写小结 |
| `AccountMaintenanceService` | 探活落库、补昵称、面板同步。首页「Cookie 同步」与 `CheckInWorker` 共用这一份 |
| `AutoRelogin` | 账密 / ALC 重签、退避与硬停策略 |
| `CrawlService` | 抓取**单闸门**：全应用同一时刻只允许一个抓取任务 |
| `CrawlEngine` | 单轮抓取的总装；按 `CrawlPlanner` 的规划派发 |
| `CrawlPlanner` / `CrawlProgress` | 规划（增量 / 全量 / 重试）与进度归约，纯函数 |
| `AlbumCrawler` / `TimelineCrawler` | 两条枚举链路的实现 |
| `CrawlSaver` / `PostAssets` | 落盘、三层去重、索引写入 |
| `EngageService` | 互动任务编排：配置 → 登录 → 关注校验 → 计划 → 文案/目标 → 逐条执行（预占/熔断）→ 收尾 |

不放：Android UI、资源 `R.*`、任何对 `:data` 的 import。

### `:app` — UI 与装配

`WcmApp`（`@HiltAndroidApp`）、`MainActivity`（ComponentActivity + NavHost 壳）、
`LoginWebViewActivity`（唯一保留 ViewBinding 的页面）、`Theme.kt`（`WcmTheme`）、
五个 Tab 的 Screen/ViewModel、浏览/选图/预览/签到统计 route、`CheckInWorker`、`EngageWorker`、`DailyCheckinWorker`（+ `DailyCheckinScheduler`）、`DomainModule`。

0.18.0 新增（均在 `:app`，不改变模块依赖方向）：

| 文件 | 职责 |
| --- | --- |
| `WcmNotify.kt` | 三个通知渠道（签到结果 / 登录态 / 互动任务）+ 登录态每日去重提醒 |
| `DailyCheckinWorker.kt` | `DailyCheckinScheduler`（排期同步）+ `DailyCheckinPlan`（纯函数：下一次 08:00 的延迟）+ 定时签到 Worker（默认关闭，预算 8 分钟） |
| `CheckinOutcomes.kt` | `:domain` 的 `CheckinService.AccountOutcome` → `:core` 的 `CheckinHistory.Entry` 映射 |
| `CheckinStatsScreen.kt` / `CheckinStatsViewModel.kt` | 签到统计二级页（连续天数、近 30 天格子） |
| `Diagnostics.kt` | 脱敏诊断包（版本 / 设备 / 账号状态 / 自动化 / 近 15 条历史） |
| `Previews.kt` | 设置页 / 签到统计的 `@Preview` 示例状态 |

命名约定：`*Tab.kt` 是 route 入口，`*Screen.kt` 纯渲染，`*Ui.kt` 是 UI 状态模型
（不含 Compose），`*ViewModel.kt` 持状态与编排。四类之外只有 `Theme.kt`（主题）、
`DomainModule.kt`（装配）与零散工具。

### 2.1 主题与设计令牌

**色值的唯一来源是 `res/values/colors.xml`（浅色）与 `res/values-night/colors.xml`（深色）**，
两处都只存令牌名，不带语义判断。往下有两条消费路径，必须同时照顾：

| 消费者 | 映射处 | 说明 |
| --- | --- | --- |
| 残留 XML 页面（登录 WebView） | `res/values/themes.xml` 的 `Theme.Wcm` | 把令牌映射到 Material 3 的 XML 属性 |
| 全部 Compose 页面 | `:app` 的 `Theme.kt` 的 `WcmTheme` | 把令牌映射到 M3 色彩角色 |

改色值只改 `colors.xml`，两边自动一起变；**新增一个角色则两处都要补**。
`WcmTheme` 自 v3.0 起把 `error` 系列映射到 `danger*` 令牌，M3 组件与业务代码同源；
原因见 `Theme.kt` 的类注释。

## 3. 运行时结构

### 3.1 导航

`MainActivity` 用 Navigation Compose + `NavigationBar`，14 条 route 注册（15 个 route 常量，
`engage_texts/{kind}` 与 `engage_task/{action}` 带路径参数）：

```
home ─┐
topic ─┤
gallery ┼─ 五个 Tab（saveState/restoreState，切回保留滚动与筛选）
settings ┤
engage ─┘
        └─ galleryBrowse / browsing / postPick / imagePreview / remotePreview /
           engage_texts/{kind} / engage_task/{action} / engage_posts /
           checkin_stats（入栈子页）
```

五个 Tab 的 ViewModel 挂在 **Activity 作用域**，切 Tab 不丢状态；子页各用自己的
ViewModel。只有一个 Activity，只有登录页例外。

### 3.2 状态与并发

| 主题 | 约定 |
| --- | --- |
| 长任务 | 挂 `:core` 的 `AppScope`（`SupervisorJob + Dispatchers.IO`），不随页面销毁。ViewModel 只观察，不拥有任务 |
| 跨组件状态 | `StateFlow`（不可变快照，整体替换）/ `SharedFlow`（一次性事件）。不写回 `MutableState` 字段 |
| 首页整屏状态 | `HomeViewModel.uiState: StateFlow<HomeUiState>`：9 条内部流 `combine` 成一个快照（`stateIn(WhileSubscribed(5s))`），首页只订阅这一条；内部流仍保留给既有调用点 |
| 超话快照 | `HomeViewModel.topicStates: StateFlow<Map<String, TopicState>>`，IO 写、主线程读，避免遍历时并发扩容 |
| 抓取闸门 | `CrawlService` 单实例 + companion 里的 `GATE` / `STOP`，即使误配两个实例也不会出现两个闸门 |
| 账号表并发 | `AccountStore` 的读改写在 `LOCK` 内；抓取设置由 `CrawlSettings.LOCK` 保护 |
| 可测性 | 纯函数（`CrawlPlanner` / `CrawlCursor` / `CrawlProgress.reduce` / `AssetName` / `ReloginPolicy` / `CookieLife`）保持 JVM 可测，是 703 个 JVM 单测的主体；编排服务（`CheckinService` / `AutoRelogin` / `EngageService` 全链路）已补上特征测试，可测性靠**不带 Context 的窄端口**（见 [`testing.md`](testing.md)）；0.18.0 起 `:domain` 行覆盖率有 38% 底线门禁（`:app:coverageGate`） |

### 3.3 依赖注入

`WcmApp` 标注 `@HiltAndroidApp` 并实现 `Configuration.Provider`；
manifest 关闭 WorkManager 默认初始化，避免自定义 `HiltWorkerFactory` 被覆盖。

| 注入点 | 注解 |
| --- | --- |
| Application | `@HiltAndroidApp` |
| `CheckInWorker` / `EngageWorker` | `@HiltWorker` + `@AssistedInject` |
| 10 个 ViewModel | `@HiltViewModel` |
| 服务与端口 | `DomainModule` 的 20 条 `@Provides`，全部 `@Singleton` |

`:domain` **刻意不引入 Hilt**：它只有构造函数注入，装配集中在 `:app` 的 `DomainModule`。
好处是 `:domain` 不依赖 DI 框架，将来抽 `:feature` 或换框架不用动业务代码。

`CrawlSaver` 的纯函数（`slotsForPics`、`preDownloadDecision`、`isContentDuplicate` 等）
留在 `companion object`，单测调用点零改动。

版本：Hilt `2.57.2`、KSP `2.2.21-2.0.5`，与 Kotlin `2.2.21` 对齐（版本统一在
`gradle/libs.versions.toml` 维护，Compose 使用独立编译器插件，strong skipping 默认开启）。

## 4. 不变量：改动时必须保留

违反任意一条都会造成线上数据损坏或行为回归，**没有例外**。

1. **抓取单闸门**：任何新增入口（定时、通知、快捷方式、后台）都必须经 `CrawlService`。
   绕过它会同时出现两条抓取任务写同一个 SAF 目录。
2. **三层去重与索引终态语义**：不要绕过 `CrawlSaver` 直接写文件或索引。
   索引的终态记录是「这帖抓完了」的唯一判据。
3. **数据兼容**：SharedPreferences 文件仍叫 `wcm`，索引仍是
   `filesDir/crawl/index/<treeTag>.ndjson`，抓取模式常量仍是 `album` / `timeline`，
   keystore 与签名不变。改任何一个都会让老用户升级后丢账号或重抓。
4. **安全口径**：出站 URL 只允许 https + 微博域名白名单；面板地址公网必须 https。
   登录 WebView 的白名单与出站白名单是两套，不要把 `isLoginHost` 用到出站请求上。
5. **凭据不落地明文**：cookie、账号密码、ALC 一律经 `SecretBox` / `CredentialVault`
   用 Keystore 加密；日志与错误信息不得包含凭据本身。
6. **签到与面板同步解耦**：签到成功不因面板 5xx 被判失败。两件事的失败语义分开。
7. **不调用 `sso/updatetgt.php`**：那条旧「更新链」会让原凭证在 5 秒内作废，
   是「续期变自杀」，见 `WeiboAlcLogin` 类注释。
8. **挂起函数里的 `catch` 必须先重抛 `CancellationException`**：

   ```kotlin
   } catch (e: CancellationException) {
       throw e
   } catch (e: Exception) { … }
   ```

   吞掉它会把「用户点了停止 / 超时」记成一次业务失败。0.15.0 之前
   `CheckinService` 的三处 catch 就少了这段（其余 4 个模块都有），一旦接上
   「停止签到」按钮，剩余超话会在一瞬间全被记成失败并落一条假小结。
   回归用例：`CheckinServiceTest.cancellationDuringPause_propagatesAndWritesNoSummary`。

## 5. 加新功能时往哪放

| 你要加的东西 | 放哪 | 注意 |
| --- | --- | --- |
| 新的微博接口 | `:core` 的 `WeiboTopicApi` / `WeiboPostApi` 等 | 出站走 `WeiboHttp`，不要自己 new OkHttpClient |
| 新的纯计算逻辑 | `:core`，写成顶层纯函数 | 配套 JVM 单测，别塞进 ViewModel |
| 新的持久化字段 | `:data` 的 `StorePrefs` 键集 + `:core` 的模型 | 必须给默认值，老数据要能读 |
| 新的业务编排 | `:domain` 的新服务 | 依赖只允许是 `:core` 的端口 |
| 新服务要读的本地状态 | 先在 `:core` 的 `Ports.kt` 加接口，再在 `:data` 的 `PortAdapters.kt` 实现 | 端口**不声明默认值**，默认值留实现类；带 `Context` 的端口无法在 JVM 单测里假造，编排服务要可测就得像 `ProbePort` 那样另开窄口 |
| 新页面 | `:app` 的 Screen + ViewModel + 一条 route | 长任务仍挂 `AppScope` |
| 新的一次性后台任务 | `:app` 的 `@HiltWorker` + `DomainModule` | Worker 类名要进 `proguard-rules.pro` 的 keep 列表 |
| 新颜色 / 新尺寸令牌 | `res/values/colors.xml` + `res/values-night/colors.xml` | 同时补 `values/themes.xml`（XML 页面）与 `Theme.kt`（Compose）；漏一处会出现「Compose 页新色、登录页旧色」 |

## 6. 构建入口

本机 JDK 需显式指定（机器上没有全局 `java`）：

```bash
JAVA_HOME=$JDK17_HOME ./gradlew --offline \
  :app:testDebugUnitTest :app:assembleDebug

# release（R8 + 资源收缩 + 固定签名）
JAVA_HOME=$JDK17_HOME ./gradlew --offline :app:assembleRelease

# 真机/模拟器冒烟（需连接设备）
JAVA_HOME=$JDK17_HOME ./gradlew :app:connectedDebugAndroidTest
```

环境版本、CI 流水线与产物指标见 README 的「环境要求」「构建」「发版」三节；
最近一次全量门禁结果与待执行的真机清单见 [`docs/verification.md`](verification.md)。
