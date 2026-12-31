# 生产级就绪评估报告（2026-12-31）

> 评估对象：`wcm-checkin`（com.wcm.checkin），工作区 `本地仓库`
> 评估基线：工作区当前内容（`versionName = 0.18.0` / `versionCode = 50`），HEAD = `e3f7d45`（0.16.1）
> 评估方法：静态代码审查 + 构建产物/测试报告/混淆映射核验 + 配置与清单核对；未在真机/模拟器上复跑运行时用例（本次环境不具备）。
> 证据口径：所有"实测"数字来自 `app/build/test-results/`、`app/build/reports/jacoco/jacocoTestReport.xml`、`app/build/outputs/mapping/release/mapping.txt` 与 `git` 状态。

---

## 1. 总体结论

**结论：架构与安全工程化水平明显高于同类个人项目，但当前这份工作区内容尚不满足"直接发版"的生产门槛；完成 P0/P1 项后可上线（内部/自用渠道），上架应用商店前还需补 P2 中的合规与可观测性项。**

一句话概括：**代码写得比它的发布流程更可靠。**

主要支撑：

- 四个 Gradle 模块（`:app/:core/:data/:domain`）+ 架构依赖门禁 `tools/arch_gate.sh`、Hilt 组合根、端口/适配器分层，边界清晰且被 CI 自动化。
- 703 个 JVM 单测 / 54 个类 / 0 失败 0 跳过；lint（NewApi 硬错误）、detekt、R8 + 资源收缩、Baseline Profile 均已接入；release APK 4.53 MB。
- 安全基线扎实：`allowBackup=false` + `dataExtractionRules` 全排除、Keystore AES-256-GCM 封存 cookie/密码/ALC、登录页 `FLAG_SECURE`、WebView 导航白名单、微博接口 https + 域名白名单、面板同步禁重定向 + HMAC 防重放、日志凭据脱敏。
- 明显短板：**0.18.0 的全部改动仍未提交**（CI/发版流水线未在这份代码上跑过）；**覆盖率 26.0% 行 / 17.4% 分支**，新功能（通知/定时签到/配置备份）的 Worker 与 Store 零覆盖；发现 1 个已确认的功能缺陷（配置备份不覆盖互动任务配置）和 2 个安全边界缺口（重定向携带 Cookie、面板令牌明文）。

### 1.1 分项评分（10 分制）

| 维度 | 权重 | 得分 | 依据摘要 |
| --- | --- | --- | --- |
| 功能完整性与可用性 | 15% | 7.8 | 签到/超话/抓图/互动/通知/统计/备份链路齐全；配置备份的互动配置项失效（F-01）；网络异常被误报为"Cookie 已失效"（F-06） |
| 稳定性与异常处理 | 15% | 7.5 | 取消语义、写前预占、三态收敛、单闸门做得细；手动互动执行挂 `viewModelScope`（F-07）、预算日志重复（F-11）、`runCatching` 吞取消（F-12） |
| 安全性 | 15% | 7.5 | 凭据加密/备份排除/导航白名单到位；API 重定向可把 Cookie 带出白名单域（F-03）、降级明文可能永久残留（F-04）、面板令牌明文（F-05） |
| 性能 | 10% | 7.0 | Baseline Profile、48MB 缩略图磁盘 LRU、缓存解析、R8 到位；冷启动急切加载三套文案库（F-08）、账号表整表重加密（F-13） |
| 兼容性 | 10% | 8.0 | minSdk 23 + desugaring + NewApi 硬错误；targetSdk 36；API 37 已预留 `ACCESS_LOCAL_NETWORK`；`cleartextTrafficPermitted=true` 在 API 23 无 OS 兜底（F-10） |
| 架构与代码质量 | 10% | 8.0 | 分层与端口设计好；但 `HomeViewModel` 1027 行、`EngageScreen` 1206 行、`EngageViewModel` 766 行，UI 与编排混在一起，全局可变标志多 |
| 可维护性 | 10% | 7.5 | 文档/注释密度罕见地高（README 42KB、CHANGELOG 105KB、docs/ 三件套）；151 处宽泛 `catch (e: Exception)`、detekt 仅 3 条规则且存量进 baseline、README 有重复行 |
| 测试覆盖 | 8% | 5.0 | 703 用例但行覆盖 26.0%、分支 17.4%；SecretBox/SafTreeStore/PanelApi/Worker/LoginWebView/HistoryStore 0 覆盖；7 个仪器测试 CI 不跑 |
| 上线风险 | 7% | 5.5 | 工作区脏（95 项改动，32 项未跟踪）、未打 tag、无崩溃遥测/远程开关；自动化互动与保存密码存在 ToS/风控/商店政策风险 |

**加权总分：7.3 / 10（B，有条件通过）**

- 自用 / 内测 / GitHub Release 分发：完成 P0（提交并发版）与 P1（F-01、F-02、F-03）即可。
- 面向公众 / 应用商店分发：还需完成 P2 全部项并补齐合规评估。

---

## 2. 已核验的工程事实（基线）

| 项 | 实测值 | 来源 |
| --- | --- | --- |
| JVM 单测 | 703 用例 / 54 类 / 0 失败 / 0 跳过 | `app/build/test-results/testDebugUnitTest/*.xml` |
| 仪器测试 | 3 个类 / 7 例，CI 未接入 | `app/src/androidTest/`、workflows 无 emulator 步骤 |
| 覆盖率（JaCoCo） | 行 4,680/17,968 = **26.0%**；分支 2,813/16,145 = **17.4%**；方法 29.2% | `jacocoTestReport.xml` |
| `:domain` 行覆盖 | 40.3%（门禁 ≥38%，目标 60%） | `docs/testing.md`、`app/build.gradle.kts:277-322` |
| release APK | 4,746,341 B ≈ 4.53 MB，含 baseline.prof | `app/build/outputs/apk/release/` |
| R8 映射 | `CheckInWorker`/`DailyCheckinWorker`/`EngageWorker` 类名均保留；`HomeViewModel -> z7.me` | `mapping.txt:350300/366415/383947/390799` |
| lint | 0 error / 0 warning（`checkTestSources=false`） | `lint-results-debug.txt` |
| Git | HEAD `e3f7d45`（0.16.1, versionCode 48）；工作区 63 个已修改文件 + 32 项未跟踪；本地 tag 最新 `v0.9.18` | `git status` / `git log` |
| 代码规模 | Kotlin 约 4.33 万行（app 26,493 / core 9,866 / data 2,533 / domain 4,375） | 脚本统计 |

---

## 3. 问题清单（按严重程度）

> 编号 F-xx；等级 P0 = 发版阻断，P1 = 高，P2 = 中，P3 = 低。

### P0（阻断发版）

#### F-00 0.18.0 发版内容全部停留在未提交工作区
- **位置**：`git status`（63 modified + 32 untracked，含 `app/build.gradle.kts`、`CHANGELOG.md`、`README.md`、两个 workflow、新增的 Worker/Store/测试）；`app/build.gradle.kts:69-70`。
- **影响范围**：整个 0.18.0 版本（通知、定时签到、签到统计、配置备份、诊断包、CI 的 lint/arch 门禁改动）。CI 的 `build-apk.yml` 只在 push 到 `main` 时触发，`release-apk.yml` 只在 `v*` tag 触发；两者都从未见过这份代码。HEAD 仍是 0.16.1（versionCode 48），本地也没有 v0.17.0 / v0.18.0 的 tag。
- **触发条件**：现在直接构建发布 → 产物不可追溯、无法用 git 回滚、文档中"最近一次全量门禁（2026-12-31）"只是本地结果，无法在 CI 复现。
- **依据**：`git log --oneline -15`、`git status --short`、`.github/workflows/*.yml` 触发条件。
- **改进建议**：按仓库既定约定先提交（可拆为 `feat:` 与 `chore(release): 0.18.0` 两次提交），推送后让 `build-apk.yml` 完整跑一遍（含新增的 lint 步骤与 `tools/arch_gate.sh`），再打 `v0.18.0` tag 走 `release-apk.yml`。提交前确认 `app/keystore/` 未被纳入版本库（`.gitignore` 已覆盖）。

### P1（高）

#### F-01 配置导出/导入不覆盖"互动任务配置"，且导入会写入无人读取的键
- **位置**：`core/src/main/java/com/wcm/checkin/ConfigBackup.kt:22-32`（白名单含 `cfg_v1`）；`data/src/main/java/com/wcm/checkin/ConfigBackupStore.kt:17-28, 36-52`（只读写 `StorePrefs` = `wcm`）；`data/src/main/java/com/wcm/checkin/EngageStore.kt:21-22, 49-54, 423`（`cfg_v1` 存在 `wcm_engage`）。
- **影响范围**：README / CHANGELOG 宣称"配置导出/导入……互动任务配置"。实际导出永远取不到 `cfg_v1`（不在 `wcm` 里）；导入时把 `cfg_v1` 写进 `wcm`，`EngageStore.loadConfig()` 读的是 `wcm_engage`，永远读不到。换机/重装后互动任务配置（开关、次数、间隔、节奏、文案模式、风险声明状态）全部丢失，而界面仍提示"已导入 N 项"。
- **触发条件**：设置 → 数据与备份 → 导出配置，在另一台设备导入。
- **依据**：`ConfigBackupStore.export` 只遍历 `StorePrefs.get(ctx).all`；`grep -rn "cfg_v1"` 全仓仅 `ConfigBackup.kt:31` 与 `EngageStore.kt:423` 两处。现有 `ConfigBackupTest.kt` 只测纯编解码（`ConfigBackup.encode/decode`），不经过 Store，因此漏检。
- **改进建议**：`ConfigBackupStore` 对 `cfg_v1` 单独从 `wcm_engage` 读取并写回（或把 `EngageStore` 的配置读写抽成纯函数在导出/导入时复用）；补一条 Store 级测试（可用 `mockk` 的 `Context`/`SharedPreferences`，项目已引入 mockk）。同时修正 README/CHANGELOG 的表述。

#### F-02 自动化测试与质量门禁存在结构性盲区
- **位置**：`app/build.gradle.kts:239-322`（coverageGate 只统计 13 个 domain 类的 LINE）；`.github/workflows/build-apk.yml`（无 emulator 步骤）；`app/build.gradle.kts:131-135`（`checkTestSources = false`）；`core/config/detekt/detekt.yml`（仅 LongMethod/LargeClass/LongParameterList 三条）。
- **影响范围**：`SecretBox`（0/49）、`SafTreeStore`（0/50）、`PanelApi`（0/44）、`LoginWebViewActivity`、`DailyCheckinWorker`、`EngageWorker`、`CheckinHistoryStore`、`Diagnostics`、`CrawlMarks` 等 0 行覆盖；整个 Compose UI 层与 WorkManager 调度不在自动化范围内；7 个仪器测试只在本地手动跑。
- **触发条件**：任何改动落在上述类或 UI/Worker 层 → 只能靠真机人工回归发现。F-01 就是直接后果。
- **依据**：`jacocoTestReport.xml` 逐类统计；`docs/testing.md` 自述"下一个目标是 AlbumCrawler/TimelineCrawler/CrawlEngine 与 EngageStore"；CI workflow 无 `connectedAndroidTest`。
- **改进建议**：
  1. 为 0.18.0 新增路径补 JVM 测试：`ConfigBackupStore`、`DailyCheckinPlan` 已有、`DailyCheckinWorker`（mock `CheckinService`）、`CheckinHistoryStore`（临时目录 + 假 Context）、`SecretBox` 降级/恢复路径、`PanelApi`（MockWebServer 或自定义 `Interceptor`）。
  2. CI 增加一个 API 30+ 的模拟器 job 跑 3 个 smoke 测试 + 1 条登录/同步关键路径。
  3. `coverageGate` 扩展到 `:core` 纯逻辑类与 `:data` 的 Store，并把 `:domain` 底线从 38% 逐步提到 60%。
  4. 让 `lint` 分析 test sources（或单独对 androidTest 跑一次）并记录 AGP 异常是否已修复。

#### F-03 微博接口请求的 Cookie 头会随 OkHttp 自动重定向跨域发送
- **位置**：`core/src/main/java/com/wcm/checkin/WeiboHttp.kt:63-66`（`client` 未关闭重定向）、`:78-90`（`request()` 把整串 Cookie 设为请求头）、`:353-356`（`call()` 直接 `newCall(req).execute()`）。
- **影响范围**：所有走 `WeiboHttp.client` 的账号态请求（探活、超话列表、签到、帖子流、写接口），携带含 `SUB` 的完整登录态。OkHttp 跟随跨 host 重定向时只剥离 `Authorization`，**不会**剥离调用方手工设置的 `Cookie` 头。
- **触发条件**：任一接口返回 302 到非白名单域（登录墙跳转 `passport.weibo.com` 已是常态；若出现开放重定向或接口被篡改指向第三方域，Cookie 会原样送出）。
- **依据**：`WeiboHttp.kt` 注释只约束了初始 URL 的 scheme/host（`weiboUrl`），没有约束重定向目标；同仓库的 `PanelApi.kt:19-29` 已因"自定义头会随 302 原样转发"显式关闭了重定向，说明该风险模式在项目内已被认知但未应用到微博侧。
- **改进建议**：`WeiboHttp.client` 设 `followRedirects(false)`，用统一函数处理 3xx：仅允许跳转到 `isWeiboHost`（或登录链路的 `isLoginHost`）且仍为 https 的目标，逐跳重新构造请求；跨 host 时移除 `Cookie`。`WeiboPasswordLogin` 用的是带 `CookieJar` 的独立 client（按域匹配），不受此问题影响。

### P2（中）

#### F-04 加密降级后明文 cookie 可能永久残留，且恢复后提示不会清除
- **位置**：`core/src/main/java/com/wcm/checkin/SecretBox.kt:114-121`（`sealOrPlain` 失败写明文并 `SecretHealth.markDegraded`）；`data/src/main/java/com/wcm/checkin/AccountStore.kt:67-76`（`save` 走 `sealOrPlain`）、`:92-104`（`migrateToSealed` 看到 `cookie_sealed_v1=true` 直接返回）。
- **影响范围**：账号表里被降级写入的 cookie。`cookie_sealed_v1` 一旦置位就永不复位，之后每次保存都失败也只能持续写明文；即使 Keystore 恢复，也不会自动重封，首页"本机加密不可用"横幅（`HomeTab.kt:163-171`）不会消失。
- **触发条件**：某次 `save` 时 Keystore 抛异常（少数 ROM、密钥被系统失效、锁屏策略变化），之后密钥恢复。
- **依据**：`KEY_SEALED` 仅在 `migrateToSealed` 中读写；`SecretHealth.clear` 只在该函数内调用；`grep` 确认无其它复位路径。
- **改进建议**：`migrateToSealed` 的提前返回条件改为 `KEY_SEALED && !SecretHealth.isDegraded(ctx)`；全量重封成功后再 `SecretHealth.clear` 并保留 `KEY_SEALED=true`；补一条"先降级→恢复→再启动自动重封"的单测。

#### F-05 面板同步令牌以明文存放，与其它凭据口径不一致
- **位置**：`data/src/main/java/com/wcm/checkin/PanelSettings.kt:17-25`。
- **影响范围**：`panel_token` 同时是 `X-Panel-Token` 与 `PanelSignature` 的 HMAC 密钥。拿到它即可向面板 `POST /api/mobile/sync` 覆盖账号 cookie（面板侧按 token 鉴权）。cookie/密码/ALC 都已用 Keystore 封存，唯独它还是明文。
- **触发条件**：root 设备、应用数据被提取、或未来误开备份/调试接口。
- **依据**：`AccountStore.save` 对 cookie 调 `SecretBox.sealOrPlain`，`CredentialVault`/`AlcVault` 各自加密，`PanelSettings.savePanel` 直接 `putString`。
- **改进建议**：复用 `SecretBox` 封存（读时兼容旧明文、写时改密文，与 `GuestSession` 的迁移方式一致）；设置页展示时保持掩码。

#### F-06 网络异常被展示为"Cookie 已失效"
- **位置**：`app/src/main/java/com/wcm/checkin/HomeViewModel.kt:656-675`（`refreshTopics`）、`:901-917`（`showTopics`）。
- **影响范围**：断网、超时、HTTP 432/429 等异常时，`WeiboAuthApi.verify` 抛异常被捕获为 `null`，与 `login=false` 合并处理：超话状态写成 `home_cookie_dead`、`TopicStore.saveError` 写入"Cookie 已失效"，`showTopics` 还会弹出"Cookie 已失效"对话框。虽然未调用 `markDead`（账号不会被判死），但用户看到的是错误结论，可能重复扫码/重登，且真正原因（网络/风控）被掩盖。
- **触发条件**：切到弱网、飞行模式、微博风控拦截时进入首页或点账号行。
- **依据**：两处均以 `if (verify == null || !verify.login)` 进入同一分支，且异常对象被丢弃（`catch (e: Exception) { null }`）。
- **改进建议**：拆成两个分支：`verify == null` 时记录 `e.message`（或统一"网络异常/风控"文案），调用 `AccountStore.markCheckError` 而不是写"Cookie 已失效"；`showTopics` 的对话框同样区分。

#### F-07 手动/单项互动执行绑定 `viewModelScope`，Activity 销毁即中断
- **位置**：`app/src/main/java/com/wcm/checkin/EngageViewModel.kt:632-666`（`launchRun`）、`:718-738`（`confirmPost`）。
- **影响范围**：默认单轮预算 12 分钟。`EngageScheduler` 的注释（`EngageScheduler.kt:17-19`）明确写着"挂 viewModelScope 会随 Activity 销毁被取消，跑一半停在那里，留下不知道发没发的烂摊子"，因此后台路径用了 WorkManager；但"立即执行一次 / 单项执行 / 确认发送"仍挂在 `viewModelScope`。开发者选项"不保留活动"、系统回收、用户从最近任务划掉应用都会中断；发帖若停在请求途中，台账留 `UNCERTAIN` 并锁死当日发帖（安全设计，但需要用户手工收敛）。
- **触发条件**：手动执行期间 Activity 被销毁（非旋转，旋转时 ViewModel 存活）。
- **依据**：`launchRun`/`confirmPost` 均 `viewModelScope.launch { service.run(...) }`；`EngageService` 注释亦称"手动执行只在 Activity 存活期间跑"。
- **改进建议**：手动执行也交给 WorkManager（加 `manual` inputData 或单独 work name），或退而求其次挂 `AppScope` + 前台通知；`confirmPost` 同理。若坚持现状，至少在界面明确提示"离开应用可能中断"。

#### F-08 冷启动即加载全部文案库与运行记录，即使从未进入任务页
- **位置**：`app/src/main/java/com/wcm/checkin/MainActivity.kt:98`（`engageViewModel` 由 `by viewModels()` 在 Activity 创建时实例化）；`app/src/main/java/com/wcm/checkin/EngageViewModel.kt:48-62, 87-130`（`init { refresh() }`）；`data/src/main/java/com/wcm/checkin/EngageStore.kt:291-297`（`loadRuns` 每次遍历 `prefs.all` 并解析全部运行 JSON）。
- **影响范围**：每次冷启动都会解析三套文案库（单库上限 2000 条、JSON 最大约 2 MB）、当日计数、最多 10 条运行记录（`EngageRun` 含 records 与 logs，体积不小）、构建预览，并调用 `PresetLibrary.items` 与 `EngagePreset.counts`。`EngageViewModel` 已提供 `onEnter()` 做懒加载，但 `init` 里的 `refresh()` 让懒加载形同虚设。
- **触发条件**：每次启动应用。
- **依据**：`MainActivity` 的 5 个 ViewModel 全部 Activity 作用域急切创建；`EngageStore.loadRuns` 用 `prefs.all` 全量扫描；`EngageViewModel.onEnter` 的注释说明设计意图是"用户不进任务页就不该白发请求"。
- **改进建议**：把 `init { refresh() }` 改为仅在 `onEnter()`（或首帧后）调用；`loadRuns` 改为按前缀维护索引或缓存解析结果；`texts` 分库按需加载。

#### F-09 缺少线上可观测性与故障收敛手段
- **位置**：全仓无崩溃上报；`AppScope` 仅 `Log.e`（`AppScope.kt`）；`WcmLogBuffer` 为内存 500 行；`Diagnostics.kt` 需用户手动导出；无远程开关/接口版本协商。
- **影响范围**：微博非公开接口随时可能改版（项目自身已记录多起：18 图截断、403、登录墙、prelogin 公钥格式变更）。上线后若签到/登录/互动链路失效，只能等用户反馈；无法远程关闭高风险动作，也无法统计故障率。
- **触发条件**：线上接口变更、ROM 兼容问题、Keystore 异常等。
- **依据**：`docs/verification.md` 的运行时验证停留在 0.11.0–0.13.0；无任何上报 SDK 或自建上报端点；诊断包不自动上传。
- **改进建议**：接入最小化崩溃/ANR 采集（或自建脱敏上报，只传异常类型、堆栈、版本、接口错误码，不传凭据）；把"最近一次失败原因/错误码"持久化进诊断包；为自动化互动增加服务端或本地配置的 kill-switch。

#### F-10 明文流量策略在 API 23 无 OS 兜底，且全局 `cleartextTrafficPermitted=true`
- **位置**：`app/src/main/res/xml/network_security_config.xml:17-20`；`app/src/main/AndroidManifest.xml` 注释（自述 API 23 忽略该配置）。
- **影响范围**：minSdk 23 设备上系统层不拦截任何明文；安全边界完全依赖 `PanelUrl` / `WeiboHttp.weiboUrl` 的应用层校验。任何新增的直连 http 请求、WebView 子资源、第三方 SDK 都会成为明文出口。当前 WebView 只对主/子框架导航做了白名单（`LoginWebViewActivity.kt:165-182`），图片/脚本/XHR 子资源不受限。
- **触发条件**：Android 6.0 设备 + 任一未走 `weiboUrl`/`PanelUrl` 的请求。
- **依据**：清单与 network_security_config 注释；`shouldInterceptRequest` 未覆写。
- **改进建议**：`LoginWebViewActivity` 覆写 `shouldInterceptRequest`，对 https + 登录域之外的子资源直接返回空响应；评估是否值得把面板 http 收敛为"仅允许用户显式确认的私有地址"（如首次保存时二次确认）；在 README 安全策略里明确 API 23 差异。

### P3（低）

#### F-11 预算耗尽日志重复输出
- **位置**：`domain/src/main/java/com/wcm/checkin/CheckinService.kt:74-86`。
- **影响**：`runAll` 用 `forEachIndexed` + `return@forEachIndexed` 实现"跳过剩余账号"，实际会继续迭代并在每个剩余账号上再打一遍"本轮时间预算用尽，剩余 N 个账号"，日志重复 N−1 行；无功能影响。
- **触发**：定时签到（8 分钟预算）或前台多账号签到超时。
- **依据**：`return@forEachIndexed` 只结束当前 lambda 迭代，不终止循环。
- **建议**：改为 `for ((index, acc) in accounts.withIndex())` + `break`，或首次命中后记一个标志。

#### F-12 取消异常被 `runCatching` 吞掉
- **位置**：`app/src/main/java/com/wcm/checkin/EngageWorker.kt:42-48`；`app/src/main/java/com/wcm/checkin/EngageViewModel.kt:648-649, 722-724`。
- **影响**：`runCatching` 捕获 `Throwable`，把 `CancellationException` 记成"后台补跑异常/执行异常"并返回 `Result.success()`；取消语义被掩盖，排障时误判为业务异常。
- **触发**：用户关闭任务（`EngageScheduler.cancel`）或 Activity 销毁导致协程取消。
- **依据**：`EngageService.run` 内部特意在 `finally` 里解锁并收尾，但上层把取消当失败处理。
- **建议**：`catch (e: CancellationException) { throw e }` 放在 `runCatching` 之前，或改用 `try/catch` 显式处理。

#### F-13 账号表每次定点更新都整表重新加密与重写
- **位置**：`data/src/main/java/com/wcm/checkin/AccountStore.kt:67-76, 419-511`。
- **影响**：`patchAccount`（探活、签到小结、同步时间、cookie 轮换）每次 `load` → 修改 → `save`，`save` 对所有账号的 cookie 逐个调用 `SecretBox.sealOrPlain`（每次一次 Keystore AES 运算）并重写整份 JSON。账号数 N 增长时写放大为 O(N)，且 `save` 与 `load` 共用全局 `LOCK`。
- **触发**：每次探活/签到/同步。
- **建议**：密文按账号缓存（原文未变不重加密）；或改为逐账号存储（`accounts_<uid>`）减少整表重写。

#### F-14 `LoginWebViewActivity` 在主线程做 Keystore 加解密与落盘
- **位置**：`app/src/main/java/com/wcm/checkin/LoginWebViewActivity.kt:301-347`（`onVerified` 的 `lifecycleScope.launch` 默认 Main 调度器，`AccountStore.upsert` / `saveReloginState` / `setAlcAt` 都在主线程）。
- **影响**：登录成功瞬间主线程执行 N 次 Keystore 加密 + prefs 写入，低端机可能掉帧；属于 StrictMode 违规。
- **触发**：网页登录成功。
- **建议**：把这三步包进 `withContext(Dispatchers.IO)`，仅 `finish()` 回主线程。

#### F-15 `EngageStore.clearAll()` 未持锁且只清当前账号
- **位置**：`data/src/main/java/com/wcm/checkin/EngageStore.kt:369-382`。
- **影响**：`clearAll()` 不参与 `LOCK`，若此时有运行中的一轮，会与其计数/台账写入竞争；另外只清理 `wcm_engage` 的配置与文案，其它账号的 `counter_v1_/post_v1_/run_v1_` 孤儿键保留（`clearAll(uid)` 只对当前 uid 调用）。
- **触发**：任务页"清除任务数据"。
- **建议**：`clearAll()` 加 `synchronized(LOCK)`；明确是否应清空所有账号的计数/台账/运行记录。

#### F-16 抓取命名时区硬编码东八区
- **位置**：`domain/src/main/java/com/wcm/checkin/CrawlEngine.kt:295-303`（`ZoneOffset.ofHours(8)`）。
- **影响**：抓取文件名的 `HHmmss` 固定按北京时间，而签到日期键、`TopicStore.isToday`、`DailyCheckinPlan` 使用设备本地时区。设备不在东八区时，文件名时间与界面日期可能相差数小时，排查与按日期分组时容易困惑。
- **触发**：设备时区非 UTC+8。
- **建议**：统一使用同一时区口径（建议都按东八区，或在 UI 明示"北京时间"），至少加注释说明这是有意为之。

#### F-17 文档与配置细节不一致
- **位置**：`README.md:23`（"打开 App 即自动签到"重复出现两次）；`app/src/main/java/com/wcm/checkin/WcmApp.kt:10, 26`（注释称"Android 12+ 自动跟随系统壁纸取色"，与 README"不再跟随系统取色"矛盾）；`app/proguard-rules.pro`（显式 keep 了 `CheckInWorker`/`EngageWorker`，新增的 `DailyCheckinWorker` 未列；当前依赖 work-runtime 的 `-keepnames` 规则已保留类名，mapping 已验证，但建议补一条显式 keep + 注释防回归）。
- **影响**：维护者误导、R8 升级后潜在回归（低概率）。
- **建议**：修正文档；`proguard-rules.pro` 补 `-keep class com.wcm.checkin.DailyCheckinWorker { <init>(...); }`。

#### F-18 诊断包包含个人信息
- **位置**：`app/src/main/java/com/wcm/checkin/Diagnostics.kt:21-53`。
- **影响**：虽不含 Cookie/令牌/密码，但包含微博昵称、UID、最近签到小结与历史。用户分享到公开渠道会暴露账号身份。
- **建议**：导出前提示"含账号昵称/UID，请勿公开分享"，或在设置页提供"匿名化（隐藏昵称与 UID 后 4 位）"选项。

#### F-19 产品合规与分发风险（非代码缺陷）
- **位置**：`EngageService` 全套自动发帖/评论/转发/点赞；`CredentialVault` 保存账号密码并自动重登；README 自述风险自担。
- **影响**：违反微博用户协议，存在限流、禁言、封号风险（项目已在界面提示并默认关闭）；若上架 Google Play，自动化互动与账号密码存储可能触发"未经授权访问/用户数据"政策审查。
- **建议**：保持默认全关与风险声明；不提交 Play 或先做法务评估；在 README 顶部显著位置写明分发渠道与风险。

---

## 4. 值得肯定的设计（避免误伤，供后续保持）

- **依赖倒置 + 自动化门禁**：`tools/arch_gate.sh` 把四条模块依赖规则变成 CI 硬失败；`:domain` 不引 Hilt、端口在 `:core`，可测性设计明确。
- **凭据安全**：`allowBackup=false` + `dataExtractionRules` 全排除；Keystore AES-256-GCM；`SecretBox` 读兼容明文、写改密文；`WeiboAuthApi` 探活缓存只存摘要不存 cookie 原文。
- **登录页**：`FLAG_SECURE`、禁止 file/content 访问、混合内容 `NEVER_ALLOW`、主/子框架导航白名单、入库后清空 WebView Cookie 库、日志不打印含 ticket 的完整 URL。
- **面板同步**：禁重定向、公网强制 https、仅私网/回环/`.local`/`.lan` 允许 http、HMAC 防重放。
- **数据一致性**：`AccountStore` 进程级写锁 + 合并写回（防止旧快照覆盖新 cookie）；抓取三层去重、索引 last-wins、游标与全量页码分离；互动任务写前预占 + UNCERTAIN 三态收敛 + 人工确认模式。
- **工程化**：R8 + 资源收缩、Baseline Profile、JaCoCo、detekt baseline、release 签名校验、发布说明从 CHANGELOG 自动生成。

---

## 5. 优先级整改清单

| 优先级 | 编号 | 事项 | 预估工作量 | 验收标准 |
| --- | --- | --- | --- | --- |
| P0 | F-00 | 提交 0.18.0 全部改动 → 推送 → 等 CI 全绿 → 打 `v0.18.0` tag | 0.5 天 | `build-apk.yml` 的 arch gate / detekt / lint / 单测 / coverageGate / release 构建全通过；GitHub Release 附件可覆盖安装 |
| P1 | F-01 | 修复配置备份：`cfg_v1` 从 `wcm_engage` 读写，补 Store 级测试，修正文档 | 0.5 天 | 导出文件含互动配置；导出→清除数据→导入后任务页配置完全恢复；新测试覆盖 |
| P1 | F-02 | 补 0.18.0 新路径测试（Worker/Store/SecretBox/PanelApi）；CI 加 emulator smoke job | 2–3 天 | 新增类行覆盖 ≥60%；CI 出现 connectedAndroidTest 且通过；coverageGate 覆盖 core/data 关键类 |
| P1 | F-03 | `WeiboHttp` 关闭自动重定向，改为白名单逐跳处理，跨 host 移除 Cookie | 0.5 天 | 单测：302 到 `passport.weibo.com` 允许且保留 Cookie；302 到第三方域被拒且不带 Cookie |
| P2 | F-04 | 加密降级自动重封 + 恢复后清提示 | 0.5 天 | 单测模拟"降级→恢复→重启重封"；`SecretHealth` 被清除 |
| P2 | F-05 | 面板令牌改 Keystore 封存（兼容旧明文迁移） | 0.5 天 | 旧数据升级后自动改密文；面板同步仍可用 |
| P2 | F-06 | 区分"探活异常"与"Cookie 失效"的展示与状态写入 | 0.5 天 | 断网时首页显示网络异常而非 Cookie 失效；不写 `dead` |
| P2 | F-07 | 手动/单项互动执行迁到 WorkManager 或前台服务 | 1 天 | 手动执行期间退出 Activity 不中断；发帖台账不出现意外 UNCERTAIN |
| P2 | F-08 | `EngageViewModel` 改为进入任务页再加载；`loadRuns` 优化 | 0.5 天 | 冷启动不解析文案库；首次进入任务页正常显示 |
| P2 | F-09 | 崩溃/ANR 采集 + 错误码持久化 + 远程 kill-switch 评估 | 2 天 | 线上异常可在后台看到（脱敏）；可远程关闭互动任务 |
| P2 | F-10 | WebView 子资源拦截；API 23 明文兜底说明与评估 | 0.5 天 | `shouldInterceptRequest` 仅放行登录域；文档更新 |
| P3 | F-11 ~ F-18 | 日志重复、取消语义、写放大、主线程 IO、清理加锁、时区、文档与混淆规则、诊断包提示 | 1–2 天 | 各自单测/代码评审通过 |
| P3 | F-19 | 合规评估与风险披露 | 视渠道而定 | 上架前完成法务/政策核对 |

---

## 6. 上线前检查清单（建议直接勾选）

- [ ] 工作区干净，`git log` 含 `chore(release): 0.18.0`，tag `v0.18.0` 已推送
- [ ] CI：arch gate、detekt、lint、`testDebugUnitTest`、`coverageGate`、`assembleRelease` 全绿
- [ ] 配置导出/导入在真机走通（含互动任务配置恢复）
- [ ] 断网/飞行模式下首页与账号行的错误文案正确
- [ ] 登录 WebView：正常登录、二次验证、取消登录三条路径均不残留 Cookie
- [ ] 定时签到（Android 13+ 通知权限授予/拒绝两种状态）、6 小时保活至少各观察一轮
- [ ] 签名指纹与上一版一致（`apksigner verify --print-certs`）
- [ ] release APK 覆盖安装旧版成功、数据（账号/配置）完整
- [ ] 备份 keystore（仓库外）与口令可用

---

## 7. 整改记录（2026-12-31 落地）

> 全部按 F-00 → F-19 顺序处理；本轮验证在本地离线环境完成（JDK 17 / Gradle 8.13）。
> 真机 / 模拟器运行时项（登录、定时签到、CI 仪器测试任务）未在本机复跑，已在验收清单里标注。

| 编号 | 状态 | 落地内容 | 验证 |
| --- | --- | --- | --- |
| F-00 | 已整改 | 全部改动提交为 `chore(release): 0.18.0`（含审查整改），打本地 tag `v0.18.0`；未推送远端 | `git status` 干净、`git log`/`git tag` 可查 |
| F-01 | 已整改 | `ConfigBackup` 增加 `ENGAGE_KEYS` / `encodeFrom` / `splitForWrite`；`ConfigBackupStore` 按归属分别读写 `wcm` 与 `wcm_engage`；坏 `cfg_v1` 不覆盖已有配置 | `ConfigBackupStoreTest`（4 例）通过 |
| F-02 | 已整改 | 新增 `WeiboHttpRedirectTest`(7) / `ConfigBackupStoreTest`(4) / `CheckinHistoryStoreTest`(4) / `PanelApiRequestTest`(3) / `CrashRecorderTest`(2) 与回归用例共 25 例；`coverageGate` 增补关键类聚合 ≥90%（实测 96.6%）并把 `:domain` 底线提到 40%（40.4%）；lint 重新纳入测试源码（0 errors / 0 warnings）；CI 新增 API 34 模拟器 `connectedDebugAndroidTest` 任务 | 728 用例 / 59 类全绿；lint / detekt / coverageGate 通过；CI 仪器任务待首次远端运行验证 |
| F-03 | 已整改 | `WeiboHttp.client` 关闭自动重定向，新增 `WeiboHttp.execute` 逐跳校验（https + 微博域名白名单、跨 host 去 Cookie、POST 302→GET、最多 5 跳）；探活 / 超话 / 帖子流 / 写接口 / 缩略图 / 原图下载全部改走该校验 | `WeiboHttpRedirectTest`（同 host 保留 Cookie、跨 host 去 Cookie、白名单外拒绝且不发、http 降级拒绝、跳数上限、POST 降级、逐跳吸收 Set-Cookie） |
| F-04 | 已整改 | `AccountStore.needsSealMigration(sealed, degraded)`：降级过就重跑全量封存；`AlcVault.resealIfNeeded` / `GuestSession.resealIfNeeded`；`WcmApp` 三处都封好才清 `SecretHealth` | `AccountStorePureTest` 新增 2 例 |
| F-05 | 已整改 | `PanelSettings` 令牌改 `SecretBox.sealOrPlain` 存储（读兼容明文），按原文缓存明文避免主线程重复解密 | 编译 / lint / 单测通过；真机升级路径待验 |
| F-06 | 已整改 | `HomeViewModel.refreshTopics` / `showTopics` 区分 `verify==null`（异常）与 `login==false`（失效），异常走 `markCheckError` + 新文案 `home_probe_failed_fmt` | 编译 / lint / 单测通过 |
| F-07 | 已整改 | 手动执行 / 单项执行 / 确认发送改挂 `AppScope`；`EngageService` 新增 `progress` / `running` StateFlow 与 `lastOutcome` / `lastPublishOutcome`；`EngageViewModel` 订阅并在 `running: true→false` 时统一收尾提示 | `EngageServiceTest` / `EngageServiceRunTest` 通过 |
| F-08 | 已整改 | `EngageViewModel` 去掉 `init` 里的 `refresh()`，仅 `onEnter()` 触发；`EngageStore.loadRuns` 按 runId 时间倒序只解析需要的条目 | 单测通过 |
| F-09 | 部分整改 | 新增 `CrashRecorder`：未捕获异常本地脱敏落盘（最多 3 条）并随 `Diagnostics` 导出；诊断包顶部提示含昵称 / UID / 崩溃栈。**未做**：联网上报、远程 kill-switch（需后端，超出本地工程范围） | `CrashRecorderTest`（2 例）通过 |
| F-10 | 已整改 | `LoginWebViewActivity.shouldInterceptRequest` 仅放行 https + 登录域子资源，其余 403 空响应；README 安全策略补充 API 23 明文差异说明（见 README「安全策略」） | 编译 / lint 通过 |
| F-11 | 已整改 | `CheckinService.runAll` 改 `for + break`，预算耗尽只打一行日志 | `CheckinServiceTest` 新增回归用例 |
| F-12 | 已整改 | `EngageWorker`、`EngageViewModel` 显式重抛 `CancellationException` | 编译 / 单测通过 |
| F-13 | 已整改 | `AccountStore` 增加按明文原文缓存的 `sealCached`（只缓存成功密文，上限 64 条） | 编译 / 单测通过 |
| F-14 | 已整改 | `LoginWebViewActivity.onVerified` 的 `fetchProfile` / `upsert` / `saveReloginState` / `AlcVault.save` 移入 `Dispatchers.IO`；`probeAlc` 留在主线程读 CookieManager | 编译 / lint 通过 |
| F-15 | 已整改 | `EngageStore.clearAll()` 加 `LOCK` 并清理全部账号的计数 / 台账 / 运行记录，清空文案解析缓存 | 编译 / 单测通过 |
| F-16 | 已整改 | `CrawlEngine.prefixOf` 补充时区口径注释（文件名固定东八区、界面日期跟设备时区，属有意为之） | 文档 |
| F-17 | 已整改 | README 重复行修正；`WcmApp` 注释与 README 口径一致；`proguard-rules.pro` 显式 keep `DailyCheckinWorker`（mapping 已核验类名保留） | mapping / 构建通过 |
| F-18 | 已整改 | `Diagnostics` 顶部提示包含昵称 / UID / 崩溃栈；设置页导出文案沿用「脱敏」但不再声称「不含任何可识别信息」 | 编译通过 |
| F-19 | 部分整改 | README 顶部新增「使用风险与分发」说明（协议 / 封号风险、仅 GitHub Releases 分发、上架前需合规评估）。**未做**：法务评估（非代码事项） | 文档 |

### 本轮门禁实测（2026-12-31）

- `detekt`（core / data / domain / app）：0 违规
- `lintDebug`（含测试源码）：0 errors / 0 warnings
- `testDebugUnitTest`：728 用例 / 59 类 / 0 失败 / 0 跳过
- `:app:jacocoTestReport`：行 4,861 / 18,231 = 26.7%；分支 2,900 / 16,220 = 17.9%；方法 1,247 / 4,184 = 29.8%
- `:app:coverageGate`：`:domain` 40.4% ≥ 40%；关键类聚合 96.6% ≥ 90%
- `assembleDebug` / `assembleRelease`：成功；release 4,746,769 字节 ≈ 4.53 MB

### 仍需在发布前人工确认

1. 推送主干与 `v0.18.0` tag，确认 GitHub Actions 的 `build-apk.yml`（含新增 `instrumented` 任务）全绿。
2. 真机回归：网页登录（含二次验证 / 取消）、升级覆盖安装（面板令牌与 cookie 自动从明文迁移为密文）、断网时首页提示、定时签到通知权限授予 / 拒绝、手动互动执行期间退出 Activity 不中断。
3. 上架任何应用商店前完成合规评估（F-19）。
