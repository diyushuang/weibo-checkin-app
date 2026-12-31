# 微博签到助手 · Android 客户端

「微博超话签到管理面板」的手机端（Kotlin / Jetpack Compose，包名 `com.wcm.checkin`）。
把登录态的「根」放到手机上：在微博官方页面登录一次，之后在真机 + 家宽/移动网络直接签到，
最新 Cookie 可同步回面板。登录态与账号密码、ALC 票据一律用 Android Keystore 加密落盘。
当前版本 `0.18.0`（versionCode 50），变更记录见 [`CHANGELOG.md`](CHANGELOG.md)。

> **使用风险**：本应用通过微博网页端 / 非公开接口完成签到与超话互动（自动发帖 / 评论 /
> 转发 / 点赞），可选保存账号密码用于自动重登 —— 可能违反微博用户协议，存在限流、禁言、
> 封号风险；相关功能默认关闭、首次开启需勾选风险声明，请自行评估。本工程只通过
> GitHub Releases 分发 APK；上架前需完成平台合规评估（见
> [`docs/review/production-readiness-review-2026-12-31.md`](docs/review/production-readiness-review-2026-12-31.md) F-19）。

## 功能

| 模块 | 说明 |
| --- | --- |
| 签到（v0.18.0） | 打开 App 即逐账号自动签到（未签超话随机间隔 3–8 秒）；每日定时签到（默认关闭，08:00、单轮 8 分钟预算）；漏签一键补签；签到统计（连续天数 / 近 30 天日历）；本地通知三渠道（签到结果 / 登录态 / 互动任务，Android 13+ 需通知权限）；配置导出导入（不含凭据）与脱敏诊断包 |
| 超话面板 | 账号切换、关注 / 今日已签 / 待签概览、等级徽章、按待签/已签/Lv7+ 筛选排序、点开懒加载详情（缓存 30 分钟）、行菜单单条签到 |
| 超话互动任务（默认关闭） | 对指定超话设评论 / 转发 / 点赞 / 发帖的每日次数；发帖 / 评论 / 转发三套独立文案库（顺序 / 随机、分类筛选、逐条编辑、停用恢复、互导）+ 内置预设 396 条；节奏五档（低于安全线提示限流）；四个动作各一个子页面（配置 / 运行状态 / 间隔 / 日志）；发帖前展示下一条正文，发过的进发帖记录；超时/断网会锁死当日发帖待人工确认；单轮预算默认 12 分钟（可配 1–20，后台压到 9） |
| 图片抓图 | 时间线 / 相册（游客优先）两条链路共用闸门与索引；浏览博主 → 选图 → 批量勾选抓取；单博主增量 / 全量；Live Photo 端内转 GIF（自研 GIF89a 编码器，失败回退存 mov）；按日期命名平铺、游标断点续跑、三层去重；图库浏览（筛选 / 排序 / 分组 / 多选批处理 / 全屏缩放） |
| 账号与登录态 | 多账号列表（今日已签 N/M）；网页登录取 Cookie（短信 / 账密都在微博官方页完成）；每 6 小时 WorkManager 后台保活换发 Cookie；失效 / 临期（≤2 天）自动重登（账密走 SSO 或 ALC 票据重签，24h 内最多 3 次、指数退避）；有效期卡按真实登录时刻与微博换发凭据起算 |
| 面板同步 | 推送 Cookie 到面板 `POST /api/mobile/sync`（HMAC-SHA256 防重放签名，老面板忽略）；**签到与同步失败语义分开**，签到不因面板 5xx 被判失败 |

互动已知边界：点赞不计超话经验、超话评论每日仅前 4 条计分、转发仅前 2 条 —— 界面提示但不阻止。

## 界面

Material 3，底部导航：首页 / 超话 / 图片 / 设置 / 任务。颜色 / 字体 / 间距 / 圆角全部
令牌化（冷灰底 + 白卡 + 玫红，不跟随系统取色），四档宽度各自覆写，
统一顶栏与「结论 + 说明 + 动作」空态；规范见
[`docs/design/ui-system-v3.0.md`](docs/design/ui-system-v3.0.md)。

| 首页 | 超话 |
| --- | --- |
| ![首页（空状态）](docs/images/home.png) | ![超话（空状态）](docs/images/topics.png) |

## 自动重登：账密或 ALC（默认开启，风险自担）

微博没有「续期」接口：登录态只能靠**账密重走 SSO** 或 **`ALC` 票据重签**换回一套全新凭据。

- 设置页总开关 + 单账号「账号密码 / 自动重登」；「保存了凭证 + 该账号开启 + 总开关打开」三者同时满足才触发。
- 只在 Cookie 被判失效或临期（剩余 ≤2 天）时尝试；成功后整份替换 Cookie 并记录真实登录时间。
- 凭证用 Keystore AES-256-GCM 加密存 `wcm_credentials`；日志与错误信息只出现固定文案 + `retcode`，不含凭据。
- 失败分类处理：密码错误 / 验证码 / 二次验证 / 凭证读不出 → 立即暂停提示人工处理，不硬试。
- ⚠️ **永不调用 `sso/updatetgt.php`**：那条旧「更新链」会让原凭证在 5 秒内作废（「续期变自杀」）。

机制细节与实测结论见 [`docs/design/long-term-login.md`](docs/design/long-term-login.md)。

## 抓取机制

| 模式 | 枚举方式 | 身份 | 适用 |
| --- | --- | --- | --- |
| 相册（`AlbumCrawler`，默认） | `getImageWall` 相册墙 | 游客优先（两步握手签发，失效自动刷新） | 只枚举有图微博，不占账号频次；拿不到游客身份整轮回退时间线 |
| 时间线（`TimelineCrawler`） | `107603<uid>` 分页列表 | 必须账号 | 兜底；能拿到帖级 `live_photo` |

- **进度**：游标（覆盖区间 + 时间锚点 + 页码提示）按「相册目录 + uid」双键隔离，断点续跑；
  全量扫描另有独立页码断点（`scanPage`），连续下行专补历史空洞；每个目标的起始日期是硬下界。
- **去重三层**：L1 文件名比对 → L2 业务身份（post / pic 已终态跳过）→ L3 内容 SHA-256。
- **预算**：单轮有页数 / 详情数 / 文件数 / 时间上限，跑不完下轮接着来；任何入口（定时、通知、
  手动）都必须经 `CrawlService` 单闸门，同一时刻只允许一个抓取任务。
- 索引是追加式 NDJSON（`filesDir/crawl/index/<treeTag>.ndjson`，超 1MB 自动 compact）。
  设计细节见 [`docs/design/full-scan-crawl.md`](docs/design/full-scan-crawl.md) 与
  [`docs/design/interactive-crawl-design.md`](docs/design/interactive-crawl-design.md)。

## 安全策略

| 面 | 策略 |
| --- | --- |
| 出站请求 | 只允许 https + 微博域白名单（`weibo.cn` / `weibo.com` / `weibocdn.com` / `sinaimg.cn`）；重定向不自动跟随，每一跳重新过白名单（`WeiboHttp.execute`），跨 origin 移除 Cookie / X-XSRF-TOKEN / Authorization |
| 面板地址 | 公网必须 https；仅私有网段（10/8、172.16/12、192.168/16、127/8、169.254/16、`.local`、`.lan`）允许 http，且 http 地址在设置页显示明文同步风险提示 |
| WebView | 只放行「https + 微博域 + 新浪护照域」导航与子资源，其余 403；关闭 `file://`/`content://` 与混合内容；会话入库后立即清空 WebView Cookie；登录页 `FLAG_SECURE` 禁止截屏 |
| 本地凭据 | cookie / 账号密码 / ALC / 游客 cookie / 面板令牌全部 Keystore AES-256-GCM 封存（别名分开）；升级首启一次性改写存量明文，校验不过回滚；加密降级会持久化标记并在首页提示，密钥恢复后启动自动重封 |
| 备份 | `allowBackup=false` + `dataExtractionRules` 全量排除，Cookie 不会被云备份带走 |

**权限**：`INTERNET`、`ACCESS_LOCAL_NETWORK`（Android 17 起连局域网面板需要）、
`POST_NOTIFICATIONS`（Android 13+，未授予时通知静默跳过）。WorkManager 经 manifest 合并额外
注入 `WAKE_LOCK` / `ACCESS_NETWORK_STATE` / `RECEIVE_BOOT_COMPLETED` / `FOREGROUND_SERVICE`。
不申请存储、定位、通讯录等任何其它权限。

## 环境要求

| 项 | 版本 |
| --- | --- |
| JDK | 17 |
| AGP / Kotlin | 8.13.2 / 2.2.21（K2 + Compose 编译器插件） |
| Gradle | 8.13（见 `gradle/wrapper/gradle-wrapper.properties`） |
| Hilt / KSP | 2.57.2 / 2.2.21-2.0.5 |
| Compose / lifecycle / navigation | BOM 2025.12.01（Compose 1.10 / Material3 1.4）/ 2.10.0 / 2.9.8 |
| compileSdk / targetSdk | 36 |
| minSdk | 23（Android 6.0；`java.time` 靠 core library desugaring） |

## 构建

```bash
# Debug APK → app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleDebug

# 单元测试（733 用例；纯函数 + 编排服务特征测试）
./gradlew testDebugUnitTest

# 静态检查（lint NewApi 硬错误；detekt 三条结构化规则 + baseline）
./gradlew lintDebug detekt

# 覆盖率门禁（:domain 行覆盖 ≥ 40%，关键类聚合 ≥ 90%）
./gradlew :app:coverageGate

# 与发版 CI 同口径的签名 release APK
./gradlew testDebugUnitTest assembleRelease

# 重新采集启动 Baseline Profile（需 API 28+ 设备/模拟器，产物已提交在 app/src/release）
./gradlew :app:generateReleaseBaselineProfile
```

Windows 用 `gradlew.bat`，或直接用 Android Studio 打开本目录。命令行构建需要 Android SDK：
设 `ANDROID_HOME`，或在根目录 `local.properties`（已 gitignore）写
`sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk`。

## 发版：推 tag 自动出 APK

推一个 `v*` tag，`.github/workflows/release-apk.yml` 会：校验版本号 → 跑单测 → 构建签名
release APK → 发布 GitHub Release（附件 `wcm-checkin-<版本>-release.apk`）。

```bash
# 三处同步版本号：versionName/versionCode、CHANGELOG.md 的 ## [x.y.z] 小节、README 标注
git commit -am "chore(release): x.y.z" && git push
git tag vX.Y.Z && git push origin vX.Y.Z
```

硬校验（不满足直接失败）：tag 必须与 `versionName` 一致；`CHANGELOG.md` 必须有对应小节
（发布说明取自该小节）；Secret `WCM_KEYSTORE_B64` / `WCM_KEYSTORE_PASSWORD` 必须已配置。
同一 tag 重跑会覆盖同名附件，不会堆出第二个包。不打 tag 空跑验证可在 Actions 手动
Run workflow（默认只出产物不发 Release，勾选 `publish` 才发）。

## APK 签名（覆盖安装升级的前提）

1. 固定 keystore 在 `app/keystore/wcm-release.p12`（gitignore，**请备份到仓库之外**——
   丢失后无法再覆盖升级）；口令本地存 `local.properties` 的 `wcm.keystore.password`，
   CI 存 Secret `WCM_KEYSTORE_PASSWORD`。
2. CI Secrets：`WCM_KEYSTORE_B64`（keystore 的 base64）+ `WCM_KEYSTORE_PASSWORD`。
   未配置时日常构建退回一次性 debug 密钥并告警，**发版流水线直接失败**。
3. 口令来源优先级：环境变量 `WCM_KEYSTORE_PASSWORD` > `local.properties`。
   keystore 存在但两处口令都未配置时构建直接报错（避免静默错签）。
4. 首次启用前旧版需卸载一次再装（签名不同无法覆盖，卸载会清掉本地账号）。

## 工程结构

五个 Gradle 模块，Kotlin 包名全部 `com.wcm.checkin`（Android `namespace` 带模块后缀，只影响 `R` 类）。
**模块边界由 Gradle 依赖强制**，CI 有依赖门禁：

```
:app ──▶ :domain ──▶ :core
  └────▶ :data   ──▶ :core
```

| 模块 | 放什么 |
| --- | --- |
| `:core` | 模型、6 个端口接口（`Ports.kt`）、纯算法、微博客户端（`Weibo*Api` / `WeiboHttp` / `GuestSession`）、文件与媒体原语、字段级加密 `SecretBox`、`AppScope` |
| `:data` | 需要 `Context` 的本地状态：`AccountStore`、`CrawlSettings`、`EngageStore`、`PanelSettings`、`CredentialVault`、`CheckinHistoryStore` 等 + 5 个端口适配器 |
| `:domain` | 服务编排：`CheckinService`、`EngageService`、`CrawlService`（单闸门）、`AutoRelogin` 等，只认端口不认实现（探活端口 `ProbePort` 也在这层实现） |
| `:app` | Compose UI、Navigation 壳、`CheckInWorker` / `EngageWorker` / `DailyCheckinWorker`、Hilt 组合根 `DomainModule`（19 条 `@Provides`） |
| `:baselineprofile` | Macrobenchmark 采集模块，不进 APK |

命名约定：`*Tab.kt` route 入口、`*Screen.kt` 纯渲染、`*Ui.kt` 状态模型、`*ViewModel.kt` 编排与状态。

## 文档索引

| 文档 | 内容 |
| --- | --- |
| [`docs/architecture.md`](docs/architecture.md) | **当前结构**：模块划分、依赖规则、状态与并发、DI、不变量、加新功能往哪放 |
| [`docs/testing.md`](docs/testing.md) | **测试策略与覆盖率**：用例分布、两道覆盖率门禁口径、补测优先级 |
| [`docs/verification.md`](docs/verification.md) | **验证记录**：基线指标、门禁结果、运行时验证、待执行的真机清单 |
| [`docs/design/engage-task.md`](docs/design/engage-task.md) | 超话互动任务设计：模块落点、七阶段编排、文案库与节奏 |
| [`docs/design/long-term-login.md`](docs/design/long-term-login.md) | 长期登录机制：会话模型、失效判据、自动重登设计 |
| [`docs/design/ui-system-v3.0.md`](docs/design/ui-system-v3.0.md) | UI 规范（v2.0 配色仍有效，见 [`ui-system-v2.0.md`](docs/design/ui-system-v2.0.md)） |
| [`docs/design/topic-fields.md`](docs/design/topic-fields.md) | 超话字段清单：三个接口能读到什么、怎么解析、怎么降级 |
| [`docs/design/full-scan-crawl.md`](docs/design/full-scan-crawl.md) / [`interactive-crawl-design.md`](docs/design/interactive-crawl-design.md) | 全量抓取 / 浏览选图批量抓取的设计（均已实施） |
| `docs/research/` | 微博接口研究：免登录端口档位、持久登录、写接口实测 |
| `docs/review/` | 历史审查记录（重构审计 / 代码审计 / 上线就绪审查） |

## 已知遗留

- 旧版 `crawl_done` 记录的是「尝试过的槽位数」而非「成功落盘数」：旧版本里下载失败却被标成
  完成的图，升级后不会自动补回 —— 需要的话把目标移除后重新添加、设起始日期重跑。
- 旧版 Live Photo 产生的 `_live.gif` + 同序号 `.jpg` 成对文件不会自动删除，需要时手动删掉 jpg。

## 与面板的关系

App 只通过 HTTP 与面板交互，不共享代码：`POST {面板}/api/mobile/sync` 推送 Cookie
（需面板生成的同步令牌；面板侧实现见同级目录 `微博签到/app/api/mobile.py`）。
面板连接失败时 App 仍可独立完成签到，仅同步功能不可用。
