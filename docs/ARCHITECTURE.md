# 架构

- 这份文档说明 Watchful（中文界面叫"访问监控"）是怎么搭起来的: 整体结构、每个功能一步一步怎么实现、用了什么方法、为什么这样做。
- 写法: 先结论再细节。文件路径、类名、函数名都是代码里真实的名字，可以直接搜。
- 以代码为准。这里和代码不一致时，代码是对的，这里要改。
- 标着"还没实现"的部分是设计，代码里没有。
- 路径里的 `…` 代表 `src/main/kotlin/io/github/handsomevictor/accessmonitor`。比如 `core/…/core/rules/RuleEngine.kt`。

## 目录

1. [总览](#总览): 做什么、数据怎么流动、模块、边界规则
2. [分层和约定](#分层和约定): 三层、`Reading`、线程、依赖组装、错误处理、时间
3. [每个功能是怎么实现的](#每个功能是怎么实现的): 一个功能一小节
4. [数据库表（Room）](#数据库表room): 每张表、保留期、迁移
5. [性能和耗电](#性能和耗电)
6. [测试和检查](#测试和检查): 测试、静态检查、脚本
7. [构建和发布](#构建和发布): Gradle、版本目录、两个 workflow、签名
8. [构建配置](#构建配置): 四种构建
9. [权限清单](#权限清单androidmanifestxml)
10. [联网的主机](#联网的主机)
11. [参考代码](#参考代码)

## 总览

### 做什么，不做什么

- 做的事: 只读地看手机上每个 App 的这几样，把变化记下来，按规则给出提示。
  - 权限和特殊权限（无障碍、通知使用权、设备管理员、悬浮窗……）。
  - 最近一次访问敏感数据（位置、相机、麦克风、通讯录……）是什么时候、在前台还是后台。
  - 流量（按天、前台后台、Wi-Fi 和移动网络）。
  - 使用时长。
  - 安装、卸载、更新、换签名、权限增减这些变化。
- 不做的事:
  - 不卸载、不停用、不清数据、不撤销权限、不改 AppOps 模式、不改系统设置。要改任何东西，界面只给一个"在系统设置中打开"的入口，由用户自己去系统设置里改。
  - 不上传任何数据。没有统计、崩溃上报、广告、Google Play 服务、Firebase。
  - 不参与云备份和换机迁移（清单里 `allowBackup="false"`，`app/src/main/res/xml/data_extraction_rules.xml` 把每一类数据都排除）。
  - 不常驻后台。后台只有一个每 6 小时一次的 `JobScheduler` 任务。
- 本 App 自己发起的连接只有一个用途: 检查和下载本 App 自己的更新，只有正式版会做。联网权限的另一个用处是抓包: 替别的 App 把它们自己的连接转发出去，不连任何别的地方。
- 唯一会改变系统状态的功能是抓包（建立一个本地 VPN），只能由用户手动开启。见"抓包"一节。

### 数据怎么流动

```text
触发                          :data                                          :core（纯计算）
────                          ─────                                          ──────────────
MainActivity.onStart ─┐
下拉刷新 ─────────────┼─▶ Refresher ─▶ MonitorRepository.refresh
JobScheduler ─────────┘   SnapshotJobService ─▶ SnapshotRunner
                                        │
                                        ▼
系统接口（只读）              RefreshPipeline（Dispatchers.IO，同一时间只跑一个）
PackageManager ──────┐          1. 读数据库里上一次的状态
特殊权限的各个接口 ───┤          2. 读各数据源（网关）                 ◀──▶ SnapshotDiff.diff
AppOpsManager ───────┼─▶ 网关 ─▶ 3. 比对出变化                        ◀──▶ OpTimeline.infer
NetworkStatsManager ─┤  Reading  4. 算规则                            ◀──▶ RuleEngine.evaluate
UsageStatsManager ───┘           5. 在一个事务里写库
                                        │
                                        ▼
                              Room 数据库 monitor.db（15 张表）
                                        │ Flow（数据库一变就发新值）
                                        ▼
                              MonitorRepository（行转模型，Dispatchers.IO）
                                        │ Flow
────────────────────────────────────────┼──────────────────────────────────────────────────
:app                                    ▼
                              ViewModel（combine，Dispatchers.Default）  ◀──▶ AppList / Overview /
                                        │ StateFlow<UiState>                  FeedEntries / chart
                                        ▼
                              Screen（无状态的 Composable，只画算好的结果）
```

- 界面从不直接读系统。它只读数据库（经过 `MonitorRepository`），所以一打开就有上一次的内容，刷新在后台跑完以后数据库变了，界面自己跟着变。
- 系统接口只在两个地方被调用: 网关（`data/…/data/gateway/System*Gateway.kt`），和几处只关系到本 App 自己的调用（通知、安装更新、取图标、打开系统设置页）。
- 写数据库的只有四处: 刷新流程、保留期清理、改信任标记、清除全部数据。

### 模块

| 模块 | 类型 | 内容 | 依赖 |
|---|---|---|---|
| `:core` | 纯 Kotlin（JVM），不依赖 Android | 数据模型、规则引擎、快照比对、列表和各页面内容的整理、图表的几何计算、通知的判断、JSON 读写、时间和保留期、流量数字的格式化、版本比较、更新校验、抓包用的数据包解析和改写 | 无 |
| `:data` | Android 库 | 系统接口的封装（网关）、Room 数据库、仓库、刷新流程、定时快照任务、通知的计划、设置的存储、数据的导出和清除、更新里碰系统的部分、诊断 | `:core`（`api`） |
| `:capture` | Android 库 | 抓包: VPN 服务、转发、记录、开始和停止的入口和状态。它要用的纯逻辑在 `:core` 的 `net` 包里 | `:core`、`:data` |
| `:app` | Android 应用 | 界面、导航、`AppContainer`、界面触发的刷新、授权状态、发通知、更新的流程和界面 | `:core`、`:data`、`:capture` |
| `:benchmark` | Macrobenchmark（`com.android.test`） | 启动和滑动基准、生成 Baseline Profile | 被测的是 `:app` |
| `:probe` | Android 应用（仅调试用，不发布） | 探针 App: 开发时用来摸清系统接口的行为 | `:core`（只用 `net` 包，做抓包的原型） |

- 依赖方向只有一个: `:app` → `:data` → `:core`。`:core` 不依赖任何模块，也不依赖任何第三方库（测试除外）。
- `settings.gradle.kts` 里登记的就是这六个模块。

### 每个模块为什么存在

- `:core`: 能放进来的逻辑都放进来。
  - 原因: 纯 Kotlin 的代码在电脑上直接跑测试，不需要手机、模拟器，也不需要 Robolectric。规则、比对、整理、几何计算这些最容易出错的地方，都能用大量例子和 property test 守住。
  - 做法: 它是 `kotlin("jvm")` 模块（`core/build.gradle.kts`），根本没有 Android 的类可用。
- `:data`: 所有碰系统和碰磁盘的事。
  - 原因: 把"系统给了什么"和"我们怎么理解它"分开。网关只负责取数，整理交给纯函数（`Normalize`），判断交给 `:core`。
  - `:app` 的正式代码看不到 Room: 数据库只通过 `MonitorRepository` 用。
- `:capture`: 抓包单独一个模块。
  - 原因: 它是整个 App 里唯一允许有前台服务、唯一允许有循环的地方。单独放，静态检查可以按目录放行，别的模块一律不许。
- `:app`: 界面和组装。
  - 页面不含逻辑: 整理和计算在 `:core`，ViewModel 只是把几条数据流合起来。
- `:benchmark`: Macrobenchmark 要求测试 App 和被测 App 是两个进程，所以必须是单独的模块。
- `:probe`: 一个很小的 App，对每个数据来源做一次真实调用，把结果存成文件。它不进发布的 App。除了 `:core` 的 `net` 包（抓包的原型用），和正式代码不共用任何东西。

### 边界规则，和守着它们的检查

每条规则都有自动检查。规则只写在文档里是守不住的。

| 规则 | 怎么保证 |
|---|---|
| `:core` 里不出现 Android 的类 | 它是纯 JVM 模块，写了也编译不过；`scripts/static_checks.py` 的 T-PURE 再查一遍源码和构建脚本 |
| 没有轮询、闹钟、wakelock、`WorkManager`、定时器 | T-NOROLL 查全部源码。只有 `capture/` 下带 `// NOROLL-OK: 原因` 标记的循环放行 |
| 只读: 不调用任何会改变其他 App 或系统状态的接口 | T-READONLY 查全部源码（卸载、停用、授权、撤销、清数据、改 AppOps 模式、改系统设置、执行 shell 命令） |
| 只连白名单里的主机 | T-HOSTS 查源码和资源里每个写死的地址，并核对代码里的白名单和本文档"联网的主机"一节相同；运行时 `HostAllowlist` 在发请求前和每一跳跳转时各查一次 |
| 不带统计、广告、崩溃上报、Google Play 服务 | T-DEPS 查发布版的依赖清单 |
| 权限只能是权限表里的那几项 | T-MANIFEST 查发布版安装包的清单；`DebugManifestTest` 查调试版的权限正好是该有的那几项、没有安装更新那一项；`InstalledAppSmokeTest` 在设备上核对系统看到的权限 |
| 依赖只从 Google 和 Maven Central 下载 | `settings.gradle.kts` 里 `RepositoriesMode.FAIL_ON_PROJECT_REPOS`，模块自己加下载源会让构建失败 |
| 编译警告和 Lint 的警告都算错误 | 根 `build.gradle.kts` 的 `allWarningsAsErrors`；各模块 `lint { warningsAsErrors = true }` |
| 界面参数都是稳定的（Compose 能跳过重组） | `scripts/compose-stability.sh` 读 Compose 编译器的报告（T-STABLE） |
| 个人数据和密钥不进仓库 | `scripts/check-no-private-data.sh`（T-PRIVATE），提交前钩子自动跑 |
| 两个 workflow 的触发条件、权限、action 版本符合规则 | `scripts/workflow_check.py`（T-WORKFLOWS） |

每项检查具体查什么，见"测试和检查"。

## 分层和约定

### 三层

- `:core`（判断）: 输入是不可变的数据，输出是不可变的数据。不读时钟、不读磁盘、不碰系统。同样的输入永远给出同样的结果。
- `:data`（取数和存数）: 网关把系统接口变成 `Reading<T>`；`RefreshPipeline` 把读到的东西和数据库里的比对，写进数据库；`MonitorRepository` 把数据库变成 `Flow`。
- `:app`（显示）: 每个页面是三样东西。
  - `UiState`: 一个标了 `@Immutable` 的 data class，页面要显示的全部内容。里面的列表建好以后不再改。
  - `ViewModel`: 把仓库的几条 `Flow` 和用户在页面上选的东西合成一个 `StateFlow<UiState>`。整理用 `:core` 的函数，在后台线程上算。
  - `Screen`: 无状态的 Composable。参数只有 `UiState` 和一个装着回调的 `Actions` 对象。它可以直接放进测试和截图测试里。
  - 把 `Screen` 接上 `ViewModel` 和导航的那一层在 `app/…/ui/shell/Pages.kt`（`OverviewPage`、`AppsPage`、`AppDetailPage`……）。

### `Reading`: 读不到不等于没有

这是贯穿三层的一条约定，很多设计都是从它来的。

- 类型: `core/…/core/model/Reading.kt`。
  - `Reading.Ok(value)`: 读到了。
  - `Reading.Unavailable(reason, detail)`: 读不到。`reason` 是 `NOT_GRANTED`（没授权）、`UNSUPPORTED`（这个系统不支持）、`FAILED`（调用失败）三种之一。`detail` 只放异常的类名，不放报错的文字（文字里可能有包名）。
  - 辅助: `valueOrNull()`、`reasonOrNull()`、`map`。
- 为什么: 系统的很多接口在没授权时不报错，只返回空的结果。把空的结果当成"没有"，界面就会把"读不到访问记录"显示成"没有 App 访问过相机"，这是误导。
- 每一层怎么守:
  - 网关: 读不到时返回 `Unavailable`，不抛异常，也不用空列表代替。流量、使用情况、访问记录在调系统之前先检查授权（见各自的小节）。
  - 刷新流程: 每个数据源读没读到，记在 `read_state` 表（`lastAttempt`、`lastOk`、`okSince`、`reason`、`detail`）。读不到的数据源，数据库里它那部分保持上一次的值，不清空。
  - 规则引擎: 读不到的数据在输入里是 null，规则遇到 null 不下结论。
  - 仓库: `sources` 这条 `Flow` 给出每个数据源现在读不读得到（`SourceStatus`）。访问记录、流量这些 `Flow` 给的是"上一次读到的值"，界面必须两个一起看。
  - 界面: 读不到时用 `UnreadableNote` 写明读不到什么、为什么，不画成 0，也不画空的图。详情页的图是 `SectionUi.Loading / Unreadable(reason) / Ready(content)` 三种之一。
  - 一条读取情况都没有（从没检查过）也按"读不到"算，不按"没有"算。

### 线程

- 主线程只做三件事: Compose 的绘制、收 `StateFlow`、把点击转给 ViewModel。不做 IO，不做批量的系统调用，不做解析。
- 网关是普通的阻塞函数。`RefreshPipeline.refresh` 用 `withContext(dispatcher)` 把整个流程放到 `Dispatchers.IO` 上。
- 仓库的每条 `Flow` 都带 `flowOn(dispatcher)`（默认 `Dispatchers.IO`）: 行转模型、解析 JSON 不占主线程。
- ViewModel 的 `combine` 带 `flowOn(compute)`（默认 `Dispatchers.Default`）: 排序、筛选、分组、算图表都在这里。然后 `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 初始状态)`。
  - 等 5 秒才停止订阅: 转屏、切到别的页面马上回来时不用重新查。
- 页面用 `collectAsStateWithLifecycle` 订阅: App 退到后台以后停止订阅数据库，后台的定时快照写库时界面不跟着重算。
- 跟着整个 App 走的事（界面触发的刷新、看授权状态、更新的流程、盯着设置）在 `AppContainer` 的 `appScope` 里跑（`SupervisorJob() + Dispatchers.Default`）。页面关了，已经开始的刷新照常跑完。
- 定时快照任务有自己的范围（`SnapshotJobService` 里的 `CoroutineScope(SupervisorJob() + Dispatchers.Default)`），系统让它停时取消。
- 同一时间只跑一个刷新: `RefreshPipeline` 里一把 `Mutex`。`refresh` 用 `tryLock`，拿不到就返回 `RefreshOutcome.AlreadyRunning`；`exclusive { }`（导出、清除用）是等到锁再做。
- 没有任何定时器和轮询。看起来需要"盯着"的事都改成"有事发生时看一次": 进入前台、窗口重新拿到焦点、页面出现、用户点了按钮。
- 分发器、时钟、时区都是构造函数的参数（`dispatcher: CoroutineDispatcher`、`clock: () -> Long`、`zone: () -> ZoneId`），测试里换成可控的。

### 依赖组装: 手写的 `AppContainer`

- 文件: `app/…/AppContainer.kt`。`MonitorApp`（`Application`）在 `onCreate` 里建一个，`MainActivity` 和 `SnapshotJobService` 从它拿东西。
- 没有用依赖注入框架。原因: 要组装的东西只有几十个，一个文件看得完；不多一个依赖，不多一步代码生成，启动时也没有反射。
- 每一样都是 `by lazy`: 用到时才建。启动时只建启动要用的那几样，定时任务被系统叫醒时也只建它用到的那一条链。
- 里面有什么（按依赖顺序）:
  - `database`（`MonitorDatabase.open`）、六个网关、`grants`（`SystemGrantGateway`）。
  - `pipeline`（`RefreshPipeline`）、`repository`（`MonitorRepository`）、`refresher`（`Refresher`）、`grantMonitor`（`GrantMonitor`）。
  - `settings`（`DataStoreSettings`）和 `userSettings`（`StateFlow<UserSettings?>`，null 是还没从文件里读出来）。
  - `iconLoader`（Coil 的 `ImageLoader`）、`notifier`（`SnapshotNotifier`）、`snapshotWork`（定时任务要做的事）、`userData`（导出和清除）。
  - 更新用的一串: `UrlConnectionTransport` → `UpdateClient` → `UpdateDownloader` → `updates`（`UpdateController`）。
  - 几个动作: `keepSnapshotScheduleInStep()`、`cleanHistoryIfDue()`、`storageBytes()`、`noticeChannelOn()`、`networkAllowed()`、`finishOnboarding()`、`ensureNotificationChannel()`、`runSelfCheck()`。
- ViewModel 通过各自的 `factory(...)` 拿依赖，在 `MainActivity` 里用 `viewModels { factory }` 建。六个: `OverviewViewModel`、`AppsViewModel`、`FeedViewModel`、`AppDetailViewModel`、`SettingsViewModel`、`UpdateViewModel`。每种整个 App 只有一个，所以都标了 `@Stable`。
- 测试: `AppContainerTest`。

### 错误处理

- 系统接口的异常在网关里就地变成 `Reading.Unavailable`（`SystemPackageGateway.kt` 里的 `readSafely`）: `SecurityException` → `NOT_GRANTED`，`UnsupportedOperationException` → `UNSUPPORTED`，别的 → `FAILED`。
- 网关按约定不抛异常；真抛了，刷新流程也只把那一个数据源记成读取失败，别的继续。
- 一个数据源读不到不算"刷新失败"。`Refresher` 的 `RefreshState.failed` 只在整个流程抛了异常时才是 true，界面这时显示一句话加"重试"（`ErrorLine`），不弹对话框。
- 数据库里读不懂的行（坏的 JSON、不认识的规则编号、不认识的枚举名）跳过，不让一条坏记录挡住整页。
- DataStore 的文件坏了就换成空的（设置可以重设，不能让 App 打不开）。
- 来自网络的输入（发布信息、校验文件）任何内容都不能让解析抛异常: `ReleaseParser.parse` 对所有输入都返回一个结果。更新的每种失败是 `UpdateFailure` 里的一种，界面按它显示原因。
- 导出的失败分三种（`ExportFailure`: 打不开、没写完、读不出来），结果写在设置页那一行上。

### 时间和时区

- 存的都是毫秒时间戳。"没有"用 NULL，不用 0 或 -1（系统用 -1 和 0 表示"没有记录"，在网关里就换成 null）。
- `:core` 的函数都接收时间参数，不自己读系统时间。这样规则和比对的测试可以随便指定"现在"。
- 三种"天":
  - 流量按 UTC 的天存（`net_daily.day`）。原因: 系统的流量统计是按固定的时间桶给的，用 UTC 存不受换时区、夏令时影响。代价是"今天"和手机上的今天可能差几个小时，详情页的流量图下面有一句说明（`TrafficUi.dayBoundary`，手机时区正好是 UTC 时不显示）。
  - 使用情况按系统划分的一天存（`usage_daily.startTime`、`endTime`），不自己重新切。
  - 界面上的"哪一天"按手机的时区算（`FeedEntries.dayOf`、`WhenText.dayOf`），是一个从纪元起的天数。
- `core/…/core/time/TimeBuckets.kt`: `MINUTE`、`HOUR`、`DAY` 常量；`fixed`（固定长度的桶）；`days(start, end, zone)`（按时区切天，夏令时那天不是 24 小时也切得对）；`sum`、`indexOf`。桶的个数有上限（`MAX_BUCKETS`），参数错了不会切出几百万个。
- `core/…/core/time/DayDistance.kt`: 一个日子离今天多远，五种: `TODAY`、`YESTERDAY`、`THIS_WEEK`（6 天以内）、`THIS_YEAR`、`OTHER_YEAR`。
- `app/…/ui/components/WhenText.kt`: 全 App 唯一把时间写成字的地方。
  - `moment`（"今天 09:00""昨天 09:00""周一 09:00""6月3日 09:00"，不在今年的才带年份）、`day`、`date`、`stamp`（列表行右边的短写法）、`header`（按天分组的小标题）。
  - 月日的写法取当前语言的日期格式再去掉年份（`monthDayPattern`），不写死。
  - "今天"是哪一天由 `UiState` 带过来，是算出这份状态的那一刻。画的时候不看时钟: 页面不定时重画，文字和它旁边的数据是同一刻算出来的，放着不动也不会自己变错。
  - 它是普通的类，不是 Composable，可以直接测（`WhenTextTest`）。
- `core/…/core/time/Retention.kt`: 保留期（`RetentionPeriod`: 30、90、365 天，默认 90）和截止时间的计算。

### `:core` 的包

路径都在 `core/…/core/` 下。全部是纯函数和不可变的数据。

- `model`: `AppRecord`、`AppState`、`Snapshot`、`PermissionState`、`Protection`、`SpecialAccessType`（13 种）、`OpAccess`、`OpMode`、`OpEvent`、`NetUsage`、`UsageDay`、`ChangeEvent`、`Finding`、`RuleId`、`Severity`、`Evidence`、`DataCategory`（17 类数据）、`AppComponents`、`Reading`。抓包用的模型以后和抓包一起加。
- `rules`: `RuleEngine`、`AppFacts`、`RuleThresholds`、`Findings`。见"规则引擎和提示"。
- `diff`: `SnapshotDiff`（状态的比对，结果无损）、`OpTimeline`（从前后两次的访问记录推断时间线上的点）。
- `catalog`: 三张对照表。
  - `OpCatalog`: 关心哪些敏感操作、每个操作属于哪类数据、哪些操作必须有哪项权限才做得了（规则 R19 用）。
  - `PermissionCatalog`: 权限名到数据类别、权限和操作的对应。
  - `PackageCatalog`: 系统核心组件名单、应用商店名单、已知数据收集组件名单（现在是空的）、UID 的换算。
- `list`: 应用列表的一行（`AppListItem`）和筛选、排序（`AppList`）。
- `overview`: 总览页四张卡片的内容（`Overview`）。
- `detail`: 详情页"权限"分区（`PermissionSections`）和最上面的摘要（`DetailSummary`）。
- `feed`: 动态页的内容（`FeedEntries`）和一条变化对应哪条提示（`FeedLevels`）。
- `chart`: 图表要画的内容和几何计算。`Timeline`（`Timeline.kt`）、`BarCharts`（`BarChart.kt`）、`TimeWindow` 和 `ChartZoom`（`TimeWindow.kt`）、`AxisLabels` 和 `TimeTicks`（`AxisLabels.kt`）、`ValueAxes`（`ValueAxis.kt`）、`Share`（`Share.kt`）。
- `notify`: 一次定时快照之后该不该发通知、发什么（`SnapshotNotice`）。
- `json`: 手写的 JSON 读写（`Json`）和两个编解码器（`ChangeEventCodec`、`EvidenceCodec`）。
  - 没有引入 JSON 库: 要存的结构很少，自己写的够用，少一个依赖。
  - 解析是严格的，嵌套深度有上限（`MAX_DEPTH`）。`Json.encode` 给出字符串；`Json.write` 直接写进输出流，导出数据时一行一行写，不先拼成一整块。
  - 编解码无损: null 的字段不写，集合排好序，不认识的字段忽略。数据库里的 `detailJson` 和 `evidenceJson` 用它。
- `time`: `TimeBuckets`、`DayDistance`、`Retention`。
- `format`: 流量数字的格式化（`ByteFormat`，1000 进位，和系统设置一致；数字和单位之间用不换行的空格）。
- `update`: 应用内更新里所有不需要 Android 的部分。见"应用内更新"。
- `net`: 抓包要用的纯逻辑: 数据包头的解析和构造、校验和、地址改写、会话表、DNS 报文、虚拟域名服务器地址的判断和选服务器、从 TLS 握手和 HTTP 请求里取域名、连接记录的合并。见"抓包"。

### `:data` 的目录

路径都在 `data/…/data/` 下。

- `gateway/`: 网关的接口（`Gateways.kt`）、真实实现（`System*Gateway.kt`）、整理原始数据的纯函数（`Normalize.kt`）、假实现（`FakeGateways.kt`）。
- `db/`: `Entities.kt`（15 张表）、`Daos.kt`（`StateDao`、`OpsDao`、`UsageDao`、`FeedDao`、`CaptureDao`）、`MonitorDatabase.kt`。
- `refresh/`: `RefreshPipeline.kt`、`Rows.kt`（行和模型的互转）、`RetentionCleaner.kt`。
- `repo/`: `MonitorRepository.kt`，界面唯一的数据入口。
- `job/`: `SnapshotJob.kt`（定时快照任务的全部: `SnapshotSchedule`、`SnapshotJobService`、`SnapshotRunner`）。
- `notify/`: `SnapshotNotices.kt`（`SnapshotNoticePlanner`、`NotifyingSnapshot`、`NoticePoster`）、`NoticeStore.kt`。
- `settings/`: `SettingsStore.kt`（`UserSettings`、`DataStoreSettings`）。
- `export/`: `DataExporter.kt`、`LocalData.kt`。
- `update/`: `UrlConnectionTransport.kt`、`ApkInspector.kt`、`UpdateInstaller.kt`、`UpdateStore.kt`。
- `diag/`: `SelfCheck.kt`。
- 清单 `data/src/main/AndroidManifest.xml`: 声明数据层用到的四项权限和 `SnapshotJobService`，构建时合并进 `:app` 的清单。

### `:app` 的目录

路径都在 `app/…/` 下。

- 顶层: `MonitorApp.kt`、`MainActivity.kt`、`AppContainer.kt`、`Refresher.kt`、`GrantMonitor.kt`。
- `ui/shell/`: 外壳（`AppShell.kt`: 底部四个标签加 `NavDisplay`）和 `Pages.kt`。
- `ui/nav/`: `Route.kt`、`Navigator.kt`。
- `ui/overview/`、`ui/apps/`、`ui/detail/`、`ui/feed/`、`ui/settings/`、`ui/onboarding/`: 各个页面。
- `ui/charts/`: 三种图和它们共用的部分。
- `ui/components/`: 通用组件。
- `ui/icons/`: 自己画的线条图标（`AppIcons.kt`）和 App 图标的加载器（`AppIconLoader.kt`）。
- `ui/theme/`: `Theme.kt`、`Color.kt`。
- `ui/TestTags.kt`: 界面元素的固定名字，性能基准靠它找元素。
- `notify/SnapshotNotifier.kt`、`update/UpdateController.kt`、`export/UserData.kt`、`diagnostics/`（`DiagnosticsScreen.kt`、`SelfCheckRunner.kt`）。

## 每个功能是怎么实现的

- 每一小节按同一个顺序写: 给用户看什么 → 数据从哪来（接口、授权、读不到时怎样）→ 经过哪些类 → 存在哪 → 怎么比较和计算 → 界面怎么显示 → 取舍和已知限制 → 由哪些测试守着。
- 数据源的编号（S1 到 S7）和设计文档 `docs/DATA_SOURCES.md` 里的一样。这里把要点写全，不需要看那份文档。

| 编号 | 数据 | 系统接口 | 要什么授权 |
|---|---|---|---|
| S1 | 已装的 App、权限、签名 | `PackageManager` | 清单里的 `QUERY_ALL_PACKAGES`，不用用户操作 |
| S2 | 特殊权限、默认应用 | 每种一个接口（见下） | 不用 |
| S3 | 每个敏感操作最近一次访问 | `AppOpsManager`（反射） | `GET_APP_OPS_STATS`，用 ADB 授予一次 |
| S4 | 访问的时间线 | 没有接口，由前后两次 S3 推断 | 同 S3 |
| S5 | 流量 | `NetworkStatsManager` | "使用情况访问"，用户在系统设置里开 |
| S6 | 使用时长 | `UsageStatsManager` | 同 S5 |
| S7 | 连接记录（抓包） | 本地 `VpnService`，见"抓包"。由用户在抓包页手动开始 | 用户在系统的确认框里允许本 App 建 VPN |

### 应用列表和单个应用的权限（S1）

- 给用户看什么:
  - 应用页的列表: 每个 App 一行，名称、提示的最高级别、有权限的数据类别、7 天后台流量。
  - 详情页的头部（名称、包名、版本、"系统应用""已卸载"的小标签）、"权限"分区、"应用信息"、"技术信息"（UID、目标 SDK、签名摘要、声明的服务和开机自启接收器）。
- 数据从哪来:
  - `PackageManager.getInstalledPackages`，带 `GET_PERMISSIONS` 和 `GET_SIGNING_CERTIFICATES`。一次调用拿到全部 App 和它们申请的权限、授予情况、签名。
  - 要 `QUERY_ALL_PACKAGES`（写在清单里，系统直接给，不用用户操作）。
  - 有没有桌面图标: 一次 `queryIntentActivities` 查出全部能从桌面打开的包，不逐个问。
  - 安装来源: `getInstallSourceInfo`。名称: 应用自己的标签。这两项要逐个 App 问系统，慢，所以调用方把上次读到的记录传进来（`installedApps(known)`），版本号和更新时间都没变的 App 沿用上次的。
  - 签名: 只有一个签名者时取 `signingCertificateHistory`（带轮换历史），多个签名者时取 `apkContentsSigners`。每张证书算 SHA-256，存成一个集合。
    - 为什么带轮换历史: 开发者按系统的办法换密钥以后，旧签名者还在历史里。规则 R04（换了签名）只在"前后两次没有一个相同的签名者"时才报，这样正常的密钥轮换不会被误报。
  - 权限的保护级别（普通、危险、签名、其他）逐个权限问系统，结果缓存着，同一个权限只问一次；有 App 装了或更新了才清掉重问。
  - 读不到时: 抛的异常变成 `Reading.Unavailable`。读到的列表是空的也当成读取失败（手机上不可能一个 App 都没有，空的只会是出了问题）。
- 经过哪些类: `SystemPackageGateway.installedApps` → `RefreshPipeline`（第 1 步）→ `SnapshotDiff.diff` → 写库。
- 存在哪: `app`（每个 App 一行）、`permission_state`（每个 App 每项权限一行）、`permission_seen`（见规则 R19）。
- 怎么计算:
  - 列表的一行: `MonitorRepository.appList()` 把五条数据流合起来（还装着的 App、提示、有类别的已授予权限、最近访问、7 天后台流量），每个 App 调一次 `AppList.item` 得到 `AppListItem`。提示的概况不含标了"我信任"的。
  - 筛选和排序: `AppList.apply(items, filter, sort, …)`。筛选条件是 `AppFilter`（搜索词、系统还是用户应用、有没有提示、有没有桌面图标、有哪类权限、最近 24 小时访问过哪类数据）。排序是 `AppSort`（严重程度、名称、后台流量、最近访问、安装时间）。分不出先后时按名称再按包名，所以结果和输入的顺序无关。名称按当前语言的习惯排（`Collator`，中文按拼音）。
  - 详情页的"权限"分区: `PermissionSections.build(permissions, ops, deniedSince)`。按数据类别分组；每项权限正好出现一次；访问记录挂在对应的权限上；没有对应权限的访问（没申请那个权限，或者像剪贴板那样本来就不需要权限）单独列。
  - 详情页最上面的摘要: `DetailSummary.build`。只数事实（几条提示、最严重的是哪条、拿到了哪几类数据），不写"安全"或"危险"。
- 界面: 见"应用页"和"应用详情页"。
- 取舍和已知限制:
  - 只看当前用户空间。工作资料里的 App 不在范围内。
  - "声明的服务和开机自启接收器"不存库: 只在详情页展开"技术信息"时按单个 App 现读一次（`ComponentGateway`，`MonitorRepository.components`），因为每个 App 可能有几百个组件，全存下来没有用处。
  - 卸载了的 App 记录保留（`app.removedAt` 填上时间），它的当前状态（权限、特殊权限、最近访问、信任标记）删掉，历史留着。
- 测试: `SystemPackageGatewayTest`、`SystemComponentGatewayTest`、`NormalizeTest`（`:data`）；`AppListTest`、`PermissionSectionsTest`、`DetailSummaryTest`、`CatalogTest`（`:core`）；模拟器上的 `scripts/signer-rotation-check` 核对系统给的签名集合里确实带轮换历史。

### 特殊权限和默认应用（S2）

- 给用户看什么: 详情页"权限"分区里的特殊权限；动态页里"开启了无障碍"这类变化；规则 R05、R06、R07、R09、R10、R14、R16。
- 一共 13 种（`SpecialAccessType`），各读各的:

| 类型 | 怎么读 |
|---|---|
| 无障碍 | `AccessibilityManager` 里启用的服务 |
| 通知使用权 | `Settings.Secure` 的 `enabled_notification_listeners` |
| 设备管理员 | `DevicePolicyManager.getActiveAdmins` |
| 输入法 | `InputMethodManager.getEnabledInputMethodList` |
| 悬浮窗、所有文件访问、使用情况访问、安装未知应用、修改系统设置 | `AppOpsManager.checkOpNoThrow`，只问申请了对应权限的 App |
| 默认短信、默认电话 | `Telephony.Sms.getDefaultSmsPackage`、`TelecomManager.getDefaultDialerPackage` |
| 默认浏览器、默认桌面 | 用一个标准的 Intent 问系统谁来处理 |

- 都是只读的查询，不需要授权。
- 读不到时: 每种单独返回一个 `Reading`。一种读不到不影响别的；读不到的那一种在数据库里保持上一次的值，并在 `read_state` 里记一行（数据源的名字是 `special:<类型>`）。
- 经过哪些类: `SystemSpecialAccessGateway.read(apps)` → `Normalize`（判断 AppOps 模式算不算"开着"、从组件名里取包名、认出系统的"选择应用"窗口）→ `RefreshPipeline`（第 2 步）。
- 存在哪: `special_access`。有一行就是持有，没有行就是没有。
- 怎么比较: 和 S1 一起交给 `SnapshotDiff.diff`，得到 `ChangeEvent.SpecialAccessChanged`。某一种第一次读到时只当起点，不产生"新开启"的变化（不然装上以后第一次读到就会报一堆）。
- 取舍:
  - 悬浮窗这几种只问申请了对应权限的 App: 没申请的不可能有，不用为每个 App 多一次系统调用。
  - 没有默认浏览器（系统弹"选择应用"窗口）时，处理者是系统的选择器，不能当成"默认浏览器是系统"。`Normalize.defaultHandler` 认出这种情况，返回没有。
- 测试: `SystemGatewaysTest`、`NormalizeTest`、`RefreshPipelineTest`。

### 敏感访问记录（S3）和访问时间线（S4）

- 给用户看什么:
  - 总览页"敏感访问"卡片: 每类数据最近 24 小时有几个 App 访问过。
  - 应用页的筛选"最近访问过某类数据"和按最近访问排序。
  - 详情页"权限"分区里每项权限下面的"最近一次访问"，和"访问时间线"图。
  - 规则 R03、R13、R19、R20。
- 数据从哪来（S3）:
  - `AppOpsManager.getPackagesForOps(String[])`。这个方法不在公开的 SDK 里，用反射调（`ReflectiveAppOpsSource`），返回的对象也用反射读。
  - 只查 `OpCatalog.WATCHED_OPS` 里的操作（位置、相机、麦克风、通讯录、通话记录、短信、日历、账号、设备标识、存储和媒体、传感器、附近设备、剪贴板、使用情况、录屏、悬浮窗、通知）。系统不认识其中某个名字时，退回成查全部操作再自己筛。
  - 每个（App、操作）给出: 模式、最近一次前台访问、最近一次后台访问、最近一次被拒绝、最近一次的时长、现在是不是正在用。
  - 授权: `GET_APP_OPS_STATS`。它是只能用 ADB 授予的权限，引导第 3 步给出要在电脑上运行的那条命令。
  - **先检查授权再问系统**: 没有这项权限时系统不报错，只悄悄返回本 App 自己的记录。那样会被当成"别的 App 都没有访问过"。所以 `SystemAppOpsGateway` 先 `checkSelfPermission`，没有就直接返回 `NOT_GRANTED`。
  - 反射找不到方法（系统改了）时返回 `UNSUPPORTED`，界面写"这个系统不支持"。
- 时间线（S4）怎么来:
  - 系统只给"最近一次"，不给历史（系统的历史接口普通 App 读不到）。
  - 做法: 每次刷新时，把这次读到的"最近一次"和数据库里上次的比。时间变了，就说明这两次刷新之间至少发生过一次访问，在时间线上记一个点（时间是系统给的那个"最近一次"）。
  - `OpTimeline.infer(packageName, old, new)`: 前台和后台分开比；时长只在这个点就是最近那次访问时才带。
  - `OpTimeline.firstBackgroundAccesses`: 一个 App 第一次在后台访问某个操作，产生一条 `ChangeEvent.FirstBackgroundAccess`（只在前后两次可以比的时候）。
- 经过哪些类: `SystemAppOpsGateway.read()` → `Normalize.ops`（只留当前用户空间、-1 换成 null）→ `RefreshPipeline`（第 3 步，`trackOps`）→ `OpTimeline`。
- 存在哪:
  - `op_last`: 每个（App、操作）的当前值。只重写变了的行。
  - `op_event`: 时间线上的点。（App、操作、时间、前后台）上有唯一索引，插入时冲突就忽略，同一个点只存一次。
- 界面:
  - 详情页的时间线: `AppDetailViewModel.timeline` 读 `MonitorRepository.timeline(包名, 起点)`，用 `Timeline.build(events, window)` 整理成每类数据一行、同一时刻的几个操作合成一个标记。
  - 一行的文字: `DetailText` 把一次访问写成一句话（发短信和读剪贴板各有自己的说法）。
- 取舍和已知限制（界面上都写明了）:
  - 时间线是推断的，不是完整的记录。两次刷新之间访问了很多次，也只看得到最后一次。所以时间线上的一个标记是"某次检查时看到的最近一次访问"，图上不写次数。
  - 刷新越勤，时间线越细。后台每 6 小时一次，打开 App 时再一次。
  - 访问记录从什么时候起才不间断，由 `read_state` 的 `okSince` 给出。图的范围比它早时，图下面说明更早的可能不全。
  - 时间在将来的记录（系统时间被改过）规则不采信。
- 测试: `SystemAppOpsGatewayTest`（给反射喂方法名相同的替身对象）、`NormalizeTest`、`OpTimelineTest`、`TimelineTest`、`RefreshPipelineTest`；模拟器上的冒烟测试核对真实的反射调用。

### 流量（S5）

- 给用户看什么: 总览页"后台流量前几名"；应用页每行的"7 天后台流量"和按后台流量排序；详情页的流量图（按天，可以按前台后台分，也可以按 Wi-Fi 和移动网络分）；规则 R02、R12、R21。
- 数据从哪来:
  - `NetworkStatsManager.querySummary`，Wi-Fi 和移动网络各查一次。一次查询返回这段时间里每个 UID 的收发字节，带前台后台的状态。
  - 授权: "使用情况访问"（`PACKAGE_USAGE_STATS`），用户在系统设置里开。
  - 先检查授权（`SystemGrantGateway`），没开就不问系统，返回 `NOT_GRANTED`。
  - 要按天的数字就一天问一次: 系统的一次查询只给合计，不给按天的明细。
- 经过哪些类: `SystemNetStatsGateway.query(start, end)`（内部的 `NetStatsSource` 负责真正的系统调用）→ `Normalize.net`（按 UID 和网络类型合计）→ `RefreshPipeline.readNet`（第 4 步）。
- 存在哪: `net_daily`，主键（`uid`、`day`、`network`），四个数（前台收、前台发、后台收、后台发）。`day` 是 UTC 的天。
- 怎么读才是增量的:
  - 第一次往回补 14 天（`NET_BACKFILL_DAYS`）。
  - 之后从上次读到的那一天开始重读到今天: 上次那一天当时还没过完，数字是半截的，要重读一次盖掉。
  - 只重写变了的行。
- 怎么计算:
  - 总览页: `MonitorRepository.trafficByUid(since)` 在数据库里按 UID 合计，`Overview.topTraffic` 取后台流量前 5 名，配上 App 的名字。"24 小时"取昨天加今天两个 UTC 的天（`Overview.trafficSince`）。
  - 详情页: `BarCharts.traffic(usage, since, now, split, recordedSince)` 把每天的数切成一根根柱。没有记录的天（存档还没开始）和"是 0"的天分开，前者铺一层底色，不画成 0。
  - 数字的写法: `ByteFormat`，1000 进位，和系统设置里一致。
- 取舍和已知限制:
  - 流量是系统按 UID 记的。几个 App 共用一个 UID（比如一批系统组件）时分不开。界面写明"这是它们的合计，另外还有 N 个应用"；依赖流量的规则对共用 UID 的 App 不下结论。
  - 按 UTC 的天存，见"时间和时区"。
  - `NetworkStatsManager` 在 Robolectric 里模拟不了，所以把系统调用拆成一个内部接口（`NetStatsSource`）: 网关的判断逻辑用假的来源测，真实的那一小段由模拟器上的冒烟测试核对。
- 测试: `SystemGatewaysTest`、`NormalizeTest`、`BarChartTest`、`OverviewTest`、`ByteFormatTest`、`RefreshPipelineTest`。

### 使用情况（S6）

- 给用户看什么: 详情页的"使用时长"图（每天打开了多久）和合计；规则 R12、R19、R21 里的"有没有用过"。
- 数据从哪来:
  - `UsageStatsManager.queryUsageStats`，按天的粒度（`INTERVAL_DAILY`）。每个 App 每天给出前台时长、带常驻通知运行的时长、最近一次使用的时间。
  - 授权: "使用情况访问"，和流量是同一项。
  - **先检查授权再问系统**: 没开时这个接口不报错，只返回空列表，会被当成"所有 App 都没被打开过"。
- 经过哪些类: `SystemUsageGateway.daily(start, end)` → `Normalize.usage` → `RefreshPipeline.readUsage`（第 4 步）。
- 存在哪: `usage_daily`，主键（`packageName`、`startTime`）。`startTime` 和 `endTime` 是系统划分的这一天的起止。
- 增量: 第一次往回补 30 天（`USAGE_BACKFILL_DAYS`），之后每次重读最近 2 天（`USAGE_OVERLAP_DAYS`）盖掉没过完的那一天。
- 怎么计算:
  - 详情页: `BarCharts.usage` 和 `BarCharts.usageTotals`，按手机时区的天。
  - 规则要知道"从什么时候起一直看着这个 App 的使用情况": `UsageCoverage.knownSince`（`refresh/Rows.kt`）。存档中间有超过 26 小时的缺口时，从缺口之后重新算起。原因: 缺口里 App 有没有被打开过不知道，不能说"这段时间没用过"。
- 取舍: 系统只保留有限的历史，而且按它自己的时间切天。这里不重新切，照存。
- 测试: `SystemGatewaysTest`、`NormalizeTest`、`RowsTest`、`BarChartTest`。

### 快照和变化比对

- 给用户看什么: 动态页的每一条变化；总览页的"最近变化"；通知。
- "快照"是什么: 一次刷新读到的全部 App 的状态（`Snapshot(time, apps)`，每个 App 是 `AppState`: 基本信息、权限、特殊权限）。数据库里不存整份快照，只存当前状态和每次的变化，`snapshot` 表只记"哪次刷新、什么时候、谁触发的"。
- 怎么比: `SnapshotDiff.diff(old, new): List<ChangeEvent>`（`core/…/core/diff/SnapshotDiff.kt`）。
  - 输出的种类（`ChangeEvent`）: `Installed`、`Removed`、`Updated`（版本变了）、`InfoChanged`（名称、桌面图标、安装来源等）、`SignatureChanged`、`PermissionChanged`（新申请的、新授予的、撤销的）、`SpecialAccessChanged`、`FirstBackgroundAccess`。
  - 顺序固定: 按包名，同一个 App 里先基本信息、再签名、再权限、再特殊权限。
  - 无损: `SnapshotDiff.apply(base, events, time)` 把变化重新套回旧状态，得到的和新状态一样。property test 守着这一条，保证变化记录没有漏掉任何信息。
- 存在哪: `change_event`（`type` 加 `detailJson`，用 `ChangeEventCodec` 编码），每条带着它属于哪次快照（`snapshotId`）。
- 怎么整理给界面: `FeedEntries.of(records)`（`core/…/core/feed/FeedEntries.kt`）。
  - 同一次检查里同一个 App 同一种权限变化合成一行（一次更新可能新增几十项权限）。
  - 应用信息的变化拆成"改了名称、桌面图标、安装来源"。
  - 签名的变化分成"整个换了（和规则 R04 用同一个判断）、有增减、第一次读到、没读到"。
  - 没有可说的记录不出现（比如只有签名不同的那条基本信息变化，签名另有一条）。
  - `FeedEntries.records` 从记录里找出已经卸载的 App 的名称；`FeedEntries.dayOf` 算一个时间是哪一天。
  - `FeedLevels`: 这条变化同时对应着哪条提示、是什么级别。只认"有了这个变化就一定命中"的几条: 签名整个换了（R04），和六种特殊权限新开启（无障碍 R05、通知使用权 R06、设备管理员 R07、所有文件访问 R09、悬浮窗 R14、使用情况访问 R16）。系统核心组件和规则那边一样降成"信息"。
- 取舍:
  - 第一次刷新只是起点，不产生变化记录。不然装上 App 以后动态页会一下子出现几百条"安装了"。
  - 这次没读到应用列表时不比对（没法区分"卸载了"和"没读到"）。
- 测试: `SnapshotDiffTest`（含往返的 property test）、`ModelCodecsTest`、`FeedEntriesTest`、`FeedLevelsTest`、`RefreshPipelineTest`。

### 规则引擎和提示

- 给用户看什么: 应用页每行的级别标记；总览页"需要关注"；详情页的"提示"（每条能展开看: 这个级别是什么意思、这条提示是什么意思、可以怎么做、依据）。
- 入口: `RuleEngine.evaluate(facts: AppFacts): List<Finding>`（`core/…/core/rules/RuleEngine.kt`）。纯函数，对任何输入都不抛异常。
- 输入 `AppFacts`（`rules/AppFacts.kt`）: 一个 App 的全部事实。
  - `state`（基本信息、权限、特殊权限）、`now`、`recentChanges`（最近的变化，带时间）、`ops`（最近访问）、`opEvents`（时间线上的点）、`deniedSince`（每项权限从什么时候起看到它是"未授予"）、`usage`（`UsageFacts`: 从什么时候起一直看着、最近一次使用、每天的使用、流量、是不是共用 UID）、`specialAccessKnown`（哪几种特殊权限这次读到了）、`specialAccessSince`。
  - 读不到的数据是 null 或者不在集合里。
- 输出 `Finding(packageName, rule, severity, evidence)`:
  - `severity`: `HIGH`、`MEDIUM`、`LOW`、`INFO`。每条规则有自己的级别（`RuleId`）。
  - `evidence`: 依据，一组 `Evidence`（`KnownCollector`、`NoLauncherIcon`、`GrantedPermission`、`DeniedPermission`、`Access`、`Special`、`Traffic`、`RegularUpload`、`NotUsed`、`SignatureChange`、`Installer`、`PersistentSystemUid`）。界面把每条依据写成一句话（`DetailText`），用户可以对着核对。
  - 每条命中的规则都带依据；结果按规则编号排序、不重复。
- 规则表（阈值都在 `rules/RuleThresholds.kt`）:

| 规则 | 级别 | 什么时候命中 |
|---|---|---|
| R01 | 高 | 包名在已知数据收集组件名单里。名单（`PackageCatalog.KNOWN_COLLECTORS`）现在是空的，所以这条现在不会命中 |
| R02 | 高 | 没有桌面图标，至少有一项已授予的危险权限，最近 7 天有流量。系统应用是"中" |
| R03 | 高 | 最近 24 小时在后台访问过位置、相机或麦克风 |
| R04 | 高 | 签名整个换了: 前后两次都读到了签名，并且没有一个相同的签名者。发现以后提示 30 天 |
| R05 | 中 | 开着无障碍服务 |
| R06 | 中 | 有通知使用权 |
| R07 | 中 | 是设备管理员 |
| R08 | 中 | 授予了后台位置（`ACCESS_BACKGROUND_LOCATION`） |
| R09 | 中 | 有所有文件访问权限 |
| R10 | 中 | 第三方输入法已启用，并且有联网权限 |
| R11 | 中 | 最近 7 天新授予了危险权限，并且现在还授予着 |
| R12 | 中 | 30 天没在前台用过，但最近 7 天后台流量超过 10 MB |
| R13 | 中 | 最近 7 天在后台读过剪贴板 |
| R14 | 低 | 有悬浮窗权限 |
| R15 | 低 | 有 `QUERY_ALL_PACKAGES` |
| R16 | 低 | 有使用情况访问 |
| R17 | 信息 | 用户应用不是从应用商店装的（商店名单在 `PackageCatalog.STORE_INSTALLERS`） |
| R18 | 信息 | 系统应用，共用系统 UID，并且是常驻的 |
| R19 | 高 | 某项权限没授予，却在那之后有访问记录 |
| R20 | 高 | 不是默认短信应用，也不是默认电话应用，最近 7 天却发过短信 |
| R21 | 中 | 7 天没用过，但 7 天里至少 6 天在后台上传过（每天至少 10 KB） |

- 几条共同的原则（都有测试守着）:
  - 读不到的数据不下结论。没读到流量时，R02、R12、R21 不命中，而不是"流量是 0"。
  - 时间在将来的记录不采信。
  - 共用 UID 的 App，依赖流量的规则不下结论（流量分不开）。
  - 系统核心组件（系统应用，并且包名在 `PackageCatalog.CORE_COMPONENTS` 里）命中的提示降成"信息"，`Finding.downgraded` 记着这件事。原因: 系统的设置、电话、短信本来就该有这些权限，照常报"高"只是噪音。
  - 同样的输入得到同样的输出；输入里列表的顺序不影响结果；多一次访问或多一项已授予权限，提示不会变少。
- 宁可漏报也不误报。R19 最保守:
  - 只看"没有这项权限就一定访问不了"的操作（`OpCatalog.GATING_PERMISSIONS`: 相机、麦克风、位置、通讯录、通话记录、短信、日历）。电话状态、存储、蓝牙这些故意不收: 它们有不需要权限的正当读法，或者放行条件随系统版本变。
  - 一个操作对应几项权限时（精确位置和大致位置），有一项授予了就不算。
  - 访问必须晚于"第一次看到这项权限是未授予"的时间（`permission_seen.deniedSince`）。权限一授予这条记录就清掉，重新算。
  - 那以后到访问之间不能有打开过这个 App 的记录（用户可能授予以后又撤销了，中间用过一次），并且使用情况的存档要盖得住这一段。
  - 系统 UID 的不算。
- "我信任"（`rules/Findings.kt`）:
  - 用户可以把某个 App 的某条规则标成信任（`Trust(packageName, rule)`），存在 `trust` 表。
  - 信任不改规则的计算结果。`Findings.toAlert(findings, trusted)` 只是把信任的从"要提醒的"里去掉。详情页照常列出来，带着标记，可以随时取消。
  - `Findings.summary` 给出最高级别和条数。没有总分: 把不同性质的事加成一个数没有意义。
- 存在哪: `finding`（当前命中的，带 `firstSeen`、`lastSeen`，依据用 `EvidenceCodec` 编成 `evidenceJson`）、`trust`。
- 什么时候算: 每次刷新的第 5 步，对全部还装着的 App 算一遍（这次没读到应用列表时不算）。只把变了的行写回数据库。
- 界面上的文字: 每条规则有标题、"这是什么意思"、"可以怎么做"三段（`DetailText.kt` 里的 `RuleId.title`、`RuleId.meaning`、`RuleId.action`）。它们是穷举的 `when`，新加一条规则不写文字就编译不过。
- 测试: `RuleEngineExamplesTest`（每条规则命中和不命中的例子）、`RuleEnginePropertyTest`（上面那几条性质）、`CatalogTest`、`DetailTextTest`、`StringResourcesTest`。

### 刷新流程

- 这是整个 App 的主干: 所有数据都经过它进数据库。文件: `data/…/data/refresh/RefreshPipeline.kt`。
- 触发（只有三种，`RefreshTrigger`）:
  - `OPEN`: App 进入前台，且距上次刷新超过 15 分钟（`MonitorRepository.refreshIfStale`）。从来没刷新过、或者上次刷新的时间在将来（改过系统时间），也算要刷新。
  - `MANUAL`: 用户下拉刷新，或者点"重试"。
  - `SCHEDULED`: 定时快照任务。
- 界面触发的那两种经过 `Refresher`（`app/…/Refresher.kt`）:
  - 整个 App 共用一个，所以各个页面看到的"正在刷新"是一致的。
  - `onForeground()` 在 `MainActivity.onStart` 里调，`manual()` 在下拉时调。已经有一次在跑就不再起一个。
  - 在 `appScope` 里跑，不跟着页面走。
  - `state: StateFlow<RefreshState>` 给界面: `running`、`failed`。
- 步骤（`RefreshPipeline` 里的 `Run.execute()`，全部在后台线程，步骤之间检查有没有被取消）:
  1. 读数据库里上一次的状态（还装着的 App、权限、特殊权限）。`read_state` 里应用列表从没读到过，这次就是"起点"。
  2. 读 S1。读到的列表是空的当成失败。
  3. 读 S2。没读到的类型沿用上一次的值；某种类型第一次读到时只当起点。
  4. `SnapshotDiff.diff` 比对出变化（起点那一次不比）。顺带更新 `permission_seen`。
  5. 读 S3，`OpTimeline` 推断时间线上的点和"首次后台访问"。
  6. 读 S5 和 S6，只取上次之后的时间段。
  7. 对每个 App 凑齐 `AppFacts`（最近 31 天的事实），`RuleEngine.evaluate`，和数据库里的提示比，得出要写的行和这次新出现的提示。
  8. 在一个数据库事务里写完: 前面攒下的全部改动、一条 `snapshot`、这次的 `change_event`、每个数据源的 `read_state`。
- 为什么是这个顺序:
  - 先读后写，写放在最后的一个事务里: 事务开始之前被取消或者出错，数据库一个字都没改；事务要么全写要么全不写，不会留下半截的状态。
  - 先比对、后算规则: 规则拿到的变化记录包含这次刚发现的（R11"新授予的权限"当场就能命中）。
- 返回值: `RefreshOutcome.Done(result)` 或 `RefreshOutcome.AlreadyRunning`。`RefreshResult` 里有: 这次的时刻、新增几条变化和这几条变化本身、这次新出现的提示（给通知用；起点那一次是空的）、哪些数据源没读到和原因、每张表写了几行。
- 每个数据源读到没有，记在 `read_state`: 最近一次尝试（`lastAttempt`）、最近一次读到（`lastOk`）、这一段连续读到的开头（`okSince`，中间断过就重新算）、读不到的原因。界面的"读不到"和规则的"从什么时候起一直看着它"都从这里来。
- 增量: 没变化的 App 不重写数据库。一次什么都没变的刷新只写一条 `snapshot` 和几行 `read_state`。
  - 这也是界面不抖的原因: Room 的 `Flow` 在表被写时才发新值，没写的表不会让界面重算。
- `exclusive { }`: 做一件不能和刷新同时进行的事（导出、清除全部数据）。和刷新用同一把锁。
- `lastDurationMs`: 上一次刷新用了多久，诊断页显示。
- 卸载的 App: `app.removedAt` 填上时间；删掉它的 `permission_state`、`special_access`、`permission_seen`、`op_last`、`trust`；时间线、流量、变化记录留着，到保留期再清。
- 测试: `RefreshPipelineTest`（用 `FakeGateways` 和内存数据库走完整的流程: 起点、增量、每个数据源读不到、取消、并发）、`RowsTest`、`MonitorRepositoryTest`、`RefresherTest`。

### 自动检查（定时快照任务）

- 给用户看什么: 不打开 App 时也能发现变化；设置页有一个开关可以关掉。
- 用什么: `JobScheduler` 的周期任务。文件: `data/…/data/job/SnapshotJob.kt`。
  - 周期 6 小时（`SnapshotSchedule.PERIOD_MS`）。
  - 条件: 设备空闲（`setRequiresDeviceIdle`）、电量不低（`setRequiresBatteryNotLow`）。不要求充电。
  - `setPersisted(true)`: 重启以后任务还在（需要 `RECEIVE_BOOT_COMPLETED`）。
- 为什么是 `JobScheduler`，不是别的:
  - 它由系统统一安排，和别的 App 的任务凑在一起跑，条件不满足就不跑，不用自己醒着。
  - 不用 `WorkManager`: 它会往清单里带进 `WAKE_LOCK` 等用不到的权限。
  - 不用 `AlarmManager`、前台服务、wakelock: 这些都会让手机多醒，T-NOROLL 和 T-MANIFEST 直接禁止。
  - 不满足条件就不跑，几次没跑也没关系: 系统自己保留着流量和使用情况，下次读得到；访问时间线会粗一些。
- 经过哪些类:
  - `SnapshotSchedule`: 周期和条件的常量；`ensureScheduled()` 登记（已经登记并且条件一样时什么都不改）；`cancel()`；`apply(开关)` 按设置办；`status()` 给诊断页看。
  - `AppContainer.keepSnapshotScheduleInStep()`: 盯着设置里的开关。App 启动时照办一次，之后开关一变就照办。
  - `SnapshotJobService`（`JobService`）: 系统叫醒时 `onStartJob` 启动一个协程，跑完调 `jobFinished(params, false)`。系统让它停（`onStopJob`）时取消，不要求重试。它从 `Application`（`MonitorApp` 实现 `SnapshotHost`）拿到要做的事。
  - `SnapshotRunner`: 刷新一次（触发来源记成 `scheduled`），再让 `RetentionCleaner` 看看要不要清理。
  - `NotifyingSnapshot`: 包在外面的一层，跑完以后看要不要发通知（见下一节）。
- 取舍: 周期和条件集中定义成常量，要调整（比如改成每天一次并要求充电）只改一处。
- 测试: `SnapshotJobTest`；模拟器上的冒烟测试（`scripts/smoke`）强制跑一次任务，核对它在时限内跑完、写了一条快照，并核对系统里只登记了这一个任务、没有服务、闹钟、wakelock。

### 通知

- 给用户看什么: 定时快照发现了要紧的变化时发一条通知。可以整个关掉，也可以只关某几种。
- **通知是定时快照任务自己在跑完时顺带发的，没有为它加任何后台工作**: 没有另外的任务、闹钟、前台服务、wakelock 或轮询。所以通知不是实时的，最晚要等到下一次快照。
- 通知哪些事（`NoticeKind`，六种，最要紧的在前）:
  - `DENIED_ACCESS`: 权限没授予却有访问（R19）。
  - `SMS_SENT`: 不是默认短信应用却发了短信（R20）。
  - `SIGNATURE_REPLACED`: 签名整个换了（R04）。
  - `SPECIAL_ACCESS`: 新开启了无障碍、通知使用权、设备管理员、输入法之一。
  - `PERMISSION_GRANTED`: 新授予了危险权限。
  - `BACKGROUND_ACCESS`: 第一次在后台访问位置、相机、麦克风、剪贴板。
- 判断: `SnapshotNotice.decide(input: NoticeInput): Notice`（`core/…/core/notify/SnapshotNotice.kt`），纯函数。
  - 输入: 这次刷新新增的变化和新出现的提示、信任标记、哪些是系统核心组件、设置里开着哪几种、已经通知过哪些。
  - 不算的: 已经信任的、被降级的（系统核心组件）、关掉的种类、已经通知过的。同一个 App 已经因为 `DENIED_ACCESS` 被说过，就不再为 `BACKGROUND_ACCESS` 说一次。
  - 输出: 要说的几件事（`NoticeItem`）和这次通知了哪几条提示的记号（`keys`）。
  - 记号是"规则 + 最近一条依据的时间 + 包名"（`keyOf`）。提示会因为某次数据读不到而消失、之后又原样出现，靠它认出是同一件事，不重复通知。
- 经过哪些类（顺序）:
  1. `SnapshotRunner` 跑完。这次没有新增的变化、也没有新出现的提示，就到此为止，不读数据库。
  2. `NotifyingSnapshot` 问 `NoticePoster.ready()`: 现在发不发得出去。发不出去就什么都不做。
  3. `SnapshotNoticePlanner.plan`: 把 `decide` 要的事实凑齐，给出要发的内容（`PlannedNotice`）和应用的名字。
  4. `NoticePoster.post`: 发一条。
  5. `SnapshotNoticePlanner.sent`: 记下通知过的提示。
- 发通知的那一层: `app/…/notify/SnapshotNotifier.kt`（实现 `:data` 的 `NoticePoster`）。
  - 一个通知类别（`changes`，默认重要程度，锁屏上不显示内容），`MonitorApp` 启动时建；重复建没有副作用。
  - `ready()`: 系统里允许了通知，并且这一类没被关掉。
  - 只有一个通知编号，新的一条盖掉上一条。每次快照最多一条。
  - 一件事时标题是应用的名字、正文是发生了什么；几件事时标题写有几项、正文列最要紧的两件加"还有 N 条"。文字用动态页和详情页的那一套（`FeedText`、`DetailText`）。锁屏上的版本只写有几项。
  - 点通知用一个不可改的 `PendingIntent` 打开 `MainActivity`，带一个参数（`EXTRA_OPEN_FEED`）让它从 [总览, 动态] 开始。
- 存在哪: `NoticeStore`（`data/…/data/notify/NoticeStore.kt`），DataStore 里单独的一个文件 `notices`，和设置分开放。文件坏了就换成空的。只留最近 31 天的，最多 500 条。
- 取舍:
  - 打开 App 时的刷新和手动刷新不发通知: 它们不经过这里，用户正看着屏幕。
  - 发不出去就什么都不做: 不报错，不重试，不记成通知过。从不在后台申请权限。
  - 通知的种类存的是"关掉的那几种"，以后新增一种时它默认是开着的。
- 设置页怎么表示"现在发不出通知": 见"设置、信任列表、关于"。
- 测试: `SnapshotNoticeTest`（`:core`）、`SnapshotNoticesTest`、`NoticeStoreTest`（`:data`）、`SnapshotNotifierTest`（`:app`）。

### 总览页

- 给用户看什么: 最上面一段状态（监控着多少个 App、上次什么时候检查的、缺什么授权），下面四张卡片: 需要关注、敏感访问、后台流量前几名、最近变化。可以下拉刷新。
- 数据: 全部来自数据库，经过 `MonitorRepository`。这个页面自己不读系统。
- 经过哪些类: `OverviewViewModel`（`app/…/ui/overview/OverviewViewModel.kt`）把四组数据流 `combine` 成一个 `OverviewUiState`。
  - 存着的东西: `appList()`、还装着的 App、提示、各数据源读不读得到（`sources`）、最近一次刷新的时间。
  - 选中范围的流量: `trafficByUid(since)` 和 `trafficRecordedSince`。换范围时用 `flatMapLatest`，旧的那一份先留在屏幕上，新的查出来了再换，中间不空一下。
  - 最近的变化: `feed(200)`。读 200 条是因为一次更新可能一下记几十项权限，它们会合成一行，要比显示的条数多读很多。
  - 页面外面来的状态: 两处展开没有、`Refresher.state`、`GrantMonitor.state`。
- 怎么计算（都是 `:core` 的 `Overview`，在 `Dispatchers.Default` 上）:
  - `Overview.alerts`: 去掉已信任的和已卸载的 App 的提示，按严重程度排。
  - `Overview.groups`: 分成两组。"高"和"中"是需要关注的；"低"和"信息"另成一组（"其他，知道就行"），默认收着。原因: 它们不用人去处理，和要紧的混在一起列，要紧的几条反而不显眼。
  - `Overview.visible`: 没展开时最多 5 条。
  - `Overview.accessCounts`: 每类数据最近 24 小时有几个 App 访问过。和 `AppList` 的"24 小时内访问过"用同一个判断，所以点进应用页看到的个数一样。
  - `Overview.topTraffic`: 后台流量前 5 名，按 UID 合计，几个 App 共用一个 UID 时合成一行。每行带"后台占它全部流量的百分之几"和横条的长度（和第一名比）。范围是 `TrafficRange`: 24 小时、7 天、30 天，默认 7 天（和应用列表里写的是同一个数）。
  - `Overview.recentChanges`: 最近 5 条变化，整理方法和动态页一样（`FeedEntries`）。
- 界面（`OverviewScreen.kt`）:
  - 一个 `LazyColumn`。一张卡片不是一个整块，而是连在一起的几项（标题、一行一行的内容、收尾）。原因: "需要关注"展开以后可能有几百条，拆开了列表才能只画屏幕上看得到的那几行。
  - 四张卡片各管各的。某个数据源读不到时，对应的卡片不留上一次的内容，只写读不到和原因（没授权的带"去设置"），不显示成 0，也不影响别的卡片。
  - 访问记录或流量读不到时，"没有需要关注的事"后面带一句: 依赖它们的提示不会出现（`alertsPartial`）。
  - 一次都没检查过时不画四张空卡片，整页只说"还没有检查过"，带一个刷新按钮。
  - 这次没读到应用列表时，最上面不写"正在监控 N 个应用"，换成"没读到，下面是哪一次的结果"加"重试"（`AppsUnreadNotice`，三个标签页共用）。
  - 点一类敏感数据: `AppsViewModel.showAccessed(category)` 设好应用页的筛选，再切到应用页。
  - 正式版有新版本时，卡片上面多一条提示（`Pages.kt` 的 `UpdateNotice`）。
  - `OverviewPage` 里的 `ReportDrawnWhen { !state.loading }`: 数据库里已有的内容读出来以后才向系统报告"画完了"，启动时间量的是"到内容可用"。
- 文字: `OverviewText` 把时间和流量写成句子；变化的写法用 `FeedText` 的那一套，时间用 `WhenText` 的那一套。
- 测试: `OverviewTest`（`:core`）；`OverviewViewModelTest`、`OverviewScreenTest`、`OverviewPageTest`、`OverviewScreenshotTest`（`:app`）。

### 应用页

- 给用户看什么: 全部 App 的列表。标题、搜索框和筛选标签固定在上面，不随列表滚动；排序在右上角的菜单里。可以下拉刷新。
- 经过哪些类: `AppsViewModel`（`app/…/ui/apps/AppsViewModel.kt`）把 `appList()`、`sources`、筛选条件、排序、刷新状态合成 `AppsUiState`。筛选和排序是 `AppList.apply`，在后台线程上算。
- 几个细节:
  - 搜索框里的文字单独放（`query`，一个 Compose 的状态）。打字时输入框立刻显示刚打的字，不等列表算完。
  - 筛选和排序放在 ViewModel 里，转屏和切标签都不丢。
  - 一行的摘要（`rowSummary`）: "有权限：位置、相机 · 7 天后台流量 120 MB"。权限那一段前面写明"有权限"，和详情页摘要是同一句。按最近访问或安装时间排序时，把那个时间放在最前面，看得出为什么是这个顺序。
  - 访问记录读不到时摘要里写"读不到"，不写成"没有访问记录"。
  - 缺授权时顶上有一条横幅（`GrantBanner`），可以关掉（这次打开期间不再出现）。
  - 列表: `LazyColumn`，每行一个 `ListRow`，`key` 里带着包名。图标用 `AppIconImage`。
- 取舍: 全部 App 一次读进内存（几百行，每行只有摘要要用的字段）。没有分页: 几百行不值得。
- 测试: `AppListTest`（`:core`）；`AppsViewModelTest`、`AppsScreenTest`、`AppsScreenshotTest`（`:app`）；`ScrollBenchmark.appListFling` 量滑动。

### 应用详情页

- 给用户看什么（从上到下）: 头部、摘要、提示、权限、访问时间线、流量、使用时长、连接记录、应用信息、技术信息，最下面是"在系统设置中打开"。
  - 先结论后细节: 摘要是一眼能看完的几句话，下面各个分区是依据。
  - 只显示，不改任何东西。
- 经过哪些类: `AppDetailViewModel`（`app/…/ui/detail/AppDetailViewModel.kt`）。
  - 整个 App 只有一个，`show(包名)` 决定看哪个 App。换 App 时它手里还是上一个 App 的内容，页面按状态里的 `packageName` 判断是不是自己要的（不是就显示加载中）。
  - 上半部分（`basics`）: `app(包名)`、`ops(包名)`、`findingsOf(包名)`、`sources`、安装来源的名称，合成头部、摘要、提示、权限。
  - 三张图（`charts`）: 各有一条数据流，各查各的，在后台线程上算成图要画的内容。它们不拖住上半部分: 上半部分的结果先到就先显示。
  - 每张图是 `SectionUi` 三种之一: `Loading`、`Unreadable(reason)`、`Ready(content)`。读到了但是这段时间什么都没有时写一句话，不画空的图。
  - 每张图上一次算出来的结果留一份（`SectionCache`）。离开页面一会儿再回来时先拿它顶上，不闪一下"正在加载"。
  - 看的时间范围和流量怎么分放在 ViewModel 里；换去看另一个 App 时回到默认（三张图默认都看 7 天，上下对得上）。
  - "声明的服务和开机自启接收器"是现读的，而且等用户展开"技术信息"才读（`loadComponents`）。
  - 安装来源写的是那个应用的名称（比如应用商店），从已经存着的应用列表里找，不为它另外问系统；找不到写包名。
- 界面:
  - `AppDetailScreen.kt`: 一个 `LazyColumn`。哪些地方展开是页面自己记的。
  - `DetailChartSections.kt`: 三个带图的分区。每个分区在列表里拆成"标题、范围按钮、图、说明"几项，滚动时一项一项地生成。
  - 图上"放大到哪、选中了哪个、隐藏了哪个系列"放在页面这一层记着（`DetailChartStates`），不放在各张图里面: 图滚出屏幕、或者暂时换成"正在加载"时，这些状态不能丢。
  - 读不到某项数据时: 没授权的说清楚授权以后能看到什么，给一个去引导的入口；别的原因写明原因。同一屏上两个分区因为同一项授权读不到时，第二个只说一句"同上"，不再放一个指向同一处的按钮。
  - 一条提示展开以后从上到下是: 这个级别是什么意思、这条提示是什么意思、可以怎么做、依据，然后是去系统设置的按钮和"我信任"的开关（开关下面一句打开以后会怎样）。
  - 摘要: 读不到访问记录时说一句；读不到流量或使用时长时也说一句（`AppDetailUiState.usageUnreadable`）。这几样读不到，依赖它们的规则不会命中，"没有提示"不能被当成"都查过了"。
  - 权限分区的标题下面有一行默认收起的"这些状态是什么意思"（最近一次访问、被系统拒绝、没有访问记录、仅使用期间各一句）。读不到访问记录时这几种状态不会出现，这一行也不出现。
  - 权限关着、却写着访问时间的那一行，下面加一句说明（`:core` 的 `DetailNotes.deniedAccess`）。四种情况:
    - 这次访问正是"权限关着，却有访问记录"那条提示的依据: 指到上面那条提示。按这一行的操作在不在那条提示的依据里判断，不是按应用有没有那条提示（精确位置和大致位置各算各的）。
    - 这个操作归那条规则管，但这次没有命中，记着的访问都不晚于最早看到权限关着的时间（`PermissionLine.deniedSince`；没记过这个时间也算这一种）: 说可能是权限还开着时用的，并说有把握的才会列进提示。
    - 同样归那条规则管、没有命中，但有访问晚于那个时间（"正在使用"也算）: 不能再说是关掉之前用的。只说规则没有把握它是在权限关着时用的，所以没列进提示，并举规则不命中的两个常见原因（那之后用户打开过这个应用；读不到那段时间的使用情况）。先后的比法和规则一样，同一刻不算之后。
    - 这个操作不归那条规则管（不一定要这项权限才用得到）: 说明这一类不会列进提示。
    - 只被系统拒绝过、没有访问时间的行不加: 拒绝是权限在起作用。
  - 没有对应权限状态的访问（`AccessLine`）写明为什么它旁边没有权限状态: 这个应用没有申请对应的权限，或者本来就没有单独管这一项的普通权限。两种都写明不代表越权。
  - 连接记录: 要靠抓包才有（`connectionsSection`）。库里还没有这个应用的记录时是一句说明（去抓包页抓一次，抓的时候用一用这个应用）和一个去抓包页的按钮；有记录时的样子见"抓包"的"已经实现的界面"。
- 文字: `DetailText`（`app/…/ui/detail/DetailText.kt`）把数据写成句子: 权限状态、访问记录、每种依据、每条规则的三段说明。普通的类，直接测。
- "在系统设置中打开": 打开系统设置里这个 App 的"应用信息"页（`Pages.kt` 的 `openAppSettings`）。这是用户自己去改东西的唯一出口。
- 测试: `PermissionSectionsTest`、`DetailSummaryTest`、`DetailNotesTest`（`:core`）；`AppDetailViewModelTest`、`AppDetailChartsViewModelTest`、`AppDetailChartSectionsTest`、`AppDetailScreenTest`、`DetailTextTest`、`AppDetailScreenshotTest`（`:app`）；`ScrollBenchmark.detailOpenAndReturn` 量进出详情页。

### 动态页

- 给用户看什么: 按天分组的变化记录，新的在前。可以只看一个 App，可以只看某几类变化。可以下拉刷新。
- 经过哪些类: `FeedViewModel`（`app/…/ui/feed/FeedViewModel.kt`）。
  - `feed(501)`: 最多显示 500 条（`LIMIT`），多读一条才知道还有没有更早的没显示。历史可以有几万条，全读进内存没有必要。
  - 只看一个 App 时单独读它自己的 500 条（`feedOf`），所以它更早的记录也看得到。刚选了一个 App、它自己的记录还没读出来时，先从手头最近的记录里挑出它的，不让列表空一下。
  - 整理: `FeedEntries.of` → 按种类筛 → 配上名称和图标（`feedRow`）→ 按天分组（`FeedEntries.dayOf`）。
  - `feedRow` 是动态页和总览页"最近变化"共用的，两处写出来的一样。
  - 已经卸载的 App 的名称只能从记录里找（`FeedEntries.records`）。
- 界面（`FeedScreen.kt`）:
  - 标题和筛选标签固定，下面是按天分组的 `LazyColumn`。
  - 没有内容时分开说: 还在加载、没检查过、检查过没有变化、筛选以后没有。它们不能混成一句"没有变化"。
  - 一行: 图标、应用名、一句话说发生了什么，右边是时间。有对应提示的变化带级别标记（`FeedLevels`）。点一下去详情页，已经卸载的也能点。
  - "只看一个应用"的选择框是只画看得见的那几行的列表（清单可能有上百项）。
- 文字: `FeedText` 把一条变化写成一句话。一行只说发生了什么，不摆原始的权限名、包名和签名摘要（那些在详情页的"技术信息"里）。权限的名称用 `DetailText` 的那一套。
- 测试: `FeedEntriesTest`、`FeedLevelsTest`（`:core`）；`FeedViewModelTest`、`FeedScreenTest`、`FeedTextTest`、`FeedScreenshotTest`（`:app`）；`FeedRulesEndToEndTest`（`:app`）用真实的规则引擎、真实的数据库和刷新流程，从"系统里出现一个变化"一路核对到动态页的那一行和它的级别标记，假的只有网关。

### 图表

- 三种图，都用 Compose 的 `Canvas` 自己画，没有引入图表库。原因: 要的图很少、很具体（缩放、隐藏系列、读屏、"没有记录"和"是 0"要分开），自己画控制得住，少一个依赖。
  - `TimelineChart`（`app/…/ui/charts/TimelineChart.kt`）: 访问时间线。横轴是时间，每类数据一行，每次访问一个标记。
  - `DailyBarChart`（`DailyBarChart.kt`）: 按天的柱状图，几个系列从下往上叠。流量和使用时长用。
  - `MiniBar`（`MiniBar.kt`）: 小比例条。总览页用的是不带图例、不能点的 `MiniBarCompact`。
- 分工: "画什么"在 `:core` 算，"怎么画"在 `:app`。
  - `:core` 的 `chart` 包（纯函数，直接测）:
    - `Timeline.build(events, window)`: 访问记录按数据类别分行，同一时刻的几个操作合成一个标记（`TimelineMark`）。`Timeline.hit`: 按位置找最近的标记。
    - `BarCharts.traffic`、`BarCharts.usage`: 按天分成一根根柱（`Bar`），没有记录的天（`known` 是 false）和"是 0"的天分开。`BarCharts.plot`: 现在看的这几天里每根柱的位置和高度。`BarCharts.hit`: 点在哪一天。
    - `ChartZoom`（在 `TimeWindow.kt`）: `fit`、`zoom`、`pan`。缩放和拖动以后看的是哪一段时间，不会超出整个范围，也不会比最小跨度更小。
    - `ValueAxes`（在 `ValueAxis.kt`）: 竖轴只有三条刻度线（0、一半、最上面），取念得出来的整数。
    - `AxisLabels`、`TimeTicks`（在 `AxisLabels.kt`）: 横轴的字怎么放才不重叠、间隔一样。
    - `Share`: 占比。不是 0 的最少写 1%，不是全部的最多写 99%。
  - ViewModel 在后台线程上调这些函数，页面拿到的是算好的、不可变的结果。
  - Composable 只画。画的时候现算的只有"现在看的这一段里每根柱多高"这种几十个数的事。
- 共用的部分（`ChartParts.kt`、`ChartState.kt`、`ChartText.kt`）:
  - `ChartSeries`、`SeriesStyle`: 每个系列长什么样。图和图例用同一个定义，所以两边一定对得上。
  - `ChartLegend`: 图例。点一下隐藏这个系列，再点一下显示。
  - `ChartToolbar`: 现在看的是哪一段时间，和缩小、放大、还原三个按钮。
  - `ChartReadout`: 图下面的一行字。点了一个标记或一根柱以后，它的数值和时间写在这里。
  - `ChartState`: 用户动过的地方（隐藏的系列、放大到的范围、选中的那个）。用 `rememberSaveable` 那一套存，转屏和进程被回收以后都能恢复。选中的记的是"它是谁"（哪一行、什么时间、哪个系列），不是它排第几，数据刷新以后还能找回同一个。
  - `ChartText`: 把时间和数值写成句子（坐标轴上的字、点一下以后那句话、读屏的摘要）。普通的类，直接测。
- 手势（`Modifier.chartGestures`）: 点一下选中、双击还原、双指缩放、放大以后横向拖动，是一个手势处理做的。
  - 没有用现成的"缩放手势": 它一按下就把竖着的滑动也拿走，图所在的页面就滚不动了。这里只在确实是双指、或者已经放大并且手指是横着走的时候才把手势拿过来，别的情况留给页面去滚动。
  - 点一下马上就算，不等"是不是双击"。
  - 双指做不了、或者用读屏的时候，上面的按钮同样能缩放和还原。
  - 最多放大到: 时间线看 1 小时（访问的时间是推断出来的，再细没有意义），柱状图看 3 天。
- 读数写在图的外面，不是浮在图上的气泡: 不会挡住旁边的数据，字体放大以后也不会被裁掉。先占好行高，点一下的时候下面的内容不会跳。
- 不只靠颜色:
  - 每一对系列除了颜色不同，还一个实心一个空心；时间线上前台是空心圆、画在一行的上半边，后台是实心菱形、画在下半边。
  - 颜色在 `theme/Color.kt` 的 `ChartColors` 里定义，浅色和深色各一套，不跟着壁纸取色变: 后台永远是紫，前台永远是青绿，移动网络是洋红，Wi-Fi 是蓝。
  - 隐藏的系列在图例里名称上划一道线，读屏时念"已隐藏"，不只靠变灰。
  - 比例条里隐藏的那一段留着它的位置，别的段不会因此变长: 长度的意思不变。
- 读屏: 整张图有一句摘要；每个标记、每根柱、比例条的每一段各有一个看不见的节点，可以单独聚焦和点击（测试也靠它找到某一个）。时间线没放大、标记太多时不放节点（一行超过 40 个），摘要已经说了各有几个。
- 字体放大: 横轴的字放不下时少画几个，不缩小、不截断、不重叠。
- 没有持续播放的动画。
- 测试: `TimelineTest`、`BarChartTest`、`ChartZoomTest`、`AxesTest`（`:core`）；`ChartsTest`、`ChartTextTest`、`ChartsScreenshotTest`（`:app`）；`ThemeContrastTest` 核对图表颜色和底色的对比度。

### 首次引导和授权

- 给用户看什么: 第一次打开时的四步引导（说明、使用情况访问、访问记录、通知），每一步都能跳过；之后缺授权时的横幅；设置页里三项授权的状态。
- 三项授权怎么拿:

| 授权 | 用来读什么 | 怎么给 |
|---|---|---|
| 使用情况访问 | 流量、使用时长 | 引导打开系统设置里的那一页，用户自己开 |
| 访问记录（`GET_APP_OPS_STATS`） | 最近访问、时间线 | 用户在电脑上用 ADB 运行一条命令。引导给出命令（里面是本 App 自己的包名），可以复制 |
| 通知 | 变化通知 | 用户点了"允许通知"才向系统申请（`POST_NOTIFICATIONS`） |

- 授权都由用户在系统界面或电脑上完成，本 App 不替用户做。不给也能用，只是对应的数据读不到，界面明说。
- 现在有没有: `SystemGrantGateway.current()` 返回 `Grants(appOpsStats, usageAccess, notifications)`。
  - 访问记录: `checkSelfPermission`。
  - 使用情况访问: 问 AppOps 这一项的模式；模式是"默认"时再看 `checkSelfPermission`。
  - 通知: `areNotificationsEnabled`。
- `GrantMonitor`（`app/…/GrantMonitor.kt`）: 整个 App 共用一个，引导页、横幅、设置页看到的是同一份（`state: StateFlow<Grants?>`，null 是还没看过）。
  - 只在有事发生时看一次: `MainActivity.onStart`（回到前台）、`onWindowFocusChanged`（系统的授权弹窗或通知栏关掉以后）、用户在引导里点"检查"。没有定时，没有轮询。
  - 所以用 ADB 授权以后，要点一下"检查"或者离开再回到 App 才会更新。
  - 读数据要用的授权从没有变成有时，马上触发一次刷新（不然数据库里还是"读不到"，要等到下次进入前台超过 15 分钟）。
  - 还没看过授权状态时不说缺（`MissingGrants.of` 返回 null）: 不知道的事不乱提醒。
- 界面:
  - `OnboardingScreen`（`app/…/ui/onboarding/OnboardingScreen.kt`）: 只管显示。`OnboardingStep` 是四步的枚举。
  - `Pages.kt` 的 `OnboardingPage`: 接上授权状态和系统界面。走到第几步由页面自己记（能恢复）；打开系统设置、申请通知权限、复制命令都在这里。
  - 第 2 步在 Android 15 及以上多显示一段"受限制的设置"怎么解除: 不是从应用商店安装的应用，系统默认不让打开这个开关，要先在应用信息里允许。本 App 读不到自己是不是被限制了，所以在这些系统上一律显示。
  - 第 4 步里用户刚才没有允许通知时，按钮换成"打开通知设置": 再申请一次系统多半不再弹窗。
  - 底部的按钮: 这一步的授权有了就是"下一步"，没有就是"跳过"，最后一步是"完成"。
- 引导什么时候出现:
  - `MainActivity` 等 `AppContainer.userSettings` 从文件里读出来以后才画页面。不然第一次打开会先闪一下总览，选了深色的用户会先看到一下浅色。
  - 没看过（`UserSettings.onboardingDone` 是 false）就从 [总览, 引导] 开始。
  - 引导页从"在显示"变成"不在了"（走完、跳过、按返回都算）时记下"看过了"（`AppContainer.finishOnboarding()`）。
  - 横幅和设置页里的授权行点了以后，回到引导里对应的那一步（`Route.Onboarding(start)`）。
- 测试: `GrantMonitorTest`、`OnboardingScreenTest`、`OnboardingPageTest`、`OnboardingScreenshotTest`、`MainActivityTest`。

### 应用内更新

- 给用户看什么: 设置页的"更新"一行和更新页（现在的版本、检查、下载并安装、自动检查的开关）；有新版本时总览页上的一条提示。**只有正式版有**: 调试版和基准用的版本按包名关掉了这个功能，这一行不出现。
- 整个流程: 检查 → 下载 → 校验 → 交给系统安装。来源是本项目在 GitHub 上的 Releases。
- 什么时候联网（只有两种）:
  - 用户点了按钮。
  - App 进入前台、设置里开着自动检查、并且距上次检查超过 24 小时。
  - 没有后台任务。定时快照任务不联网。
- 分层:
  - `:core` 的 `update` 包（`core/…/core/update/`）: 全部判断，不碰 Android，电脑上直接测。
  - `:data` 的 `update/`: 碰系统的三样（联网、读安装包、安装）和一个小的存储。
  - `:app` 的 `UpdateController`: 流程。整个 App 只有一个，页面关了下载照常进行。
- 一步一步:
  1. 检查: `UpdateClient.latestRelease()` 向 GitHub 的接口发一个 GET。
     - 最底下是 `HttpTransport` 接口（发一个 GET、不跟跳转）。真的实现是 `:data` 的 `UrlConnectionTransport`: **本 App 自己发起连接的唯一出口**（抓包时替别的 App 转发的连接走 `:capture` 的本机代理，那些不是本 App 自己要发的，见“抓包”）。用系统自带的 HTTPS 连接，没有引入网络库。发出去之前再查一遍白名单；连接 15 秒、读 30 秒超时；不用缓存；不写日志。
     - 请求头只有 `Accept`、`User-Agent`，发给 `api.github.com` 的再加一个接口版本。不带任何凭证。
     - 跳转自己处理: `Redirects.next` 每一跳都重新查白名单，最多 5 跳。
     - 回来的 JSON 有大小上限。
     - 没有联网权限时系统抛 `SecurityException`，归成"没有网络"，不崩。
  2. 解析: `ReleaseParser.parse`。输入来自网络，任何输入都不抛异常。
     - 草稿和预发布不认；tag 必须是 `v` 加一个合法的版本号。
     - 必须正好有一个 `.apk` 和一个同名的 `.apk.sha256`。
     - 下载地址不在 `api.github.com` 上的，整个发布都不认。
     - 文件大小、说明长度都有上限。不取 JSON 里的网页地址。
  3. 比版本: `AppVersion`（主.次.修订；`versionCode` = 主 × 10000 + 次 × 100 + 修订，和 `app/build.gradle.kts` 里是同一个算法）。`UpdateCheck.of` 给出"有新版本"或"已是最新"。
  4. 下载: `UpdateDownloader.fetch`。
     - 先取校验文件（很小），解析出 SHA-256（`Checksum.parseSha256File`）。
     - 再下载安装包到缓存目录下的 `update/`，文件名固定。大小必须和发布信息里写的正好一样，多了少了都算失败。
     - 每读一块看一次"还要不要继续"，用户点取消马上停。
  5. 校验（三道，全过才往下走）:
     - SHA-256 和校验文件里的一样（`Checksum.verify`）。
     - `UpdateVerifier.problem`: 包名和现在装着的一样；版本比现在的新，并且正好是发布信息里说的那个版本；签名证书的集合和现在装着的完全一样，并且不是空的。
     - 读安装包内容的是 `:data` 的 `ApkInspector`（只看现在签名的那张证书，不带轮换历史）。
     - 没过就删掉文件。
  6. 安装: `SystemUpdateInstaller`，用 `PackageInstaller` 会话。
     - 会话写明包名（`setAppPackageName`），只能装本 App 自己。包名或签名不同的安装包系统自己也会拒绝，这是第四道。
     - 系统每次都弹确认框，由用户点。
     - 结果通过一条只发给本 App 的广播回来；接收器只在安装期间注册，不导出，不写在清单里。取消时放弃会话。
  7. 收尾: 不管怎么结束（装完、失败、取消），下载下来的文件都删掉。App 下次进入前台时再清一次上次可能留下的。
- `UpdateController`（`app/…/update/UpdateController.kt`）:
  - 状态 `UpdateStatus`: `Idle`、`Checking`、`UpToDate`、`Available`、`Downloading`、`Installing`、`Failed`。
  - 同一时间只做一件事。
  - 自动检查失败时不打扰用户（状态回到原来的样子）。用户自己点的检查失败了才显示原因。
  - GitHub 给了答复（不管是什么）就算查过一次；连不上不算，下次打开再试。
  - `supported`: 现在装的包名是正式版的包名时才是 true。不是时所有函数什么都不做。
- 失败的原因: `UpdateFailure`（十几种，比如没有网络、被限流、发布信息读不懂、校验不过、签名不一样、空间不够、用户取消）。HTTP 状态码由 `HttpStatus.failure` 归类。界面每一种有一句话。
- 存在哪: `UpdateStore`（`data/…/data/update/UpdateStore.kt`），DataStore 里单独的一个文件 `update`，只有"上次检查的时间"。文件坏了就换成空的（当成没查过）。
- 为什么这样做:
  - 不经过应用商店，所以校验要自己做全: 只信"和现在装着的是同一个签名者签的、更新的版本"。
  - 白名单只在一处定义（`HostAllowlist`），发请求前、每一跳跳转、传输层各查一次。任何一处漏了，另外两处还拦得住。
  - 没有网络权限时（有的系统可以关掉单个 App 的联网权限）别的功能都照常，只是查不了更新。
- 测试: `AppVersionTest`、`ChecksumTest`、`HostAllowlistTest`、`ReleaseParserTest`、`UpdateClientTest`（用 `FakeHttp`）、`UpdateRulesTest`（`:core`）；`UpdatePlatformTest`、`UpdateStoreTest`（`:data`）；`UpdateControllerTest`、`UpdateViewModelTest`、`UpdateScreenTest`、`UpdateNoticeTest`、`UpdateScreenshotTest`、`DebugManifestTest`、`AppVersionTest`（`:app`，核对构建脚本和 `:core` 算出来的版本号一样）。

### 导出和清除全部数据

- 给用户看什么: 设置页最下面"数据"一组的两行。进行中和结果都写在各自那一行上，不另弹框报错。
- 导出:
  - 先弹一段说明（文件里是隐私信息，只写到用户选的位置），再打开系统的文件选择器（`ACTION_CREATE_DOCUMENT`）。文件名是 `watchful-export-<日期>.json`。
  - 不申请存储权限: 只靠这一次选择给的授权写这一个文件（`DocumentTarget`）。
  - `DataExporter`（`data/…/data/export/DataExporter.kt`）: 把数据库里的每一张表和设置写成一个 JSON 文件，带一个格式版本号。
    - 表和列在 `TABLES` 里逐个写明。测试核对它和数据库的结构一致: 加了表或列而没写明怎么导出时测试不通过。
    - 格式版本号只在已有的内容换了写法时才加；只是多了表或列不加。所以加了抓包的两张表以后它仍然是 1，文件里另有一项 `databaseVersion` 写着数据库是第几版。
    - 全部在一个数据库事务里读（导出的是同一个时刻的数据），一行一行写进输出流，不先在内存里拼成一整块。
    - 存成 JSON 的列（`detailJson`、`evidenceJson`）嵌进去，不是字符串里套字符串。
  - `UserData`（`app/…/export/UserData.kt`）: 把异常变成界面能说清楚的结果（`ExportFailure`: 打不开、没写完、读不出来）。只有写完并关上才算成功；没成功时把写了一半的文件删掉。
- 清除:
  - 先弹确认框，写明删什么、不动什么。确认按钮是错误色；用键盘操作时焦点一开始在"取消"上，连按确认键不会把数据删掉。
  - `LocalData.clear()`: 清空数据库的每一张表，加上"已经通知过哪些"（`NoticeStore`）和存下来的诊断结果（`selfcheck.json`）。设置不动，授权不动。
- 两件事都和刷新互斥（`RefreshPipeline.exclusive`）: 有刷新在跑就等它写完；它们进行期间来的刷新这一次不跑。
- 都在跟着 ViewModel 走的范围里跑，转屏不会打断；同一时间只做一件。
- 测试: `DataExporterTest`、`LocalDataTest`（`:data`）；`UserDataTest`、`SettingsViewModelTest`、`SettingsScreenTest`（`:app`）。

### 设置、信任列表、关于

- 设置存在哪: `:data` 的 `settings/SettingsStore.kt`，DataStore 里的一个小文件 `settings`，和监控数据分开。
  - 全部设置是一个 `UserSettings`: 首次引导看过没有、定时快照开不开、历史保留多久、主题（跟随系统 / 浅色 / 深色）、用不用壁纸取色、打开 App 时自动检查更新、发不发通知、通知哪几种变化。默认值写在这个类里。
  - 读是一个 `Flow<UserSettings>`，改是 `update { 旧 -> 新 }`（在现有设置的基础上改，不会把别的项冲掉）。存的是名字；读不懂的名字当成没设过。
  - 这里只管存和取。设置改了以后要做的事由盯着设置的那一处做: 定时任务的登记和取消在 `AppContainer.keepSnapshotScheduleInStep()`，主题在 `MainActivity`，保留期在清理时现读。
- 语言不在这个文件里: 用系统自带的"应用语言"功能（`SystemLanguageSwitch`，经过 `LocaleManager`）。选了什么由系统记着，和系统设置里"应用语言"是同一个开关。只改本 App 自己的语言。有哪几种语言写在 `app/src/main/res/xml/locales_config.xml`（英文和简体中文）。
- `SettingsViewModel`: 把设置、授权状态、通知类别开没开、占用空间、信任列表的条数、语言、"更新"那一行、有没有联网权限合成一个 `SettingsUiState`。每一项的 null 都是"还没读出来"，界面写"正在查看"，不写成默认值。设置页和信任列表页共用它。
- 不是一直盯着的东西，设置页每次出现时看一次（`Pages.kt` 的 `SettingsPage` 里的 `LifecycleResumeEffect`）: 数据库文件有多大（`MonitorDatabase.sizeBytes`，主文件加辅助文件）、系统里这一类通知开没开、现在选的语言、本 App 有没有联网权限（`AppContainer.networkAllowed()`，问系统一次）。没有轮询。
- "联网"一组（`SettingsScreen` 的 `NetworkRows`）: 只是说明，没有开关。写明只在哪几种时候联网（检查和下载自己的更新；抓包时替被抓的应用转发连接）、记录的内容不发到任何地方、现在有没有联网权限、不想让它联网时怎么做。
  - 没有应用内更新的版本（调试版、基准用的版本）只写抓包那一种，也不提更新页里的开关。
  - 有没有联网权限还没读出来时写"正在查看"；没有时写明哪些功能用不了。
  - 提到的开关和按钮的名字用格式参数取那几条字符串本身，改了名字这里跟着变。
- "通知"一组: 总开关、通知哪些变化（六种各一个勾）。
  - 通知现在发不出来时（`NotifyBlock`: 系统里没允许通知、这一类通知在系统里被关了、自动检查关着；同时有几种时只说最先要处理的那一种），开关画成关着的灰色、点不动，下面一句原因和一个去处理的入口。
  - 存着的偏好不动，原因消除以后开关回到原来的选择。
  - 看不出来发不发得出去时不算发不出来。
- 信任列表（`TrustListScreen`）: 来自仓库的 `trusts`（信任表配上 App 的名称）。可以一项一项移除，不用确认（随时可以在详情页里重新标上）。已经卸载的应用写卸载前的名称，后面标"已卸载"。
- 关于页（`AboutScreen`）: 版本、源码、许可、隐私声明、去说明页的一行、用到的开源库。全部是写死的文字。
  - 隐私声明里"什么时候联网"那一句跟着这个版本有没有应用内更新走（和"联网"一组同一个判断）: 没有时只说抓包那一种。有时写明自动检查更新在哪里关，开关的名字用格式参数取更新页上那条字符串本身。首次引导第一页里的那一句也按同一个值分两种（`OnboardingUiState.updates`）。
  - 版本号问系统要（本 App 自己的安装信息）。
  - "源码"用浏览器打开网页，联网的是浏览器，不是本 App。
  - 开源库清单写在 `AboutScreen.kt` 的 `AboutLibraries`，T-DEPS 核对发布版带的每个库都列在里面。
- 说明页（`HowItWorksScreen`，`Route.HowItWorks`）: 把"它读什么、什么时候读、存在哪、联不联网、抓包时做什么、查不到什么"讲全的一页，最下面是默认收起的名词解释。入口有两个: 设置页"其他"一组里"诊断"的上面，和关于页隐私声明的下面。
  - 全部是写死的文字，不读数据，没有 ViewModel，所以没有加载中，也不会读不到。
  - 唯一的输入是"这个版本有没有应用内更新"（`AppShell` 的 `inAppUpdates` 参数，`MainActivity` 从 `AppContainer.updates.supported` 拿），关于页用的是同一个。没有时"联不联网"只说抓包那一种。
  - 耗电只写做法（最多多久自动检查一次、在什么条件下、没有常驻的服务、抓包是唯一明显耗电的功能），不写数字: 数字因手机而异，写了就成了保证。
  - 提到的设置项（"清除所有数据"、"联网"一组）的名字用格式参数取那几条字符串本身。
  - 名词解释每一条是"词：解释"，显示时把第一个冒号前面的词加粗（`termText`）。
- 测试: `DataStoreSettingsTest`（`:data`）；`SettingsViewModelTest`、`SettingsScreenTest`、`TrustAndAboutScreenTest`、`HowItWorksScreenTest`、`AppLanguageTest`、`SystemLanguageSwitchTest`、`SettingsScreenshotTest`、`HowItWorksScreenshotTest`（`:app`）。

### 诊断页

- 给用户看什么: 对每个数据源做一次真实调用，把"读不读得到、读到多少、花了多久"列出来。正式版和调试版都有。入口: 总览右上角 → 设置 → 诊断。
- 为什么有它: 不同手机、不同系统版本上接口的表现不一样。出了"读不到"的情况，这一页直接告诉人是哪一个数据源、什么原因。
- 经过哪些类:
  - `SelfCheck`（`data/…/data/diag/SelfCheck.kt`）: 用和刷新流程同一组网关各调一次。只记数量和耗时（`CheckItem`），不改数据库。另外带上三项授权、定时任务在系统里登记成什么样（`JobStatus`）、数据库里有多少东西（`StoreStatus`）。
  - `SelfCheckRunner`（`app/…/diagnostics/SelfCheckRunner.kt`）: 先等界面触发的那次刷新跑完（最多等 15 秒），再在后台线程上跑检查。原因: 刷新跑到一半时去数数据库，数出来的是半截的数。结果另存成私有目录里的 `selfcheck.json`。
  - `DiagnosticsScreen`（`app/…/diagnostics/DiagnosticsScreen.kt`）: 显示。
- 隐私: 页面和文件里只有数量和耗时，没有任何 App 的名字。
- 读不到的项和读到的项一样列出来，写明原因（没有授权 / 这个系统不支持 / 调用失败）。
- 调试版还可以用启动参数 `selfcheck` 直接打开这一页（冒烟测试用，不经过引导）。正式版忽略这个参数（`MainActivity` 先看自己是不是可调试的）。
- 测试: `SelfCheckTest`（`:data`）；`SelfCheckRunnerTest`、`DiagnosticsScreenshotTest`（`:app`）；模拟器和手机上的冒烟测试读的就是 `selfcheck.json`。

### App 图标

- 给用户看什么: 列表和详情页里每个 App 的图标。
- 用什么: Coil 3，自定义的 `Fetcher`。文件: `app/…/ui/icons/AppIconLoader.kt`。
  - `AppIconKey(packageName, version)`: 要加载哪个 App 的图标。版本号只用来区分缓存，App 更新后图标会重新取。
  - `AppIconFetcher`: `PackageManager.getApplicationIcon`（只读），按显示所需的大小画成位图（最大 512 像素）。由加载器在后台线程调用，不在主线程，也不在列表项里直接调系统。
  - `AppIconKeyer`: 缓存的键是"包名 + 版本号"。
  - `appIconLoader`: 内存缓存最多占可用内存的十分之一。没有磁盘缓存（图标本来就在手机上）。
  - `AppIconImage`: 加载之前、加载失败时（比如 App 刚被卸载）画一个中性色的圆角方块。图标是装饰，读屏时不读（旁边有名称）。
- 没有联网: 引入的是不带全局单例的 `coil-compose-core`，没有引入 Coil 的联网模块。
- 加载器由 `AppContainer` 创建，页面通过 `LocalAppIconLoader` 拿。没有提供时（截图测试、预览）只画占位块，截图才稳定。
- 测试: `AppIconLoaderTest`。

### 主题、字体放大、深色、无障碍

- 主题（`app/…/ui/theme/Theme.kt`、`Color.kt`）:
  - `AccessMonitorTheme` 包在最外层（`MainActivity`），页面自己不包。
  - 深浅: 跟随系统、浅色、深色三选一。取色: 系统动态取色（跟着壁纸变），或者内置的低饱和蓝灰配色（`LightScheme`、`DarkScheme`）。
  - 状态栏、导航栏上图标的深浅跟着 App 的主题走（`MainActivity.applySystemBars`），用户选的可以和系统的不一样。内容画到系统栏下面（edge-to-edge）。
  - 彩色只用于严重程度和图表，别的地方用中性色。页面里不写死色值，都从主题里拿。
  - 严重程度的颜色（`SeverityColors`: 高是红，中是琥珀，低是蓝，信息是中性灰）和图表的颜色（`ChartColors`）不跟着动态取色变: 红就是红，换了壁纸含义也不能变。
  - 间距基于 4dp 网格（`Spacing`），圆角三档，可点击区域最小 48dp。
  - 数字用等宽数字（`tabularNumbers`），列表里右对齐时上下能对齐；包名、UID、签名用等宽字体。
- 对比度: 内置配色里每一对文字和底色至少 4.5:1；图表的颜色和底色至少 3:1。`ThemeContrastTest` 逐对算。
- 字体放大（系统字体最大 200%）:
  - 文字不截断、不重叠。横着排不下的东西改成竖着排（`isLargeText()`: 字体 150% 以上）。
  - 紧挨着文字的小图标跟着字体放大（`scaledIconSize`）。
  - 分段按钮（`SegmentedChoice`）里的字可以折行，几段始终一样高。
  - 底部标签的字最多放大到 130%: 四个标签并排，每个的宽度是固定的，再大就会被截断。
  - 每个页面都有 200% 字体的截图基准（`ScreenshotCoverageTest` 核对一张不少）。
- 不只靠颜色: 严重程度的标记（`SeverityBadge`）总是图标加文字，四个级别的图标形状各不相同；图表见上面。
- 读屏:
  - 分区标题标成标题，可以按标题跳着听。
  - 列表的一行读成一句话；开关的一行读成一个开关。
  - 图表有摘要和逐个的节点。
  - 装饰性的图标不读。
- 大屏和横屏: 内容最宽 640dp，居中（`pageWidth()`）。
- 从右往左书写的语言: 清单里开着 `supportsRtl`，返回箭头自动翻转。
- 没有循环动画。骨架屏不闪动，而且先等 300 毫秒才出现（界面先显示缓存，通常根本看不到它）。
- 图标: 自己画的线条图标（`AppIcons`），没有引入图标库。用到的只有十几个，自己画少一个依赖，风格也统一。
- 语言: 英文和简体中文。`StringResourcesTest` 核对两份文案一一对应、占位符一样、复数形式齐全，以及用词和标点的规矩。
- 测试: `ThemeContrastTest`、`ComponentsTest`、`ComponentsScreenshotTest`、`StringResourcesTest`、`ScreenshotCoverageTest`。

### 导航和外壳

- 单 Activity（`MainActivity`），Compose，Navigation 3。
- `Route`（`app/…/ui/nav/Route.kt`）: 能去的每个页面。四个标签页（总览、应用、动态、抓包），加上设置、诊断、信任列表、关于、说明页（"它是怎么工作的"）、更新、应用详情（带包名）、引导（带从哪一步开始）。
- `Navigator`（`Navigator.kt`）: "现在在哪、按返回去哪"，就是一个列表，最后一个是正在显示的页面。
  - 列表的第一个永远是总览。
  - 选别的标签时，列表变成 [总览, 那个标签]。所以在别的标签上按返回会先回到总览，在总览上按返回才退出 App。系统的返回手势（含预测性返回的动画）不需要任何特殊处理。
  - 设置、详情这些页面接在后面，按返回一层一层退。
  - 导航状态存成字符串（`Route.encode`、`Route.decode`），App 被系统回收再回来能回到原来的页面。
- `AppShell`（`app/…/ui/shell/AppShell.kt`）: `Scaffold` 加底部四个标签，中间是 Navigation 3 的 `NavDisplay`。进出页面是横向滑动，切标签是淡入淡出，都很短。
- `Pages.kt`: 把每个页面接上它的 ViewModel 和导航。抓包页（`CapturePage`）和挑应用的页面（`CapturePickerPage`）也在这里；系统的"允许建 VPN"确认框是从 `CapturePage` 弹的（见"抓包"的"已经实现的界面"）。
- 正在抓包时，底部"抓包"标签的图标上有一个小点（`AppShell` 的 `capturing` 参数，`MainActivity` 从 `CaptureControl.state` 收来）。状态变了才重画，没有定时去看。
- `PageScaffold`（`ui/components/PageScaffold.kt`）: 一个页面的框。四个标签页用固定的小标题（搜索框和筛选标签不会被大标题挤走）；别的页面用大标题，往上滑时收起，左上角有返回箭头。
- 一开始显示什么（`MainActivity`）: 没看过引导 → [总览, 引导]；点通知进来 → [总览, 动态]；别的 → [总览]。
- `MainActivity.onStart` 里做四件事，都是"看一次"，不是轮询: `refresher.onForeground()`、`grantMonitor.check()`、`cleanHistoryIfDue()`、`updates.onForeground()`。
- 测试: `NavigatorTest`、`AppShellTest`、`MainActivityTest`、`ShellScreenshotTest`。

### 抓包（S7）: 已实现

- 现状: 抓包的服务、转发、记录都已经实现，在 `:capture` 模块里；要用的纯逻辑在 `:core` 的 `net` 包（见"已经实现的纯逻辑"）；记录存在哪见"已经实现的存储"；开始、停止和显示结果的界面见"已经实现的界面"。App 里只有一处调用 `CaptureController.start`: 抓包页的"开始抓包"按钮（经过 `CaptureViewModel.start`）。
- 目的: 用户手动开一小段时间，看每个 App 连了哪些域名和 IP。不是常驻功能。
- 做法: 本地 `VpnService`。流量不离开手机，不解密内容。
  - 能看到: 目的 IP 和端口、DNS 查询的域名、TLS 握手里的域名（SNI）、明文 HTTP 的 Host、每条连接的字节数、所属 App。
  - 看不到: 加密的内容。用了加密 DNS 的连接可能只有 IP。
  - 不留任何负载: 转发的字节只数个数。库里只有 `capture_flow` 的那几列。
- 这是整个 App 里唯一会改变系统状态的功能，也是唯一有前台服务的地方。规矩:
  - 必须由用户手动开启。代码里没有任何自己开始的路径；服务不导出，被系统结束以后不会重新拉起来（`START_NOT_STICKY`），清单里关掉了"始终开启的 VPN"。
  - 默认 30 分钟自动停止；用户可以选"不限时"，这时由用户手动停止。
  - 运行期间有一条一直显示的通知，上面有"停止"按钮。

#### 入口和状态

- `CaptureController`（`capture/…/capture/CaptureController.kt`）: 整个进程只有一个（`CaptureController.instance`）。
  - `start(context, request)`: 先做判断，过了才启动服务。马上返回 `StartResult`（`Started`、`NeedsConsent`、`Refused(原因)`）。
  - `stop()`: 让正在跑的服务收尾。没有在抓时什么都不做。
  - `consentIntent(context)`: 系统的"允许建 VPN"确认框。
  - `state: StateFlow<CaptureState>`: 给界面观察。
  - `writeNow()`（挂起）: 让正在跑的服务把攒着的记录马上写进库，写完才返回（没有新东西可写时也返回）。没有在抓时什么都不做，返回 false。界面的"刷新"用它。
- `CaptureRequest(scope, durationMinutes)`: 范围是 `CaptureScope`（全部应用、只抓选中的应用，或全部应用除了选中的）；时长只能是 `CaptureDefaults` 里的 10、30、60 分钟和不限时，别的值建不出来。
- `CaptureState`（`CaptureState.kt`）:
  - `Idle`: 没有在抓。
  - `NeedsConsent`: 要先在系统的确认框里点同意。
  - `Refused(原因)`: 上一次开始被拒绝。
  - `Starting(scope)`: 已经决定开始，VPN 还没建好。
  - `Running(sessionId, startedAt, endsAt, scope, lastWrittenAt)`: 正在抓。`endsAt` 是自动停止的时刻，不限时是 null。`lastWrittenAt` 是最近一次把记录写进库的时刻（墙上时间），这一次还没有写过是 null；界面的"上次更新"就是它。它只在内存里，不进库: 抓包一停这个状态就换掉了，结束以后的结果页也不显示它。
  - `Stopping(原因, sessionId)`: 正在收尾。
  - `Stopped(原因, sessionId)`: 停了。
  - `Starting`、`Running`、`Stopping` 三种算"忙"，这时不能再开始一次。
- 拒绝开始的原因（`StartRefusal`）和判断的顺序（`StartGate`，纯逻辑）:
  1. `ALREADY_RUNNING`: 已经有一次在开始、在抓或者在收尾。
  2. `NO_NETWORK_PERMISSION`: 本应用没有联网权限（有的系统可以关掉）。建了 VPN 也转发不了，所有应用都会断网，所以不建。
  3. `OTHER_VPN_ACTIVE`: 别的 VPN 连着。系统同一时间只允许一个 VPN。这一条必须排在"同意了没有"前面: 光是问系统"同意了没有"就可能把那个 VPN 挤掉（本应用以前被允许过时，系统在回答的同时就把现在连着的 VPN 收回了）。看的是全部网络，不只是默认的那张: 只给一部分应用用的 VPN 也会被挤掉。
  4. 还没同意: 不是拒绝，交给界面去请求。
  - 服务里另有三种: `NO_NETWORK`（手机现在没连着任何网络，或者连着的那张网没有可以用的 DNS 服务器）、`NO_APP_TO_CAPTURE`（选中的应用一个都没装）、`NOT_IN_FOREGROUND`（本应用不在前台，系统不让启动服务）。
  - 服务在 `onStartCommand` 里把同样的判断再做一遍: 服务也可能不经过 `CaptureController` 被启动。
- 停止的原因（`StopReason`）: `USER`（点了停止）、`TIME_UP`（到时间）、`REVOKED`（系统把 VPN 收回了: 用户在系统设置里断开，或者另一个 VPN 连上了）、`START_FAILED`（系统没让 VPN 建起来或者没让进前台）、`TUNNEL_ERROR`（网卡读写出错）、`STORAGE_ERROR`（记录写不进库）、`RECORD_DELETED`（这次抓包的记录被用户删了）、`SERVICE_DESTROYED`（系统结束了服务）。几处同时要求停止时，先到的那个原因算数。
- `:capture` 不依赖 `:app`。服务要用的三样东西由 `Application` 通过 `CaptureHost` 接口给: 存储（`CaptureSessions`）、通知的小图标、点通知打开哪个页面。`MonitorApp` 实现了它。

#### 服务: `CaptureVpnService`

- 开始（`onStartCommand`）: 判断通过 → 马上进前台、挂上通知 → 在后台线程上依次: 在库里开一次会话、建 VPN、起转发。任何一步没成，都会把已经做的收拾掉（关网卡、把库里刚开的那次会话删掉、退出前台、结束服务；没开始成的那一次什么都没记到，所以不在"以前的抓包"里留一条空记录），状态变成 `Stopped(START_FAILED)` 或 `Refused`，不会留下一个挂着通知却没在抓的服务。
- VPN 管哪些应用（`TunnelApps.apply(scope, 本应用的包名, 登记的动作)`，建 VPN 之前调）:
  - 全部应用: 什么都不登记，系统默认所有应用都走 VPN。
  - 只抓选中的: 每个选中的应用登记进"允许"名单（`addAllowedApplication`），没装的跳过；一个都没装时拒绝开始（`NO_APP_TO_CAPTURE`）。本应用自己也登记进去: 通往 VPN 网卡的路由是按 UID 范围写的，代理的套接字属于本应用；本应用不在范围里的话，代理回给应用的包回不到 VPN 网卡。
  - 全部除了选中的: 每个不抓的应用登记进"不允许"名单（`addDisallowedApplication`），没装的跳过。本应用自己不登记: 理由同上，它得留在 VPN 里。不抓的一个都没装时名单是空的，和全部应用一样，不拒绝。
  - 系统不允许一个 VPN 同时有两种名单，所以一次只用一种。
  - 被排除的应用的流量根本不进虚拟网卡: 本应用看不到、不转发、不记录，也不为它多耗电。
  - 这一段从服务里单独拿出来，是因为建 VPN 的那个系统类在电脑上的测试里用不了；登记的动作换成假的以后，"该调哪个、调几次"就能测了。
- 前台服务的类型是 `systemExempted`: 系统把"用户允许过建 VPN 的应用"算在这一类里，不需要别的条件。在目标系统版本的模拟器上核对过，系统接受这个类型（`scripts/capture-check` 的 CC-01 每次都查）。
- VPN 怎么配:
  - 网卡地址是一个私有的 IPv4 地址和一个私有的 IPv6 地址，默认路由全部进 VPN。
  - 本 App 自己留在 VPN 里: 只抓选中的 App 时，也把自己的包名加进允许名单。自己往外的每个套接字先调 `protect()` 再用，`protect()` 失败就放弃那条连接（不然它会绕回 VPN 里转圈）。
    - 为什么不能把自己排除在外: 通往 VPN 网卡的路由规则是按 UID 范围写的。代理的套接字属于本 App 的 UID；这个 UID 不在 VPN 的范围里时，代理回的 SYN-ACK 不会回到 VPN 网卡，而是带着 VPN 网卡的地址从真实网络发出去。回环断了，还往外漏了一个包。
  - DNS 服务器配的是一个**虚拟的地址**（`addDnsServer`）: 网卡自己那个小网段里的另一个地址，IPv4 一个；VPN 带 IPv6 时 IPv6 也配一个。它在真实的网络上不存在，发给它的查询由转发在往外接的那一刻换成"现在底下那张网的 DNS 服务器"（见"转发"里的"虚拟域名服务器"）。所以用的还是用户原来的 DNS，查询的内容不改。
    - 为什么不直接配底下那张网的服务器: VPN 的 DNS 服务器建好以后改不了（要改只能重建 VPN）。底下的网一换（Wi-Fi 换成移动网络、换一个 Wi-Fi），查询还是发往原来的服务器；那常常是路由器的私有地址，从新的网到不了，所有应用都解析不了域名。
    - 为什么取在网卡的网段里: 发往这个网段的包本来就进 VPN 网卡，不用另外加路由；这个网段已经因为网卡的地址归了 VPN，再用其中一个地址不会多挡住真实网络上的任何东西。
    - 不配 DNS 服务器的话系统直接走底下的网去查，VPN 网卡上一个 DNS 包都看不到。
    - 开始的那一刻底下那张网没有可以用的 DNS 服务器时不开始（`NO_NETWORK`）。
  - IPv6 只在底下那张网有 IPv6 的默认路由时才接进 VPN。接进来而底下没有的话，App 连 IPv6 地址会"先连上"（连的是本机代理）再被复位，比一开始就连不上更糟。
  - 不把这张网标成按流量计费的（跟着底下那张网走）: App 的行为不因为抓包而变。
- 结束: 收尾在后台线程上按这个顺序做: 停下读网卡的线程 → 关网卡（VPN 断开，手机的网络马上恢复原样，不用等后面的写库）→ 关代理和 UDP 转发 → 把最后一批记录写进库 → 给会话写上结束时间 → 退出前台、结束服务 → 放出 `Stopped`。
  - 收尾用的协程不跟着服务取消: 服务被系统结束时（`onDestroy`）也要把记录写完。
  - "退出前台"先排进主线程的队列，然后才允许下一次开始: 紧跟着来的下一次开始不会刚进前台就被上一次的"退出前台"撤掉。
- 通知: 单独一个通知类别（`capture`，不出声、不弹出），和"值得知道的变化"分开，用户可以分别关。内容是"正在抓包"加一行字: 有时限的写几点几分自动停止（绝对时间，照用户的 12 / 24 小时制），不限时的写怎么停。一个"停止"按钮。文字在 `capture/src/main/res/values/strings.xml` 和 `values-zh-rCN/strings.xml`。用户没有允许通知时，系统不显示这条通知，抓包照常进行。

#### 转发

- 线程。都只在抓包期间存在；没有事的时候都睡着，不定时醒来（接线在 `CaptureEngine`）:

  | 线程 | 类 | 做什么 | 睡在哪 |
  |---|---|---|---|
  | `capture-tun` | `TunLoop` | 读 VPN 网卡；TCP 的包改写以后写回去，UDP 的包交给 `UdpRelay`。也是唯一看时间的地方 | `poll`（网卡、叫醒用的管道） |
  | `capture-proxy` | `TcpProxy` | 本机代理，所有 TCP 连接在一个选择器上。`select()` 一个键都没有选中就回来时，把不在等事件的那几头查一遍（见下面的 `TcpProxy`） | `select()`，没有超时 |
  | `capture-udp` | `UdpRelay` | 收 UDP 的回包，现造一个 IP 包写回网卡 | `select()`，没有超时 |
  | `capture-owner` | `OwnerResolver` | 问系统每条连接属于哪个 UID | 任务队列 |

  - 写库在协程里（`FlowWriter`），不占上面的线程。
- 数据怎么流: 网卡上的包 → `PacketRouter`（判断和改写）→ 会话表 `NatTable` → 代理或 UDP 转发 → 每条流一个 `LiveFlow` 记字节数 → `FlowRecorder` 隔一小段汇总成行 → `FlowWriter` → `CaptureRepository`。
- 虚拟域名服务器（`VirtualDns` 在 `:core`，`DnsRedirect`、`UnderlyingDns` 在 `:capture`）: 发给配给 VPN 的那个虚拟地址的流量，往外接时换成现在底下那张网真实的 DNS 服务器。
  - 换在哪一步: 只在代理和 UDP 转发往外开套接字的那一步。包的改写和会话表不知道这件事，在它们眼里远端就是虚拟地址；回给应用的包也是以虚拟地址的名义回的，应用和系统的解析服务看不出区别。
  - 哪些端口: UDP 的 53；TCP 的 53 和 853。端口不变，只换地址；真实的服务器的地址族可以和应用用的不一样（应用用 IPv4 问虚拟地址，底下那张网只有 IPv6 的服务器，照样转得过去）。虚拟地址上别的端口没有东西: UDP 的包丢掉，TCP 的连接马上复位，都不往外发。
  - 现在底下那张网是谁（`UnderlyingDns`）: 向系统登记一个回调（`registerBestMatchingNetworkCallback`），跟着"能上网、不是 VPN 的网里最合适的那一张"。这张网换了、它的属性变了、没了的时候系统才来通知，通知里把新的服务器放进一个原子引用；转发每次要用时读一下。**没有轮询，没有定时器**。抓包结束时注销。
    - 不能问系统"现在默认用的是哪张网": 本 App 自己在抓包的 VPN 里，问到的是 VPN 自己。
    - 登记之前的值是建 VPN 之前看到的那张网的服务器，所以 VPN 一建好就有服务器可用。
    - 登记不上（系统拒绝）时一直用这个一开始的值，抓包照常进行。
  - 选哪个服务器（`VirtualDns.pick`）: 底下那张网给了几个，按它给的顺序。这张网有 IPv4 时用第一个 IPv4 的；没有 IPv4 的可用、这张网有 IPv6 时用第一个 IPv6 的；都对不上时也拿第一个试（连不上和丢掉查询是一个结果）。"这张网有没有某种地址族"看的是有没有那种默认路由或者地址（IPv6 的本地链路地址不算）。只选一个，不轮换，没有应答也不自己换下一个重发: 应用和系统的解析服务会重发，重发时网要是已经换了，自然用上新的。
  - 底下的网换了以后: UDP 的每个包来的时候都问一次现在的服务器，和这条流开的时候不一样（换了服务器，或者服务器地址一样但已经是另一张网）就把旧的套接字关掉、换一个新的。TCP 的连接（TCP 上的查询、加密的查询）不特别处理: 往外的那一头会断，两头都复位，发起的一方重连时连到新的服务器上。
  - 现在没有任何底下的网（飞行模式、刚断开还没连上别的）: 发给虚拟地址的 UDP 包丢掉，TCP 连接马上复位。有了网以后自己恢复。
- TCP 的转发方式（不自己实现 TCP 协议栈）。记号: A 是网卡地址，R 是 App 要连的远端，sp 是 App 的源端口，dp 是远端端口，P 是本机代理的端口:
  1. App 发出的包 `A:sp → R:dp`: 连接的第一个包在会话表里记一条"(sp, R) → dp"；后面的包只查不记，查不到就丢。然后改写成 `R:sp → A:P`，重算校验和，写回网卡。内核把它交给本机代理。
  2. 代理接受连接: 对端的地址正好是 `R:sp`，拿它查会话表得到 dp，用一条不走 VPN 的连接连到 `R:dp`，两个方向搬字节。App 发出的头几个包另外喂给 `HostSniffer` 看域名；它只是旁观，转发不等它。
  3. 代理回给 App 的包 `A:P → R:sp` 再次进入网卡: 查会话表，改写成 `R:dp → A:sp`，写回。App 收到的就像是远端回的。
- `PacketRouter`（纯逻辑，不碰网卡）: 上面第 1、3 步的判断和改写。ICMP、分片、认不出的、源地址不是网卡地址的包丢掉，只计数。ICMP 不转发: 普通应用开不了发 ICMP 的套接字，代理也替不了它；ping 在抓包期间不通。
- `TcpProxy`:
  - 不阻塞: 读进一块公用的缓冲，马上写给另一头。另一头一时写不完时，剩下的另存一份，同时停止从这一头读（让系统的流量控制去拦住发送方）。所以每条连接平时不占缓冲。
  - App 的 `connect()` 总是先成功（连上的是本机代理）。往外连不通、`protect()` 失败、任何一头出错时，把 App 那一头**复位**（不是正常结束）: App 才知道这是出错，不是对方说完了。往外连通之前不从 App 那一头读。
  - 监听在所有地址上（改写过来的连接，目的地址是网卡的 IPv4 或 IPv6 地址，一个监听口两种都接），所以接进来以后查不到会话的连接不是从网卡绕过来的，马上复位，不往外连。
  - 同时最多 1024 条连接，超过的新连接马上复位: 每条占两个文件描述符，不设上限的话一个 App 就能把本 App 的文件描述符用光。
  - **关一条连接时，先把会话标成关闭中，再关套接字。** 套接字一关，App 可以马上用同一个源端口再连同一个远端；先关套接字、后关会话的话，后来的这一次"关会话"关掉的可能是新连接的。关会话时带着这条连接自己的远端端口，会话已经换成别的连接时不会关错。代理拿到的会话表接口（`ProxySessions`）只有带远端端口的这一种关法。
  - 网络切换不特别处理: 上游断了，那条连接两头都复位，App 自己重连。
  - **不在等事件的那一头**（`SocketCondition.kt`）。一条连接的某一头常常什么事件都不等: 往外连通之前 App 那一头不读；一头读到头了（对方半关）又没有要写给它的；另一头有没写完的数据时这一头暂停读。
    - 出的问题: 这样的一头要是出了错（对方复位）或者两个方向都结束了，系统每次都马上把它报给选择器；选择器因为它什么都不等，不把它算作选中。结果 `select()` 马上回来、一个键都没有，再等又马上回来，这个线程占满一个核空转，直到这条连接因为别的原因被关掉（往外连不通要等系统的连接超时；上游不关的话一直转下去）。最常见的触发: App 发完请求就半关、后来放弃（进程被结束、连接被复位）而上游不关；往外还没连通 App 就放弃；上游复位时 App 正好没在读。
    - 怎么处理: `select()` 一个键都没有选中就回来（又不是别的线程叫的）时，把不在等事件的那几头各问一次系统（`PolledConditions`: 对套接字做一次不等待、一种事件都不要的 `poll`，只看得到"出错"和"挂断"，不读走字节）:
      - 出了错的: 整条连接复位关掉，照常先关会话、写记录。App 那一头已经没了的连接不留着占名额。
      - 两个方向都结束了、只是另一头还有数据没送完的: 把这一头从选择器上拿下来（取消登记），套接字照常开着，数据照常送完；以后要它再等事件时重新登记。这样的一头以后不再问: 它该给的都给了，之后再出错也不连累另一头没送完的数据。一头读到头、要给它的也给完的那一刻，也直接拿下来，不等系统来报。
      - 问不到的（文件描述符用光了之类）: 也拿下来。拿下来的一头不会再让选择器白醒，只是它出错不会马上知道。
      - 好着的: 留着不动。正常的半关（一头说完了、另一头还在说）就是这种，不会被提前关掉。
    - 查不出原因的白醒连着 4 次（`EmptySelectGuard`），就把所有不在等事件的那几头都拿下来: 只有它们能让选择器白醒。这一条不依赖系统怎么报，是最后一道保险。
    - 读网卡的线程每次做例行的清理时（它本来就醒着，最多 10 秒一次）顺手让代理把这几头再查一遍（`TcpProxy.sweep`）: 被拿下来的一头后来出了错、系统不会再来报的，靠这一遍收掉。不定时，没有流量时不会发生。
  - App 要连的是虚拟域名服务器的地址时，往外连的是现在底下那张网的 DNS 服务器（见上面的"虚拟域名服务器"）；关会话用的仍然是 App 要连的那个地址。
- `UdpRelay`:
  - 每条流（App 的源端口 → 远端地址和端口）用一个不走 VPN 的套接字替 App 收发。发包直接在读网卡的线程上做（不阻塞，发送缓冲满了就丢这一个包，和 UDP 平时一样）。
  - 目的端口是 53 的流，回来的包另外交给 `DnsCache` 看。别的 UDP（包括 443 上的 QUIC）只记地址、端口和字节数。
  - 发给虚拟域名服务器的查询，套接字连的是现在底下那张网的 DNS 服务器；流还是按包上的虚拟地址记在表里，回包也以虚拟地址的名义造出来。应答照常交给 `DnsCache`。
  - 一条流 60 秒没有包就关掉；域名查询的流只留 10 秒（一问一答就完了，而且每次查询换一个源端口）。回收不靠定时，由读网卡的线程在本来就醒着的时候顺手做。同时最多 512 条，满了新的流的包就丢掉，不挤掉还在用的。
  - 多播和广播的包不转发。
- `TunLoop`:
  - 用 `poll` 同时等三件事: 网卡上有包、有人叫醒、等够了时间。等多久由 `LoopSchedule`（纯逻辑）定: 只在"到时间自动停止"和"有一批记录等着写"这两件事上有期限，都没有时无限期地等。没有流量、不限时的抓包，这个线程一直睡着。
  - 一个包写不进网卡就丢掉这个包（两头的 TCP 会重传），只计数。网卡没了或者连着失败很多次，报告网卡不能用了，抓包以 `TUNNEL_ERROR` 结束。
- 到时间自动停止（`CaptureDeadline`），不用闹钟，也不用 wakelock:
  - 用的是"开机以来过了多久"的那个钟（包括手机睡着的时间），用户改时间、换时区都不影响。
  - 手机睡着的时候线程不会被叫醒，所以睡着期间到了时间不会马上停。手机一醒，下面三件事里先发生的那件让读网卡的线程转一圈，一比发现过了时间就停: 任何一个包经过网卡；屏幕亮了（服务收到系统的广播，只在有时限的抓包进行期间登记）；`poll` 里剩下的时间走完。
  - 最坏的情况: 睡着期间多"开"了一会儿（这段时间手机本来也不联网），醒来的那一刻停。
- DNS 进了 VPN 以后看到的情况:
  - 明文查询（UDP 53）的归属: App 自己直接发的查询，归属是那个 App。经过系统的域名解析服务发的（绝大多数 App 是这样），发包的是那个服务: 抓全部应用时记在它名下（一个没有包名的系统 UID）；只抓选中的应用时归属查不到，记成"归属不明"。所以由域名查询推断域名时，"同一个 UID 自己查到过的"通常用不上，用的是"任何 UID 最近查到的"。
  - 底下那张网的 DNS 服务器支持加密 DNS（853 端口）时，系统会改走加密连接: 域名看不到。这时域名只能靠 TLS 握手里的域名。系统是往虚拟地址的 853 端口试的，转发把它接到真实服务器的 853 端口上。
  - 本 App 不拦加密 DNS。拦掉 853 端口的话系统会退回明文查询，能多看到一些域名，但被抓的 App 的 DNS 查询在抓包期间就从加密变成了明文: 为了看得更全而降低用户原有的保护，不做。真实的服务器不支持加密 DNS 时，那条连接往外连不通，系统自己退回明文查询。
  - 用户在系统里指定了加密 DNS 的服务商时，系统直接连那个服务商的地址，不经过虚拟地址，和别的连接一样转发。
  - 读底下那张网的 DNS 服务器地址、跟着底下那张网的变化、判断有没有别的 VPN 正连着，都要 `ACCESS_NETWORK_STATE`（普通权限，不弹框）。

#### 记录

- 归属（`OwnerResolver`）: 每条新的流问一次系统这条连接属于哪个 UID，再从 UID 到包名。
  - 在单独的线程上问: 问一次要零点几到几毫秒，偶尔几十毫秒，读网卡的线程和代理的线程都不能等它。排队有上限，一下子涌进来太多新连接时，排不上的记成"归属不明"。
  - 用改写之前的地址问（本机一头是网卡地址和 App 的源端口）。
  - 一个 UID 下面只有一个 App 时，包名就是它。几个 App 共用一个 UID 时分不出是哪一个，包名记成不知道（UID 照记）。
- 域名:
  - 连接自己说的优先: TLS 握手里的域名、明文 HTTP 的 Host（`HostSniffer`）。
  - 没有的话问 `DnsCache`: 这个地址是不是这次抓包里某次明文域名查询的结果。是的话记成"由域名查询推断"（`HostSource.DNS`），界面上照这个说。一个地址对应几个域名时，先取同一个 UID 自己查到过的，再取任何 UID 最近查到的（系统会缓存查询结果）。
  - 都没有就只有地址。
- 远端地址: 记的是实际转发到的地址。平时它就是 App 要连的地址。发给虚拟域名服务器的流量，记的是当时转过去的那个真实的 DNS 服务器，不记虚拟地址（它在手机上别处看不到）；抓包中途底下的网换了，前后的查询就记在各自的服务器名下。问系统"这条连接是谁的"用的仍然是 App 要连的那个地址（`FlowSink.opened` 的两个地址参数）。
- 汇总（`FlowRecorder`）:
  - 每条流的字节数由转发的线程直接加在 `LiveFlow` 上，不是每个包发一个事件。写库的时候把每条流自上一次以来新增的量取出来，用 `FlowMerge` 合成行。一条流第一次上报时算一条连接，之后只补报新增的字节数，次数不会重复算。
  - 先定型，再上报: 一行的键里有 UID、包名和域名，而这几项在流刚开始时还不知道。所以一条流要等归属查完、域名有了结论（或者流已经结束，或者开了 10 秒还没等到）才第一次上报，之后键不再变。不然同一条连接会先记成"不知道是谁、没有域名"的一行，后来又记成另一行。
  - 什么时候写: 事件驱动。有了新的东西并且之前没有要写的，就记下时间、叫醒读网卡的线程；5 秒以后写一批。没有流量时谁都不会醒。所以长时间开着的连接也是边抓边写的，进程中途被结束时最多丢最后几秒。
- 写库（`FlowWriter`）: 一次只写一批。存储说这次会话不在了（用户删了这一次，或者清除了全部数据），抓包以 `RECORD_DELETED` 停止；写的时候出错，以 `STORAGE_ERROR` 停止。
  - 每写进去一批（真的有行写了），把那一刻的墙上时间报给 `CaptureController`，它记进 `Running.lastWrittenAt`。一批是空的时不报: 时刻说的是"页面上的数是什么时候的"，没有新行时数没有变。
  - 马上写（`FlowWriter.writeNow()`，界面的"刷新"）: 不另起一条写库的路。写库的协程只有一个，它从一个信箱里取"该写了"的请求；`writeNow` 往同一个信箱里放一个请求，然后等。
    - 怎么知道自己要的那一次写完了: 两个计数。`asked` 是到现在为止有几次"马上写"的要求，`served` 是写库的协程开始某一批之前读到的 `asked`，那一批写完以后公布出来。`writeNow` 把 `asked` 加一，记下自己的号，等 `served` 不小于这个号。
    - 这样正好等到"在我要求之后才开始的那一批"写完: 要求来的时候有一批正在写，那一批开始得比要求早，可能没带上最新的记录，所以不算数，等的是它后面的那一批。
    - 没有新东西可写时，那一批是空的，照样公布 `served`，所以等的人照样返回。抓包收尾、写库的协程出错退出时，`served` 直接标成最大，等的人都放行，不会有人一直等下去。
    - 没有定时器，没有轮询: 等的是一个状态的变化。写库仍然在服务自己的后台协程上。
    - 马上写只写已经"定型"的流（见上面"先定型，再上报"）。刚开始、归属和域名还没有结论的流，这一次不写，最多晚 10 秒。
- 会话的开始和收尾（`CaptureSessions`，`CaptureStore.kt`）:
  - 抓包进行到一半进程被系统结束，库里那次会话就没有结束时间。`MonitorApp.onCreate` 调 `AppContainer.closeUnfinishedCaptures()`，在后台给它补上。
  - "正在抓的那一次"也没有结束时间。补的动作要是排在用户新开始的一次之后才轮到，会把正在抓的这一次也收尾掉。所以开始和补用同一把锁，并且这个进程里开始过抓包以后，补的动作什么都不做（开始的那一刻已经顺带把以前没结束的都收尾了）。

#### 已经知道的限制

- 系统同一时间只允许一个 VPN。用户在用别的 VPN 时不能抓包；抓包期间另一个 VPN 连上，这次抓包就结束。
- 系统用加密 DNS 时，DNS 域名看不到，只能靠 TLS 握手里的域名。
- 有特权的系统组件可以绕过 VPN，它们的连接看不到（流量仍然计入 S5）。
- 几个 App 共用一个 UID 时，连接记在那个 UID 上，分不出是哪一个 App。
- 连上马上就关的连接、停止前最后一瞬间才开的连接，归属可能来不及查到。
- ping 在抓包期间不通。
- 抓包期间，应用连不上手机所在的本地网络里的地址（路由器的管理页面、同一个 Wi-Fi 里的别的设备）: 目标系统版本不让没有"本地网络"权限的应用往本地网络发包，而替应用往外连的是本 App，它没有申请这个权限。应用那一头的表现是"连上了，过很久才断"（往外的连接一直停在正在连，等系统的连接超时）。发给本地网络里的域名服务器的查询不受影响（系统对域名服务器的端口放行）。在目标系统版本的模拟器上看到的，真实手机上没有核对过。
- 往外一直连不通的连接（上面这种，或者远端不应答），在应用自己放弃之前占着代理的一个名额，最长到系统的连接超时。应用放弃（复位）时马上收掉；应用只是正常关闭时，要等到往外的连接超时。
- 代理的监听口连着接不进新连接（比如文件描述符真的用光）时，代理的线程会反复去接，这种情况没有另外处理（从代码看出来的，没有重现过）。
- VPN 带不带 IPv6 是开始的那一刻按底下那张网定的，中途不变（要变只能重建 VPN）:
  - 在只有 IPv4 的网上开始，换到带 IPv6 的网: App 在抓包期间仍然只用 IPv4。能连上，只是用不上 IPv6。
  - 在带 IPv6 的网上开始，换到只有 IPv4 的网: App 仍然以为有 IPv6。连 IPv6 地址会"先连上"（连的是本机代理）再被复位，要等 App 自己改用 IPv4 地址重试；不重试的 App 连不上同时有两种地址的网站。域名查询不受影响。停止抓包再开始一次就好了。

#### 测试

- `:capture` 的单元测试（`capture/src/test/…/capture/`，电脑上跑）:
  - `StartGateTest`: 判断的顺序；前面没过时后面的不问。
  - `CaptureDeadlineTest`: 到时间的判断，每一圈最多睡多久。
  - `PacketRouterTest`: 每种包怎么办（改写、交给 UDP、丢掉）。
  - `TcpProxyTest`: 用真实的本机套接字。转发、半关、往外连不通时复位、查不到会话时复位、上限、**先关会话再关套接字**、关会话带着远端端口。发给虚拟域名服务器的连接: 连到现在的服务器（地址族不一样也行）、记录里是真实的服务器、别的端口和没有网时复位。不在等事件的那一头（"系统说它怎么样"用假的回答代替）: 半关以后出了错的连接被收掉、会话关了、记录写了；半关的连接好着时查一遍不动它，后面的应答照常送到；问不到的那一头被拿下来以后数据和结束照常；暂停读的那一头被拿下来以后重新登记，数据一个字节不少；两个方向都结束的那一头不再问，它之后出错不连累另一头没送完的数据；连着白醒时全部拿下来。
  - 电脑上的选择器不会因为"不等事件的一头出了错"白醒，`PolledConditions` 用的也是系统的 `poll`: 这个问题本身在电脑上重现不了，由下面端到端检查的 CC-14 到 CC-17 在模拟器上守着。
  - `UdpRelayTest`: 转发、回包造出来的 IP 包、域名查询的应答进了 `DnsCache`、回收、上限。发给虚拟域名服务器的查询: 转给现在的服务器、应答以虚拟地址的名义写回、记录里是真实的服务器、别的端口丢掉、没有网时丢掉并且之后自己恢复、网换了以后换套接字。
  - `UnderlyingDnsTest`（Robolectric）: 从一张网的属性里选哪个服务器；网换了、属性变了、没了的时候值怎么变；登记的是"能上网、不是 VPN"的网；注销以后系统那边不留回调。
  - `DnsCacheTest`、`OwnerResolverTest`、`FlowRecorderTest`、`FlowWriterTest`: 域名和连接的关联、归属、先定型再上报、分批写、结束时写完、会话的收尾和开始不打架；"马上写"写完才返回、没有新东西也返回、收尾和出错时不会一直等。
  - `TunnelAppsTest`（Robolectric）: 三种范围各登记什么、本应用自己怎么办、没装的跳过、两种名单不同时出现。
  - `CaptureServiceTest`（Robolectric）: 入口的每一种拒绝、服务自己再判断一遍、启动指令读不懂时不开始、测试用的短时长只有可调试的版本认、VPN 没建起来时会话从库里去掉、清单里服务的属性、通知的内容、虚拟域名服务器的地址在网卡自己的网段里。
  - `CaptureStringsTest`: 中英文两份文字一一对应，用词和标点照文字规则。
  - `TunLoop` 用的是系统的 `poll`，电脑上跑不了: 它的判断都在 `PacketRouter` 和 `LoopSchedule` 里测，整条路由下面的端到端检查守着。
- 端到端检查: `scripts/capture-check`（判定在 `scripts/capture_check.py`，只在模拟器上跑）。装调试版，真的抓六次，核对库里记下来的东西，和转发事后闲不闲得下来（CC-01 到 CC-17）:
  - 抓包的时候网络照常通；VPN 连上、服务在前台、类型对。
  - 库里每次会话有开始和结束时间；产生流量的两个不同 UID（探针 App 和 shell）的连接都记下来了，带着包名、域名和来源、上下行字节。
  - 只抓选中的应用时，别的应用一条都不记。
  - 库文件里找不到请求里的一段随机记号（没有负载），`capture_flow` 的列正好是那几列。
  - 停止以后网卡没了、没有服务在跑；到时间自动停止；正在抓的时候再开始一次不理。
  - 另一个 VPN 连着时拒绝开始，那个 VPN 不受影响；正在抓的时候 VPN 被系统收回、进程被结束，会话都收得了尾。
  - 处理器时间（读 `/proc/<进程号>/task/*/stat`，按线程分）: 抓包开着、没有流量时，20 秒里抓包的几个线程加起来不超过 500 毫秒；探针 App 把连接弄坏在代理不等事件的时候（发完就半关、远端不关、然后复位；往外连不通、然后复位）以后也一样，并且代理那边这条连接的两个套接字都关了。有一个线程空转时，它自己就是 2 万毫秒上下。
  - 探针发完请求就半关、过十几秒才开始读，远端发完就关: 探针还没读的时候（往外的那一头两个方向都结束了，数据还有一部分在代理手里）代理不空转，也不关连接；探针读到的一个字节不少。上面这几条连接（包括坏掉的）的记录照常，字节数对。
  - 最后这个场景里连接的另一头也是探针 App（`SocketProbe`，一个只听回环地址的服务器），所以它什么时候不关、什么时候复位说了算，流量不出模拟器。探针这一头连的是模拟器里代表电脑本机的地址（连回环地址的话连接不进 VPN）；检查用模拟器的 root 加一条只管本 App 这个 UID 的转发规则，把代理往外的这条连接送到回环地址上的那个服务器，场景结束时删掉。没有加规则的端口，代理往外连不通（见"已经知道的限制"里本地网络的那一条），正好用来做"往外连不通"。
  - `scripts/capture-check cpu [秒]`: 只量一段时间里调试版每个线程用的处理器时间，打印成表。怀疑有线程空转时用它看是哪一个。
  - 它启动服务用的是模拟器的 root: 服务不导出，没有为测试加导出的入口。"到时间自动停止"用的短时长参数只有可调试的版本认。
- 在真实手机上核对过的（模拟器上做不到或者不一样的）:
  - 抓全部应用: 浏览器和别的应用的连接都记在各自名下，认不出是谁的只有零星几条系统自己的连接。每个应用的域名查询（53 端口）也记在应用自己名下。
  - 由域名查询推断域名这条路在真实系统上走得通: 用 QUIC（UDP 443）的连接没有明文的域名，靠它得到域名。
  - 抓包中途从 Wi-Fi 换到移动网络再换回来: 域名查询跟着换到新的那张网的服务器，网页照常打开，记录里两张网的服务器各有各的行，没有虚拟地址。
  - 下载 200 MB 以上的文件；从最近任务里划掉 App 后抓包继续；从通知上停止；到时间自动停止；别的 VPN 连上时抓包被系统断开，记录保留，页面写明原因。
- 没有核对过的: 手机真的睡着以后醒来的那一刻停止；IPv6 的上游转发（核对时用的网络，VPN 里都没有 IPv6 的连接）；严格模式的私人 DNS；在带 IPv6 的网络上开始、换到只有 IPv4 的网络。

#### 已经实现的纯逻辑（`core/…/core/net/`）

- 两条总的要求:
  - 任意字节输入都不抛异常。读不懂的用返回值表示（结果码、null、密封类），不用异常控制流程。
  - 每个经过 VPN 的包都要走这里，所以解析和改写直接在一个 `ByteArray` 加偏移和长度上原地做，不为每个包新建对象。另有一套不可变的模型（`Packet`）给测试和造包用。
- 包头的解析: `PacketHeader.parse(buf, offset, length): PacketVerdict`（`PacketHeader.kt`）。一个实例反复用，不是线程安全的，一个线程一个。
  - 读出: 版本、总长度、上层协议、两个地址的偏移、传输层的偏移和长度、两个端口、TCP 标志位、负载的偏移和长度、校验和字段的位置。
  - 结果码 `PacketVerdict`: `OK`、`TOO_SHORT`、`NOT_IP`、`BAD_IP_HEADER`、`TRUNCATED`、`FRAGMENT`、`UNSUPPORTED`、`BAD_TRANSPORT`。只有 `OK` 的包才改写。
  - 长度不一致时的规则（和内核一样）: IP 头写的长度比缓冲区长是 `TRUNCATED`；比缓冲区短就按头里的长度，尾巴忽略。UDP 长度小于 8 或者超出 IP 负载是 `BAD_TRANSPORT`。
  - IPv4: 认选项（IHL）。分片（MF 置位或偏移不为 0）是 `FRAGMENT`，不重组。带源路由选项的是 `UNSUPPORTED`: 这时头里的目的地址不是最终目的地，校验和会算错。
  - IPv6: 跳过逐跳、路由、目的选项三种扩展头，最多 8 个。分片头是 `FRAGMENT`。认证头、加密头和其他的是 `UNSUPPORTED`。路由头里剩余段数不为 0 的也是 `UNSUPPORTED`。不支持超大包（jumbogram）。
- 不可变的模型和编解码: `Packet`（`Ipv4Layer`、`Ipv6Layer`、`Ipv6Extension`、`TcpLayer`、`UdpLayer`，`Packet.kt`）、`PacketCodec.encode` 和 `PacketCodec.decode`（`PacketCodec.kt`）。`decode` 会丢掉保留位，只用来测试和造包，不用于转发。`PacketCodec.writeUdp` 是给转发用的: 直接往缓冲区里写一个 UDP 包，不新建对象。
- 校验和: `InternetChecksum`（`InternetChecksum.kt`）。
  - 从头算: 互联网校验和、IPv4 头校验和、TCP 和 UDP 的校验和（带 IPv4 或 IPv6 的伪首部）。
  - 增量更新（`update`、`delta`、`apply`）: 只改了几个 16 位的字时，按新旧值的差更新，不重算整个包。
  - UDP 的两条特殊规则: 字段是 0 表示"没有校验和"，改写以后保持 0；算出来正好是 0 时写成 0xFFFF。
  - 解析不验证校验和。原来就是错的，改写以后仍然是错的: 不替坏包把校验和"修好"。
- 地址改写: `NatRewriter`（`NatRewriter.kt`）。对应上面转发方式的第 3 步和第 5 步。
  - `outbound`: App 发出的包，源地址和目的地址对调，目的端口换成本机代理的端口。
  - `inbound`: 代理回给 App 的包，源地址和目的地址对调，源端口换回原来的远端端口。
  - 对调两个地址不改变按 16 位相加的和，所以 IPv4 头的校验和、伪首部那一部分都不用动，只按换掉的那一个端口做增量更新。
  - 另有通用的 `rewrite`（四个值全部换成给定的），失败时包保持不动。
- 会话表: `NatTable`（`NatTable.kt`）。记着"这条连接原来要去哪"。
  - 键是（地址族、App 的源端口、远端地址），值是远端端口和最后活动的时间。只用源端口做键不够: 同一个源端口可以同时连不同的远端。两个查表的地方手里本来就有远端地址，所以多这一项没有代价。
  - 同一个键、远端端口却不同时，返回 `CONFLICT`，保留旧的那条，调用的地方把包丢掉。代理关掉一条连接时调 `close`（不是 `remove`），见下面的"关闭"。
  - 哪些包记、哪些包查: 打开连接的包（TCP 的 SYN、UDP 的每个包）用 `recordOutbound` 记；一条 TCP 连接后面的包用 `lookupOutbound` 查，查不到就丢。`lookupOutbound` 不新建会话，记着的远端端口和包的目的端口不一样时也算查不到。代理回的包用 `lookupInbound`。
  - 关闭: 代理关掉套接字以后，内核里还没发完的数据和收尾的包还要经过 VPN 网卡改写，所以那一条不能马上删。`close` 把它标成"关闭中": 照样查得到、照样改写，但不再按空闲时间过期，而是从关闭和最后一次活动里晚的那个算起留 30 秒（`closeLingerMs`），并且从关闭算起最多留 4 倍的时间（一直有包也一样）。关闭中的会话遇到同一个键、不同远端端口的新连接时直接被顶掉（不算冲突）；遇到同一个远端端口的新连接时重新打开。`remove` 是马上删，留给出错时用。
  - 关的时候带着远端端口（`close(remote, sourcePort, remotePort, now)`）: 只有记着的远端端口相同时才关。代理手里的连接和表里的会话各过各的期，会话过期以后同一个键可以被另一条连接占上；不核对的话，原来那条连接的代理后来才来关，关掉的是别人的会话。转发只用这一种（另有一个不核对的版本，只给确定键上还是自己那条连接的调用方）。代理的做法是先关会话、再关套接字，原因见"转发"里的 `TcpProxy`。
  - 没人应的连接: 会话记下以后，要等代理接受了这条连接才有人负责关它。SYN 被丢掉的、App 发了 SYN 就不管了的，代理从头到尾不知道，按空闲时间算要白占两个小时的位置。所以还没见过任何入方向包的会话按短得多的时间过期（`unansweredTimeoutMs`，默认 75 秒，从最后一次活动算起）。75 秒是因为系统重发 SYN 的间隔每次加倍，最长的一段等待是 64 秒，每次重发都重新计时，再留一点余量；再长没有用处，App 那一头已经放弃了。见过一个入方向的包以后按空闲时间算。新记的、顶掉旧的、从关闭中重新打开的，都从"没见过"算起。
  - 容量有上限（默认 4096 条）。满了先回收过期的，还满就拒绝新的（`FULL`），不挤掉还活着的会话。
  - 空闲多久算过期由构造参数给（默认 124 分钟，是已建立的 TCP 连接惯用的超时）。时间由调用的地方传进来，表自己不看钟。过期的条目即使还没清，也查不到，可以被覆盖。
  - 用一把锁保证线程安全: 读 VPN 网卡的线程和代理的线程都会用它，锁住的只是一次哈希查找。查表用一个反复用的键，不新建对象。
- 虚拟域名服务器: `VirtualDns`（`VirtualDns.kt`）。为什么要有、转发怎么用它，见"转发"里的"虚拟域名服务器"。
  - `isVirtual`: 一个地址是不是配给 VPN 的虚拟地址。直接在包的数组上按偏移比，不建对象。网卡上没配 IPv6 时，IPv6 的地址都不算。
  - `udp`、`tcp`: 发给一个地址和端口的流量怎么办，结果是 `Verdict`: `NOT_VIRTUAL`（不归它管，照原样转发）、`FORWARD`（换成真实的服务器）、`REFUSE`（虚拟地址上别的端口，按接不通处理）。
  - `pick`: 底下那张网给了几个服务器，选哪一个。规则见"转发"。服务器的类型由调用方定（转发用的是系统给的地址对象: IPv6 的本地链路地址带着"从哪个网卡走"，换成只有字节的表示会丢掉）。
- DNS 报文: `DnsParser.parse`（`Dns.kt`），返回 `DnsMessage` 或 null。
  - 只解析，不构造。只读问题和应答两段，只留 A、AAAA、CNAME 三种记录。任何一处读不懂，整条都不认。
  - 名字的压缩指针必须指向当前这一段开头之前，再加上跳转次数的上限，所以成环、指到报文外面都一定会终止。
  - `DnsMessage.resolutions()` 把别名链跟到最初查询的名字，给出"域名 → 地址"的对应。
  - `DnsParser.tcpMessageLength` 给 TCP 上的 DNS 拆帧（前面两个字节是长度）。
- 从连接开头的字节里取域名: 接口 `StreamSniffer`（`StreamSniffer.kt`），一段一段喂字节，结果是 `Sniffed`: `NeedMore`、`Found(host, source)`、`NotMatched`、`NoHost`、`TooLong`。
  - `TlsSniSniffer`（`TlsSniSniffer.kt`）: 从 TLS 握手的 ClientHello 里取服务器名（SNI）。ClientHello 可以跨多个 TLS 记录；最多缓冲 16 KB，一读到握手长度超过上限就放弃，不先收着。
  - `HttpHostSniffer`（`HttpHostSniffer.kt`）: 认明文 HTTP 的请求行，在头部里找 `Host`（不分大小写，去掉端口和空白）。最多缓冲 8 KB。请求行里写了完整地址但没有 `Host` 头的，不从请求行取。
  - `HostSniffer` 把两种一起试。
  - 结果只取决于字节的内容，和怎么分段到达无关；有了结论就不再变。结构不对是 `NotMatched`；结构对但没有名字、或者名字不合规是 `NoHost`。
  - 域名统一经过 `Hostnames.normalize`（`Hostnames.kt`）: 查长度和字符，转成小写。
  - 取域名只是旁观，转发不等它。
- 域名的来源: `HostSource`（`DNS`、`SNI`、`HTTP_HOST`、`NONE`）。
- 连接记录的合并: `FlowMerge`（`FlowMerge.kt`），对应 `capture_flow` 表。
  - `FlowSample` 是一次上报，`MergedFlow` 是合并后的一行。键是（UID、包名、协议、远端地址、远端端口、域名）。
  - 字节数相加（加到上限就停在上限，不溢出），次数相加，时间取最早和最晚。
  - 来源不在键里: 同一行有几种来源时取最直接的（`SNI`、`HTTP_HOST`、`DNS`、`NONE` 依次减弱）。
- 测试（`core/src/test/kotlin/io/github/handsomevictor/accessmonitor/core/net/`）: `PacketCodecTest`、`InternetChecksumTest`、`NatRewriterTest`、`NatTableTest`、`DnsParserTest`、`VirtualDnsTest`、`TlsSniSnifferTest`、`HttpHostSnifferTest`、`HostnamesTest`、`FlowMergeTest`。
  - 守着的性质: 构造、解析、再构造，字节完全相同；增量更新的校验和等于从头算的；出方向改写再入方向改写，地址和端口恢复原样；任意的记录、查询、关闭、过期序列下，不同的连接不会查到对方的目的地，带着远端端口的关闭不会关掉别的连接的会话，没人应的会话到时间就查不到；DNS 和取域名对任意字节都不抛异常；ClientHello 拆成任意多段，结果和整段到达一样；不是虚拟地址的流量永远不归虚拟域名服务器管，给了服务器就一定选得出一个、选出来的一定是给的那几个里的。
  - 例子用手工构造的已知字节核对。写进测试文件的域名只用保留给示例的域名，地址只用保留给文档的网段和私有网段，没有真实抓到的包。

#### 已经实现的存储

- 模型（`core/…/core/net/CaptureRecords.kt`）: `CaptureSession`（一次抓包: 什么时候开始、什么时候结束、范围）、`CaptureScope`（`All` 是全部应用，`Selected(packages)` 是只抓选中的那些，`AllExcept(packages)` 是全部应用除了选中的那些；后两种的清单都不能是空的）、`CaptureFlow`（会话里的一行连接记录）、`CaptureAppSummary`（一次会话里按应用的汇总）。
- 两张表（`data/…/data/db/Entities.kt`）:
  - `capture_session`: 主键 `id`（自增），`startedAt` 上有索引。`endedAt` 是 NULL 表示还没结束。`scope` 是一段文字: 全部应用存 `*`，选中的应用存排好序、用逗号连起来的包名，全部应用除了选中的存 `*-` 加同样写法的包名（`CaptureScope.encode`、`decode`）。
    - 第三种是后来加的，表的结构没有变。`*-` 开头的文字以前读不懂（包名里不能有 `*`），所以库里原来存着的每一个值读出来都和以前一样；有一条性质测试拿以前的读法和现在的逐个比。
  - `capture_flow`: 主键 `id`（自增）。（`sessionId`、`uid`、`packageName`、`proto`、`dstIp`、`dstPort`、`host`）唯一，这就是 `FlowMerge` 的键加上会话；它的前缀同时用来按会话查。（`packageName`、`lastSeen`）上另有索引，用来按包名查。
  - `packageName` 和 `host` 不知道时存空字符串，不存 NULL: 唯一索引里 NULL 互不相等，存 NULL 就守不住"同一个键只有一行"。模型里仍然是 null，由仓库互相转换。
  - 没有外键，和别的表一样；删一次会话时在同一个事务里先删它的连接记录。
  - 只有这些列，没有任何一列存负载内容。
- 读写: `CaptureRepository`（`data/…/data/repo/CaptureRepository.kt`），在 `AppContainer` 里是 `captures`（用到时才建）。底下是 `CaptureDao`。
  - `start(scope)`: 开始一次会话，返回编号。开始之前先给以前没结束的会话收尾，所以库里最多只有一个没结束的。
  - `end(sessionId)`: 写结束时间。只写一次，不早于开始时间。
  - `closeUnfinished()`: App 被系统杀掉以后会留下没有结束时间的会话。把它的结束时间补成它最后一条记录的时间；一条记录都没有就补成开始时间。它会把正在进行的会话也收尾，只能在确定没有抓包在跑的时候调。
  - `record(sessionId, samples)` 和 `recordRows(sessionId, rows)`: 批量写入。在一个事务里和库里已有的同键的行合并（合并的规则就是 `FlowMerge`），不会插出重复的行。分几批写、一条一条写、先合并好再一次写，结果都一样。会话不存在或者已经结束时不写，返回 false。每一批必须是这段时间新增的量，不是累计值。
    - 要合并的那一行是每一批在事务里按键现查的（`CaptureDao.flow`，走唯一索引），内存里不记行号，也不记整行。所以一行被保留期清理删掉以后（见“保留期和清理”），同一个键再有流量就是查不到、插一行新的: 里面只有删掉之后新增的量，更新不会落空。
    - 一条从删之前一直开到现在的连接补报字节时，抓包那一头给的连接次数是 0（它早就算过一次了），所以新的那一行可以是“有字节、0 次连接”；开始时间仍是这条连接当初打开的时间。
  - 读（都是 `Flow`，数据库一变就发新值）: `sessions`（全部会话，新的在前）、`session(sessionId)`、`flows(sessionId)`（一次会话的连接记录）、`flowsOf(packageName)`（一个应用在所有会话里的连接记录，给详情页的"连接记录"用）、`summary(sessionId)`（按应用汇总: 多少行、多少次连接、上行下行各多少、多少个不同的域名和地址）。
  - 汇总在 Kotlin 里算，不用 SQL 的 `SUM`: 字节数加到上限就停在上限，而 SQLite 对整数求和溢出会直接报错。
  - `delete(sessionId)`: 删一次会话和它的连接记录。
  - 库里读不懂的行跳过，和提示、变化记录的做法一样。
- 为了把库里的文字读回模型，`:core` 多了 `IpAddress.parse`（地址的文字写法读回字节）和 `FlowMerge.combine`、`FlowMerge.mergeRows`（已经合并过的行再合并）。
- 导出带着这两张表；清除全部数据会清掉它们。保留期清理对已经结束的会话按整次删，对还没结束的会话按连接记录删（见“保留期和清理”）。
- 测试: `CaptureRecordsTest`、`IpAddressParseTest`（`:core`）；`CaptureRepositoryTest`、`MigrationTest`、`DataExporterTest`、`LocalDataTest`（`:data`）。

#### 已经实现的界面

- 开始和停止（`app/…/ui/capture/`）:
  - `CaptureControl`（接口）是界面看到的"抓包的服务": 现在的状态、开始、停止、系统的确认框。App 里用 `SystemCaptureControl`，它只是把调用转给 `CaptureController.instance`；测试里换成假的，不建 VPN。
  - `CaptureViewModel` 把三样东西合成抓包页的状态（`CaptureUiState`）: `CaptureControl.state`（现在是哪个阶段）、数据库（以前的抓包，和正在进行的那一次目前记到了什么）、用户在页面上的选择（时长、范围、选中的应用）。全部是"有变化才发新的内容"，**没有任何定时刷新**。
    - 阶段（`CapturePhase`）: 可以开始、等用户看说明（系统还没允许建 VPN）、正在开始、正在抓、正在停止。
    - 没能开始的原因（`StartProblem`）: `StartRefusal` 的六种，加上"在系统的确认框里没同意"和"系统的确认框打不开"。当场知道的（`start` 的返回值）和服务后来才说的（状态变成 `Refused`）都算。
    - 上一次是怎么结束的（`CaptureEnded`）: 状态是 `Stopped` 时带着原因和会话编号。`CaptureController` 的状态不会自己回到 `Idle`，所以用户点"关闭"以后 ViewModel 记着"这个状态已经看过了"，不再显示；下一次开始时清掉。
    - 范围有三种（`ScopeMode`）: 全部、只抓选中的、全部除了选中的。后两种各有一份清单，分开记: 来回切换范围，两份都不丢；挑应用的页面改的是现在这种范围的那一份。
    - 要挑应用的两种范围而一个都没选时，`start()` 什么都不做（页面上那时按钮是灰的，并写着原因）。"全部除了选中的"一个都没选时不当成"全部应用"去抓: 用户选了这种范围，就是有想去掉的应用，悄悄抓全部和他要的不一样。选了以后又卸载掉的应用不算在内，也不交给抓包。
    - 本应用自己不能被排除（见下面"VPN 管哪些应用"）。挑不抓的应用时列表里不列它，清单里就算有它也不算数。
    - 正在进行的那一次也在库里、也没有结束时间。它不算"以前的抓包": 抓包正在进行时，库里没有结束时间的会话单独拿出来放在 `live` 里（同一时间只有一次抓包在跑；上一次被打断留下的会话在 App 启动时已经补上了结束时间）。
    - 通知栏里那条带"停止"按钮的通知显示得出来吗（`StopNotification`）: 看通知权限（`GrantMonitor`）和"正在抓包"这一类通知有没有被关掉（页面回到前台时问一次系统）。发不出来不拦着开始，只在页面上写明要回到这一页来停；页面上别处提到这条通知的句子这时换成不提通知的版本。
    - 范围里的应用的名称（`CaptureUiState.names`、`SessionUiState.names`: 包名 → 名称）: 只抓选中的应用时，会话的一行（`SessionLine.selected`）和正在抓的阶段（`CapturePhase.Running.selected`）带着选中的包名；全部除了选中的那一种带着不抓的包名（`SessionLine.excluded`、`CapturePhase.Running.excluded`）。ViewModel 从应用列表里只取这些包名的名称。页面拿到的不是整张应用列表。查不到名称的（已经卸载、没有名称）不在里面，由界面写包名。
  - 系统的"允许建 VPN"确认框: `start` 返回"要先同意"时不直接弹，页面先原地说明接下来系统会问什么（`CapturePhase.Consent`）；用户点"继续"以后 `CapturePage` 才用 `CaptureController.consentIntent` 的 Intent 去弹（Activity Result）。同意了 ViewModel 接着再开始一次；没同意就在页面上写明。`VpnService.prepare` 只在这一步才调（见"入口和状态"）。
  - `CaptureScreen`（抓包页）是一个能滚的列表，加上列表下面固定的一块。
    - 列表从上到下: 最上面的一张说明（系统询问之前的说明、没能开始的原因、上一次是怎么结束的，同一时间最多一张）→ 没有在抓时是说明、时长、范围、"开始以后"（一直显示的四条: 屏幕顶上的 VPN 图标和通知、费电、别的 VPN、什么时候停；不限时和通知发不出来时各换一句），正在抓时是开始时间、什么时候停、范围（全部除了选中的那一种下面多一项"不抓的应用"）、目前记到了什么、"上次更新"和刷新按钮、怎么提前停、"停止抓包" → 抓包做不到的事（收着）→ 以前的抓包。
    - 固定在页面底部的一块（`StartBar`）: "开始抓包"按钮，一个都没选时按钮是灰的、上面写着原因。只有可以开始和正在开始这两个阶段有；系统询问之前的说明显示着、正在抓、正在停止时没有。它不在列表里，列表滚到哪里它都在，列表的高度是页面减去它。
    - 按钮固定以后列表可能停在任何位置，所以点"开始抓包"时列表先回到最上面，接下来的那张说明出现在那里。不弹窗。"正在抓包"和上一次是怎么结束的刚出现时，列表也自己回到最上面（只滚这一次，从别的页面回来不再滚）。
    - 没有联网权限的那一种原因下面有一个按钮，打开系统设置里本 App 的页面（只是打开）。
    - 开始区不等数据库。
  - `CapturePickerScreen`（挑应用，`Route.CapturePicker`）: 应用列表来自 `MonitorRepository.apps`，桌面上有图标的在前，按名称排；可以搜索、多选。选了什么直接记在 ViewModel 里。挑要抓的和挑不抓的是同一个页面、同一个目的地，`PickerUiState.excluding` 决定标题、搜索框下面的一句话和"选了几个"的说法。没有图标的那一组里没有名称的行，包名下面注明它是没有名称的系统部件。
- 下面这些是显示结果的部分。
- 整理: `CaptureViews`（`core/…/core/capture/CaptureViews.kt`），纯函数。界面和 ViewModel 不做判断，只画它算好的结果。
  - 会话列表的一行（`SessionLine`）: 什么时候开始、持续多久（没有结束时间的写"没有正常结束"）、范围（`selected`: 选中的包名；`excluded`: 不抓的包名；两个都是 null 是全部应用，不会两个都有）、涉及几个应用、几个域名、几个不知道域名的地址、总流量。
  - 一次会话的结果: 按应用分组，流量多的在前；认不出是哪个应用的归成一组，排在最后。记录里只有 UID、没有包名的连接（那个 UID 是几个应用共用的，见 `OwnerResolver`），拿应用列表去对: 这个 UID 下面有两个以上应用时，每个这样的 UID 自己成一组，带着共用它的应用的包名，排在认得出的应用后面；对不上的才归进"认不出"。只是显示时现算，库里的结构没有变。每个应用下面按域名合并，同一个域名的几个地址和端口合成一行，可以展开看每一个。只有地址、不知道域名的单独一段。
  - 结果页里应用的排序（`CaptureViews.sortGroups(groups, sort, names, order)`，`SessionSort`: 流量、名称、连接数）:
    - 哪一种排法都分三段: 知道是哪个应用的在前，几个应用共用一个 UID 的在后，认不出的那一组在最后。后两段不是某一个应用，排进应用中间会看不出它们是另一回事。
    - 流量: 收发加起来多的在前，和上面"一次会话的结果"给出的顺序是同一个。连接数: 次数多的在前。
    - 名称: 用显示的名称比（应用列表里的名称；没有或者是空白的用包名）。怎么比是一个参数: `:core` 里默认不分大小写；界面给的是手机现在的语言的排序规则（`Collator`，不分大小写）。共用 UID 的那些组没有一个名称可比，照流量排。
    - 比不出先后的再按包名、按 UID，所以同样的输入总是同样的顺序。
    - 排序只是换顺序，不重新整理记录: `CaptureViewModel` 先把记录整理成组（要算的多），再套上排序，换一种排法不用重算。
  - 谁是浏览器（`WebBrowsers.of(handlers)`，`core/…/core/capture/WebBrowsers.kt`）: 输入是两份名单，"能打开任意 http 网页链接的应用"和"能打开任意 https 网页链接的应用"；两份里都有的才算浏览器。有一份问不到（null）结果就是空的: 拿不准时不说。
  - 一个应用的连接记录（给详情页）: 这个应用在所有会话里连过的域名和地址，合并去重，最近连过的在前，标出最近是在哪一次抓包里见到的。
  - 守着的性质: 记录不丢不多，每条恰好落在一个组里；每一层的合计等于输入的合计；输入的顺序不影响结果。
  - 一次会话是不是开得比保留期还久（`CaptureViews.outlastsRetention(session, now, period)`）: 从开始到结束（还没结束就到现在）的时长超过了保留期。等价于“开始时间早于按结束时间算的保留期起点”，也就是它有没有可能被保留期清理删过行。正好等于保留期的不算；结束早于开始（时钟被往回调过）的不算；时间极大极小时不溢出。
- 界面（`app/…/ui/capture/`）: `CaptureViewModel`、`CaptureScreen`（抓包页）、`SessionScreen`（一次抓包的结果页）、`CaptureText`（文字）。
  - `CaptureText` 把并排的几项（几个应用、几个域名、多少流量）用分隔点连成一行。字体放得很大时（`isLargeText()`）建它的地方传 `stacked = true`，这几项各占一行，没有分隔点；抓包页、结果页和详情页的"连接记录"都这样建。
  - 范围写成文字（`CaptureText.scope`）: 全部应用；选中的应用写名称，按名称排，最多三个，后面写还有几个；查不到名称的写包名。抓包页的"正在抓"、"以前的抓包"的每一行、结果页的概况用的是同一个。
    - 全部除了选中的那一种: 范围写一句"全部应用，除了不抓的"，不抓的是哪几个另外写一项（`CaptureText.excluded`，和选中的名称是同一种写法）。不把名称接在"除了"后面: "除了甲、乙、丙，还有 2 个"读不出那 2 个是抓了还是没抓。
  - 结果页的排序: "按应用看"的说明下面是一个写着现在排法的按钮（"排序：流量"），点开是一个三项的菜单。用按钮加菜单，不把三个选项并排摆出来: 字放到 200% 时三个并排放不下。选的排法记在 `CaptureViewModel` 里（看别的抓包、转屏还在，进程重启回到按流量）。按连接数排的时候，每个应用的卡片上多写一项"几次连接"（`CaptureText.groupSummary(connections = true)`）: 不写的话看不出为什么是这个顺序。
  - 上次更新和刷新（只在正在抓的那一次上有）:
    - 抓包页"正在抓包"的卡片上、结果页概况的最上面各有一行: "上次更新 10:12:37"（`Running.lastWrittenAt`，写到秒，12 / 24 小时制跟系统）和一个刷新按钮。结果页还可以下拉。还没写过库时写"还没有更新"。
    - 点刷新: `CaptureViewModel.refresh()` 调 `CaptureControl.writeNow()`（见"写库"里的"马上写"）。新行写进库以后，页面观察的数据库查询自己会发新内容；时刻跟着 `CaptureState` 变。界面不为它另外读库。
    - 转圈什么时候收: ViewModel 每做完一次刷新（不管有没有新行、是不是还在抓）把 `SessionUiState.refreshes` 加一，页面看到它变了就收。不用一个"正在刷新"的布尔值: 没有新东西可写时，它在同一帧里从真变回假，页面可能根本看不到这次变化，转圈就收不掉了；计数只增不减，变没变总看得出来。
    - `SessionUiState.refreshable` 只有状态是 `Running` 并且抓的就是这一次时为真。正在收尾（最后一批已经在写）、看别的一次、已经结束的都为假: 没有这一行，下拉不起作用。
  - 浏览器那一组的说明: `SessionAppUi.browser` 为真的组，展开以后在"查看这个应用的详情"下面多一句（别的应用借浏览器显示网页时，连接记在浏览器这里）。
    - 事实来自 `WebLinkGateway`（`data/…/gateway/SystemWebLinkGateway.kt`）: 问系统"谁能处理一个没有主机名的 http 链接"和"…https 链接"（`ACTION_VIEW` 加 `CATEGORY_BROWSABLE`，`MATCH_ALL`，不只是默认的那一个）。没有主机名的链接只有登记了"任何网址"的应用接得住，只登记了自己域名的应用接不住。用到的是清单里已有的读应用列表的权限，没有加新的。判断在 `WebBrowsers`（见上面）。
    - 两次查询在后台线程上（`AppContainer.webBrowsers()`）。每打开一次结果页问一次；页面不等它，问到之前谁都不标，问到了再补上。问不到就一直不标。
  - 抓包页下面的"以前的抓包": 有会话时才有这一段，新的在前，点一行进结果页。
  - 结果页上共用一个 UID 的那一组: 标题是"分不清是其中哪一个应用"，下面写是哪几个应用（收着时只写前三个）；展开以后先说明手机用一个内部编号区分应用、这几个共用一个，所以分不清是其中哪一个，再列名称（最多 20 个，后面写还有几个），没有去应用详情的入口。界面上不说"UID"，说"内部编号"。
  - 认不出是哪个应用的那一组: 收着的时候卡片上多一行为什么认不出；展开以后下面有完整的说明，这一行不重复。
  - 还在进行的那一次也能打开结果页: 标题是"目前记到的连接"（结束以后才是"抓包结果"），"持续时间"写"还在进行"，没有删除按钮。它观察的是数据库，新的记录写进库以后页面自己跟着变（记录是攒一小段才写的，想马上看用刷新）。
  - 开得比保留期还久的那一次（`SessionUiState.pastRetention` 不是 null）: 结果页的概况里，在"流量"的上面多一句，写明更早的连接记录会按保留期删除、下面的合计不包含已删除的记录。保留期的写法和设置页一样（`settings_days`）。还在进行的和后来结束了的都一样。
    - `CaptureViewModel` 多拿一个 `retention`（设置里现在选的保留期，`Flow`），和会话、连接记录合在一起算。还没结束的算到现在；不为它定时重算，记录一变就重算一次。
    - 看的是现在选的保留期，库里没有记"这一次有没有真的被删过行"。所以这一句只说规则和后果，不说"已经删了多少"。
    - 只在结果页写。"以前的抓包"列表的行上不标；应用详情页的"连接记录"也不写。
  - 抓包页选了"不限时"时，时长选项下面的那句话除了"会一直运行并持续耗电"，还写连接记录按设置里保留期那一项选的时间保留（设置项的名字取 `settings_retention`，和设置页是同一条文字）。
  - 系统导航栏: 结果页的列表铺到屏幕最下面，导航栏的高度加在列表内容的最后（`contentPadding`），最后一行能滚到导航键上面；挑应用的页面整个排在导航栏上面。
  - 结果页是一个新的目的地 `Route.CaptureSession(id)`: 概况（开始时间、持续时间、范围、流量、记到了什么）、按应用的卡片（能展开，展开后第一行是去这个应用的详情页）、最下面用白话写明抓包看得到什么、看不到什么。右上角可以删除这一次的记录，先弹确认框。
  - 详情页的"连接记录"（`ui/detail/`）: 有记录时列前 5 条，"查看全部"就地展开；点一行去它最近出现的那一次抓包。
  - 域名是怎么知道的，界面上只在不是最可靠的那一种时写: 从抓包期间的域名查询推断的（可能不准）、从没加密的网页请求里看到的。建立加密连接时看到的最常见，不另外注明；只有地址的也不写。
- 读的接口: 除了"已经实现的存储"里列的，`CaptureRepository.allFlows`（全部连接记录）给会话列表算每一行的合计。合计在 Kotlin 里算，代价是全部连接记录要读进内存。
- 测试: `CaptureViewsTest`、`WebBrowsersTest`（`:core`）；`SystemWebLinkGatewayTest`（`:data`）；`CaptureViewModelTest`、`CaptureScreenTest`、`CapturePickerScreenTest`、`SessionScreenTest`、`CaptureTextTest`、`DetailConnectionsTest`、`CapturePagesTest`、`CaptureScreenshotTest`（`:app`）。

### 探针 App（`:probe`）

- 不是 App 的功能，是开发工具: 对每个数据来源做一次真实调用，把结果显示出来并存成文件，用来在动手实现之前摸清系统接口在真实设备上的行为。
- 文件: `probe/…/probe/ProbeActivity.kt`、`ProbeRunner.kt`、`Reflect.kt`。
- 它还给抓包的端到端检查当"别的应用": `ClientProbe.kt`（不建 VPN，解析一次域名、发一个 HTTPS 请求）、`SocketProbe.kt`（不建 VPN，按指定的方式用一条连接: 发完就半关、不读、复位、连一个连不通的端口、下载一大段、发一批域名查询；连接的另一头是它自己开在回环地址上的服务器）、`VpnProbeService.kt`（建它自己的 VPN，用来做"另一个 VPN 连着"的场景）。
- 只用调试版，不发布，不进正式版。包名和正式 App 同前缀。
- 它的 `nodebug` 构建和调试版完全一样，只是关掉"可调试": 用来在模拟器上核对隐藏接口的限制对不可调试的 App 是不是同样放行（正式版就是不可调试的）。
- 运行: `scripts/probe-app`（装、跑、取回结果、卸载）和 `scripts/probe.sh`（只读的 ADB 命令）。取回的结果里有设备上的 App 列表，所以存在一个被 git 忽略的目录里，不提交。提交进仓库的只有脱敏过的样本（`fixtures/sanitized/`）。

## 数据库表（Room）

| 表 | 主要字段 | 说明 |
|---|---|---|
| `app` | `packageName`（主键）、`uid`、`label`、`versionCode`、`versionName`、`isSystem`、`hasLauncher`、`installer`、`signingSha256`、`targetSdk`、`firstInstall`、`lastUpdate`、`sharedUserId`、`persistent`、`firstSeen`、`removedAt` | 当前状态。卸载后保留记录并填 `removedAt`。`firstSeen` 是本 App 第一次看到它的时间。签名摘要排好序用逗号连成一个字段 |
| `permission_state` | `packageName`、`permission`、`granted`、`protection` | 当前状态 |
| `special_access` | `packageName`、`type` | 当前状态。有一行就是持有，没有行就是没有 |
| `op_last` | `packageName`、`op`、`mode`、`lastAccessFg`、`lastAccessBg`、`lastReject`、`lastDurationMs`、`running` | S3 的当前值 |
| `op_event` | `id`、`packageName`、`op`、`time`、`durationMs`、`background`、`source` | 时间线。`source` 现在只会是 `SNAPSHOT`（快照推断）。`HISTORY`（系统历史）这个值留着没用: 系统历史普通 App 读不到 |
| `net_daily` | `uid`、`day`、`network`、`rxFg`、`txFg`、`rxBg`、`txBg` | 按天存档 |
| `usage_daily` | `packageName`、`startTime`、`endTime`、`foregroundMs`、`fgServiceMs`、`lastUsed` | 按天存档，主键是（`packageName`、`startTime`），没有单独的 `day` 列。`startTime` 和 `endTime` 是系统划分的这一天的起止时间，规则 R19 用它判断"访问当天有没有用过 App" |
| `snapshot` | `id`、`time`、`trigger` | `trigger` 是 `open`、`manual` 或 `scheduled` |
| `permission_seen` | `packageName`、`permission`、`deniedSince` | 我们第一次看到该权限为"未授予"的时间。权限被授予时清掉。给规则 R19 用 |
| `change_event` | `id`、`snapshotId`、`time`、`packageName`、`type`、`detailJson` | 动态页的数据 |
| `finding` | `packageName`、`ruleId`、`severity`、`evidenceJson`、`firstSeen`、`lastSeen` | 当前命中的提示 |
| `trust` | `packageName`、`ruleId`、`createdAt` | 用户的信任标记 |
| `read_state` | `source`（主键）、`lastAttempt`、`lastOk`、`okSince`、`reason`、`detail` | 每个数据源最近一次读取的情况。界面用它显示"哪一步读不到、为什么"。`okSince` 是最近这一段"每次都读到了"的开头，有一次没读到就清空（规则 R20 的起点要用） |
| `capture_session` | `id`、`startedAt`、`endedAt`、`scope` | 抓包会话 |
| `capture_flow` | `id`、`sessionId`、`uid`、`packageName`、`proto`、`dstIp`、`dstPort`、`host`、`hostSource`、`bytesUp`、`bytesDown`、`firstSeen`、`lastSeen`、`count` | 同一会话里相同（App、目的、域名）的连接合并成一行 |

- 现在是第 2 版，共 15 张表。抓包的两张表（`capture_session`、`capture_flow`）是第 2 版加的；由抓包的服务往里写（见"抓包"的"记录"）。它们的主键、索引和读写接口见"抓包"一节的"已经实现的存储"。
- 文件: 数据库叫 `monitor.db`，在 App 的私有目录里。定义在 `data/…/data/db/`: `Entities.kt`（表）、`Daos.kt`（读写接口）、`MonitorDatabase.kt`（版本、迁移、打开）。
- 枚举存成名字（文本）。时间都是毫秒时间戳，"没有"用 NULL。
- 表之间没有外键: 历史表（时间线、流量、变化记录）里的记录在 App 卸载以后还留着，到保留期才清，所以不和 `app` 的行绑在一起。卸载时要删的当前状态由刷新流程自己删。

### 每张表: 谁写、谁读、留多久

三类表，清理的规矩不一样。

- 当前状态（每次刷新更新，只保留"现在"）:

| 表 | 主键 | 谁写 | 谁读 | 什么时候删 |
|---|---|---|---|---|
| `app` | `packageName` | 刷新流程（第 1 步的比对结果） | 应用页、详情页、总览、动态（查名称） | 卸载后留着；卸载时间早于保留期才删 |
| `permission_state` | （`packageName`、`permission`） | 刷新流程 | 详情页、应用列表的"有权限" | App 卸载时 |
| `special_access` | （`packageName`、`type`） | 刷新流程 | 详情页、规则 | App 卸载时 |
| `op_last` | （`packageName`、`op`） | 刷新流程（第 3 步） | 详情页、应用列表、总览的"敏感访问" | App 卸载时 |
| `permission_seen` | （`packageName`、`permission`） | 刷新流程 | 规则 R19、详情页 | 权限被授予时；App 卸载时 |
| `finding` | （`packageName`、`ruleId`） | 刷新流程（算完规则） | 总览、应用页、详情页 | 不再命中时 |
| `trust` | （`packageName`、`ruleId`） | 用户在详情页和信任列表里改 | 总览、应用页、详情页、通知的判断 | 用户取消时；App 卸载时 |
| `read_state` | `source` | 刷新流程；保留期清理借一行记"上次什么时候清的" | 各页面的"读不到"、规则的起点 | 不删 |

- 历史（只增加，到保留期才删）:

| 表 | 主键 | 索引 | 谁写 | 谁读 |
|---|---|---|---|---|
| `op_event` | `id`（自增） | （`packageName`、`op`、`time`、`background`）唯一；`time` | 刷新流程（`OpTimeline` 推断的点） | 详情页的时间线、规则 |
| `net_daily` | （`uid`、`day`、`network`） | `day` | 刷新流程 | 流量图、总览的排行、应用列表、规则 |
| `usage_daily` | （`packageName`、`startTime`） | `startTime` | 刷新流程 | 使用时长图、规则 |
| `snapshot` | `id`（自增） | `time` | 每次刷新一行 | "上次什么时候检查的"、诊断 |
| `change_event` | `id`（自增） | （`packageName`、`time`）；`time`；`snapshotId` | 刷新流程 | 动态页、总览的"最近变化"、规则、通知 |

- 索引的原则: 按包名查的走主键的前缀或（`packageName`、`time`）索引；按时间范围查和按时间清理的列都有索引。`op_event` 上（App、操作、时间、前后台）不能重复，同一个点只存一次。

### 读写接口

- 五个 DAO: `CaptureDao`（`capture_session`、`capture_flow`，只通过 `CaptureRepository` 用）和另外四个。`StateDao`（`app`、`permission_state`、`special_access`、`permission_seen`、`read_state`）、`OpsDao`（`op_last`、`op_event`）、`UsageDao`（`net_daily`、`usage_daily`）、`FeedDao`（`snapshot`、`change_event`、`finding`、`trust`）。
- 普通函数是阻塞的，只能在后台线程调（Room 不允许在主线程上读写，会直接报错）；给界面用的返回 `Flow`。
- `:app` 的正式代码不直接用 DAO，只通过 `MonitorRepository`。
- Room 库自带声明了一个服务（多进程同步用）。本 App 只有一个进程，用不到，在 `:app` 的清单里去掉了，合并后的清单里没有它。

### 保留期和清理

- 保留多久由用户在设置里选: 30、90（默认）或 365 天（`RetentionPeriod`）。
- `RetentionCleaner.cleanIfDue(period)`（`data/…/data/refresh/RetentionCleaner.kt`）:
  - 一天最多清一次。上次清理的时间借 `read_state` 里名叫 `retention` 的一行记着。
  - 在一个事务里删: 早于截止时间的 `op_event`、`net_daily`（整天都在保留期之外才删）、`usage_daily`、`change_event`、`snapshot`，以及卸载时间早于截止时间的 `app`。
  - 不清当前状态、提示和信任标记。
  - 已经结束的抓包按整次删: 一次抓包的结束时间早于截止时间，`capture_session` 的那一行和它在 `capture_flow` 里的全部连接记录一起删（先删连接记录，表之间没有外键）。只看会话的结束时间，不看每条连接记录的时间: 按记录删会让一次结束了的抓包只剩半截，汇总出来的字节数和连接数就不对了。
  - 还没结束的抓包（`endedAt` 是 NULL）按连接记录删: `capture_flow` 里属于它、`lastSeen` 早于截止时间的行删掉（`CaptureDao.deleteStaleFlowsOfUnfinishedSessions`）；正好等于截止时间的留着，和别的历史表一样。`capture_session` 的那一行不删。
    - 原因: 不限时的抓包可以一直不结束。只等它结束才清的话，它的记录永远清不到，库会一直变大。
    - 看的是 `lastSeen`（这一行最近一次出现），不是 `firstSeen`: 一行是同一个键的全部连接合起来的，最近还在出现的行整行留着，连同它更早攒下的字节数。所以删掉的只是“超过保留期没有再出现”的行，留着的行里的数不会被削掉一截。
    - 代价: 这样的一次抓包开得比保留期还久以后，合计不再是从开始算起的全部。结果页上写明（`CaptureViews.outlastsRetention`，见“已经实现的界面”）。它结束以后按上一条办: 之后不再按记录删，到期整次删。
    - 和正在写库的抓包: 清理在 `db.runInTransaction` 里，写入（`CaptureRepository.recordRows`）也在自己的事务里，Room 只有一个写连接，两个事务一个做完才轮到另一个，谁也读不到对方做了一半的样子；清理不拿别的锁，不会互相等死。写入每一批按键现查要合并的行，行被删了就重新插（见“已经实现的存储”）。读的一方（界面的 `Flow`）只看得到已经提交的内容。
    - 上一次没来得及收尾的会话（进程被结束，`endedAt` 还是 NULL）在收尾之前也按这一条清；收尾时结束时间补成它还留着的最后一条记录的时间，一条都不剩就补成开始时间，之后到期整次删。
  - 保留期改短以后不会马上删，等下一次到时间的清理。
- 什么时候跑: 定时快照任务里（`SnapshotRunner`）；App 进入前台时也做（`AppContainer.cleanHistoryIfDue()`）。后一处是因为用户可以关掉定时快照，那时只有这里清。保留多久每次清理时现读。
- 占用空间: 设置页显示数据库文件的大小。按 600 个 App、保留 90 天估算在几十 MB 以内。
- 测试: `RetentionTest`（`:core`）、`DaoTest`、`DatabaseSizeTest`、`SnapshotJobTest`（`:data`）。还没结束的抓包被删过行以后再写入、清理和写入同时来: `CaptureRepositoryTest`（`:data`）。

### 迁移

- 从第一版起就导出结构（`data/schemas/`，提交进仓库；`room { schemaDirectory(...) }`）。
- 现在是第 2 版。`MonitorDatabase.MIGRATIONS` 里有一步: 第 1 版到第 2 版，只新建抓包的两张表和它们的索引，已有的数据一行不动。
- 不允许"版本对不上就清空重建": 打开数据库时只加迁移，没有开破坏性的回退。升级 App 不能丢用户的历史。
- `MigrationTest`: 用导出的旧结构建库，再用现在的代码打开，确认每一步迁移都写了、迁移后的结构和现在的代码一致。改了表而没升版本、没写迁移时它会失败。具体核对:
  - 用第 1 版的结构建库，每张表都放上数据，跑迁移，逐表逐行比对前后一字不差；新表是空的、能写。
  - 升级上来的库和全新建的库，表、索引、建表语句逐字相同。
  - 在正式的位置放一个带数据的第 1 版库，用正式的打开方式打开，旧数据读得出来，新表能读写。
  - 全新安装直接建成当前版本。
  - 迁移一步只升一版，从第 1 版连到当前版本，中间不缺。

### 不在数据库里的东西

三个 DataStore 文件，各管各的，都很小:

| 文件 | 内容 | 定义 |
|---|---|---|
| `settings` | 用户的设置（`UserSettings`） | `data/…/data/settings/SettingsStore.kt` |
| `notices` | 哪几条提示已经通知过 | `data/…/data/notify/NoticeStore.kt` |
| `update` | 上次检查更新的时间 | `data/…/data/update/UpdateStore.kt` |

- 为什么不放进数据库: 它们和监控数据的生命周期不一样。"清除所有数据"清空数据库和 `notices`，不动设置。
- 文件坏了都是换成空的，不让 App 打不开。
- 都不进备份（`allowBackup` 关闭，并在数据提取规则里排除）。

## 性能和耗电

### 界面流畅

- 主线程不做 IO、不做批量的系统调用、不做解析。见"线程"。
- 界面永远先显示数据库里的缓存，再在后台刷新。打开 App 到看见内容，中间没有任何系统调用挡着。
- 列表:
  - 都是 `LazyColumn`，每一项有稳定的 `key` 和 `contentType`。
  - 一组连在一起的行、一张卡片，都拆成列表里的多项（见"总览页"），不在一项里再套一个列表。几百个 App 的列表、展开到几百条的卡片，也只画屏幕上看得到的那几行。
  - 图标按显示尺寸取，带内存缓存。
- 让 Compose 能跳过重组:
  - 传给页面的状态整个是一个标了 `@Immutable` 的 data class，里面的列表建好以后不再改。没有引入 `kotlinx.collections.immutable`: 靠这条约定就够了，不为它多一个依赖。
  - Compose 编译器只认得用它自己编译的模块（`:app`）里的类。`:core` 和 `:data` 里传给界面的类型登记在 `app/compose-stability.conf`。登记是一个承诺，编译器不替人检查，所以加一行之前要确认那个类真的没有可变的属性。
  - ViewModel 标了 `@Stable`，回调收在一个 `Actions` 对象里。
  - 检查: `scripts/compose-stability.sh` 让 Compose 编译器对发布版的代码生成稳定性报告，`scripts/compose_stability.py` 读报告。有不稳定的参数，或者有不能跳过的界面函数，就失败并列出来。
- 数据库只在有变化时才写（见"刷新流程"），所以一次什么都没变的刷新不会让任何页面重算。
- 没有循环动画。转场很短。
- 启动:
  - `MonitorApp.onCreate` 只做三件事: 建容器（里面每一样都是用到才建）、让定时任务的登记和设置一致、建通知类别。
  - 首页（总览）等数据库里已有的内容读出来才向系统报告"画完了"（`ReportDrawnWhen`）。
- Baseline Profile:
  - `app/src/main/baseline-prof.txt`，是"启动、看应用列表、进详情页"用到的类和方法的清单，提交进仓库。
  - 构建发布版时编进安装包，装上以后系统按它提前编译这些代码。所以第一次打开就快，不用等系统自己慢慢学。
  - 由 `:benchmark` 的 `BaselineProfileGenerator` 生成（`scripts/bench profile`），不手写。
- 怎么量: `:benchmark`（Macrobenchmark）。
  - `StartupBenchmark.coldStart`: 冷启动，到第一帧和到内容可用。
  - `ScrollBenchmark.appListFling`: 应用列表快速滑动的帧时间。
  - `ScrollBenchmark.detailOpenAndReturn`: 进出详情页的帧时间。
  - 量的是和发布版一模一样的 `benchmark` 构建（R8、资源压缩、Baseline Profile）。列表里是设备上真实的应用，不灌合成的数据。
  - `scripts/bench_report.py` 把结果读成一张表，对照预算。模拟器上只列数字，不判通过与否。
  - Macrobenchmark 运行时有几件作用于整台设备的事（清文件缓存、让系统重新编译被测的包等），所以 `scripts/bench` 在真机上默认是关着的，平时只在模拟器上跑。

### 耗电

- 原则: 不让手机为本 App 多醒一次。
- 后台只有一个任务: 每 6 小时一次的 `JobScheduler` 周期任务，条件是设备空闲并且电量不低。见"自动检查"。
- 禁止的东西，都由 T-NOROLL 和 T-MANIFEST 自动拦:
  - 常驻的前台服务（唯一的例外是抓包会话，由用户手动开启，到时间自动停止）。
  - wakelock（清单里出现 `WAKE_LOCK` 直接不通过）。
  - `AlarmManager`、`WorkManager`、`Timer`、定时的线程池、`Handler` 的延时循环。
  - 任何轮询: `while (true)` 这类循环、循环里带 `delay` 或 `sleep`。
- 通知不另起后台工作，是定时快照跑完时顺带发的。
- 更新不在后台检查，只在 App 进入前台时（最多每 24 小时一次）和用户点按钮时。
- 界面上所有"看一下现在怎样"的事都是事件触发的: 进入前台、窗口拿回焦点、页面出现、用户点击。
- App 退到后台以后，页面停止订阅数据库（`collectAsStateWithLifecycle`），进程可以进入缓存状态。
- 定时快照本身要快: 增量读（流量和使用情况只读上次之后的几天）、名称和安装来源沿用上次的、没变化不写库。
- 怎么核对: `scripts/smoke`（判定在 `scripts/smoke.py`）在模拟器或手机上装调试版，强制跑一次定时任务，让 App 退到后台等几分钟，再读系统的状态: 没有在跑的服务、没有闹钟、没有 wakelock、系统里只登记了那一个周期任务、进程在缓存状态。

## 测试和检查

### 分几层

| 层 | 在哪跑 | 用什么 | 测什么 |
|---|---|---|---|
| `:core` 单元测试 | 电脑（JVM） | JUnit Jupiter | 规则、比对、整理、几何计算、解析的例子 |
| `:core` property test | 电脑（JVM） | Kotest property | 对任意输入都成立的性质 |
| `:data` 单元测试 | 电脑（Robolectric） | JUnit 4 + Robolectric + Room 的内存数据库 | 网关、DAO、刷新流程、迁移、导出、定时任务 |
| `:app` 单元测试 | 电脑（Robolectric） | JUnit 4 + Robolectric + Compose 的测试规则 | ViewModel、文字、页面的交互 |
| 截图测试 | 电脑（Robolectric） | Roborazzi | 每个页面的样子 |
| 仪器测试 | 模拟器或手机 | AndroidX Test | 装上以后系统看到的包名和权限 |
| 冒烟测试 | 模拟器或手机 | `scripts/smoke` | 真实的数据流、定时任务、耗电静态项 |
| 性能基准 | 模拟器（真机默认关着） | Macrobenchmark | 启动、滑动 |
| 静态检查 | 电脑 | `scripts/static_checks.py` 等 | 边界规则 |

- 原则: 纯逻辑先写测试再写实现；能在电脑上测的不留到设备上。

### 单元测试和 property test

- `:core` 的测试在 `core/src/test/`，和被测的包一一对应。
- property test 的公共入口是 `PropTest`（`core/src/test/kotlin/io/github/handsomevictor/accessmonitor/core/testing/PropTest.kt`）: 每条性质跑多少次由系统属性 `prop.iterations` 决定（日常 100 次，全量 10000 次）。失败时 Kotest 把随机种子打印在错误信息里，用它可以重现。生成器在 `Generators.kt`。
- 守着的性质举例:
  - `SnapshotDiff`: 比对出的变化套回旧状态，得到新状态（无损）；和自己比没有变化。
  - `RuleEngine`: 同样的输入同样的输出；输入的顺序不影响结果；多一次访问提示不会变少；信任标记不改变计算结果；任意输入都不抛异常；流量是极大值时求和不溢出；读不到的数据不下结论。
  - 图表、时间分桶、JSON 的往返。
  - 数据包的编解码、校验和、地址改写、会话表、DNS、取域名（见"抓包"）。
- `:core` 的行覆盖率不低于 90%: Kover，`core/build.gradle.kts` 里 `minBound(90)`，全量测试时核对。
- `:data` 的测试用假网关（`FakeGateways.kt`，放在正式代码里，`:app` 的测试和预览也能用；发布版里没人引用，R8 会去掉）和 Room 的内存数据库。
- 时钟、时区、分发器都是注入的，测试里不等真实的时间。

### 界面测试和截图

- 页面的 `Screen` 是无状态的，测试里直接给它一个 `UiState`。每个页面有一份样本数据（`*Samples.kt`）。
- 交互的测试（`*ScreenTest`）: 点了以后回调有没有被调、读不到时写没写明、读屏的语义对不对。
- 截图测试（`*ScreenshotTest`，Roborazzi，在电脑上用 Robolectric 画）:
  - 基准图在 `app/src/test/screenshots/`，提交进仓库。界面有意改动后重新生成，看过再提交。
  - 统一用 `Screenshots.kt` 里的 `captureScreen` 拍（它先让整个页面重画一次再比对）。
  - 截图里关掉动态取色，不提供图标加载器（画占位块），结果才稳定。
  - `ScreenshotCoverageTest`: 只看基准图的文件名，核对每个页面都有浅色和深色、中文和英文、100% 和 200% 字体。新页面没补齐时它会失败。
- `StringResourcesTest`: 两份文案一一对应、占位符一样、复数形式齐全、用词和标点合规矩。
- `TestTagsTest`: 界面元素的固定名字在 `:app` 的 `ui/TestTags.kt` 和 `:benchmark` 的 `Journeys.kt` 里各写了一遍（基准是另一个 App，不能共用代码），这里核对两边一样。

### 代码检查

- Kotlin 的编译警告一律当成错误（根 `build.gradle.kts`，对每个模块生效）。
- Android Lint: error 和 warning 都让构建失败（各模块的 `lint { }`）。只关掉了"有更新的版本"那三项提示: 升级是有意安排的事，不让它随时打断构建。
- 这两样合起来叫 T-LINT。

### `scripts/static_checks.py` 的七项

只用 Python 标准库，按文本和正则查，不依赖构建。`fast` 跑只看源码的四项，`all` 跑全部，`selftest` 用内置的正反例自测。

| 检查 | 查什么 |
|---|---|
| T-PURE | `core/` 的源码里没有 `android.`、`androidx.`、`dalvik.` 的 import 和全名引用；`core/build.gradle.kts` 里没有 Android 插件和 AndroidX 依赖 |
| T-NOROLL | 全部源码里没有 `AlarmManager`、wakelock、`WorkManager`、`Timer`、定时线程池、`Handler` 的延时投递、`ticker`、`CountDownTimer`；没有 `while (true)`、按 `isActive` 转的循环、循环体里带 `delay` 或 `sleep` 的循环。只有 `capture/` 下带 `// NOROLL-OK: 原因` 的放行 |
| T-READONLY | 全部源码里没有卸载、停用、授权、撤销、清数据、AppOps 的 `setMode`、`Settings` 的写入、杀进程、挂起 App 这些调用；没有会改状态的 shell 命令；没有 `Runtime.getRuntime` 和 `ProcessBuilder` |
| T-HOSTS | 发布的源码和资源里每个写死的地址都是 https、主机在白名单里、不带端口和账号、不是拼出来的；没有直接连主机的 `Socket`；私有地址的字面量只能出现在 `capture/`；代码里的白名单和本文档"联网的主机"一节一样；`HostAllowlistTest` 存在 |
| T-DEPS | 依赖里没有 Google Play 服务、Firebase、广告、崩溃上报、统计、`androidx.work`。给了依赖清单时，发布版带的每个库都能在关于页的开源库清单里找到出处 |
| T-MANIFEST | 发布版安装包的清单里: 权限都在本文档的权限表里（`FOREGROUND_SERVICE_` 开头的类型权限跟着 `FOREGROUND_SERVICE` 那一行走）；没有 `WAKE_LOCK`；只有 `CaptureVpnService` 可以是前台服务；正式版有 `INTERNET` 和 `REQUEST_INSTALL_PACKAGES` |
| T-SIZE | 发布版安装包不超过 60 MB（超过 15 MB 给一句提醒） |

- T-HOSTS 和 T-MANIFEST 会读这份文档: "联网的主机"一节标题后的第一行，和权限表里每一行的权限名。改这两处时格式不能变。

### 脚本

都在 `scripts/` 下。从仓库根目录运行。

- 入口:
  - `gw`: Gradle 的唯一入口。先把缓存和配置目录指到仓库内，再调 `./gradlew`。
  - `adb`: adb 的唯一入口。用仓库内的 adb 和单独的端口，不影响电脑上别的 adb 服务。
  - `env.sh`: 被别的脚本引入，不直接运行。把所有工具的缓存、配置都指到仓库文件夹里面；关掉 adb 对别的模拟器的自动扫描。
- 测试:
  - `test.sh`: 测试的唯一入口，四个档位。
    - `quick`: 约 2 分钟。静态检查的四项、几个脚本的自测（包括抓包端到端判定的自测）、版本号和 workflow 的核对、`:core` 的全部测试、最近改动过的模块的单元测试。`quick all` 跑每个模块的。
    - `extensive`: 全部电脑上的测试。property test 每条 10000 次、覆盖率、截图比对、Lint、稳定性检查、发布版构建（R8）、静态检查全部七项、隐私检查。
    - `emulator`: 在仓库内的模拟器上跑仪器测试、签名轮换检查、冒烟测试、抓包的端到端检查。
    - `device`: 在连着 USB 的手机上跑仪器测试和冒烟测试。
  - `test_failures.py`: 某一步失败后把失败的测试列出来（哪个模块、哪条、原因、property test 的随机种子）。
  - `static_checks.py`: 见上。
  - `compose-stability.sh`、`compose_stability.py`: 界面参数的稳定性检查。
  - `check-no-private-data.sh`: 个人数据和密钥不能进仓库（路径、私钥和 token 的样式、邮箱、设备序列号、家目录路径；脱敏样本里的 MAC、IMEI、IP 和近期的时间）。可以查暂存区、全部文件或完整的历史。
  - `githooks/pre-commit`: 提交前自动跑上面这一项，不通过就提交不了。
- 设备:
  - `emu`: 管理仓库内的模拟器（建、开、核对、关、重置）。只操作确认是自己的那一台。
  - `instrument`: 在一台指定并核对过的设备上跑仪器测试。不用构建工具自带的设备任务: 它自己找设备，可能装到别的模拟器上；连不上时一个测试都没跑却报通过。
  - `smoke`、`smoke.py`: 冒烟测试和耗电静态项。
  - `bench`、`bench_report.py`: 性能基准和 Baseline Profile。
  - `signer-rotation-check`: 在模拟器上造一个换过签名密钥的 App，核对系统给的签名集合里带着轮换历史（规则 R04 靠它不误报）。用的是当场生成、用完就删的一次性测试密钥。
  - `capture-check`、`capture_check.py`: 抓包的端到端检查（CC-01 到 CC-17），只在模拟器上跑。见"抓包"的"测试"。
  - `probe-app`、`probe.sh`: 探针。
- 发布:
  - `release_meta.py`: 版本号和更新日志的核对（版本号的格式、`CHANGELOG.md` 里有这一版、tag 和版本号对得上），以及取出这一版的发布说明。
  - `workflow_check.py`: 核对两个 workflow 符合规则（T-WORKFLOWS）。
  - `release-apk`: 给发布版安装包签名、校验、算 SHA-256。只在 CI 里用。

## 构建和发布

### Gradle 的结构

- Gradle Kotlin DSL。六个模块在 `settings.gradle.kts` 里登记。
- 版本目录: `gradle/libs.versions.toml`。所有依赖和插件的版本都在这一个文件里，模块的构建脚本只写 `libs.xxx`。都用稳定版。
- 下载源: 只有 Google 和 Maven Central（插件另加 Gradle 插件门户）。`RepositoriesMode.FAIL_ON_PROJECT_REPOS`: 模块自己加下载源会让构建失败。
- 根 `build.gradle.kts`: 只声明插件（不应用），并给每个模块统一配置: 编译警告当错误、测试的日志、property test 的次数、测试进程的"家目录"指到仓库内。
- `gradle.properties`: 并行、构建缓存、配置缓存都开着；不让 Gradle 自己找或下载 JDK；Kotlin 编译在 Gradle 进程里做。
- 各模块用的插件:
  - `:core`: `kotlin("jvm")` 和 Kover。字节码目标是 17。
  - `:data`: Android 库、KSP（Room 的代码生成）、Room 的 Gradle 插件（导出结构）。
  - `:capture`: Android 库。
  - `:app`: Android 应用、Compose 编译器插件、Roborazzi。
  - `:benchmark`: `com.android.test`，目标是 `:app`。只启用 `benchmark` 和 `profile` 两种构建。
  - `:probe`: Android 应用、Compose 编译器插件。
- `compileSdk` 37（小版本 2）、`targetSdk` 37、`minSdk` 34。界面资源只打包英文和简体中文。
- 版本号只写在一处: `app/build.gradle.kts` 的 `appVersionName`。`versionCode` 由它算出来（主 × 10000 + 次 × 100 + 修订），和 `:core` 的 `AppVersion` 是同一个算法。发布的 tag 是 `v` 加上它，`CHANGELOG.md` 里要有它的一段。

### 用到的库

- 发布的 App 里带的: AndroidX Core、Activity Compose、Lifecycle、Compose（BOM 管版本）和 Material 3、Navigation 3、Room、DataStore、Coil 3（不带联网模块）、Kotlin 协程。
- 只在测试里用的: JUnit Jupiter、Kotest property、JUnit 4、Robolectric、Roborazzi、AndroidX Test、Kover、Macrobenchmark、UI Automator。
- 故意没有的:
  - 依赖注入框架（手写 `AppContainer`）。
  - 网络库（系统自带的 HTTPS 连接够用）。
  - JSON 库（手写的读写器）。
  - 图表库、图标库（自己画）。
  - `WorkManager`（会带进多余的权限）。
  - 任何统计、崩溃上报、广告、Google Play 服务。
- 原则: 依赖越少越好。每多一个依赖，就多一份要信任的代码、多一些安装包体积。

### 两个 workflow

都在 `.github/workflows/`。`scripts/workflow_check.py` 核对它们符合下面的规则。

- 共同的规则:
  - 推送到分支不触发；没有定时触发。
  - 每个文件只有一个 job，跑在 `ubuntu-latest` 上。
  - 新的运行取消旧的（`concurrency`）。
  - 每个 action 都用完整的提交哈希固定版本。
  - 检出代码时不保留凭证（`persist-credentials: false`）。
  - 权限只在文件最外层写一次，给到刚好够用。
- `ci.yml`:
  - 触发: 别人提 pull request 时，或者手动触发。
  - 权限: 只读代码。不用任何加密配置。
  - 做什么: `scripts/test.sh quick all`，再跑 Android Lint。
- `release.yml`:
  - 触发: 推送 `v*` 的 tag 时，或者手动触发（手动选的是分支时只演练，不创建 Release）。
  - 步骤: 核对 tag 和构建脚本里的版本号一样 → `scripts/test.sh extensive`（全量测试，顺带构建出未签名的发布版并检查它的清单、大小和依赖）→ `scripts/release-apk package`（签名、校验、算 SHA-256）→ 创建 GitHub Release，附上 `access-monitor-<版本>.apk` 和同名的 `.sha256`，说明取自 `CHANGELOG.md`。
  - 全量测试不过就不出 Release。

### 签名

- 正式版**只在 `release.yml` 里签名**。仓库里没有任何密钥文件，构建脚本里不配置发布签名。
- 本地构建出来的发布版是没签名的，只用来检查清单、大小和 R8，装不上。
- 签名不经过 Gradle（`scripts/release-apk` 直接调 SDK 的签名工具）。原因: 签名材料不会进 Gradle 的守护进程、配置缓存和构建缓存。
- 签名材料只在签名的那一步、只经环境变量交给脚本；脚本不打印它们，不写进文件，用完就删掉临时文件。
- 签完以后脚本自己再校验一遍: 签名有效、是正式版的包名、版本号和构建脚本里的一样、不可调试、不是调试密钥签的。
- 调试版和基准用的构建用构建工具自动生成的临时调试密钥签名，那把密钥不提交，也不需要保护。
- 用户这边怎么信任一次更新: 见"应用内更新"的校验（校验文件、包名、版本、和现在装着的同一个签名者）。

## 构建配置

- `debug`: `applicationIdSuffix = ".debug"`，用构建工具在 `.android-home/` 自动生成的临时调试密钥签名（不提交，构建脚本里不写任何口令），可以和正式版同时安装。没有安装更新的权限，也没有应用内更新这个功能（按包名关掉）。
- `release`: 开启 R8 和资源压缩，带 Baseline Profile。只在 CI 里签名。本地构建的发布版不签名，只用来检查清单、大小和 R8。安装更新的权限只写在 `app/src/release/AndroidManifest.xml` 里。
- `benchmark`、`profile`: 只给性能基准用，不发布。`benchmark` 和 `release` 一样（量性能）；`profile` 不混淆（生成 Baseline Profile，记下来的是源码里的名字）。用临时调试密钥签名，包名带 `.benchmark` / `.profile`，清单里多一行允许 shell 采集性能数据（`app/src/benchmark/AndroidManifest.xml`）。
- R8 的保留规则在 `app/proguard-rules.pro`，目前不需要额外规则。
- Baseline Profile: `app/src/main/baseline-prof.txt`，是"启动、看应用列表、进详情页"用到的类和方法的清单，提交进仓库。构建发布版时编进安装包，装上以后系统按它提前编译。由 `:benchmark` 的 `BaselineProfileGenerator` 生成（`scripts/bench profile`），不手写。
- `:benchmark`: 一个单独的测试 App，从外面启动和操作被测的 App。靠 `ui/TestTags.kt` 里的固定名字找界面元素（名字在两边各写了一遍，`TestTagsTest` 核对它们一样）。只用 `scripts/bench` 运行。
- Compose 编译器的稳定性配置: `app/compose-stability.conf`。稳定性报告平时不生成，`scripts/compose-stability.sh` 带上 `-Pcompose.reports=true` 才生成。
- 截图测试的基准图目录登记成了测试任务的输入: 只增删了基准图而代码没变时，测试也会重跑。
- Android SDK 在仓库内的 `.android-sdk/`，由 `local.properties` 指定。
- `kotlin.compiler.execution.strategy=in-process`（减少仓库外的写入）。
- 所有 Gradle 调用走 `scripts/gw`。

## 权限清单（`AndroidManifest.xml`）

| 权限 | 用途 |
|---|---|
| `QUERY_ALL_PACKAGES` | 读全部已装 App |
| `PACKAGE_USAGE_STATS` | 流量和使用情况（用户在设置里开） |
| `GET_APP_OPS_STATS` | 访问记录（ADB 授予） |
| `INTERNET` | 两个用处: 检查和下载更新（只有正式版会做）；抓包时替别的 App 把它们的连接转发出去（本机代理要开套接字）。所有构建都有 |
| `ACCESS_NETWORK_STATE` | 抓包开始前读底下那张网的 DNS 服务器地址、看有没有别的 VPN 连着；抓包期间跟着底下那张网的变化（换网以后域名查询改发给新的网的服务器）。普通权限，不弹框 |
| `REQUEST_INSTALL_PACKAGES` | 安装更新，系统每次都弹确认框。只有正式版有 |
| `POST_NOTIFICATIONS` | 变化通知和抓包通知。只在用户在引导里点了"允许通知"以后才向系统申请（设置页的入口也是去引导的那一步）；后台从不申请 |
| `RECEIVE_BOOT_COMPLETED` | 让定时快照任务在重启后继续有效 |
| `FOREGROUND_SERVICE` 和对应的类型权限 | 只给抓包会话用。类型权限是 `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`: 系统把用户允许过建 VPN 的应用算在这一类 |

- 不允许出现: `WAKE_LOCK`、定位、相机、麦克风、通讯录、存储等任何敏感权限。
- 合并后的清单要有测试检查（见 `docs/TESTING.md` 的 T-MANIFEST）。
- 不声明 `GET_HISTORICAL_APP_OPS_STATS`: 在真实手机上试过，它授予不了。
- 不用 Shizuku，清单里没有它的声明: 不靠它也读得到需要的数据。
- 权限写在哪:
  - 数据层用到的四项（`QUERY_ALL_PACKAGES`、`PACKAGE_USAGE_STATS`、`GET_APP_OPS_STATS`、`RECEIVE_BOOT_COMPLETED`）在 `data/src/main/AndroidManifest.xml`，构建时合并进来。
  - `POST_NOTIFICATIONS` 在 `app/src/main/AndroidManifest.xml`。
  - `REQUEST_INSTALL_PACKAGES` 只在 `app/src/release/AndroidManifest.xml`。调试版和基准用的构建不合并这个文件。
  - 抓包用到的四项（`INTERNET`、`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SYSTEM_EXEMPTED`）和 VPN 服务的声明在 `capture/src/main/AndroidManifest.xml`，构建时合并进来，所有构建都有。抓包在调试版和正式版里都要能转发，所以 `INTERNET` 不能只给正式版。
  - `BIND_VPN_SERVICE` 不是本 App 申请的权限: 它写在服务的声明上，意思是只有系统能绑定这个服务。
- 这张表是权限的唯一出处。新增权限要先加进这张表，T-MANIFEST 才会放行；`InstalledAppSmokeTest` 在设备上核对系统看到的权限正好是已经用到的那几项，不多不少。
- 清单里别的要点: `allowBackup="false"` 加数据提取规则（不参与云备份和换机迁移）；本 App 自己声明的组件只有三个: `MainActivity`（桌面入口）、`SnapshotJobService`（不导出，要 `BIND_JOB_SERVICE` 才能绑定，也就是只有系统的任务调度能叫它）、`CaptureVpnService`（不导出，要 `BIND_VPN_SERVICE` 才能绑定，前台服务类型 `systemExempted`，关掉了"始终开启的 VPN"）。

## 联网的主机

- App 只允许连接这些主机：`api.github.com`、`github.com`、`objects.githubusercontent.com`、`release-assets.githubusercontent.com`。只用于检查和下载更新。
- 代码里的白名单在 `:core` 的 `HostAllowlist`。这一节和它必须一致（检查 T-HOSTS）。
- 请求不带任何凭证: 没有 `Authorization` 头。请求头只有 `Accept`、`User-Agent`，发给 `api.github.com` 的再加一个接口版本。
- 没有任何统计、崩溃上报、广告、Google Play 服务、Firebase。
- App 在没有网络权限时必须能完整工作，只是查不了更新、开始不了抓包（会说明原因）。
- 白名单怎么用:
  - `HostAllowlist.isAllowed` 只认 https、默认端口、不带账号的地址，主机必须正好是名单里的一个。
  - 查三次: `UpdateClient` 发请求之前、`Redirects` 处理每一跳跳转时、`UrlConnectionTransport` 真的连出去之前。
  - 被带到名单之外时中止，界面显示对应的原因（`UpdateFailure.HOST_NOT_ALLOWED`）。
- 上面的主机名单管的是本 App 自己发起的连接。抓包时本机代理替别的 App 连出去的地址不在这张名单里: 那些是别的 App 自己要连的地方，本 App 只是照原样转发，不解密，也不保存内容（只在每条连接刚开始时读出它写明的域名）。
- 这两种联网在界面上也写着: 设置页的"联网"一组（见"设置、信任列表、关于"）、关于页的隐私声明、更新页和首次引导的第一页。几处说的是同一件事。
- 只有正式版会自己发起连接。调试版和基准用的版本也有联网权限（抓包的转发要用），但应用内更新按包名关着，没有别的代码会发起连接（`DebugManifestTest` 守着）。
- 关于页的"源码"、更新页的"发布页"是交给浏览器打开的，联网的是浏览器，不是本 App。

## 参考代码

- 本项目的代码全部从头自己写。
- TelemetryCleaner（MIT，https://github.com/Eynnzerr/TelemetryCleaner）是最初的灵感来源，但**不使用它的代码和组件清单**。
- 如果将来用了别人的代码，要在 `NOTICE` 里注明来源和许可。
