# 更新日志

本文件记录每次发版的**用户可见变化**与**修复的缺陷**。工程内部的取舍理由写在代码注释与
`docs/` 下对应文档里，这里只留结论。

版本号三处同步：`app/build.gradle.kts` 的 `versionName`、本文件小节标题、README 的功能标注。

> 历史条目里引用的文档可能已在后续版本整理中删除（尤其 `0.11.0` 清理的一批
> 重构前设计稿与旧代码审查报告）。文件内容仍可从 git 历史取回：
> `git show <该条目发布时的 tag>:docs/<路径>`。

---

## [0.18.0] - 2026-12-31 — 签到闭环：通知 + 定时签到（默认关闭）+ 签到统计 + 备份与诊断

### 新增：签到闭环

- **本地通知（三个渠道）**：签到结果、登录态（失效 / 临期，每个账号情况每天最多提醒一次）、
  互动任务（熔断 / 失败 / 待确认）。Android 13+ 申请 `POST_NOTIFICATIONS`；未授予时静默跳过，
  不影响签到主流程。
- **每日定时签到（默认关闭）**：设置 → 业务开关「每日定时签到」，**只有用户主动打开后**才通过
  WorkManager 排期（每天 08:00 左右，保留低电约束、**不加 `NetworkType` 约束**）。单轮预算
  8 分钟，时间用尽时剩余账号留给「打开 App 即自动签到」接续；当天已签过不重复执行；关闭开关
  立即取消排期，Worker 自身也复查开关。打开时会申请通知权限以告知签到结果。
- **签到历史与统计**：每账号每日一条记录（`filesDir/checkin_history.ndjson`，追加式、last-wins、
  超 512KB 自动压缩）；首页顶栏新增统计入口：连续签到天数、近 30 天成功 / 失败、30 格日历与
  最近失败原因。
- **配置导出 / 导入**：设置 → 数据与备份，用 SAF 选文件；只导白名单内非敏感设置（抓取目标、
  抓取开关、互动任务配置、定时签到开关），**不含账号、Cookie、密码、面板令牌**；导入只写白名单键
  并校验格式版本。
- **脱敏诊断包导出**：版本、设备、账号状态摘要、自动化开关、最近签到历史 15 条；不含任何凭据，
  用于替代第三方崩溃收集 SDK。

### 安全

- **面板同步防重放**：同步请求新增 `X-Wcm-Timestamp` 与 `X-Wcm-Signature`（HMAC-SHA256，密钥为
  同步令牌，覆盖「时间戳 + 原始请求体」）。老面板忽略这两个头，未升级面板时同步照常可用。

### 工程

- **首页单一 UiState**：`HomeViewModel` 9 条内部流合并为 `uiState: StateFlow<HomeUiState>`
  （`stateIn(WhileSubscribed(5s))`），页面只订阅这一条。
- **Compose 预览**：接入 `ui-tooling-preview`，新增设置页 / 签到统计（浅色、深色）`@Preview`。
- **架构门禁扩到 4 条**：`tools/arch_gate.sh` 本地与 CI 共用，覆盖 domain 不依赖 data、
  core 不依赖上层、domain 不碰 Android UI、data/core 不碰 Compose。
- **CI**：日常 push 也构建 release APK（R8 / 资源收缩问题不再拖到打 tag 才暴露）。
- **测试**：新增签到历史 / 面板签名 / 配置备份 / 定时排期 / 结果映射 / 超话 fixture 契约测试，
  单测 679 → 728（59 类）。

### 修复：上线审查整改（2026-12-31）

- **配置备份 / 导入的互动任务配置真正生效**：`cfg_v1` 存在 `wcm_engage` 文件，此前备份只读写
  `wcm`，导出拿不到、导入写进没人读的键；现按归属分文件读写，坏配置不覆盖已有配置，并补
  Store 级测试（`ConfigBackupStoreTest`）。
- **微博接口重定向白名单**：关闭 OkHttp 自动重定向，统一 `WeiboHttp.execute` 逐跳校验
  （仅 https + 微博域名白名单，跨 host 移除 Cookie，POST 302 降级为 GET，最多 5 跳）；
  探活、超话、帖子流、写接口、缩略图与原图下载全部改走该校验（面板同步仍禁重定向）。
- **加密降级自动重封**：`sealOrPlain` 降级写明文后不再被 `cookie_sealed_v1` 一次性标记挡住，
  启动时重封账号表 / ALC 票据 / 游客 cookie，三处都成功才清掉「本机加密不可用」提示。
- **面板同步令牌加密存放**：`panel_token` 改为 Keystore 密文（兼容历史明文、写时改密文），
  带内存缓存避免 UI 线程重复解密。
- **网络异常不再误报为 Cookie 失效**：首页刷新超话 / 超话清单在探活抛异常时显示真实原因并记
  `markCheckError`，只有服务端明确 `login=false` 才判失效。
- **手动互动执行不随 Activity 销毁中断**：立即执行 / 单项执行 / 确认发送改挂 AppScope；
  进度与运行状态由 `EngageService` 的 StateFlow 持有，ViewModel 重建可恢复；`EngageWorker`
  与 ViewModel 不再用 `runCatching` 吞掉取消异常。
- **冷启动不再解析三套文案库**：`EngageViewModel` 去掉 `init` 里的 `refresh()`，进入任务页才
  加载；`EngageStore.loadRuns` 按 runId 时间倒序只解析需要的条目。
- **崩溃留痕（本地、脱敏）**：未捕获异常写入 `filesDir/diagnostics/crash-*.txt`（最多 3 条，
  凭据形态抹成 `***`），随诊断包导出；诊断包顶部提示含昵称 / UID / 崩溃栈。
- **WebView 子资源拦截**：`shouldInterceptRequest` 只放行 https + 登录域，其余返回 403 空响应。
- **其它**：登录成功后的资料拉取与账号落库移出主线程；签到预算耗尽日志只打一次；账号表
  cookie 加密结果按原文缓存（未变账号不再重复 Keystore 运算）；`EngageStore.clearAll()` 加锁
  并清理全部账号的计数 / 台账 / 运行记录；`proguard-rules.pro` 显式 keep `DailyCheckinWorker`；
  README 修正重复行并补充风险与分发说明。
- **测试与门禁**：新增 `WeiboHttpRedirectTest` / `ConfigBackupStoreTest` / `CheckinHistoryStoreTest`
  / `PanelApiRequestTest` / `CrashRecorderTest` 及签到汇总、降级重封、预算日志回归用例；
  `coverageGate` 增补关键类聚合行覆盖率 ≥ 90% 门禁、`:domain` 底线提到 40%；CI 新增
  API 34 模拟器 `connectedDebugAndroidTest` 任务；lint 重新纳入测试源码（0 errors / 0 warnings）。

## [0.17.0] - 2026-12-31 — 工程优化：Kotlin 2.2 + Baseline Profile + 启动 / 存储 / 安全加固

这一版不改签到、抓取、互动任务的业务语义，集中做工程与性能优化：工具链升到 Kotlin 2.2
（K2 + Compose strong skipping），补上启动 Baseline Profile，修掉几处启动主线程开销，
并把抓取链路最关键的三个不变式（去重判定 / 单闸门 / 迁移校验）纳入单测。

### 工程：工具链与门禁

- **Kotlin 1.9.24 → 2.2.21**：改用独立的 Compose 编译器插件（`org.jetbrains.kotlin.plugin.compose`），
  默认开启 strong skipping；Compose BOM 2024.06.00 → 2025.12.01（Compose 1.10 / Material3 1.4），
  lifecycle 2.10.0、navigation 2.9.8、activity 1.13.1、core-ktx 1.18.0、Hilt 2.57.2、
  KSP 2.2.21-2.0.5。仍停在 `compileSdk 36`（core-ktx 1.19+ / navigation 2.10+ 要求 API 37，
  留给下一轮 AGP 9 迁移）。
- **引入版本目录 `gradle/libs.versions.toml`**：四个模块的依赖版本统一维护；
  升级带出的弃用 API 全部迁移（`LocalClipboard`、`androidx.lifecycle.compose.LocalLifecycleOwner`、
  `androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel`、`@param:ApplicationContext`），
  Kotlin 编译告警回到 0。
- **CI 补 lint 与并发取消**：`build-apk.yml` / `release-apk.yml` 新增 `lintDebug` 门禁；
  日常构建按分支设置 `concurrency`，新 push 取消旧构建（发版流水线只串行不取消）。
- **detekt 纳入 `:app`**：Composable 以外的 ViewModel / 工具函数同样受 `LongMethod` /
  `LargeClass` / `LongParameterList` 约束；存量 8 条圈进 `core/config/detekt/baseline-app.xml`。
- **Baseline Profile**：新增 `:baselineprofile`（`com.android.test` 采集模块），在本机
  Android 14 模拟器上采集并提交 `baseline-prof.txt`（24,927 条规则）与
  `startup-prof.txt`（22,277 条）；release APK 内置 `assets/dexopt/baseline.prof`。

### 性能：启动、重组与存储

- **启动路径减负**：`CheckInWorker.schedule` 从 `MainActivity.onCreate` 主线程挪到 `AppScope`；
  `WcmApp` 在迁移后顺手预热 `AccountStore.load` 解析缓存，避免首页首帧在主线程做 Keystore 解密。
- **Compose 稳定性**：首页 / 超话 / 图库 / 浏览 / 选图 / 预览 / 任务等 UI 状态模型补 `@Immutable`；
  图库单条抓取候选列表补 `key = bid`，减少列表状态变化时的无效重组。
- **远端缩略图磁盘缓存**：`RemoteThumb` 增加 `cacheDir/remote_thumbs/` 的 48MB LRU（按最近访问
  时间淘汰，临时文件 + rename 原子落盘）；重启或隔一段时间再浏览时不再重拉全部小图。
- **文案库解析缓存**：`EngageStore.loadTexts` 按 prefs 原文缓存解析结果，只有写盘变化才重新
  解析 JSON；任务页刷新不再反复解析三套几 MB 的文案库（`writeTexts` / 迁移后同步维护缓存）。
- **首页拆出展示逻辑**：Cookie 有效期卡映射拆到 `HomeCookiePresenter`，日志缓冲抽成线程安全的
  `WcmLogBuffer`（首页与图库页共用，带 4 个单测），`HomeViewModel` 减负约 200 行。

### 安全

- **游客 cookie 同样加密落盘**：`SecretBox` 从 `:data` 下沉到 `:core`，`GuestSession` 读写
  `wcm_guest` 时封存 / 解密；旧版明文兼容读取，下次写盘自动改写为密文。
- **登录页 `FLAG_SECURE`**：禁止截屏与最近任务缩略图，避免短信验证码 / 账号密码通过截图泄露。
- **http 面板风险提示**：设置页面板地址以 `http://` 开头时显示红字提示——同步请求会把含
  `SUB` 的 Cookie 以明文 POST 到局域网，建议配置 https 反代或只在可信网络使用。

### 测试

- 新增 `CrawlChainTest`（12 例）：`CrawlSaver.preDownloadDecision` / `isContentDuplicate`
  三层去重判定（钉住「Live 的 mov 与封面静图共用 picId 不得误判静图已存」回归）、
  `CrawlService` 单闸门（并发 Busy、`runPicked` 与 `runAll` 共用同一把锁、结束后释放）、
  `AccountStore.verifySealedMigration` 迁移校验（明文必变密文、已有密文逐字节不变、uid 集合一致）。
- 单测 663 → **679 例 / 48 类**，0 失败；行覆盖 25.5% → **26.3%**（4,502 / 17,131）。

### 修复：升级带出的 lint 问题

- Compose 组合内 3 处 `LocalContext.current.getString(...)` 改为 `stringResource(...)`
  （配置变化可被重组感知）；`app` 的 lint 关闭 test sources 分析以规避 AGP 8.13 + Kotlin 2.2
  分析 `androidTest` 时的 Analysis API 内部异常。

### 已知约束

- `:baselineprofile` 生成需要 API 28+ 设备或模拟器；没有设备时 `assembleRelease` 仍可用已提交的
  profile 产物。
- 升级后 release APK 约 4.48 MB（较 0.16.1 约 +0.5 MB，主要来自依赖升级；Baseline Profile 编译后的
  `baseline.prof` 约 12 KB）。
- `EngageStore` 文案库仍存于 SharedPreferences（本轮加了内存解析缓存，未做文件存储迁移）。

---

## [0.16.1] - 2026-12-29 — 网页登录修复 + Cookie 有效期显示修正

这一版处理两件事：网页登录（短信验证码 / 账号密码）过程中 App 自己把登录流程打断的几处隐患，
以及首页「服务端到期」时间显示不对的问题。执行链路（签到、发帖、评论、转发、点赞）逻辑未改。

### 修复：Cookie 有效期按真实时间显示

- **「服务端到期」不再显示成 9999 年**：探活响应里没有写到期时间的 Cookie，以前被当成
  「9999 年到期」参与计算，现在只认微博明确给出的到期时间。
- **到期时间贴近真实登录寿命**：优先取微博明确下发的主登录凭据（`SUB`）到期时间，其次取 Cookie
  自带的 `ALF`（实测为登录后 30 天）；不再被「登录时刻」这类本身很短的字段拉成几小时。
- **「剩余天数」改为四舍五入**：刚登录显示「剩余 30 天」，不再刚登录就少一天。
- **界面上的时间统一按北京时间显示**（登录于 / 同步于 / 到期 / 签到时间 / 日期）：设备时区
  不是东八区时，不再与微博页面上看到的时间差几个小时。
- 微博在探活时要求作废的 Cookie 不再被当成新值写回。

### 修复：网页登录过程更稳

- **回跳较慢时不再被打断**：微博跨域跳转慢时（实测单跳可达 5～6 秒），App 以前可能在登录
  还没走完时重载登录页；现在只在页面已经回到 m 站并空闲后，才补同步一次登录态，每次登录最多一次。
- **Cookie 组合更可靠**：App 读取微博 Cookie 时按域名分别组合，不再把不同域名下的同名 Cookie
  拼成一份实际不存在的组合；本地只做粗筛，最终一律以微博接口返回的登录结果为准。
- **不再长时间停在「正在验证」**：探活遇到网络超时或风控拦截时，不再把所有 Cookie 组合逐个试完。
- **`ALC` 免密重签票据改为单独采集**：账号密码网页登录时微博把 `ALC` 发在另一个域名下，
  以前读不到，现在会自动收进票据库；同一账号重新登录时，已有的 `ALC` 记录时间不再被清掉。
- 日志不再输出可能带登录票据的完整跳转地址。

### 工程

- 新增纯策略 `LoginCookiePolicy`（Cookie 候选 / 轮询节奏 / 补同步判定）、`SetCookieExpiry`
  （Set-Cookie 到期解析）与 `CstTime`（北京时间展示），均有 JVM 单测覆盖。
- JVM 单测 639 → 663 个。

---

## [0.16.0] - 2026-11-21 — 内置预设文案库 + 文案库可维护性 + 转发空白条目

这一版解决的是「文案库能不能真的用起来」：以前三套库都是空的，素材得自己从输入法圈子
一条条复制；录进去之后又只能增和删，改一个字都要重录。现在自带 396 条预设、能按分类筛选、
能逐条编辑，转发也能「这条不带附言」。执行链路（签到、发帖、评论、转发、点赞）逻辑未改。

### 新增

- **内置预设文案包（396 条，随 APK 发布）**：首次启动自动按类型分到三套库，
  不用再从输入法圈子一条条复制。分流判据是「发不出去的内容不该占库存」：
  超过 140 字的进发帖库（评论/转发有平台硬限）、日常水帖与养号文案进发帖库、
  万能短评进转发库，其余（商务代言 / 影视作品 / 杂志与时尚 / 晚会活动与综艺 / 话术参考）进评论库。
  - 文案库页面另有「导入本库预设」按钮，只导当前这一套库；重复点只补缺失的那些，
    **已停用的预设不会被灌回来**。
  - 素材来自 `tools/gen_preset_texts.py` 编译出的 `assets/preset_texts.json`，
    资产只存正文与出处，分流规则只写在代码里（一处真相）。
- **文案可维护**：新增编辑（正文 / 分类 / 项目）、停用与恢复、「显示已停用」入口。
  此前只有增和删，改一个字只能「停用旧的 + 重新录一条」，使用统计与台账追溯都会断。
- **分类筛选**：预设自带分类与项目（如「商务代言 · 奈丝公主｜品牌代言人官宣」），
  列表顶部按分类出 chip，条数多的排前面、「未分类」永远垫底，再点一次即取消筛选。
- **转发库里的「空白」条目（选到就空转发）**：此前想不带附言转发，只能在转发子页面把
  「带文案转发」整个关掉——**要么全带，要么全不带**。现在转发库里可以加一条空白条目，
  它和普通文案排在同一套库里，顺序 / 随机都会轮到它，取到它就按空转发提交
  （`comment` 留空，平台允许）。想「三条带附言、两条直接转」这种混合也能排出来了。
  - 空白条目只允许出现在**转发**库：评论与发帖正文为空会被平台直接拒绝，
    放进库里只会变成「有库存却永远发不出去」的假库存。
  - 同一套库只保留一条，避免连点几次得到一堆一模一样、只会把轮转拉长的条目。
  - 全局开关「带文案转发」仍然保留，两者分工：开关是「整轮都不带」，空白条目是「这条不带」。
- **三套文案库两两可导**：0.14.0 的「从发帖库补齐」只覆盖「发帖 → 评论 / 转发」，
  而评论与转发本质是同一批短句（都是 140 字硬限、语气通用），用户实际维护了两份重复的库。
  现在任意两个库之间都能导：超过目标库上限的不导（导过去也发不出去）、
  已经在目标库里的自动跳过，结果按「已从 X 库导入 N 条」提示。

### 变更

- **单库上限 500 → 2000 条**，并把三套文案库搬到独立的 `wcm_engage_texts` prefs 文件。
  上限抬高后单库 JSON 可达 2MB，而 SharedPreferences 每次 `apply()` 都是整份文件重写；
  文案若还和当日计数、发帖台账挤在 `wcm_engage` 里，每记一次数都要连带刷几 MB 文案。
  分开后计数写入只碰几百字节，文案只在真正增删改时落盘。
- **老数据自动迁移**：0.15.x 及以前的文案库在首次读取时搬到新文件（先写新、再删旧，
  中途被杀最坏是「两边都有」，下次按标记跳过，绝不会「两边都没有」）。
- **文案列表改用 `LazyColumn`**：原来「外层 Column + verticalScroll + 逐条铺卡」会一次性
  compose 全部条目，预设一进来就是几百条，进页面明显掉帧；现在只组合可见项。

### 修复

- **空白条目的持久化**：文案池解码原本把「空正文」一律当坏数据丢弃，空白条目重启后会静默消失。
  现在靠独立的 `bl` 标记区分「刻意空白」与「坏数据」，没有标记的空正文仍然照旧跳过。

### 同版一并发布：2026-11-20 全量审查后的修复批次

来源：[`docs/review/code-audit-2026-11-20.md`](docs/review/code-audit-2026-11-20.md) 的 9 条 P2/P3。
**没有 P0/P1**，因此本批不含功能变更，只有正确性收口与工程基础设施。
（这批先于预设文案库落地，当时没有单独发版，随 0.16.0 一起发布。）

#### 修复

- **签到途中被取消会被记成「失败」**（P2）：`CheckinService` 的三处 `catch` 吞掉了
  `CancellationException`。现在与其余 4 个模块一致先重抛——否则接上「停止签到」按钮后，
  剩余超话会在一瞬间全被记成失败，并落一条「签到 0/N」的假小结。
- **凭据明文落盘不再静默**（P2）：`SecretBox.sealOrPlain` 在 Keystore 异常时仍会降级写明文
  （可用性优先，这一点不变），但现在会写一条 `SecretHealth` 标记，首页 Cookie 卡下方
  直接提示「本机加密不可用，凭据已以明文保存」；后续全量重写成功后自动消失。
- **面板地址的私网判定补三类**（P3）：`100.64/10`（Tailscale / ZeroTier 默认网段）、
  IPv6 ULA `fc00::/7`、链路本地 `fe80::/10`。此前用 `http://100.x.y.z:8080` 的自建面板
  会被误判公网而强制 https，直接不可用。

#### 变更（用户能感知的）

- **切到后台不再空转**：五个 Tab 的状态收集改为 `collectAsStateWithLifecycle()`，
  页面进后台（切登录 WebView、按 Home）后停止收集。此前签到进度、首页每秒计时器、
  日志流在后台仍持续驱动重组。
- **键盘弹出更省**：底栏的 IME 判定下沉到底栏自身并用 `derivedStateOf` 收敛，
  键盘动画不再逐帧重组整个 `NavShell`（含 13 条 route 的 `NavHost`）。

#### 工程

- **覆盖率可测了**：接入 JaCoCo（`./gradlew :app:jacocoTestReport`），当前行覆盖 22.5%。
  没用 Kover——它在 Windows 中文路径下会把 `-javaagent` 参数写成 `E://???//...`，
  单测直接起不来。
- **编排层不再是零测试**：`CheckinService` 抽出 `:core` 的 `ProbePort`（此前直接依赖
  final 具体类，JVM 造不出来），新增 `CheckinServiceTest`（7 例）与 `AutoReloginTest`（9 例）。
  单测总数 573 → 593（另有 `PanelUrlTest` +4）。测试分布与补测优先级见新增的 [`docs/testing.md`](docs/testing.md)。
- **lint 回到 0 warning**：清掉 14 个 `engage_*` 死资源；Kotlin 编译 0 告警
  （删掉三个未使用参数，其中 `EngageSchedule.forbiddenTextDays(zone)` 是误导性 API）。
- **文档与实测对齐**：`architecture.md` / `verification.md` 落后 4 个版本的数字全部更新。
- 其他：`CrawlIndex` 的 5 个内部 `HashMap` 改私有（对外提供 `snapshotPosts()` / `picIds()`）；
  `EngageService.execute()` 拆成 `executePost` / `executeOnTarget`，消除三处 `target!!`；
  `WebAjax` 复用 `WeiboHttp.client`；6 处空 `catch` 补上「为什么可以吞」的注释。
- **拆掉 `runInternal` 这个 605 行的巨型函数**：先补 10 个特征测试
  （`EngageServiceRunTest`，手写 fake + 可覆写 `EngageGateway` 薄层，不加 mockk）锁住
  现有行为——含「文案耗尽走 NO_TEXT 不进熔断计数」这类此前未文档化的真实行为——
  然后拆成 ~46 行编排器 + 新文件 `EngageRunExecution.kt`（配置/登录/计划/执行/收尾五段 +
  单条动作执行）。拆分全程 603 用例全绿，行为零变化。单测总数 593 → 603（39 类）；
  编排层覆盖从 12.4%（71/574）升到 `EngageService.kt` 77.5% + `EngageRunExecution.kt` 91.3%，
  全项目行覆盖 22.5% → 25.4%。
- **接入 detekt 静态检查**：只开 `LongMethod(100)` / `LargeClass(650)` / `LongParameterList(≤8)`
  三条规则，配置在 `core/config/detekt/detekt.yml`（`:app` 是 Compose 声明式 UI 暂不纳入）。
  6 条抓取链路存量违规圈进 `core/config/detekt/baseline.xml`（对应 `testing.md` §5 的
  「先补测试再重构」区域），baseline 外新违规直接拦；CI `build-apk.yml` 加 detekt 门禁步骤。
  顺带把 `ReloginPolicy.shouldAttempt` 的 8 个参数捆成 `Facts` + `State` 两个数据类
  （8 → 5 参）、`WeiboPasswordLogin.login` 的 122 行拆成三段——这两处是拆分时暴露的
  同类问题。
- **清一轮死代码与无用依赖**：删掉 7 个零引用声明（`MainActivity` 的
  `selectTopicTab` / `selectHomeTab` / `setTopicBadge`——角标写入已被 HomeTab 回调链
  取代、`RemotePreviewViewModel.urlAt`、`SafTreeStore.hasFile`、`CrawlMarks.isPostDone`、
  `TopicStore.clearDetail`）、31 个未使用 import（Compose 属性委托的
  `getValue` / `setValue` 保留）、`:data` 的 okhttp 依赖（该模块无任何 okhttp3 引用，
  网络调用全在 :core/:domain）。lifecycle / profileinstaller 等版本钉保留并在
  `:domain` 补齐「版本钉不要按引用删」的注释；detekt baseline 注释修正为实际条目数
  （6 个函数，AlbumCrawler×2 / CrawlSaver×3 / TimelineCrawler×1，都在 :domain）。
  顺带修掉拆分遗留的 `EngageRunExecution.kt` 一处未使用变量告警；清理后全项目
  行覆盖 25.5%。

---

## [0.15.0] - 2026-11-20 — 界面系统 v3.0：一句「收紧」落到底

这一版不动任何业务逻辑（签到、抓取、面板同步、互动任务一行未改），只把界面做了一次系统性的收口：
字号、圆角、间距从「每页各写一套」收敛成一套令牌，六个页面统一骨架，
并把桌面模式缺失的键盘可用性补齐。

### 变更（用户能直接看到的）

- **字号整体收紧**：页面标题 28sp → **22sp**，正文 16sp → 15sp，指标数字 24sp → 20sp。
  一屏能多显示约一行内容，中文标题不再「喊」。此前 `WcmTheme` 只传了配色、没传字体，
  全站跑的是 Material 3 默认刻度 —— 这次补上 `typography` 覆盖，240+ 处调用点一处没改就生效。
- **卡片只用一种材质**：白面 + 1dp 发丝边 + 0 投影 + **16dp 圆角**，卡内边距统一 16dp（Hero 20dp）。
  此前圆角有 18 / 16 / 14 / 12 四档、内边距有 18 / 16 / 14 / 12 / 10 五档，
  同屏相邻卡片的文字左边线能差 8dp。
- **六个页面统一顶栏**：48dp 内容 + 22sp 标题 + 12sp 副标题 + 40dp 动作钮。
  此前每页各写一套（28sp / 22sp / 无标题），**任务页原来连页面标题都没有**。
- **间距改成三级节奏**：区块之间 20dp、同组卡片 12dp、列表行 8dp。
  此前全站一个 `spacedBy(10dp)` 一铺到底，标题、Hero、卡片、日志读起来是一串等价的块。
- **一屏只留一块品牌实底**：顶栏「＋」从实心玫红方块降为浅玫红底，主按钮重新变成唯一焦点。
- **空态统一**：结论 + 说明 + 有名字的动作。首页没有账号时可以直接点「添加账号」，
  此前只有一行灰字「点右上＋ 添加账号开始」。
- **详情页分组标题移到卡片外**（设置页早已如此），「这是表单/详情」与「这是列表」有了结构上的区分。

### 新增

- **桌面模式键盘可用性**（DeX / 平板接键盘 / 电视盒子）：此前**没有任何聚焦指示**，
  焦点走到哪屏幕上看不出来。
  - 聚焦环：2dp 品牌色描边 + 外扩 2dp，只在键盘聚焦时出现，触摸不显示。
  - 遍历顺序：底部导航 5 个 Tab 收成一个 Tab 停靠点（方向键在组内走）；
    超话页的账号与筛选 chip 同样处理；「账号行 → ⋮」「超话卡 → ⋮」的下一个落点写死，
    不再依赖几何就近猜测。
  - 消除重复停靠：图库开关行原来「行」和「开关」各是一站，Tab 会在同一个开关上停两次。

### 修复

- **错误红不统一**：19 处直接用 `MaterialTheme.colorScheme.error`，渲染成 M3 默认红 `#B3261E`，
  与品牌语义红 `#B42318` 并存两个红。改成品牌红，并把 `error` / `onError` /
  `errorContainer` / `onErrorContainer` 四个角色映射到 `danger*` 令牌 ——
  这样输入框校验态这类**组件自己画的**错误色也跟着一致了。
- **间隔风险提示不是「警示色」**：注释写着「amber 而不是红色」，实际取的是
  `tertiaryContainer`（本主题未映射 → M3 默认粉）。改为警示橙。
- **图库开关行读屏只念「按钮」**：整行改用 `toggleable(role = Role.Switch)`，
  读屏恢复「开关 / 已开启」。
- **任务页 1 秒计时器在后台空转**：应用退到后台后仍每秒写一次状态、每秒重组状态卡，
  改为只在 `RESUMED` 时跑。
- **`SimpleDateFormat` 的线程安全隐患**：超话页的格式器是 ViewModel 字段，靠「只在主线程用」
  的隐性约定；改为 `ThreadLocal`。

### 性能与内部

- 任务页运行中不再整页重组：计时值以 `State<Long>` 下传，只有读它的状态卡/过程卡重绘。
- 界面文案全部迁入 `strings.xml`（任务页与图库页 29 条），Compose 层不再有中文字面量。
- 移除三个 Tab 里重复套的一层 `WcmTheme`。
- 新增 `docs/design/ui-system-v3.0.md`（规范 + 调整清单 + 落地状态）与
  `docs/design/preview-v3.0.html`（四类页面可视化对照）。

## [0.14.0] - 2026-11-19 — 三套文案库 + 四个子任务页面 + 默认间隔大幅缩短

### 新增

- **发帖 / 评论 / 转发拆成三套独立文案库**。以前一个池子被三类动作共用：1200 字的发帖文案
  可能被当评论发出去（再被 140 字校验拦掉），短句又只能撑起评论。
  现在每套库有自己的条数、上限、使用统计与入口，评论库 / 转发库单条硬上限 **140 字**
  （平台错误码 `20012 输入文字太长，请确认不超过140个字符`）。
- **每套库可选「顺序」或「随机」取用**。顺序 = 按最久未用优先排队（用完排到队尾）；
  随机 = 从可用文案里打乱挑选，不容易连天重复同一句。两者共用同一套「今日/近 N 日已用排除」
  规则，预览与实发永远一致。
- **转发可以不带文案**。关闭「带文案转发」后执行空转发（平台允许转发附言留空），
  转发库整个不参与取用。
- **评论 / 转发 / 点赞 / 发帖各自一个子页面**：任务配置（关闭 / 仅手动 / 自动 + 每日次数 +
  该动作专属选项）、运行状态（今日 x/y、上次结果、单独执行、运行中的进度与等待倒计时）、
  该动作单独的间隔微调，以及**只属于它的日志**（含登录失效、免打扰这类全局流水，
  否则点进来只会看到一片空白）。
- **五档执行节奏**：慢速 / 稳健 / 均衡 / 快速（默认）/ 极速。默认从原来的「1–2 分钟发帖」
  降到 **发帖 5–15 秒、评论 1–10 秒**，一轮从约 2 分钟压到 1 分钟以内。
  间隔低于社区经验安全线（发帖 <15 秒 / 评论 <5 秒）时会提示容易被限流，但不阻止执行。

### 变更

- **任务页按功能区重新分区**：状态 → 告警 → 文案库 → 发帖预览 → 任务配置 → 间隔设置 →
  子任务入口 → 日志与记录 → 危险操作。四个动作的次数、三态、逐项间隔全部沉到子页面，
  主页每个动作只留一行「今日 3/4 · 自动 · 12:03 成功」。
- **发帖预览只负责展示效果**：不再因为「今日额度用完」「免打扰」「配置非法」而把正文换成
  一句提示。只有发帖文案库真的为空时才提示去添加。
- 老数据自动拆分：原来的单一文案池整池进发帖库（历史台账的文案 id 保持不变），
  其中 ≤140 字的再各复制一份进评论库与转发库，只执行一次。

### 移除

- **发帖设置里的「视频链接」配置**。老文案里若写过 `{video}` 占位符，现在渲染为空，
  不会把这几个字符原样发出去。

### 升级注意

- 间隔：老配置若整组等于历史默认值（0.12.x 的 5–8 分钟、0.13.x 的 1–2 分钟），升级后会
  迁移到新的默认档「快速」。自己调过间隔的配置原样保留——旧的「稳健」现在叫「慢速」、
  旧的「均衡」现在叫「稳健」、旧的「快速」现在叫「均衡」，数值一个都没改。
- 文案：拆分后评论库和转发库只装 ≤140 字的旧文案。若为空，可在对应文案库页点
  「从发帖库补齐」一次性补入。

---

## [0.13.1] - 2026-11-18 — 修「保存了账号密码，重登却报未知错误」

### 修复

- **账密重登整体失效（症状：点「立即重登」/ 保存凭证后弹「重登失败：微博登录返回未知错误」）**。
  根因是新浪换了公钥口径：`sso/prelogin.php` 返回的 `pubkey` 从「裸 16 进制 modulus」
  变成了 **PEM（X.509 SubjectPublicKeyInfo）**，老代码直接按 16 进制解析必然抛异常，
  被归成 `unknown` —— 密码对不对都不重要，请求根本没发出去。
  现同时认三种形态（PEM/X.509、PEM/PKCS#1、裸 16 进制），并把线上真实公钥固化成回归测试。
- **「需要短信/私信二次验证」不再显示成「未知错误」**。2026 年起微博对新设备/异地账密登录
  一律要求短信、私信或扫码二次验证，SSO 侧的回应常常只是一个通用码（实测为 `1117`
  「抱歉！登录失败，请稍候再试」，换任意账号都是它）或一整页 HTML。
  现在：文案里出现「验证」相关字样一律判为「需要人工处理」（优先于码表）；
  `1117` 归为风控类（退避重试，不硬停）；`prelogin` 回 `showpin=1` 时直接判需人工处理，
  不再白撞一次风控。
- **失败提示给出可执行的动作**。失败文案从「请人工扫码/手动处理」改成
  「需要验证码或二次验证（需人工处理）：账密自动重登过不去，请用「网页登录」完成一次验证，
  或填写 ALC 票据」；`1117` 附带「多为该账号需短信/私信二次验证或登录过于频繁」。

### 变更

- **重新保存凭证会清掉历史暂停**。以前只要被「密码错 / 需要二次验证」硬停过一次，
  重新填一遍账号密码也永远点不动「立即重登」（策略层对硬停码直接拒绝）。
  现在保存凭证即视为一次新授权，重置重登状态。
- **网页登录成功会清掉重登暂停**。用户在官方页面亲手走完账密 + 验证后，
  之前的「已暂停」不再成立，自动重登恢复正常工作（否则会一直显示暂停而拒绝重试）。

---

## [0.13.0] - 2026-11-18 — 执行节奏可调 + 单项动作 + 过程可视化

### 新增

- **执行节奏三档 + 逐项可调**。任务页新增「执行节奏」卡：稳健 / 均衡 / 快速三档一键切换，
  展开后可逐项微调发帖、评论、转发、点赞与动作之间的间隔（步进 5 秒 / 30 秒），
  并按当前次数实时估算「一轮约多久」。
  默认档从旧默认（现为「稳健」）换成「均衡」：同样 1 帖 + 4 评论 + 2 转发 + 3 点赞，
  一轮从约 6 分钟压到约 2 分钟。这就是「默认间隔太长」的直接修复。
- **单个动作三态**：关闭 / 仅手动 / 自动。设为「仅手动」的动作不会被
  「打开 App 时自动执行」带上，只能手动触发；从关闭切到手动/自动时若次数为 0 会自动补成 1。
- **单项手动执行**：发帖 / 评论 / 转发 / 点赞各自一个「单独执行」按钮，
  只跑这一种动作，**不消耗其它动作的当日额度**。
- **执行过程面板**（参考 GitHub Actions 的 job 页）：固定步骤清单
  （读取配置 → 校验登录态 → 校验超话 → 生成计划 → 准备文案 → 拉取帖子流 → 执行动作 → 保存结果），
  每步带状态符号与耗时；下方是带 `HH:mm:ss` 时间戳的实时流水（等待倒计时、提交中、
  成功/失败原因与单次请求耗时）；顶部是进度条 + `已完成/总数` + 百分比 + 已用时间/预计剩余。
  等间隔时显示秒级倒计时，不再是「正在执行…」一行。
- **过程随运行记录落盘**：每轮保存步骤与最近 120 条流水，运行记录条目不再只有摘要，
  点「详情」可回看这一轮经历了什么（触发方式、总耗时、每步细节、逐条流水与动作结果）。

### 变更

- 五组默认间隔整体缩短（发帖 5–8 分钟 → 1–2 分钟，评论 25–60 秒 → 10–20 秒，
  转发 60–180 秒 → 20–45 秒，点赞 15–40 秒 → 8–15 秒，动作间 5–20 秒 → 3–8 秒）。
  想恢复旧节奏：任务页选「稳健」即可，数值与 0.12.x 完全一致。
- 新增间隔上限校验（30 分钟）。间隔超过单轮预算时每个动作都会被判「来不及」而静默跳过，
  这种「设了却不执行」以前没有任何提示，现在配置阶段就拒绝。
- 目标流为空、预算不足、熔断、额度用完等分支都会写进流水并说明原因，
  不再只留下一句「0/0」。错误分类也补了中文短语（`RATE_LIMITED` → 「操作频繁被限流」）。

### 兼容

- 老配置里**恰好等于旧默认值**的五组间隔在读取时一次性迁移到「均衡」档；
  只有单边相等的（说明用户手动调过）原样保留。
- 老配置缺 `postAuto`/`commentAuto` 等新字段时按「自动」读，升级后行为不变，不会少做动作。

### 工程

- 新增 `EngagePacing`：节奏预设、区间平移、耗时估算、`describe`/`formatDuration` 文案，纯函数可单测。
- 新增 `EngageProgress`（从 `EngageModels.kt` 拆出）：步骤状态机、流水裁剪、ETA 推算。
- `EngagePlanner.plan(..., only)` 支持单项过滤，`remaining(..., only)` 只统计指定动作；
  自动轮次扣掉「仅手动」动作并给出专门的中止原因。
- `EngageService.run(background, budgetCapMs, only)`；全过程埋点统一走局部
  `emit/log/stepStart/stepEnd`，每个分支都能在界面上看到。
- `EngageRun` 增加 `trigger / only / steps / logs`，`EngageCodec` 向后兼容（缺字段读空列表）。
- 单测 **549**（新增 44 例：节奏 15、进度 14、计划 8、序列化 7）。
- 门禁：`:app:testDebugUnitTest` + `:app:assembleDebug` + `:app:lintDebug` 全过。

---

## [0.12.6] - 2026-11-17 — 发帖提到执行序列最前 + 单轮预算放宽到 12 分钟

### 变更

- **发帖改为第一个执行**（原顺序：评论 → 转发 → 点赞 → 发帖）。
  原因：发帖是唯一「必须成功」的动作，也是唯一有硬额度、最容易被限流的动作；
  排最后时前面的间隔会吃掉预算 —— 真机实测默认配置跑到发帖已耗约 300 秒，
  随机间隔取到上限时会被预算直接砍掉，整轮跑完一条帖子都没发出去。
  现在点「立即执行一次」后 1–2 秒就能发出。
  **只改执行顺序**，界面展示顺序（评论/转发/点赞/发帖）与运行摘要不变。
- **单轮预算默认 8 → 12 分钟**，可配范围放宽到 1–20 分钟。
  手动执行只在 Activity 存活期间跑，不必迁就 Worker 的系统上限；
  **后台执行仍压到 9 分钟**（`CoroutineWorker` 超过 10 分钟会被系统掐断，
  那种停法不写运行记录、不回写换发 cookie）。
- **发帖预览口径同步**：发帖现在吃文案池的**第 1 条**，评论/转发吃它后面的；
  原先按「评论+转发消耗之后」取偏移，那是发帖排最后的旧逻辑。

### 兼容

- 老配置里存的 `mrd = 480000`（旧默认 8 分钟）会在读取时迁移到新默认 12 分钟。
  该字段当时没有 UI 可改，480000 只可能来自旧默认值，迁移是安全的。

### 工程

- 新增 `EngagePlanner.EXECUTION_ORDER`，把「执行顺序」与「展示顺序」解耦。
- `EngageService.run(background, budgetCapMs)` 支持调用方压低预算；
  `EngageWorker` 传 9 分钟。
- 单测 505 → **506**：顺序断言改写 1 例、预算校验改写 1 例。
- 门禁：`testDebugUnitTest` + `assembleRelease` 全过。

---

## [0.12.5] - 2026-11-17 — 长期登录两处优化 + 三处收尾

### 新增 / 优化

- **ALC 自动提取**：登录或探活拿到的 cookie 里若自带 `ALC`，自动收进票据库
  （`CredentialPort.saveAlc` + `WeiboAlcLogin.alcFromCookie`）。
  此前只有「去浏览器开发者工具复制再粘贴」一条路，扫码登录拿到的 ALC 直接白丢 ——
  实测账号 `alcAt=0` 就是这么来的。已有 ALC 时不覆盖（手动填的可能是更新的）。
- **Cookie 有效期改为「服务端声明优先」**：原先取「经验 7 天」与「服务端声明」中更早者，
  而实测 `ALF` 给的是 30 天 —— 等于登录后第 7 天就判临期，白触发重登（没凭证时直接判死），
  比真实失效早 23 天。现在有 `ALF`/`Set-Cookie` 就按它算，经验值只在**没有服务端声明**时兜底。
  提前失效的风险由 6 小时保活兜住（探活失败即 `markDead` → 触发重登）。
- **账号行不再并列显示两个互相矛盾的到期日**：判定改用服务端后，原「服务端到期 12/17 ·
  推算到期 11/24」会让人以为只剩 6 天；现在服务端到期已知时只显示它。

### 缺陷

- **删账号没清互动任务数据**：`AccountStore.remove` 只清了密码与 ALC，
  `wcm_engage` 里的当日计数、发帖台账、运行记录按 uid 存着，永久残留 ——
  删掉的账号在任务页还能翻出它的发帖正文。现在一并清理。
- **「去微博查看」在无浏览器/无微博的设备上点了没反应**：`startActivity` 的异常被
  `runCatching` 吞掉且无提示。现在补一条 Toast。
- **确认发送（`publishConfirmed`）没有日志**：失败时只有界面 Toast，logcat 里查不到原因。
  已补关键分支的 `WcmEngage` 日志。
- **任务未开启时「立即执行一次」只是灰着**：用户不知道去哪开。现在提示「先打开右上角开关」。

### 工程

- 版本号 `versionCode 40 → 41`、`versionName 0.12.4 → 0.12.5`。
- 单测 504 → **506**（`CookieLifeTest` 按新口径改写 1 例、新增 1 例兜底路径）。
- 门禁：`testDebugUnitTest` + `assembleRelease` 全过。

---

## [0.12.4] - 2026-11-17 — 修「6 小时保活从不执行」：长期登录失效的真正原因

### 缺陷

- **症状**：Cookie 快到期时既不续期也不提醒，只能自己发现失效后重新扫码；
  设置里「自动重登」开着却从不动作。
- **根因**：`CheckInWorker.schedule()` 给每 6 小时的保活任务加了
  `NetworkType.CONNECTED` 约束，与 [0.12.3] 修掉的是同一个坑 —— WorkManager 判该约束
  看 `NetworkState.isValidated`，国内访问不到 Google 的验证服务器，该标志恒为 false，
  约束永不满足，任务**一次都不会跑，且不报错**。
- **实证**：装了三天后把 `/data/data/com.wcm.checkin/no_backup/androidx.work.workdb`
  拉出来查（Android 16）：

  ```
  CheckInWorker | state=ENQUEUED | run_attempt_count=0 | interval=6h | period_count=0
  ```

  `period_count=0` 表示一个周期都没跑过。这条链路一断，**探活换发、临期自动重登、
  失效自愈全部失效**，长期登录只是纸面功能。

### 修复

- 去掉 `NetworkType.CONNECTED`，保留 `RequiresBatteryNotLow`（低电不跑是合理行为，
  且该约束能正常生效）。没网时由 Worker 内部的探活失败 + `Result.retry()` 兜住。

### 隐藏的二次坑

`enqueueUniquePeriodicWork` 原本用 `ExistingPeriodicWorkPolicy.KEEP` —— 它会保留数据库里
已有的 work spec，**只改约束不改策略，老用户升级后照样带着旧约束永远不跑**，修复等于白做。
已改为 `UPDATE`（WorkManager 2.8+ 保留周期进度、只更新约束与参数）。

### 关于「长期登录」的完整结论

研究结论写在 `docs/design/long-term-login.md`。要点：

1. 微博**没有**可主动调用的「刷新 Cookie」接口；`sso/updatetgt.php` 那条链会让凭证作废，
   本项目永不调用。想长期保持登录，只能靠**凭证重登**拿到全新 7 天 cookie。
2. 实测这本账号：登录后经历了发帖 / 评论 / 转发 / 点赞 / 签到 / 多次探活，
   `rotateKeys` 始终是 `login`、`rotatedAt` 停在登录时刻 —— **SUB 不滚动续期**，
   所以「定期发请求自动续命」这条路不成立。
3. 续期需要一份可再生的凭证：**账号密码** 或 **ALC 票据**（二者其一即可）。
   当前账号 `credentialAt=0`、`alcAt=0`，两样都没有，所以到期只能重新扫码。
4. 现有策略是「Cookie 剩余 ≤2 天或已失效时自动重登」，属于**主动提前**而非等到失效，
   24 小时内最多 3 次、失败指数退避 —— 修完保活后这套逻辑才真正生效。

### 工程

- 版本号 `versionCode 39 → 40`、`versionName 0.12.3 → 0.12.4`。
- 门禁：`testDebugUnitTest`（504 例）+ `assembleRelease` 全过。

---

## [0.12.3] - 2026-11-17 — 修「后台自动执行永远不跑」：WorkManager 网络约束在国内等于永不满足

### 缺陷

- **症状**：打开「打开 App 时自动执行」后冷启动 App，日志里有
  `已排入后台执行 id=...`，但 `EngageWorker` 一次都没执行；界面上也看不出任何异常。
- **根因**：`EngageScheduler` 给一次性任务加了 `NetworkType.CONNECTED` 约束。
  WorkManager 判这个约束时看的是 `NetworkState.isValidated`，而该标志来自系统对
  `connectivitycheck.gstatic.com/generate_204` 的探测 —— 国内网络访问不到，
  `isValidated` 恒为 `false`。于是每次都是「排期成功 → Constraints not met → 取消」，
  **静默失败**，连 retry 都不会留下。
- **修复**：去掉网络约束。网络真不通时由 `EngageService` 的失败分类（`NETWORK`）
  与熔断兜住，最多烧掉一轮时间预算，比「永远不执行」好。

### 同轮实测（真机，Android 16 + 真实账号）

`docs/research/weibo-write-endpoints.md §9.6–9.7` 记录了完整结论，摘要：

| 路径 | 结果 |
| --- | --- |
| 转发 | ✅ 成功（mid `5000000000000004`），**不返回** remoteId |
| 发帖前确认模式 | ✅ 生成待确认台账 → 点「确认发送」→ 真实发出（mid `5000000000000005`） |
| UNCERTAIN 人工收敛 | ✅ 「确认未发出」→ 台账转失败、`pending` 清空、当日解锁 |
| 免打扰时段 | ✅ 拦截并提示「当前处于免打扰时段（13–14 点）」 |
| 签到幂等 | ✅ 已签再点签到 → 「4 已签，待签 0」，不发请求 |
| 文案新增 / 批量导入 / 软删 | ✅ 3→4→5 条，删除后「可用 4 / 共 5」 |
| 关闭任务 / 清除数据 | ✅ 清除后任务数据全空，**登录账号保留** |
| 后台补跑 | ✅ 修完后实测 `后台补跑开始 → 本轮不执行（今日已无待执行动作）→ 结束` |

### 工程

- 版本号 `versionCode 38 → 39`、`versionName 0.12.2 → 0.12.3`。
- 门禁：`testDebugUnitTest`（504 例）+ `assembleRelease` 全过。
- 研究文档补 §9.6（WorkManager 约束坑）与 §9.7（其余路径实测表），
  并记下「模拟器是 UTC 时区，测免打扰必须按 `adb shell date`」这条方法论。

---

## [0.12.2] - 2026-11-17 — 真机实测修五处：帖子流 403、账号不刷新、预览错位、记录不实时、签到统计不回写

真机（Android 16 模拟器 + 真实账号）把互动任务与签到链路完整跑了一遍，修掉 5 个
**只有真机才会暴露**的问题。实测数据落在 `docs/research/weibo-write-endpoints.md §9`。

### 缺陷

- **超话帖子流恒定 403，评论/点赞全部落空**：
  `GET weibo.com/ajax_proxy/chaohua/page` 在 App 内稳定返回 HTTP 403，而同一 cookie
  的发帖接口正常。根因是浏览器抓包时 `Origin`/`Referer`/`X-XSRF-TOKEN` 由浏览器
  自动附加，`desktopRequest` 只带了 `X-Requested-With` —— **抓包记录里没出现的头
  不等于不需要**。表现：发帖成功、评论点赞全记 `TARGET_GONE`，界面只显示
  「超话帖子流不可用：HTTP 403」。
- **登录后任务页一直显示「还没有已登录的账号」**：`EngageViewModel` 挂在 Activity 作用域，
  冷启动时还没登录；之后登录不会触发 refresh，必须杀进程重开才能用。
- **发帖预览与实发不是同一条**：预览固定拿文案池第 1 条，而实发取的是「评论+转发
  消耗之后」的那一条。实测预览显示 `t001`、真正发出去的是 `t002`（台账可核对）。
- **运行记录不实时更新**：动作级的草稿运行记录已经落盘，但界面只在 `refresh()` 时读，
  执行期间记录卡片一直停在上一轮。
- **签到成功但首页统计不动**：日志里「签到 4/4」，首页仍是「今日已签 0/4」。
  `CheckinService` 只在签到**前**存了一次超话快照，成功后的 `done=true` 没有回写。
- **预览空态误导**：「本轮不会发帖（额度用完/免打扰）」也显示成「文案库为空，先添加文案」。

### 修复

- `WeiboHttp.ajaxRequest(url, cookie, referer, xsrf)`：`weibo.com` 侧 ajax GET 统一带
  `Origin` + `Referer` + `X-XSRF-TOKEN`；`Referer` 先试超话页，403 再回退主页重试一次。
- `EngageViewModel.onEnter()` 进页面即 `refresh()`，重新读账号列表。
- 预览改用 `EngagePlanner.plan` 的**实际计划**推算偏移（评论/转发真会发几条），
  额度用完时直接提示「今日已无待执行动作」；文案不够时提示缺哪一条。
- 进度回调里按 `done` 变化重读运行记录（`reloadRuns()`），执行中即可看到逐条结果。
- `CheckinService` 签到后把成功的超话 `copy(done = true)` 回写快照并回调界面。
- 预览空态优先显示具体原因（红色），不再一律说「文案库为空」。

### 真机实测关键数据

- 评论/点赞一次通过；**发帖请求本身 0.5 秒内返回**，慢的是排队（默认间隔累计 165–440 秒）。
- 评论返回评论自身的 mid；**点赞不返回任何 id**；四类动作共用同一目标队列，不会撞同一帖。
- 签到 4/4 成功后超话等级 Lv.4 → Lv.5。
- 当日计数幂等：评论 count=3、已做 2 时第二轮只排 1 条；发帖成功后不再排发帖。

### 工程

- 版本号 `versionCode 37 → 38`、`versionName 0.12.1 → 0.12.2`。
- 门禁：`testDebugUnitTest`（504 例）+ `assembleDebug` + `assembleRelease` + `lintDebug` 全过。
- 研究文档新增 §9（真机实测），并把 N7/N8/N9 三项「未验证」补上结论。

### 已知约束

- 签到后立刻回写快照只在**签到成功**时生效；若服务端签到了但返回失败，仍以服务端为准
  （下次刷新会纠正）。
- 预览按「本轮计划」推算，若运行中前置动作失败导致文案未被消耗，实发可能取到更靠前的
  一条（例如评论全失败时发帖会用到第 2 条）。这是失败路径的固有偏差，预览不为此再模拟。

---

## [0.12.1] - 2026-11-17 — 修互动任务「点了执行什么都不发生」

### 缺陷

- **症状**：任务页点「立即执行一次」后，状态行一直停在「正在执行…」，界面上再也
  没有任何变化，`adb logcat` 里也搜不到该功能的任何日志。默认配置（4 评论 + 2 转发 +
  3 点赞 + 1 发帖）下，评论/转发/点赞按间隔逐条发完，**发帖一条都发不出去**；
  微博里看不到新增帖子，用户无法判断「在等间隔」「在跑」还是「已经挂了」。
- **根因一（发帖被时间预算恒定砍掉）**：预算判断拿「配置的理论间隔」直接和 deadline
  比（发帖默认 5–8 分钟），而节流器 `WeiboThrottle` 对同一个 key 的**首次**调用
  其实一秒都不用等（`lastAt` 为空）。跑到发帖那一步时已耗时约 300 秒，
  `300 + 390 + 30 > 480` 必然触发「本轮已达时间预算」并 `break` ——
  当天第一条帖子永远轮不到。
- **根因二（跑的过程中零可观测输出）**：运行记录只在一轮的 `finally` 里写一次，
  所以执行期间「运行记录」永远是空的；而这张卡片又排在页面第 8 个位置
  （要滑 6 屏），且只渲染一行摘要，失败原因虽已存进 `records` 却没有展示。
- **根因三（目标为空时静默空转）**：超话帖子流拿不到目标时异常被吞成空列表，
  评论/转发/点赞三类动作逐个白等 25–180 秒的间隔，8 分钟过去只留下「0/0」。
- **根因四（全链路无日志）**：`EngageService` / `EngageWorker` / `EngageScheduler` /
  写接口 / 帖子流接口里 `android.util.Log` 出现 0 次，出问题只能靠猜。

### 修复

- **预算按「实际还需等多久」判**：`WeiboThrottle` 新增 `remaining(key, gapMs)` 纯查询，
  预算判断改用它。首次请求不再被误判为「来不及」，发帖能正常执行。
- **实时进度**：`EngageService` 新增可替换的 `onProgress` 回调，逐条把
  「阶段 · 当前动作 · 已完成/总数 · 最近一条结果」推给界面，任务页状态卡实时显示
  （含「等待 N 秒后执行」）；`EngageViewModel` 在 `onCleared` 时解绑。
- **边跑边落盘**：每完成一个动作就写一份草稿运行记录（`finishedAt = 0`，
  界面标「进行中…」），一轮结束再用终态覆盖。
- **运行记录上移并展开明细**：卡片移到状态卡下方，最近一轮直接展开每条动作的
  状态与失败原因（如「评论#2 失败：超话暂无可用互动目标」）。
- **提前终止不再隐藏分母**：被预算或熔断砍掉的动作补记为「跳过」，
  摘要从「发帖 0/0」变为「发帖 0/1」，能看出是被砍掉而不是没计划。
- **目标缺失立即放弃该类动作**：不再逐条白等间隔；帖子流失败的原因随
  `notes` 一起回到界面。
- **补日志**：统一 TAG `WcmEngage`（`adb logcat -s WcmEngage`），覆盖阶段、逐动作
  结果、排期入队、后台补跑的异常。

### 工程

- 单测 496 → **504**（新增 `EngageDiagnosticsTest`：节流剩余时间、进度行格式、
  摘要分母、状态标签）。
- `app/build.gradle.kts` 增 `testOptions.unitTests.isReturnDefaultValues = true`：
  `:domain` 里用 `android.util.Log` 后，JVM 单测会因 android.jar 桩抛
  「not mocked」，开启后按默认值返回。
- 门禁：`testDebugUnitTest` + `assembleDebug` + `assembleRelease` + `lintDebug` 全过。
- 版本号 `versionCode 36 → 37`、`versionName 0.12.0 → 0.12.1`（覆盖安装需要递增）。

### 已知约束

- 单轮 8 分钟预算不变：动作多的时候仍会分多轮完成，这是刻意的（超过 WorkManager
  的 10 分钟会被系统掐断，且掐断时不写运行记录、不回写换发 Cookie）。
- 发帖仍排在最后，避免前面被中断时白占发帖名额；预算够不够现在按真实等待计算。

---

## [0.12.0] - 2026-11-16 — 超话互动任务：按设定次数自动评论 / 转发 / 点赞 / 发帖

底栏新增第 5 个「任务」页。用户授权并已登录后，对**指定的一个超话**按设定次数
自动完成互动，用于超话经验任务。**默认发帖不逐次确认**，因此首次开启必须确认风险声明。

### 新增

- **任务页**：选择执行账号（当前选中）与目标超话（从已关注列表里选，未关注会明确拒绝）、
  四类动作各自次数、免打扰时段（默认 0–7 点不执行）。
- **执行方式由开关控制，默认关闭**：任务页「执行时间」里有一个「打开 App 时自动执行」开关，
  **默认关**。开着才是「打开 App 时若今天还没成功跑过就自动跑一轮」；关着则完全不自动执行，
  只能在任务页点「立即执行一次」。开启任务 ≠ 允许它自己动，这是两条独立的授权。
- **文案库**：支持手动录入与**批量粘贴导入**（空行分段 / 一行一条 / 自定义分隔符），
  自动剥离行首序号、批内与库内去重、长度校验，并对多链接、多提及、疑似广告词给出提示
  （只提示不拦截）。文案支持 `{topic}` `{date}` `{date_cn}` `{seq}` `{time}` `{video}` 占位符。
- **发帖预览**：任务页实时显示**下一条将要发送的完整正文**与字数，
  并可「换一条看看」。预览与真正提交走同一个组装函数，二者逐字节一致。
- **发帖记录（台账）**：每条记录保存**最终提交的完整正文快照**、成功时的微博 mid、
  错误原因，可按日期回看、复制正文、跳转微博查看。
- **运行记录**：每轮一行摘要（评论 3/4 · 转发 2/2 · 点赞 3/3 · 发帖 1/1）与终止原因。
- **发帖正文**：正文 + 可选「视频：链接」行 + `#超话名#`，固定顺序组装；
  视频链接**只作为文本**，不上传、不校验域名。

### 安全与边界

- **首次开启需勾选风险声明**：内容会公开发布、发出后需本人到微博手动删除、
  平台可能因自动化发布限制账号。去掉逐次确认后，这是唯一一次事前知情。
- **结果未知时锁死当日发帖**：发帖请求超时 / 断网 / 5xx 时，客户端无法自证是否已发出，
  该记录进入「结果未知」状态并**暂停当日发帖**，必须由用户到微博确认后，
  在发帖记录里点「已确认发出 / 确认未发出」才能解锁 —— 宁可少发一条，也不重复发。
- **遇身份验证一律停止**：出现验证码 / 二次验证时任务停下并要求人工在微博 App 内完成，
  不做任何绕过（不伪造指纹、不换 IP、不重放）。
- **单独存储**：互动任务的配置、文案、计数与台账存在独立文件
  （`wcm_engage`），不写进账号表，升级不会影响既有账号数据。
- **软约束提示**：评论每日仅前 4 条计经验、转发仅前 2 条、**点赞不产生超话经验**、
  发帖本身不加分（需被他人评论），超出部分会明确提示但不阻止。

### 已知边界

- **不抓取百度输入法圈子**：该圈子没有公开接口，只能由用户自己复制文案后粘贴导入，
  应用不联网获取任何第三方文案。
- **不做固定钟点定时**：开启任务后不会在后台自行唤醒，需要打开 App（或手动点「立即执行一次」）才会执行。
  这是刻意的：WorkManager 的定时在国产 ROM 上经常被静默掐掉，与其"设了不跑"不如不给假承诺。
- 仅支持**单账号**（当前选中的账号）与**单个超话**，不做多账号批量。

### 评审修正（同版本内）

发版前做了一轮全量代码评审，以下问题在同版本内修掉，未单独发版：

- **超话 ID 口径错位**（严重）：超话列表给的是去掉 `100808` 的 hash，而写接口的
  `topic_id` 与帖子流的 `flowId` 都要求完整 containerid。修复前发帖不会归属超话、
  帖子流拿到空列表。现在统一由 `EngageSchedule.topicContainerId()` 归一，
  配置读取时也自动补前缀（老数据不用重选超话）。
- **手动「立即执行一次」必失败**：`viewModelScope` 默认在主线程，而写接口全是 OkHttp
  同步 `execute()`，会直接抛 `NetworkOnMainThreadException`。现在 `EngageService`
  内部统一切到 IO，自动与手动两条入口行为一致。
- **互动目标数量算错**：原来按三类动作的**最大值**取目标，默认配置（4 评论 + 2 转发
  + 3 点赞）只取 6 条，后面的点赞全部落空。改为**次数之和**。
- **单个动作被熔断却终止整轮**：`ABORT_ACTION` 原本直接 `break`，等级不足挡住评论时
  转发/点赞/发帖也一起不跑；现在只跳过该动作的剩余部分。
- **确认「已发出」后当天还会再发一条**：原来只释放预占、不计数。现在确认发出走
  `commitSlot`（计数 +1 并刷新 `lastPostAt`）。
- **台账同日互相覆盖**：序号改为按当日已完成数接续，同一天第二轮的记录不再覆盖第一轮。
- **请求途中被杀会永久卡死当日发帖**：发帖前先落一条 `UNCERTAIN` 占位台账，
  进程被杀后用户仍能在「发帖记录」里收敛。
- **长轮次被系统掐断**：新增 8 分钟单轮时间预算（随动作间隔一起估算），主动收尾；
  后台任务改用 `KEEP`（`REPLACE` 会取消正在跑的那一轮）并加网络约束。
- **「发帖前需要我确认」开关真正生效**：打开后发帖只生成 `AWAITING_CONFIRM` 记录，
  在「发帖记录」里点「确认发送」才真正发出，走与自动发帖相同的预占/收敛路径。
- **评论/转发不再原样发出占位符**：`{topic}` 等会先渲染；超过 140 字的评论按平台限制
  跳过并给出原因（不截断），界面也有对应提示。
- **收尾逻辑移入 `finally`**：异常或取消时，换发 cookie 与运行记录不再丢失。
- **超话列表改懒加载**：进入任务页才拉，不再每次冷启动白发十几页请求。
- **清除任务数据加二次确认**；顺带清掉 `feedPages` / `deferred` 等从未使用的死配置。

---

## [0.11.0] - 2026-11-15 — 持久登录加固：Cookie 加密落盘、登录墙判死、ALC 免密码重登

依据 `docs/research/weibo-persistent-login.md` 的诊断结论做的四项改动，**行为等价性优先**：
存量账号不需要重新登录，老数据可读。

### 安全

- **Cookie 改为加密落盘**：账号表里的 `cookie` 字段在序列化时即用 Android Keystore
  AES-256-GCM 封存（`v1:<iv>:<ciphertext>`），磁盘上不再有明文 `SUB=`。
  与账号密码用**不同的 key alias**（`wcm_secret_key_v1` / `wcm_credential_key_v1`），
  互不连累。加密失败时降级明文并打 warn 日志——宁可退化也不能让"登录成功却存不上"。
- **升级首次启动一次性全量迁移**：`AccountStore.migrateToSealed` 在 IO 线程把存量明文
  整表重写为密文，写完回读校验 uid 与 cookie 一致，不一致就回滚成原串。
- **登录成功后清空 WebView 的 Cookie 库**：此前那份明文 cookie 会长期留在
  `app_webview/Default/Cookies` 里（删账号也不清），现在会话入库后立即
  `removeAllCookies + flush`。
- **探活结果缓存不再存明文**：`WeiboAuthApi.verifyCache` 改为按 SHA-256 摘要命中，
  内存里不再长期躺着一整串凭据；命中时用调用方传入的 cookie 回填（语义等价）。
- **ALC 重签的跳转地址过白名单**：`sso/login.php` 返回的 `location.replace` 目标与
  `setCrossDomainUrlList` 的 `arrURL` 完全由服务端决定，而这一路请求携带 `ALC`。
  现在只放行「https + 微博域 / 新浪护照域」（与 WebView 导航白名单同口径），
  其余一律拒绝，避免被开放重定向把票据带去第三方主机。

### 新增

- **ALC 免密码重登（路线 E）**：`WeiboAlcLogin` 用 `ALC` 走
  `sso/login.php?useticket=1` 换一套新会话，**不使用、也不保存微博密码**。
  重登弹窗新增一个 ALC 输入框，可"只填 ALC"保存。有密码时仍优先走账密（能力更全），
  没密码但有 ALC 时自动改走重签；两者都没有才算"无凭证"。
- **账号行记录 `alcAt` / `cookieDomains`**（后者是从 Set-Cookie 学到的域映射，仅作诊断，
  当前不参与 cookie 过滤——m 站实测接受跨域 SUB，按域裁剪会引入回归）。

### 修复

- **假在线（登录墙漏判）**：此前只认 `login=false` 与 `ok=-100`，微博掉登录时常见的
  「200 + 访客页 HTML / 302 到 signin」会被当成正常响应。现在 `WeiboHttp` 增加了
  登录墙识别（`looksLikeLoginWall` / `isLoginLanding`），命中后抛带 `loginWall` 标记的
  异常，签到与后台保活据此判死；其余异常（超时、5xx、429/432）仍然只记原因、绝不判死。
- **重登失败不再误标失效**：`AutoRelogin` 失败时按"是否已过 EXPIRED"决定并保持
  `cookieDead`，避免一次网络抖动把还能用的账号标红（逻辑收敛到 `attemptLogin`）。
- **uid 取不到时不再静默退出**：登录成功后若读不到 uid，页面停住并给出可点重试的说明，
  不再直接 Toast + 关闭（此前用户以为登录成功，实际一条记录都没存，cookie 只悬空在 WebView）。

### 工程

- 新增会话对象 `WeiboHttp.WeiboSession`：超话列表、超话详情、签到、验签重试统一走它，
  **响应里的 `Set-Cookie` 会被逐条收下**（此前只有探活会合并），整批结束回写账号。
- 新增 `AccountPort.updateCookie`，把"任务内的换发回写"收敛成一个入口。
- 新增 16 个 JVM 单测（`PersistentLoginTest`）：ALC 解析、登录墙判定、会话合并、
  加密序列化契约（含明文/密文混表、解密失败降级）。
- 明确写入代码注释：**永不调用** `sso/updatetgt.php` + `sso/crossdomain.php` 那条
  "续期链"——社区认证态实测显示调用后 5 秒原凭证即失效，且不会换回新 SUB。
- **文档与注释整理**（重构后收口）：
  - 删除 6 份描述已被重构推翻的文档：`ui-system-v0.7.md`（自述废弃）、
    `ui-refresh-rationale.md` / `qa-report-ui-refresh.md`（按已删除的 `*Fragment.kt`
    与布局 XML 出结论）、`ui-preview.html`（Compose 前的「三屏」对照稿）、
    `code-review-2026-10-30.md` / `code-review-2026-11-01.md`（重构前代码的审查，
    由 `refactor-audit-2026-11-15.md` 取代）。
  - `docs/architecture.md` 重写为「当前结构说明」：模块划分、依赖门禁、状态与并发、DI、
    **不变量清单**、「加新功能往哪放」。原混在里面的构建基线与真机验证流水账
    拆到新增的 `docs/verification.md`。
  - `README.md`：依赖方向更正为 `app -> domain -> core` / `app -> data -> core`；
    文件清单删掉 5 个已不存在的 `*Activity.kt`，改按 `Tab/Screen/Ui/ViewModel`
    四类命名约定组织；新增「文档索引」。
  - `app/build.gradle.kts`：`defaultConfig` 里 0.9.1→0.10.1 的巨型版本注释收缩为
    按大版本分组的三行摘要（详情指向本文件），过期注释（"Phase 0 先验证 R8 再引入 Compose"、
    "后续逐屏替换 findViewById"）按现状改写。
  - `:app` 层 24 个此前没有文件头注释的文件补上说明；修正 6 处指向已不存在的
    `*Fragment` 的注释。
  - 设计/调研文档补「代码位置已随 0.10.0 迁移」的对照表，不再让人按旧路径找代码。
- **核查了三个"看起来没人用"的依赖，结论是都删不掉**：`androidx.fragment:fragment-ktx`、
  `androidx.recyclerview:recyclerview`、`androidx.viewpager2:viewpager2` 在全量 Compose 化后
  源码零引用，但 material / appcompat 的 POM 里声明的传递版本分别是 fragment 1.5.4 /
  recyclerview 1.0.0 / viewpager2 1.0.0 —— 删掉它们不会从 APK 里消失，只会把版本退回 2018–2022
  年的老版本。三者已在 `app/build.gradle.kts` 上标注为**版本钉并说明不可删的原因**，
  避免下次清理时又被当成死依赖删掉。
- **`WcmTheme` 从 `SettingsScreen.kt` 抽到独立的 `Theme.kt`**：主题挂在设置页文件下是
  职责错位。抽离后类注释写清了三件事：令牌唯一来源是 `colors.xml` + `values-night/colors.xml`；
  为什么两个 `ColorScheme` builder 的字段一模一样却都要留；以及**故意不映射
  `error` 系列**的原因（Compose 页出错语义直接取 `R.color.danger*`，改用
  `colorScheme.error` 会拿到 M3 默认红）。行为零变化。
- **修 lint 配置漏关规则**：四个模块的注释都写着「有更新版本可用不是代码缺陷」，
  但只 `disable` 了 `NewerVersionAvailable` / `AndroidGradlePluginVersion`，
  真正触发提示的 `GradleDependency` 没关，`core`/`data`/`domain` 长期挂着 11 条噪音。
  补齐后四模块 `lintDebug` 均为 **0 errors / 0 warnings**。
- `SecretBox` 的 ALC 读写改用 KTX 的 `edit { }` 扩展（原 `edit().putString().apply()`），
  语义相同（`edit {}` 默认 `commit = false`，即 `apply`）。清掉最后 2 条 `UseKtx` 警告。

### 已知边界

- 游客身份（`GuestSession`）的 cookie 仍是明文缓存，属 L1 免登录身份、不能代表账号操作，
  本次未改；面板同步（`PanelApi`）仍以 JSON 明文 POST cookie，内网 http 场景仍有暴露面。
- 抓图链路（`WeiboPostApi` / `WebAjax`）尚未接入会话对象，仍用字符串 cookie。

---

## [0.10.1] - 2026-11-15 — 修「浏览博主」列表一直报 NetworkOnMainThreadException

### 缺陷

- **症状**：进入「浏览博主」，点「载入」（或换博主、触底翻页）后底部弹
  「列表请求失败：NetworkOnMainThreadException」，页面中间停在
  「没有拉到微博（UID 是否正确？）」—— 无论 UID 对不对、账号是否登录，永远拉不到列表。
- **根因**：`BrowsingViewModel` 的两处编排（`startBrowse` / `loadMore`）用
  `viewModelScope.launch { }` 启动，而 `viewModelScope` 默认调度器是
  `Dispatchers.Main.immediate`；`resolveUid` / `pickCrawlCookie → verify` /
  `fetchUserName` / `fetchUserPosts` 全是 OkHttp 的同步 `execute()`，
  Android 在主线程发网络会直接抛 `NetworkOnMainThreadException`。
  异常被外层 `catch` 接住后按 `e.message ?: simpleName` 显示，于是就有了这条提示。
  探活结果有 90 秒缓存，所以这个异常**看起来只在列表请求上出现**：
  `pickCrawlCookie` 命中缓存时不发请求，真正撞上主线程限制的是第一次翻页。
  `GalleryViewModel` / `PostPickViewModel` / `TopicViewModel` 等其它编排都写了
  `Dispatchers.IO`，只有这一页漏了。
- **修复**：两处启动点显式指定 `Dispatchers.IO`；coroutine 内部的 UI 更新本来就
  全部经 `withContext(Dispatchers.Main)`，因此不需要额外搬家。

### 工程

- **全仓同类排查**：把 app/domain/core 三层的网络与磁盘调用点逐个对了一遍线程上下文 ——
  `HomeViewModel` / `TopicViewModel` / `GalleryViewModel` / `GalleryBrowseViewModel` /
  `PostPickViewModel` / `ImagePreviewViewModel` / `RemotePreviewViewModel` /
  `LoginWebViewActivity` 全部走 `AppScope`（IO 作用域）或显式 `launch(Dispatchers.IO)`；
  三处 Compose 缩略图 `produceState` 也都包了 `withContext(Dispatchers.IO)`；
  缩略图/大图下载（`RemoteThumb`）与图片解码都在 `io` 分派器里。**只此一处遗漏**。
- 顺带把两处 `catch (e: Exception)` 补上 `CancellationException` 先行重抛：离开页面
  属于正常取消，不该被记成一条「列表请求失败」。
- 版本号 `versionCode 33 → 34`、`versionName 0.10.0 → 0.10.1`（覆盖安装需要递增）。
- 无数据格式变更：抓取索引、账号表、抓取设置、已抓标记全部沿用，可直接覆盖安装。

---

## [0.10.0] — 架构现代化落版（行为不变）

> 从 0.9.18 覆盖安装即可，**不需要重登、不需要重设目录、抓取索引与「已抓」标记全部保留**。
> 版本号跳过 0.9.19，是为了把「行为等价但工程结构已变」这条线单独标出来。

### 可用性修复（重构过程中发现的回退）

- **无障碍播报补齐**：浏览页小图上的「已抓取」小勾、超话等级徽章、超话行展开/收起
  状态，都会进入 TalkBack 的朗读内容（此前只画了视觉标记）。
- **全屏大图加载失败有提示**：选图页长按看大图时，取图失败（风控 / 超 12MB / 断网）
  不再只留一块黑屏，恢复旧版的「大图加载失败」提示。
- **待签角标超过 99 显示 `99+`**，不再把底栏图标挤变形。
- **返回列表页恢复滚动位置**：浏览博主 / 选图 / 图库浏览三页此前记录了首可见项却
  无人消费，从子页返回会跳回顶部；现已接回。

### 工程

- 版本号 `versionCode 32 → 33`、`versionName 0.9.18 → 0.10.0`（覆盖安装需要递增）。
- **依赖倒置完成**：`:domain` 不再依赖 `:data`。端口（`AccountPort` / `CrawlSettingsPort` /
  `TopicCachePort` / `PanelPort` / `CredentialPort`）定义在 `:core`，实现在 `:data` 的
  `PortAdapters.kt`，由 `:app` 的 `DomainModule` 装配；`CheckinService` /
  `AccountMaintenanceService` / `AutoRelogin` / `CrawlEngine` / `CrawlSaver` /
  `TimelineCrawler` / `AlbumCrawler` 全部由 `object` 改为构造注入。CI 增加依赖门禁，
  防止 `project(":data")` 被加回 `domain`。
- **无状态代码下沉 `:core`**：微博客户端（HTTP / 接口 / 解析 / 游客身份 / 账密登录）、
  NDJSON 索引、SAF 目录、Live→GIF、图片地址构造、Cookie 有效期全部移到共享内核。
  `:data` 只保留需要 `Context` 的本地状态（账号表、抓取设置、超话缓存、面板设置、凭证库）。
- `proguard-rules.pro` 补 `-keep class com.wcm.checkin.CheckInWorker`：WorkManager 把
  worker 类名以字符串存进 `work.db`，升级后要按类名反射实例化旧任务。已用 release 包的
  `mapping.txt` 验证该类名确实未被混淆（`HomeViewModel` 等同批类已正常改名为 `n6.c8`）。
- **4 个 Gradle 模块**：`:app`（UI/Worker）、`:domain`（签到/抓取/保活/重登服务）、
  `:data`（账号表/抓取设置等需要 `Context` 的本地状态 + `PortAdapters.kt` 适配器）、
  `:core`（模型、纯算法、端口接口、微博客户端、文件原语、应用级协程）。
  依赖方向 `app -> domain -> core` / `app -> data -> core`（domain 不依赖 data）。
- **拆分大文件**：`WeiboApi`（1114 行）→ Http/Auth/Topic/Post/ImageUrl；
  `Crawler`（1681 行）→ CrawlEngine/CrawlSaver/PostAssets/AlbumCrawler/TimelineCrawler；
  `AccountStore`（933 行）→ 账号表 + PanelSettings + CrawlSettings。
- **前后台共用服务**：签到编排从 HomeFragment 抽到 `CheckinService`；
  探活/补昵称/面板同步从 HomeFragment 与 Worker 收敛到 `AccountMaintenanceService`。
- **Hilt + HiltWorkerFactory**：`@HiltAndroidApp`、`@HiltWorker`，关闭 WorkManager 默认初始化。
- **抓取单闸门类化**：`CrawlRunner` object → `CrawlService`，由 Hilt `@Singleton` 注入。
- **设置页 Compose 试点**：`ComposeView` + `@HiltViewModel`；新增 Material3 `WcmTheme`
  （使用 `colors.xml` 品牌令牌，与 XML 页面一致）。
- **首页/超话/图库/图库浏览 Compose**：Hero、账号列表、Cookie 卡、日志卡、超话筛选/
  排序/详情、抓取目标菜单/进度、`LazyVerticalGrid` 图库网格与多选均改为 Compose；
  旧 XML 与 RecyclerView 适配器删除。
- **浏览/选图/预览 Compose**：浏览页卡片 + FlowRow 小图、选图页两列网格、
  本地/远程全屏预览 `HorizontalPager`（`ZoomableImageView` 通过 `AndroidView` 复用）。
- **超话/图库 ViewModel 化**：`TopicViewModel` / `GalleryViewModel` 接管编排与状态，
  Fragment 只剩 ComposeView 与目录 launcher；切 Tab 保留筛选/展开/日志/进度。
- **导航壳 Compose**：`MainActivity` 改为 Navigation Compose + `NavigationBar`，
  四个 Tab 全部纯 Compose；Home/Topic/Gallery/Settings Fragment、`activity_main`、
  `bottom_nav`、`LogPanel` 全部删除；ViewModel 挂 Activity 作用域。
- **首页 ViewModel 化**：签到/同步/重登/超话清单/日志/昵称补拉迁入 `HomeViewModel`，
  对话框与页面跳转由 Compose 壳桥接。
- **全页面 route 化**：图库浏览/浏览博主/选图/本地预览/远程预览从 Activity 改为
  NavHost route，对应 ViewModel 接管编排；仅登录 WebView 保留独立 Activity；
  旧 `activity_*.xml` 只剩登录页。
- **资源清理**：删除迁移后无引用的 18 个 drawable、14 个 string、2 个 color、
  23 个 dimen；release APK 3.63MB。
- **UI 与 data 解耦**：图库浏览/超话清单/设置页改用 UI 模型与布尔事件，
  Compose 页不再直接依赖 `GalleryFiles`/`WeiboTopicApi`/`PanelUrl`（登录页除外）。
- **预览修复**：翻页后旋转保持当前页；图库格子补文件名 contentDescription。
- **模拟器冒烟（2026-11-14）**：首页/超话/图库/图库浏览/设置/登录/浏览页正常；
  超话筛选排序详情、图库多选、预览翻页均已走查；设置页深浅色、开关持久化、
  面板地址校验均通过；强制触发 WorkManager 后 `CheckInWorker` 由 Hilt 实例化并返回 SUCCESS。
- **ViewBinding 全量落地**：首页/超话/图库/浏览/选图/预览/登录等界面去掉手写
  `findViewById`（`LogPanel` 的通用 host 除外），Fragment 在 `onDestroyView` 清理 binding。
- **首页 Hero Compose**：进度环/待签数/pill/一句话结论改为 `HomeHeroCard`。
- **首页账号列表 Compose**：账号行、头像 tone、状态 chip、⋮ 菜单与空态迁到 Compose；
  `WcmTheme` 补齐 M3 容器色，菜单/卡片不再被品牌色 tint。
- **首页 Cookie 卡 Compose**：卡头 pill、提示、逐账号有效期、配置入口迁到 Compose。
- **首页日志卡 Compose**：收起摘要、展开终端窗口、贴底跟随迁到 Compose。
- **首页对话框 Compose**：账号删除确认、超话清单（勾选补签/查看全部）、重登凭证迁到 Compose。
- **首页 Compose 化完成**：Hero/账号/Cookie/日志/菜单/对话框全部 Compose，Fragment 只保留编排。
- **release 开启 R8/资源收缩**：APK 6.55MB → 3.55MB（含 Compose 运行时）。
- **数据零迁移**：SharedPreferences 仍是 `wcm`，索引/游标/keystore/签名格式不变。
- 验证：315 个 JVM 单测 / 0 failures；`assembleDebug` / `assembleRelease` 通过。

详见 [`docs/architecture.md`](docs/architecture.md)。

---

## [0.9.18] - 2026-11-14 — 预览时标出「这张已经抓过」

### 新增：浏览页小图 / 大图 / 选图页统一显示「已抓取」

- **小图右下角一个小勾**（14dp）：这张图已经在相册里了，不用点开、也不用翻图库去对。
- **卡片元信息**补一句「已抓 3 张」：这一帖可见的图里有几张已经抓过，一眼看出还差多少。
- **大图预览**顶部计数变成「3 / 9 · 已抓取」：翻页时逐张告诉你在不在相册里。
- **选图页**同样在右下角打勾（与左下角的 LIVE/GIF 徽标错开）：挑图时不用凭记忆判断
  「这张是不是已经抓过了」。
- **判定依据**是抓取索引里的落盘记录（`f` 记录的 picId）与帖终态，**不是文件名猜的**；
  索引里的 pid 就是缩略图 URL 的文件名，所以 URL 也能反查（`WeiboApi.pidFromImageUrl`）。
  Live 动图与被删图之后索引回退的情况同样跟着索引走。

### 工程

- 新增 `CrawlMarks`：把索引解析成「已落盘 picId + 已完成帖 id」两份集合后立刻放掉索引
  （几十万条索引常驻内存要几十 MB，而预览页只需要两个布尔），按索引文件 mtime 失效重读，
  超过 32MB 的索引直接跳过标记（宁可少标，不拖慢预览）。
- `CrawlIndex.closeReadOnly()`：只读用法不 flush、不重写「待重试」提示 ——
  拿加载时的旧快照回写会把并发抓取刚算出的数字盖旧。
- 单测 309 → 312（`pidFromImageUrl` 3 条：基名与大小写 / 查询串与片段 / 空值与无扩展名降级）。

---

## [0.9.17] - 2026-11-14 — 浏览页改小图能点开大图、增量抓取记住走到哪

### 修复：浏览博主的预览图是一条「长方形色带」，看不出图是什么

- **根因**：卡片里的图是「一行三等分的正方形格子 + `CENTER_CROP`」。格子只有
  屏幕三分之一宽，宽图要填满正方形就只能裁切 —— 一张横构图的照片被裁成一条色带，
  用户根本认不出拍的是什么。裁切布局本身没算错，是「用大格子看小图」这个前提错了。
- **改法**：格子改成 **56dp 小图**（`browse_thumb_size`）+ `FIT_CENTER`，
  整张画面按比例缩进格子里；加载中显示 `bg_thumb` 的占位底色，不再是空白方块。
  列数按可用宽度算（手机 5 列、平板能到 8~9 列），超过 9 张仍显示「+n」格。
- **点小图看大图**：新增 `RemotePreviewActivity` —— 黑底 ViewPager2 左右翻阅整帖、
  双指/双击缩放，计数以「第几张 / 共几张」显示。大图地址由
  `WeiboApi.fullFromThumb` 把缩略图的尺寸段换成 `large`（`orj360` 放大只会是糊图），
  失败时回落原缩略图；解码并发限 2，页回收即取消，避免 2MB+ 大图连滑 OOM。
- **交互分工**：点小图 = 看大图，点卡片 = 进选图页，长按卡片 = 多选；
  多选态下点小图等同点卡片（勾选整帖），不会在多选途中跳走。
- **同一口径的顺带统一**：选图页（点卡片进去那页）的 2 列格子也从 `centerCrop`
  改成 `FIT_CENTER`，整张图缩在格子里，同样不再被裁掉两边（卡片底色本来就是
  占位色，留白不刺眼）。
- 单测 301 → 309（`fullFromThumb` 4 条：尺寸段替换 / http 升级 / 查询串保留 / 异物拒绝；
  `AlbumMemo` 4 条：编解码 / 空 mid / 缺年月 / 首个分隔符切分）。

### 改进：增量抓取记住「上次抓到最后一条微博」，不再每轮重扫前面

- **现象**：相册模式（默认）每轮「补新」固定从墙顶扫 2 页，逐条查索引进而跳过，
  没有新帖时也一样 —— 等于每轮都把已经抓过的几条重新枚举一遍。
- **改法**：每轮把补新走到的最深一条记成 `mid|yyyy-MM`，按 **相册目录 + uid**
  双键存档（`crawl_album_last`）。下一轮翻墙碰到这条就**不再往更旧的页翻**：
  它前面的都抓过，日志写明「记得上次抓到最后一条（2025-11），本轮从它之后接着抓」。
  但**当前页仍要看完** —— 相册模式没有独立的 RETRY 阶段，本页里上次失败的帖
  只能靠这一遍再走一次（已终态的帖只花一次索引查询，不取详情、不重下）。
  全量扫描**刻意不用**这个记忆（它的语义就是从源头重新枚举），已抓过的帖在索引里
  仍是终态，不会重复下载。
- **安全边界**：
  - 只有**整页都走完**才推进记忆。本页被预算/停止打断时保留旧值 ——
    游标停在页首、记忆却推到页中，会让同页剩下的 mid 被永久跳过。
  - 补新停在记忆那一页**不等于**历史已走完：补历史照跑（墙下面还没走过的）；
    历史游标也不会被补新的页首游标（空串）覆盖掉 —— 那会把它整段抹回墙顶。
  - 记忆里的帖被删时自然命中不了，退化为照常翻页，正确性不变。

---

## [0.9.16] - 2026-11-13 — 账号行状态改答「今天签了吗」

### 修复：chip 显示「已签 7 / 待签 0」，同一行却写「尚未签到」

- **根因**：账号行第一行直接显示账号表里的 `lastResult`（本机最近一次签到小结），
  空串就写「尚未签到」。而 `lastResult` **只在「本机真的发起过签到」时才写** ——
  打开 App 时的自动刷新超话、点「刷新超话」、点按行查看清单都只更新超话快照，
  不碰它。于是「今天 7 个超话一个不剩地签完，但本机这个号没签过」（上一次会话签的 /
  另一台设备签的 / 面板签的）就会出现这一行自相矛盾：chip 说签完了，文字说尚未签到。
- **改法**：第一行改答「今天签了吗」，证据按权威度取 —— 今日超话快照（来自微博）
  → 今天写的本机小结 → 更早的小结（明确标注「上次」并带上日期）→ 尚未签到。
  快照已知且全部签完显示「今日已全部签到 · 7/7」，还有未签显示
  「今日已签 4/7，还有 3 个未签」；chip 与文字从此同源。
- **跨天不再冒充今天**：账号表新增 `lastResultAt`（小结写入时刻），旧版数据没有这个
  时间戳的一律按「时间未知」处理、显示为「上次：…」，不会把昨天的小结摆成今天的结论
  （与超话快照的 `freshToday` 同一口径）。
- **合并写回不再用空串覆盖已有小结**：`mergeSave` 的 `lastResult` 规则从
  「锚点新的一侧胜出（哪怕是空串）」改为「空串不算结论，两侧都有值时取锚点新的一侧」，
  时间戳跟着被采纳的那一份走。任务开始前的旧快照不会再抹掉刚落盘的结果。
- 单测 289 → 301（新增 `AccountStatusHeadTest` 8 条 + 账号表时间戳/合并 4 条）。

## [0.9.15] - 2026-11-13 — 账号密码自动重登 + 有效期口径修正

### 新增：Cookie 失效 / 临期时用账号密码自动重登（默认开启）

- 设置页新增「账号密码自动重登」总开关（默认开）；账号行 ⋮ 菜单新增
  「账号密码 / 自动重登」：保存 / 删除凭证、查看重登状态、手动「立即重登」。
- 凭证用 Android Keystore 的 AES-256-GCM 加密后存本机，每账号一条；解密失败判
  「凭证无法读取」并暂停，绝不降级明文；日志与错误信息只有固定文案 + `retcode`。
- 只在 Cookie 被判失效或临期时触发，探活健康时不登录；成功后整份替换 Cookie，
  并记录真实登录时间与服务端声明到期。
- 失败原因可见并分类：密码错误 / 验证码或二次验证 / 风控 / 网络 / 新 Cookie 未通过校验 /
  凭证不可读。密码错与验证码类立即暂停、提示人工扫码；24 小时最多 3 次，
  失败 6 小时起按 2 倍递增、封顶 24 小时退避，连续失败达上限同样暂停。

### 修复：有效期把「同步时间」当「登录时间」

- 寿命只从真实登录时刻（`SSOLoginState` / 本次登录）或微博真正换发关键凭据
  （SUB / SUBP / SCF / SSOLoginState / ALF）起算；同步、探活只更新展示字段，不再续命。
- 服务端声明到期（Set-Cookie Expires/Max-Age 或 ALF）与本地推算（真实登录 + 7 天）
  分开展示、判定取更早者；旧数据缺真实登录时间时明确标注「按同步时间估算」。
- 探活失败（网络 / 风控）不再误判为 Cookie 失效；失败原因写进账号状态行。
- 单测 261 → 289。

### 修复：签到成功后账号信息区仍显示「尚未签到」

- 首页账号行有**两个**签到状态来源：「已签 / 待签」chip 读超话快照（`TopicStore`），
  下面那行状态读账号表里的 `lastResult`。在「超话」页单条签到成功后只更新了快照，
  没写 `lastResult`，于是同一次签到后出现「提示签到成功 + 已签 7 / 待签 0」
  与「尚未签到」并排的矛盾。现在签到成功会按快照的最终口径补写状态行
  （`已签 7/7 · 22:04`），两处来自同一次结果。
- 首页整轮签到的小结改为**当场落盘**：原先只写进内存快照、等收尾合并写回，
  而签到途中探活已经把库里的时间锚点推到了快照之后，合并规则「锚点新的胜出」
  会把快照里刚算出的「签到 7/7」丢掉 —— 状态行同样停在「尚未签到」。
- 合并兜底：库里该账号的 `lastResult` 还是空串时，收下快照那份，
  不再因为锚点更晚就把「空」当成最新结论（只做「空 → 非空」，不覆盖已有结果）。

## [0.9.14] - 2026-11-01

### 修复：浏览博主抓图的预览图全空白 / 长按大图「加载失败」

- **缩略图不再一片空白**：微博图床（sinaimg）对「浏览器型 UA 且不带 Referer」的请求一律
  回 403，响应体是一段约 150 字节的 HTML —— 解码器拿不到图，九宫格就停在占位色上。
  预览图下载以前只发了 UA，于是浏览页缩略图 100% 空白、长按大图 100% 弹「加载失败」；
  现在补上 `Referer: https://m.weibo.cn/`（抓取内核用的是非浏览器 UA，所以同样的图它一直能下，
  差异只在 Referer 上）。
- **长按大图不再被自己的体积闸门拦掉**：缩略图与大图共用一份 256KB 上限，而 CDN `large`
  （orj960 量级）实测单张 2MB+，修好 403 之后仍会被判「加载失败」。现在按尺寸分档
  （缩略图 1.5MB / 大图 12MB），并改成边读边卡上限，不会把一个巨大的响应整个读进内存再丢掉。

### 改进：预览图改成「可见才加载、按顺序、少量」

- **进浏览页不再一次压上百个请求**：首屏只拉 1 页列表（筛完不足 3 条才补第 2 页），
  卡片进入可见区才发起缩略图请求、滑出即取消；卡片内的九宫格按顺序一格一格加载，
  不再 9 格并发。滚动时是「一屏一屏、一格一格」地出现，下拉再续。
- **选图页同一口径**：格子进入可见区才加载、回收即取消。勾选一次会整表重绑，
  现在 URL 没变就不清图、不重发 —— 已显示的图不会闪一下再排队重下。
- **滑回来接着拉**：滑出可见区会取消未完成的那一格，但记住断点，滑回来从下一格接着走，
  不会把整卡重新排一遍队。

### 工程

- 新增 `RemoteBytes.readBounded`：从响应流边读边卡上限，不信任 `Content-Length`
  （CDN 可能不给长度、也可能给的与真实体积不符，旧写法在这种情况下是无上限读，OOM 入口）；
  超限整张失败而不截断 —— 半张 JPEG 解码出来是一张灰图，比占位色更像 bug。补 7 条单测。
- **发版流水线自动化**：新增 `.github/workflows/release-apk.yml` —— 推 `v*` tag 即构建
  签名 release APK 并自动发布 GitHub Release（附件 `wcm-checkin-<版本>-release.apk`），
  发布说明直接取本版 CHANGELOG 小节，不用再手打包、手传附件。tag 与 `versionName` /
  CHANGELOG 小节不一致、或缺签名 Secret 时直接失败，避免发出装不上的包；
  日常 push 的构建闸门仍是 `build-apk.yml`。也可在 Actions 页面手动 Run workflow
  空跑一遍（默认只出产物不发 Release），改完流水线先验证再打 tag。
- 单测 254 → 261；编译 0 告警（主源码 372 个 class）。

---

## [0.9.13] - 2026-11-01

2026-11-01 全项目复审后的修复批次，共 56 条（P0×4 / P1×16 / P2×36 / P3×15，逐条根因见
`docs/review/code-review-2026-11-01.md`），外加两轮独立复审追加的 7 条回归修复。
这里只列用户可见的变化。

### 修复：抓取正确性（增量 / 历史 / 全量 / 勾选）

- **相册抓取不再吞掉整页**：单轮上限（40 条 / 20 分钟）或用户点停止导致本页没走完时，
  以前游标照样推进到下一页，本页剩余微博再也不被访问；现在游标停在本页起始位置，下一轮接着抓。
- **抓详情失败的帖会进「待重试」**：详情接口 432 / 超时 / `ok:-100` 的帖以前根本不进索引，
  断点按「页」推进后它落进已覆盖区间，增量永远补不回来且日志一切正常；现在记一条语义未知的可重试记录。
- **置顶帖不再污染历史锚点**：含置顶帖（尤其 2020 年那种）的账号，历史补抓以前会陷进
  「每轮抓 20 页列表、0 帖可下」的死循环且不报错；现在锚点取值与「是否越过锚点」都排除置顶帖，
  历史锚点还加了「只能变老」约束，不会来回漂。
- **勾选抓取不再毒化整帖状态**：只勾第 2、4 张时以前整帖记成已完成，1/3/5 张永远不补；
  现在未勾选槽位记为待补，后续增量 / 全量会补上。
- **空页不再一页就判「已到底」**：连续两页无可识别帖才收工。风控时接口会返回空 `data`，
  以前一次空页就把增量永久闩死。
- **全量扫描首页失败不再把断点重置回第 1 页**：失败正好发生在本轮首页时断点保持原页，
  不再出现 1→21→41→1 的往返，图库页「全量已扫到第 N 页」也不再倒退。
- **落盘失败的 0 字节图会被回滚**：写入失败时删掉已创建的文档，不再被判「已存在」永久留存一张坏图。
- **「待重试」不再被已经不存在的图卡住**：重试会把上一轮的失败槽位整体继承下来，若某张图已被博主
  删除（详情里再也解析不到），对应槽位以前永远留在失败集合里 —— 这帖停在 PARTIAL 到不了终态、
  每轮都白拉一次详情，还占着单轮重试预算；现在只会保留当前详情里真实存在的槽位。

### 修复：签到判定与账号状态

- **「签到未成功」不再被判成功**：结果判定加否定词保护并让 `errno` 参与；
  `errno != 0` 但文案里含「成功」二字时不再误判 —— 这类响应以前被判成功、不重试、界面显示已完成。
- **前台重登不再被后台保活回退**：账号合并改成「谁新用谁」比较 cookie 时间锚点，
  不再用 Worker 启动时的旧快照无条件覆盖 cookie 与「上次结果」。
- **超话页刷新能正确恢复失效账号**：改走统一的账号补丁接口，失效标记会清、cookie 时间锚点会更新，
  也不会再因为无锁整表覆盖把并发写入吞掉。
- **批量补签先探活**：从超话页弹窗批量补签前先用当前 cookie verify 一次，拿到新 cookie 与新 `st`；
  登录态已过期时明确提示「请到超话页重新登录」，而不是整批静静失败。
- **首页底部「待签 N」刷新失败不再清零**：失败分支基于旧快照 `copy`，不再用空清单覆盖内存状态。

### 修复：稳定性 / 崩溃 / 省电

- 浏览博主微博时点「原创 / 带图」筛选偶发 `ConcurrentModificationException` 崩溃（列表数据改归主线程）。
- 大图库切换排序或搜索卡到 ANR（DiffUtil 与格子的摊平都移出主线程，超大列表直接全量刷新）。
- 图库全尺寸预览快速左右滑可能 OOM（解码可取消、并发上限 2、按屏幕尺寸降采样）。
- 删除图片连点两次或删除中滑走会删错图 / 崩溃（删除闸门 + 按 URI 复核位置）。
- 协程里的通用异常不再静默丢失（`AppScope` 挂 `CoroutineExceptionHandler` 记日志）。
- 后台保活：只有「一个号都没成功且也没全被判死」才 `retry`，取消协程不再被当成失败。

### 修复：界面与交互

- 勾选下载按真的勾选集生成任务；被当前筛选挡住的会提示「N 条已跳过」，不再静默少抓。
- 提交中 / 多选态下点「载入」不再清空已抓到的列表与已勾选项。
- 图库「视频」筛选是永远空的死入口，已移除（Live 照片的 `.mov` 是配对资源、从不单独进图库）。
- 登录页 WebView 补上 `resumeTimers`、销毁顺序改为「停定时器 → 摘 View → about:blank → 清历史 → destroy」。
- 索引写盘失败不再静默（会置 `lastWriteError` 并在日志里提示），重试提示写入加了 2 秒节流。
- 超话页正文弹窗、筛选空态、错误时间戳等若干体验修正（详见报告 P2/P3 清单）。

### 工程

- 新增 `docs/review/code-review-2026-11-01.md`：56 条问题的位置 / 现象 / 触发条件 / 根因 / 影响 / 修复方案 / 验证方法。
- 提交后另做两轮独立只读复审（针对未提交 diff），追加修掉 7 条构建与单测都发现不了的问题：
  签到日志在 IO 线程改 View 会在视图 attach 后直接崩溃、勾选抓取后帖子永远到不了终态、
  超话列表并发首载会覆盖刚刷新的快照、取消签到后该超话永久「正忙」、索引 compact 失败可能
  整库重下、删图闸门在协程取消后永久失效、`errno` 回落后备失效导致「需验证」被判成功。
- 单测 239 → 254（新增抓取规划、Cookie 生命周期、勾选槽位等回归用例）；编译警告 2 → 0；
  `lintDebug` 无问题。
- P3-3（把三段翻页循环抽成公共模板）**刻意不做**：三处判据在 BUG-003 修完后已完全一致，
  抽模板属纯重构，回归风险大于收益。

---

## [0.9.12] - 2026-10-31

### 新增：单博主全量 / 增量抓取

图片抓取原来只能对**全部**抓取目标一起跑增量；历史空洞（旧版本按连续计数误判、
置顶帖绕过判定、中途断掉留下的缺口）增量永远补不回来。本版把范围与深度都交给用户选：

- **单博主抓取**：抓取目标行右侧 ⋮ 菜单新增「增量抓取（仅此博主）」「全量抓取（仅此博主）」，
  点完立刻只跑这个博主 —— 范围按 UID 收窄，顺序仍沿用目标列表顺序；
  点菜单到真正开跑之间目标被删会给出「该博主已不在抓取目标里」而不是笼统提示。
- **全量抓取**：目标行菜单里的单博主全量，以及运行卡下方新增的「全量抓取（全部目标）」，
  都会先弹确认再跑。全量从最新一页开始**连续往下翻**，不承认已有覆盖区间、
  只信索引里的终态，所以能补回增量不回头的历史空洞；已完整的帖只花一次列表请求，
  不拉详情、不重复下载，起始日期对全量同样是硬下界。
- **断点续跑**：全量进度按**页**存档（`scanPage`，与增量的时间锚点分开存，互不覆盖）。
  预算用完下一轮从下一页接着走；翻页失败留在失败页重试，不会跳过去漏一段；
  翻到空页 / 推到起始日期 / 触达 200 页硬墙才算这轮全量走完。
- **预算**：全量单轮只放宽翻页上限到 20 页，详情 / 文件 / 时间上限与增量一致，
  避免一次全量把手机跑几小时；跑不完可再点一次接着续。
- **范围隔离**：索引里的「待重试」队列按目录共享、没有 uid 维度，所以**单博主与全量
  都不跑 RETRY 阶段**，需要补失败时走「待重试」入口 —— 宁可少做，也不偷偷扩大到别的博主。

### 界面

- 目标行进度多了一句「全量已扫到第 N 页」，看得出全量断点在哪、下次会从哪续。
- 运行卡与日志区分「增量 / 增量·单博主 / 全量 / 全量·全部目标」，
  阶段标签新增「全量扫描」（不再显示成骗人的「补新」）。
- 运行中隐藏「全量抓取」按钮，避免和「停止」抢点击。

### 实现

- `CrawlPlanner.planScan` / `nextScanPage`（纯函数；7 个新单测钉住语义：
  不停在已覆盖区间、断点续跑、起始日期硬下界、翻页失败不跳过、空首页即到底、纯文字帖跳过）。
- `CrawlCursor.fullScanPageHint`（JSON `scanPage`，缺省 0 = 没有进行中的全量扫描）、
  `Budget.FULL`、`Phase.SCAN` / `CrawlPhase.SCAN`。
- `AccountStore.selectTargets` 纯函数 + 3 个单测（空集合 = 全部、保持列表顺序、未知 UID 静默忽略）。
- `Crawler.runIncremental` / `runAlbum` / `crawlTarget` 增加 `onlyUids` / `full` 透传；
  新增 `crawlFullScan`；相册模式全量的区别只是每轮扫 20 页而不是 8 页。

---

## [0.9.11] - 2026-10-31

### 新增：浏览博主抓图（预览 · 单图 · 批量勾选）

图片页新增 **「浏览博主抓图」** 主入口（原「单条抓取」保留），打开后可以像刷微博一样
预览指定博主的原创内容，再决定抓哪些图：

- **博主内容预览**：输入 UID / 主页链接 / 个性域名（或点按「已有抓取目标」直接载入），
  列表卡片显示时间、置顶/转发/图数标记、正文摘要与九宫格 orj360 缩略图；
  支持「只看原创」「只看有图」两个筛选（默认全开）、触底自动翻页；
  缩略图走内存缓存 + 并发上限 4，`http` 强制升级 `https` 且过微博域名白名单。
- **单图抓取**：点任意卡片进入选图页 —— 拉取详情后以 `pic_ids` 为权威清单
  （列表 9 图截断在此终结，18 图帖全量显示），点按勾选、工具栏全选/取消全选，
  长按打开全屏大图（双指缩放），大图页内「只下这张」是单图抓取的最短路径；
  LIVE / GIF 徽标明示图片类型（勾选实况图会像增量抓取一样落 GIF/mov 动图）。
- **批量勾选**：浏览页长按进入多选，点按勾选整帖，底部条「已选 N 帖」一键下载；
  提交的整帖任务与选图页的单图任务走同一个 `runPicked` 入口 ——
  与增量抓取**共用同一闸门、同一份索引、同一套命名**，先勾选抓一张、
  以后增量抓全量，文件在同一个名字上相遇，不会产生重复文件。

### 实现

- 内核：`Crawler.crawlPicked`（勾选任务 → picId→槽位映射 → 既有 `savePost(onlySlots)`
  落盘，三层去重与 Live「只存一份」口径不变），`CrawlRunner.runPicked`
  透出 saved/failed 汇总；槽位映射与缩略图安全口径有 JVM 单测（`PickCrawlTest`，15 例）。
- API：`RawPost` 增加列表缩略图（`pics[].url` 解析 + pid 兜底拼接
  `thumbnailUrl()`），`sanitizeThumbUrl` 强制 https + 白名单。
- UI：新增 `BrowsingActivity` / `PostPickActivity` 与对应布局、远程缩略图加载器
  `RemoteThumb`（LruCache maxMemory/8，无磁盘缓存）；全部走 v2.0 令牌样式，零新依赖、零新增权限。

---

## [0.9.10] - 2026-10-31

### 变更（行为变化，用户可感知）

- **「仅同步面板」升级为「Cookie 同步」**：与「立即签到」**等宽并列**在主行动行，
  不再是藏起来的文字按钮 —— 同步是每 7 天必须做一次的动作，藏起来就会被忘掉。
- 新增**「Cookie 同步」有效期面板**（首页账号卡上方）：
  - 每个账号一行，显示「同步/登录于某时刻 · 预计某时刻失效」与剩余天数；
  - 有效期口径对齐面板端 `describe_cookie_lifespan`：**同步时刻 + 7 天**
    （面板设置 `cookie_session_ttl_days` 的默认值；微博服务端 session 实测约 7 天
    被吊销，ALF 写着一年不作数），与 cookie 里的 ALF 取更早者；
  - **剩余 ≤2 天（含过期）整行标红**，副行直接写明「请点 Cookie 同步 重新推送」；
    探活已明确判失效的账号同样标红并置顶，显示「已失效」；
  - 面板未配置时给出「去设置配置面板」入口，点击直达设置页。
- 同步成功后把「面板基准时刻」记进账号表（面板端每次同步都会重置生命周期基准），
  界面的剩余天数从这次同步起算，而不是停留在旧估算上；后台保活的同步同样记账。

### 修复

- **账号昵称不再一直显示「（未获取到昵称）」**。根因：`fetchProfile` 读的
  `data.screen_name` 在 m 站 `/api/config` 里根本不存在（实测 data 只有
  login/st/loginUrl），兜底又写死了 `data.userinfo` 的键名（实际是
  `userInfo`/`userinfo` 随版本变），两条路全空。现在：
  - 新增 `extractProfile`：对齐面板 `_extract_weibo_profile` 的**递归解析**
    （screen_name / screenName / nickname 都认），但只从「像用户对象」
    （带头像/粉丝数/认证标记）里取泛用 `name`，避免把超话卡片的
    `buttons[i].name:"签到"` 当昵称；
  - 昵称链路改为 **Web 端 `ajax/profile/info` 优先**（实测游客 cookie 即可返回
    `data.user.screen_name`，是当前唯一稳定来源），m 站容器接口只作兜底；
  - 登录时把探活拿到的 uid 直接传给资料接口；首页对占位名账号**自动补拉一次**，
    后台保活也会顺手补，不再依赖「刷新超话」才触发。
- 探活明确判未登录（`login=false`）的账号会记一笔「已失效」（网络异常不记，
  断网/风控不会误报成整屏红字）；任何一次探活成功都会清掉该标记。

---

## [0.9.9] - 2026-10-30

一次全项目审查后的集中修复（审查清单见 `docs/review/code-review-2026-10-30.md`）。

### 变更（行为变化，用户可感知）

- **签到不再顺带同步面板**。签到、补签只负责签到本身；需要推送 cookie 到面板时点
  「仅同步面板」，后台保活（WorkManager）也仍按自己的节奏同步。
  这样「签到成功但面板 5xx」不会再看起来像签到失败。
- **首页超话状态只在打开 App 时自动刷新一次**。以前每次切回首页 Tab 都会重拉一遍
  （一个账号一次列表请求，关注 60+ 超话要翻 6 页），来回切几次就是几十个请求。
  现在切 Tab 只重绘内存快照，要看最新状态请点「刷新超话」。

### 修复

**高危（可能造成功能失效 / 数据永久缺口）**

- 游客身份改用**两步握手**（`passport.weibo.com` 的 `genvisitor2` → `visitor?a=crossdomain`）。
  旧实现走 H5 单跳入口，实测只回 `WEIBOCN_FROM`、拿不到 `_T_WM`，导致相册模式每轮
  静默回退到时间线。探活也改到 `weibo.com` 侧（游客 cookie 的域是 `.weibo.com`，
  在 m 站本来就不被接受）。
- 游客 cookie 失效时会刷新一次并重试，不再「一次 403 就整轮退化」；
  `GuestSession.refresh()` 此前全仓 0 引用，等于永远不刷新。
- **置顶帖不再污染抓取覆盖边界**。置顶帖是被置顶的老帖，把它算进「本页最老时间」
  会让覆盖下界被拉到很久以前；配合「起始日期」会让历史阶段永久停摆
  （`shouldRunHistory` 认为已推到起始日期以下），中间那段图再也抓不到。
  时间线的 `coverageHigh` 早先已排除置顶帖，这次把 `coverageLow` / `minAt` 一并修好。

**稳定性 / 数据一致性**

- 账号表的所有「读 → 改 → 整表写回」加进程级锁。此前四个写入方（签到收尾、
  超话刷新的昵称补写、超话页 cookie 轮换、后台保活）会互相吞写入，
  最典型的是刚轮换的新 cookie 被旧快照写回，下一轮直接掉登录。
- 新增 `AccountStore.patchAccount` / `setLastResult`：只改需要改的字段。
- 首页超话状态容器改成不可变快照 + 整体替换，消除 IO 线程写、主线程遍历的
  竞态（丢更新 / `ConcurrentModificationException`）。
- 签到、补签、抓取等长任务移出 `viewLifecycleOwner`：旋转屏幕、切深浅色不再
  把一轮签到砍在半路；运行态移到进程级，重建后不会误判为「空闲」而重复启动。
- 抓取索引写盘失败不再静默：会写进运行日志（此前只表现为「进度莫名回退、图重复下载」）。
- 全账号保活失败时返回 `Result.retry()`，不再干等 6 小时。

**性能**

- 图库的过滤 / 排序 / 分组移到后台线程，搜索加 250ms 防抖（10 万张的库此前每敲一个字
  就在主线程跑一遍全量排序）。
- 内容哈希查表从 O(n) 线性扫描改为哈希索引（每存一张图不再扫全表）。
- 下载前先看 `Content-Length`，超过 64MB 直接放弃，而不是先整个读进内存再判上限。
- 图片页的「待重试 N 帖」改读几字节的旁挂计数文件，不再为此解析整份索引
  （10 万张 ≈ 17MB 文件 / 25MB 内存）。

**体验 / 局部缺陷**

- 在预览页删图后，返回图库会自动刷新（此前仍显示已删除的文件）。
- 补签成功的时间戳改为「现在」（此前沿用旧快照时间，导致刚签完仍显示「非今日」）。
- 选目录的回调不再可能因 Fragment 已分离而崩（`requireContext()` → `context ?: return`）。
- 超话页的展开态 / 详情态按「账号 + 超话」区分，多账号模式下不再串号。
- 进度条不会出现 >100%，相册失败回退时间线时也不会从 20% 掉回 0。
- GIF 编码器显式校验帧尺寸一致，失败原因可读。
- 面板同步不跟随重定向（`X-Panel-Token` 是自定义头，跨域 302 会原样转发）。

**工程 / 文档**

- 新增 `CHANGELOG.md`（本文件）。
- `docs/design/topic-fields.md`：翻页节流改为 `WeiboThrottle`（可取消的 `delay`）、
  昵称兜底接口口径修正。
- `docs/design/ui-system-v2.0.md`：底部导航由「三屏」更正为四 Tab。
- `docs/research/weibo-guest-endpoint-audit.md`：两步握手的落地状态与探活口径同步。
- 日志面板、胶囊选中态、空态提示抽成公共实现（`LogPanel` / `UiExt`），
  首页与图片页不再各写一份。
- 清理未使用接口：`TopicStore.prune`、`CrawlDate.today`、`WeiboThrottle.reset`、
  `CrawlProgress.message`。
- `Crawler.RunState` 更名为 `CrawlContext`（与 `CrawlRunner.RunState` 区分）。
- **修掉一处编译不过**：`GuestSession` 的 KDoc 里写了接口路径通配 `weibo.com/ajax/*`，
  Kotlin 的块注释是**可嵌套**的，那个 `/*` 又开了一层注释，把整个 `object GuestSession`
  吞了进去；编译器却在 200 行之后某个 `*/` 处才报错，位置与真实原因完全错位。
  文档里改掉该写法，并顺带修正一处过时的测试断言（`prune` 保留 `.retry` 旁挂文件）。

---

## [0.9.8] - 2026-10-29（补记）

- 新增**相册抓图模式**：走 Web 端相册墙枚举有图微博，默认游客身份，失败自动回退时间线。
- 18 图补全：图清单以详情里的 `pic_ids` 为准，张数少于自述值时补拉账号详情。

## [0.9.7] - 2026-10-29（补记）

- 按《免登录端口审计》修三处：探活结果缓存、节流改用可取消的 `delay`、昵称改游客链路。

## [0.9.6] - 2026-10-28（补记）

- 超话状态链路对齐面板：补 `MWeibo-Pwa`、认「已签到」文案、验签失败换新 st 重试、
  快照跨天失效、全部账号视图按「账号 + 超话」去重。
