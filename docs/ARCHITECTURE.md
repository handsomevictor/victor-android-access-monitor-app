# 架构

## 模块

| 模块 | 类型 | 内容 | 依赖 |
|---|---|---|---|
| `:core` | 纯 Kotlin（JVM），不依赖 Android | 数据模型、规则引擎、快照比对、文本解析、网络包编解码、版本比较、更新校验 | 无 |
| `:data` | Android 库 | 系统接口的封装（网关）、Room 数据库、仓库、刷新流程、定时快照任务、通知的计划、数据的导出和清除 | `:core` |
| `:capture` | Android 库 | `VpnService`、转发器、会话记录 | `:core`、`:data` |
| `:app` | Android 应用 | 界面、导航、`AppContainer`、更新界面 | 以上全部 |
| `:benchmark` | Macrobenchmark | 启动和滑动基准、生成 Baseline Profile | `:app` |
| `:probe` | Android 应用（仅调试用，不发布） | 探针 App: 开发时用来摸清系统接口的行为 | 无 |

- 规则: 能放进 `:core` 的逻辑都放进 `:core`。这样大部分测试在电脑上跑，不需要手机。
- `:core` 里不允许出现 `android.*` 的 import。用构建配置强制（纯 `kotlin("jvm")` 模块）。

## `:core` 的包

- `model`: `AppRecord`、`AppState`、`PermissionState`、`SpecialAccessType`、`OpAccess`、`OpEvent`、`NetUsage`、`UsageDay`、`Snapshot`、`ChangeEvent`、`Finding`、`Evidence`、`Reading`（一次读取的结果: 读到了，或者读不到并带原因）。全部是不可变的 data class。抓包用的 `Flow` 以后和抓包一起加。
- `rules`: `docs/SPEC.md` 规则表里的全部规则（目前 R01 到 R21）。输入是一个 App 的全部事实（`AppFacts`），输出是 `List<Finding>`。纯函数。读不到的数据在输入里用 null 表示，规则遇到 null 不下结论。信任标记在规则之外处理（`Findings.toAlert`）。
- `diff`: `SnapshotDiff.diff(old, new): List<ChangeEvent>`，比较"状态"（基本信息、权限、特殊权限），结果无损。`OpTimeline`: 比较前后两次的访问记录，推断时间线上的点（方案 H2）和"首次后台访问"。都是纯函数。
- `catalog`: 已知组件清单、系统核心组件名单、应用商店名单、操作名到类别的映射、操作和权限的对应表（给规则 R19 用）、权限名到类别的映射（`PermissionCatalog`，界面按类别筛选和分组用）。
- `detail`: 详情页"权限"分区的内容（`PermissionSections`）: 把一个 App 的权限和访问记录按类别分组。每项权限正好出现一次；访问记录挂在对应的权限上，没有对应权限的（没申请那个权限，或者像剪贴板那样本来就不需要权限）单独列。
- `feed`: 动态页的内容（`FeedEntries`）。把数据库里的变化记录整理成一行一行: 同一次检查里同一个 App 同一种权限变化合成一行；应用信息的变化拆成"改了名称、桌面图标、安装来源"；签名的变化分成"整个换了（和规则 R04 用同一个判断）、有增减、第一次读到、没读到"；没有可说的记录（只有签名不同的那条基本信息变化，签名另有一条）不出现。还负责从记录里找出已经卸载的 App 的名称，以及一个时间算哪一天。纯函数。`FeedLevels` 回答"这条变化同时对应着哪条提示、是什么级别"，动态页据此在那一行带上级别标记: 只认"有了这个变化就一定命中"的几条规则（签名整个换了，和六种特殊权限新开启），级别直接取规则自己的；系统核心组件和规则那边一样降成"信息"。
- `time`: `DayDistance`，一个日子离今天有多远（今天、昨天、这一周里、今年、往年）。界面上的时间按它决定写"今天 09:00"、星期几还是日期。纯函数。
- `list`: 应用列表的一行（`AppListItem`）和筛选、排序（`AppList`）。纯函数: 分不出先后时按名称再按包名，所以结果和输入的顺序无关。
- `overview`: 总览页四张卡片的内容（`Overview`）。提示按严重程度排，去掉已信任的和已卸载的 App 的，再分成两组（`groups`）: "高"和"中"是需要关注的，"低"和"信息"另成一组；每类数据最近 24 小时有几个 App 访问过（和 `AppList` 的"24 小时内访问过"用同一个判断，所以点进应用页看到的个数一样）；后台流量前 5 名，按 UID 合计，几个 App 共用一个 UID 时合成一行；最近 5 条变化。流量按 UTC 的天存，所以"24 小时"取昨天加今天（`trafficSince`）。纯函数。
- `chart`: 图表要画的内容和几何计算，全部是纯函数。`Timeline`（访问记录按数据类别分行，同一时刻的几个操作合成一个标记；按位置找最近的标记）、`BarCharts`（流量和使用时长按天分成一根根柱，没有记录的天和"是 0"的天分开；柱的位置和高度；合计）、`ChartZoom`（缩放和拖动以后看的是哪一段时间，不会超出整个范围）、`ValueAxes`（竖轴取哪几个整数）、`AxisLabels` 和 `TimeTicks`（横轴的字怎么放才不重叠、间隔一样）、`Share`（占比）。界面只负责把算好的结果画出来。
- `notify`: 一次定时快照之后该不该发通知、发什么（`SnapshotNotice.decide`）。纯函数。只认 `NoticeKind` 里的六种情况；已经信任的、被降级的（系统核心组件）、关掉的类型、已经通知过的都不算。输出是"要说的几件事"（最要紧的在前）和这次通知了哪几条提示的记号。
- `json`: 手写的 JSON 读写（没有引入 JSON 库）。`Json.encode` 给出字符串；`Json.write` 直接写进一个输出流，导出数据时一行一行写，不先拼成一整块。
- `parse`: `appops` 和 `dumpsys` 文本的解析器（用不到就不实现）。
- `net`: IPv4 / IPv6 / TCP / UDP 头的解析和改写、校验和、DNS 报文解析、TLS ClientHello 的 SNI 提取、HTTP Host 提取、NAT 会话表。
- `update`: 应用内更新里所有不需要 Android 的部分（流程见 `docs/RELEASE.md`）。
  - `AppVersion`（版本号解析和比较）、`Checksum`（SHA-256）、`HostAllowlist`（主机白名单，App 里唯一定义"可以连哪里"的地方）。
  - `ReleaseParser`: 解析 GitHub 的发布信息。输入来自网络: 任何输入都不抛异常；下载地址不在 `api.github.com` 上的整个发布都不认；文件名、大小、说明长度都有上限；不取 JSON 里的网页地址。
  - `Redirects`: 每一跳跳转都重新查白名单。`HttpStatus`: 状态码归类成 `UpdateFailure`（界面按它显示原因）。
  - `UpdateClient`: 和 GitHub 说话。最底下的 `HttpTransport`（发一个 GET、不跟跳转）是接口: 真的实现在 `:data`，测试用假的（`FakeHttp`）。
  - `UpdateVerifier`（包名、版本、签名证书）和 `UpdateDownloader`（下载到缓存目录、校验、没过就删）。读安装包内容的那一步是传进来的函数，真的实现在 `:data`。
- `json`: 一个很小的 JSON 读写器（`Json`），以及变化记录和提示依据的编解码（`ChangeEventCodec`、`EvidenceCodec`）。数据库里的 `detailJson` 和 `evidenceJson` 用它。没有引入 JSON 库: 要存的结构很少，自己写的读写器够用，少一个依赖。
- `time`: 时间分桶、保留期计算。所有函数接收时间参数，不直接读系统时间。
- `format`: 流量数字的格式化（1000 进位，和系统设置一致）。

## `:data` 的结构

- `update/`（应用内更新里碰系统的三样，流程见 `docs/RELEASE.md`）:
  - `UrlConnectionTransport`: **App 里唯一真的联网的地方**。用系统自带的 HTTPS 连接发一个 GET（没有引入网络库）。发出去之前再查一遍白名单；不自动跟跳转；连接 15 秒、读 30 秒超时；不写日志。
  - `ApkInspector`: 读出现在装着的本 App 和下载下来的安装包的包名、版本、签名证书（只看现在签名的那张，不带轮换历史）。
  - `SystemUpdateInstaller`: 用 `PackageInstaller` 会话安装。会话写明包名，只能装本 App 自己。结果通过一条只发给本 App 的广播回来；接收器只在安装期间注册，不写在清单里。取消时放弃会话。

- 网关接口（在 `gateway/Gateways.kt`；每个都有假实现，在 `gateway/FakeGateways.kt`，供测试用）:
  - 共同的约定: 只读；是普通的阻塞函数，只能在后台线程调；读不到时返回 `Reading.Unavailable` 并带原因，不抛异常，也不用空的结果代替；只返回当前用户空间的数据；系统表示"没有记录"的 -1 和 0 在网关里换成 null。
  - 假实现放在正式代码里，`:app` 的测试和预览也能用。发布版里没人引用，R8 会去掉。
  - `PackageGateway`（S1）。调用方把上次读到的记录传进来；版本号和更新时间都没变的 App，名称和安装来源沿用上次的（这两项要逐个 App 问系统，慢）。
  - `SpecialAccessGateway`（S2）。每种特殊权限各读各的，一种读不到不影响其他的。调用方把刚读到的 App 列表传进来: 悬浮窗这几种只问申请了对应权限的 App。
  - `AppOpsGateway`（S3）。做法: 用反射调 `AppOpsManager.getPackagesForOps`。只保留当前用户空间的记录，把系统的 -1 换成"无"。时间线（S4）由刷新流程调 `:core` 的 `OpTimeline` 推断。
  - `NetStatsGateway`（S5）。一次查询返回这段时间里每个（UID、网络类型）的合计。要按天的数字就一天问一次。
  - `UsageGateway`（S6）
  - `GrantGateway`: 检查各项授权当前是否有效。
    - 界面不直接用它，用 `:app` 的 `GrantMonitor`（见下面"`:app` 的结构"）。
  - `ComponentGateway`（S1 的补充）: 一个 App 声明的服务和开机自启接收器。只在详情页展开"技术信息"时按单个 App 读，不存库。仓库的 `components(包名)` 在后台线程上调它。
- 真实网关（`gateway/System*Gateway.kt`）:
  - 只做两件事: 调系统接口取出原始数字；交给 `gateway/Normalize.kt` 整理。
  - `Normalize` 是纯函数（过滤用户空间、-1 和 0 换成"无"、按 UID 合计流量、判断 AppOps 模式算不算"开着"、认出系统的"选择应用"窗口）。不碰系统接口，在电脑上直接测。
  - 系统接口抛的异常在 `readSafely` 里变成 `Reading.Unavailable`: `SecurityException` 是"没授权"，设备没有这个服务是"不支持"，其他是"读取失败"。原因里只带异常的类名，不带报错文字（里面可能有包名）。
  - 流量和使用情况先检查"使用情况访问"有没有打开，没打开就不问系统。原因: 没打开时使用情况接口不报错，只返回空列表，会被当成"所有 App 都没被打开过"。
  - 流量的系统调用拆成一个内部接口（`NetStatsSource`）: Robolectric 模拟不了它，网关的判断逻辑用假的来源测，真实的那一小段由模拟器冒烟测试核对。
  - 访问记录同样拆成 `AppOpsSource`。真实的来源是 `ReflectiveAppOpsSource`: 用反射调系统接口、用反射读返回的对象。测试里喂给它方法名相同的替身对象。
- `MonitorRepository`（`repo/MonitorRepository.kt`）: 界面唯一的数据入口。对外只暴露 `Flow`，数据来自 Room。
  - 读: App 列表（只含还装着的）、单个 App 的详情（卸载了的也查得到，带卸载时间）、最近访问情况、时间线、流量、使用情况、动态、提示（带信任标记）、各数据源的读取情况（`sources`: 读不到时带原因）、最近一次刷新的时间。总览页另有两个: 某一天以来每个 UID 的后台流量和全部流量（`trafficByUid`，在数据库里按 UID 合计），流量的存档从哪一天开始（`trafficRecordedSince`）。
  - 写: 只有触发刷新和改信任标记。
  - 行转模型和解析 JSON 都在后台线程做。读不懂的行（坏的 JSON、不认识的规则编号）跳过，不让一条坏记录挡住整页。
  - 访问记录、流量这些 Flow 给的是"上一次读到的值"。现在读不读得到要看 `sources`，界面必须两个一起看，不能把读不到显示成"没有"。
- `RefreshPipeline`: 刷新流程（见下）。
- `SnapshotJobService`: 定时快照任务（每 6 小时）。
- `notify/`（通知里不碰系统通知接口的部分）:
  - `SnapshotNoticePlanner`: 把 `:core` 的 `SnapshotNotice` 要的事实凑齐（这次刷新新增的变化和新出现的提示、信任标记、哪些是系统核心组件、设置里开着哪几种、已经通知过哪些），给出要发的内容和应用的名字。绝大多数快照什么都没发现，这时不读数据库。
  - `NotifyingSnapshot`: 定时快照要做的事外面包的一层。快照跑完、并且真的刷新了，才看要不要发。
  - `NoticePoster`: "把通知交给系统"的接口，`:app` 实现。
  - `NoticeStore`: 哪几条提示已经通知过。存在 DataStore 里单独的一个文件 `notices`，和设置分开放；文件坏了就换成空的；不进备份。提示会因为某次数据读不到而消失、之后又原样出现，靠它认出是同一件事。只留最近 31 天的。
- `export/`:
  - `DataExporter`: 把数据库里的每一张表和设置写成一个 JSON 文件。表和列在 `TABLES` 里逐个写明（测试核对它和数据库的结构一致，加了表或列而没写明怎么导出时测试不通过）。全部在一个数据库事务里读，一行一行写进输出流。
  - `LocalData`: 导出和清除全部数据。两件事都在后台线程做，并且都和刷新互斥（`RefreshPipeline.exclusive`）: 有刷新在跑就等它写完；它们进行期间来的刷新这一次不跑。清除是清空数据库的每一张表，加上 `NoticeStore`；设置不动。
- `Clock` 和 `Dispatchers` 通过构造函数注入，测试里可以替换。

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

- 抓包的两张表（`capture_session`、`capture_flow`）以后和抓包一起加，那时写第一个迁移。现在第 1 版有 13 张表。
- 枚举存成名字（文本）。时间都是毫秒时间戳，"没有"用 NULL。
- 索引: 所有按 `packageName`、`time`、`day` 查询的列都建索引。`op_event` 上（App、操作、时间、前后台）不能重复，同一个点只存一次。
- 迁移: 从第一版起就导出 schema（`data/schemas/`，要提交）并写迁移测试（`MigrationTest`）。不允许"版本对不上就清空重建"。
- 读写接口（DAO）: `StateDao`、`OpsDao`、`UsageDao`、`FeedDao`。普通函数是阻塞的，只能在后台线程调；给界面用的返回 `Flow`。
- Room 库自带声明了一个服务（多进程同步用）。本 App 用不到，在 `:app` 的清单里去掉了，合并后的清单里没有它。
- 保留期清理: 每天最多一次。在定时快照任务里做；App 进入前台时也做（用户可以关掉定时快照，那时只有这里清）。保留多久从设置里读，每次清理时现读。
- 占用空间: 设置页显示数据库文件的大小。按 600 个 App、保留 90 天估算在几十 MB 以内。

## 刷新流程

- 触发:
  - App 进入前台，且距上次刷新超过 15 分钟。
  - 用户下拉刷新。
  - 定时快照任务。
- 步骤（全部在后台线程，可取消）:
  1. 读 S1，和 `app` 表比对，写变化。
  2. 读 S2。
  3. 读 S3 和 S4（有授权时）。
  4. 读 S5 和 S6（有授权时），只取上次刷新之后的时间段。
  5. 对有变化的 App 重新计算规则，更新 `finding`。
  6. 写一条 `snapshot` 和相应的 `change_event`，放在同一个数据库事务里。
- 实现（`refresh/RefreshPipeline.kt`）:
  - `refresh(trigger)` 是挂起函数，在后台线程上跑。返回 `Done(结果)` 或 `AlreadyRunning`。结果里有: 新增几条变化和这几条变化本身、这次新出现的提示（给通知用；第一次刷新时是空的）、哪些数据源没读到和原因、每张表写了几行。
  - `exclusive { }`: 做一件不能和刷新同时进行的事（导出、清除全部数据）。和刷新用同一把锁。
  - 顺序: 先读上一次的状态 → 读各数据源 → 比对出变化 → 算规则 → 最后在一个事务里写完。事务开始前被取消，数据库不改。
  - 先比对、后算规则: 规则拿到的变化记录包含这次刚发现的。
  - 每个数据源读到没有，记在 `read_state`: 最近一次尝试、最近一次读到、这一段连续读到的开头（中间断过就重新算）、读不到的原因。界面的"读不到"和规则的"从什么时候起一直看着它"都从这里来。
  - 网关按约定不抛异常；真抛了，流程也只把那一个数据源记成读取失败。
  - 行和模型的互转在 `refresh/Rows.kt`。
  - 几个取舍: 第一次刷新只是起点，不产生变化记录；App 列表没读到时不重算提示；流量按 UTC 的天存；使用情况的存档有缺口时，依赖它的规则从缺口之后重新算起。
- 要求:
  - 增量: 没变化的 App 不重写数据库。
  - 某一步没有授权或失败时，跳过这一步，其余继续。界面显示哪一步没成功。
  - 一次完整刷新的时间预算见 `docs/TESTING.md`。
  - 同一时间只跑一个刷新。

## 定时快照任务

- `JobScheduler` 周期任务，周期 6 小时。
- 条件: 设备空闲、电量不低。不要求充电。`setPersisted(true)`（需要 `RECEIVE_BOOT_COMPLETED`）。
- 内容: 跑一次刷新流程，按需发一条汇总通知。保留期清理每天最多做一次。
- 不满足条件就不跑。几次没跑也没关系，系统自己保留着数据。
- 周期和条件集中定义成常量。耗电实测超过预算时，改回 24 小时并加上"充电中"。
- 实现（`:data` 的 `job/SnapshotJob.kt`）:
  - `SnapshotSchedule`: 周期和条件的常量，`ensureScheduled()` 负责登记，`cancel()` 取消，`apply(开关)` 按设置办。已经登记并且条件一样时什么都不改。`AppContainer.keepSnapshotScheduleInStep()` 盯着设置里的"定时快照"开关: App 启动时照办一次，之后开关一变就照办（在后台线程）。
  - `SnapshotJobService`: 系统叫醒时启动，跑完就结束。它从 `Application`（实现 `SnapshotHost`）拿到要做的事。
  - `SnapshotRunner`: 刷新一次（触发来源记成 `scheduled`），再让 `RetentionCleaner` 看看要不要清理。
  - `RetentionCleaner`（`refresh/RetentionCleaner.kt`）: 保留期清理，一天最多一次。
- 汇总通知（规则见 `docs/SPEC.md` 的"通知"）:
  - **通知是定时快照任务自己在跑完时顺带发的，没有为它加任何后台工作**: 没有另外的任务、闹钟、前台服务、wakelock 或轮询。所以通知不是实时的，最晚要等到下一次快照。
  - 顺序: `SnapshotRunner` 跑完 → 这次有新增的变化或新出现的提示 → 问 `:app` 的 `SnapshotNotifier` 现在发不发得出去 → `SnapshotNoticePlanner` 决定发什么 → 发一条 → 记下通知过的提示。
  - 每次快照最多一条。只有一个通知编号，新的一条盖掉上一条。
  - 打开 App 时的刷新和手动刷新不发通知: 它们不经过这里。
  - 发不出去（系统里没允许通知、通知类别被关了、设置里关了）就什么都不做: 不报错，不重试，不记成通知过。从不在后台申请权限。
- `:app` 的 `AppContainer`: 手写的依赖容器，数据库、网关、刷新流程、仓库都在这里建，全部是用到时才建。`MonitorApp` 是 `Application`，持有容器。

## `:capture` 的结构

- `CaptureVpnService`: 建立 VPN，启动前台通知，到时自动停止。用户选"不限时"时不设定时，由用户手动停止。
- `TunLoop`: 一个线程读 VPN 网卡，用 `:core` 的 `net` 包解析和改写，再写回。
- `TcpProxy`: 本机代理，NIO 非阻塞，一个选择器线程。
- `UdpRelay`: 每条流一个 `DatagramChannel`，空闲 60 秒回收。
- `FlowRecorder`: 在内存里合并连接，每 5 秒批量写一次数据库。
- 设计细节见 `docs/DATA_SOURCES.md` 的 S7。
- 只有这个模块可以有前台服务。

## `:app` 的结构

- 单 Activity，Compose，Navigation 3。
- 界面代码在 `app/.../ui/` 下:
  - `theme/`: 主题（内置配色、严重程度的颜色、图表的颜色、圆角、间距）。主题包在最外层（`MainActivity`），页面自己不包。
  - `nav/`: `Route`（能去的每个页面）和 `Navigator`（"现在在哪、按返回去哪"，就是一个列表）。规则: 列表第一个永远是总览；选别的标签时列表是 [总览, 那个标签]，所以系统的返回手势不需要特殊处理。导航状态存成字符串，App 被系统回收再回来能回到原来的页面。
  - `shell/`: 外壳（底部四个标签加 Navigation 3 的 `NavDisplay`）。`Pages.kt` 把每个页面接上它的 ViewModel 和导航；还没做的抓包页也在这里，是一个整页的空状态，写着以后是什么。
  - `overview/`: 总览页。`OverviewViewModel` 把仓库的 `appList()`、提示、各数据源读不读得到、最近一次刷新的时间、选定范围的流量（`trafficByUid`）、最近的变化记录、授权状态、刷新状态合成一个 `OverviewUiState`（排序、合计、整理在后台线程上算，用 `:core` 的 `Overview`）。流量选的范围、"需要关注"和"其他"那一组展开没有，都放在 ViewModel 里，转屏和切标签都不丢。某个数据源读不到时，对应的卡片不留上一次的内容，只写读不到和原因。`OverviewScreen` 只管显示: 一个 `LazyColumn`，每张卡片拆成"标题、一行一行、结尾"几段（不在卡片里再套一个列表，展开全部时也只画看得见的行）；没检查过时是整页的空状态。`OverviewText` 把时间和流量写成句子，是普通函数，直接测；变化的写法用 `FeedText` 的那一套，时间用 `WhenText` 的那一套。点类别时由 `AppsViewModel.showAccessed` 设好应用页的筛选，再切到应用页。
  - `apps/`: 应用页。`AppsViewModel` 把仓库的 `appList()`、各数据源读不读得到、筛选条件、排序、刷新状态合成一个 `AppsUiState`（筛选和排序在后台线程上算）；`AppsScreen` 只管显示。搜索框里的文字单独放（`query`），打字时立刻显示，不等列表算完。
  - `detail/`: 应用详情页。`AppDetailViewModel` 整个 App 只有一个，`show(包名)` 决定看哪个 App；它把仓库的基本信息、访问情况、提示、各数据源读不读得到合成一个 `AppDetailUiState`。换 App 时它手里还是上一个 App 的内容，页面按状态里的包名判断是不是自己要的（不是就显示加载中）。`AppDetailScreen` 只管显示；哪些地方展开是页面自己记的。`DetailText` 把数据写成句子（权限状态、访问记录、每种依据），是普通函数，直接测。
    - 访问时间线、流量、使用时长三个分区（`DetailChartSections.kt`，状态的类型在 `DetailCharts.kt`）: 每个分区各有一条数据流，把数据库里的记录在后台线程上算成图要画的内容（用 `:core` 的 `chart`），页面拿到的已经是算好的。每个分区是"正在加载 / 读不到（带原因）/ 读到了"三种之一；读到了但是这段时间什么都没有时写一句话，不画空的图。看的时间范围和流量怎么分放在 ViewModel 里；放大到哪、选中了哪个、隐藏了哪个系列是每张图自己记的（`ChartState`），转屏以后还在。每个分区在列表里拆成"标题、范围按钮、图、说明"几项，滚动时一项一项地生成。
  - `charts/`: 三种图，都用 Compose 的 `Canvas` 自己画，没有引入图表库。`TimelineChart`（时间线: 每类数据一行，前台和后台各一条线）、`DailyBarChart`（按天的柱状图，几个系列叠在一起）、`MiniBar`（小比例条；总览页用的是不带图例的 `MiniBarCompact`）。
    - 三种图只接收算好的不可变数据，画的时候不做计算以外的事。共用的部分在 `ChartParts.kt`（图例、缩放按钮、图下面那行读数、手势）和 `ChartState.kt`（用户动过的地方: 隐藏的系列、放大到的范围、选中的那个；能存能恢复）。`ChartText` 把时间和数值写成句子，是普通函数，直接测；时间用 `WhenText` 的那一套。
    - 点一下选中、双指缩放、放大以后横向拖动、双击还原是一个手势处理做的。没放大时不拦竖向和横向的拖动，页面照常滚动。
    - 读屏: 整张图有一句摘要；每个标记、每根柱、比例条的每一段各有一个看不见的节点，可以单独聚焦和点击。
    - 每个系列除了颜色还有不同的形状或填充（空心圆和实心菱形，空心柱和实心柱），不靠颜色区分。颜色在 `theme/Color.kt` 的 `ChartColors` 里定义，浅色和深色各一套。
    - 没有持续播放的动画。
  - `feed/`: 动态页。`FeedViewModel` 把仓库的变化记录（`feed()`，最近 500 条；只看一个 App 时另读它自己的 `feedOf()`）、已装的 App、有没有刷新过、已装的 App 读不读得到、筛选条件、刷新状态合成一个 `FeedUiState`（整理、分组、筛选在后台线程上算，用 `:core` 的 `FeedEntries`）。筛选条件放在 ViewModel 里，转屏和切标签都不丢。`FeedScreen` 只管显示: 标题和筛选标签固定，下面是按天分组的 `LazyColumn`；没有内容时按"还在加载 / 没检查过 / 检查过没有变化 / 筛选以后没有"分开显示。`FeedText` 把一条变化写成一句话，是普通函数，直接测；按天分组的小标题和时间用 `WhenText` 的那一套；权限和特殊权限的名称用 `DetailText` 的那一套。
  - `onboarding/`: 首次引导（`OnboardingScreen`，四步，只管显示）和"授权缺失"的横幅（`GrantBanner`、`MissingGrants`）。引导页接上授权状态和系统界面的那一层在 `shell/Pages.kt` 的 `OnboardingPage`: 走到第几步由页面自己记；打开系统设置、申请通知权限、复制命令都在那里。
  - `icons/`: 自己画的线条图标（没有引入图标库）。
  - `components/`: 通用组件。页面的框（`PageScaffold`）、列表项（`ListRow`，一组连在一起像一个圆角容器）、分区标题、提示标记（`SeverityBadge`）、小标签（`Tag`）、横幅、空状态、出错、骨架屏，"读不到"的说明（`UnreadableNote`），这次没读到应用列表时三个页面共用的那一处说明（`AppsUnreadNotice`），以及连在一起的分段按钮（`SegmentedChoice`，几项里选一项: 时间范围、流量怎么分）。`WhenText` 是全 App 唯一把时间写成字的地方（"今天 09:00"、"周一 09:00"、日期，今年的不带年份；离今天多远由 `:core` 的 `DayDistance` 判断），是普通函数，直接测；"今天"由界面状态带过来，是算出这份状态的那一刻，画的时候不看时钟。空状态有两种: 列表里的一句话（`EmptyState`），和整页的（`EmptyPage`: 图标、标题、一两句说明，放在中间偏上，内容比一屏高时能滚动）。
- 每个页面: `Screen`（无状态的 Composable）+ `ViewModel`（暴露一个 `StateFlow<UiState>`）+ `UiState`（不可变，标了 `@Immutable`）。
- 传给页面的状态整个是一个标了 `@Immutable` 的 data class（里面的列表建好以后不再改），让 Compose 能跳过重组。没有引入 `kotlinx.collections.immutable`: 靠这条约定就够了，不为它多一个依赖。
- `AppContainer`: 在 `Application` 里创建，手写依赖组装。`ViewModel` 通过工厂拿依赖。
- `Refresher`: 界面触发的刷新，整个 App 共用一个。只有两个时机: `MainActivity.onStart`（进入前台，距上次刷新超过 15 分钟才真的刷新）和用户下拉。它在跟着 App 走的协程范围里跑，页面关了也照常跑完。没有定时，没有轮询。
- `GrantMonitor`: 本 App 自己的三项授权（使用情况访问、访问记录、通知）现在有没有，整个 App 共用一个，引导页、横幅、设置页看到的是同一份。
  - 只在有事发生时看一次: `MainActivity.onStart`（回到前台）、`onWindowFocusChanged`（系统的授权弹窗或通知栏关掉以后）、用户在引导里点"检查"。没有定时，没有轮询。所以用 ADB 授权以后，要点一下"检查"或者离开再回到 App 才会更新。
  - 读数据要用的授权从没有变成有时，马上触发一次刷新（不然数据库里还是"读不到"，要等到下次进入前台超过 15 分钟）。
- 设置: `:data` 的 `settings/SettingsStore`，存在 DataStore 里（App 私有目录下的一个小文件），和监控数据分开。
  - 全部设置是一个 `UserSettings`: 首次引导看过没有、定时快照开不开、历史保留多久、主题（跟随系统 / 浅色 / 深色）、用不用壁纸取色、发不发通知、通知哪几种变化。默认值写在这个类里。通知的种类存的是"关掉的那几种"，以后新增一种时它默认是开着的。
  - 读是一个 `Flow<UserSettings>`，改是 `update { 旧 -> 新 }`（在现有设置的基础上改，不会把别的项冲掉）。存的是名字；读不懂的名字当成没设过。文件坏了就换成空的（设置可以重设，不能让 App 打不开）。
  - 这里只管存和取。设置改了以后要做的事由盯着设置的那一处做: 定时任务的登记和取消在 `AppContainer.keepSnapshotScheduleInStep()`，主题在 `MainActivity`，保留期在清理时现读。
- 设置页: `ui/settings/`。`SettingsViewModel` 把设置、授权状态、占用空间、信任列表的条数合成一个 `SettingsUiState`（每一项的 null 都是"还没读出来"）；设置页和信任列表页共用它。`SettingsScreen`、`TrustListScreen`、`AboutScreen` 只管显示。
  - 占用空间不是一直盯着的: 设置页每次出现时看一次数据库文件有多大（`MonitorDatabase.sizeBytes`，主文件加两个辅助文件）。没有轮询。
  - "通知"一组: 总开关、通知哪些变化（六种各一个勾）。通知现在发不出来时（`NotifyBlock`: 系统里没允许通知、这一类通知在系统里被关了、自动检查关着，同时有几种时只取最先要处理的那一种），开关画成关着的灰色、点不动，下面一句原因和一个入口；存着的偏好不动，原因消除以后开关回到原来的选择。这一类通知在系统里开没开（`SnapshotNotifier.channelOn`）每次设置页出现时在后台线程上看一次，没有轮询；看不出来时不算发不出来。
  - "数据"一组（最下面）: 导出、清除。进行中和结果都写在各自那一行上（`ExportStatus`、`ClearStatus`），不另弹框报错。导出先弹一段说明，再由 `shell/Pages.kt` 的 `SettingsPage` 打开系统的文件选择器（`ACTION_CREATE_DOCUMENT`）；清除先弹确认框，确认按钮是错误色，用键盘操作时焦点一开始在"取消"上。导出和清除在跟着 ViewModel 走的范围里跑，转屏不会打断；同一时间只做一件。
- 通知: `notify/SnapshotNotifier.kt`（实现 `:data` 的 `NoticePoster`）。
  - 一个通知类别（`changes`，默认重要程度，锁屏上不显示内容），`MonitorApp` 启动时建；重复建没有副作用。
  - 一件事时标题是应用的名字、正文是发生了什么；几件事时标题写有几项、正文列最要紧的两件加"还有 N 条"。文字用动态页和详情页的那一套（`FeedText`、`DetailText`）。锁屏上的版本只写有几项。
  - 点通知用一个不可改的 `PendingIntent` 打开 `MainActivity`，带一个参数让它从 [总览, 动态] 开始。
- 导出和清除: `export/UserData.kt`。把 `:data` 的 `LocalData` 抛出的异常变成界面能说清楚的结果（打不开 / 没写完 / 读不出来）；只有写完并关上才算成功，没成功时把写了一半的文件删掉。`DocumentTarget` 是文件选择器给的位置: 只靠这一次选择给的授权写这一个文件，不申请存储权限。
  - 信任列表来自仓库的 `trusts`（信任表配上 App 的名称）。已经卸载、记录也清掉了的 App，名称从变化记录里找（和动态页是同一个做法，`FeedEntries.records`）；每一条带着"已卸载"和"详情页打不打得开"。
  - 关于页的版本号问系统要（本 App 自己的安装信息）。"源码"用浏览器打开网页，联网的是浏览器。开源库清单写在 `AboutScreen.kt` 的 `AboutLibraries`，T-DEPS 核对发布版带的每个库都列在里面。
  - 主题: `MainActivity` 按设置决定深浅和取色，状态栏、导航栏上图标的深浅跟着 App 的主题走（用户选的可以和系统的不一样）。
- 首次引导什么时候出现: `MainActivity` 等 `AppContainer.userSettings` 从文件里读出来以后才画页面（不然第一次打开会先闪一下总览，选了深色的用户会先看到一下浅色）。没看过就从 [总览, 引导] 开始。引导页从"在显示"变成"不在了"（走完、跳过、按返回都算）时记下"看过了"。调试版的冒烟启动参数不经过引导。
- 页面订阅数据用 `collectAsStateWithLifecycle`: App 退到后台以后停止订阅数据库，后台的定时快照写库时界面不跟着重算。
- App 图标: Coil 自定义 `Fetcher`，从 `PackageManager` 取图标，按显示尺寸缩小，带内存缓存。
  - 实现在 `ui/icons/AppIconLoader.kt`。缓存的键是"包名 + 版本号"，App 更新后图标会重新取。没有磁盘缓存，没有联网。加载器由 `AppContainer` 创建，页面通过 `LocalAppIconLoader` 拿；没有提供时（截图测试）只画占位块。
- 更新器自己记的状态: 只有上次检查更新的时间，用来保证自动检查最多每 24 小时一次。
  - 实现: `:data` 的 `update/UpdateStore.kt`，存在 DataStore 里单独的一个文件 `update`，和用户设置分开放。文件坏了就换成空的（当成没查过）。不进备份（`allowBackup` 关闭，并在数据提取规则里排除）。
- 诊断页: 对每个数据源跑一次真实调用，结果显示在屏幕上并可以导出。正式版和调试版都有。探针的逻辑放在这里复用。
  - 实现: `:data` 的 `diag/SelfCheck.kt` 用和刷新流程同一组网关各调一次，只记数量和耗时，不改数据库。`:app` 的 `AppContainer.runSelfCheck()` 在后台线程跑它，并把结果存成私有目录里的 `selfcheck.json`。页面是 `diagnostics/DiagnosticsScreen.kt`。
  - 读不到的项和读到的项一样列出来，写明原因（没有授权 / 这个系统不支持 / 调用失败）。
  - 入口: 总览右上角 → 设置 → 诊断。调试版还可以用启动参数 `selfcheck` 直接打开（冒烟测试用），正式版忽略这个参数。

## 权限清单（`AndroidManifest.xml`）

| 权限 | 用途 |
|---|---|
| `QUERY_ALL_PACKAGES` | 读全部已装 App |
| `PACKAGE_USAGE_STATS` | 流量和使用情况（用户在设置里开） |
| `GET_APP_OPS_STATS` | 访问记录（ADB 授予） |
| `INTERNET` | 只用于检查和下载更新。只有正式版有（`app/src/release/AndroidManifest.xml`） |
| `REQUEST_INSTALL_PACKAGES` | 安装更新，系统每次都弹确认框。只有正式版有 |
| `POST_NOTIFICATIONS` | 变化通知和抓包通知。只在用户在引导里点了"允许通知"以后才向系统申请（设置页的入口也是去引导的那一步）；后台从不申请 |
| `RECEIVE_BOOT_COMPLETED` | 让定时快照任务在重启后继续有效 |
| `FOREGROUND_SERVICE` 和对应的类型权限 | 只给抓包会话用 |

- 不允许出现: `WAKE_LOCK`、定位、相机、麦克风、通讯录、存储等任何敏感权限。
- 合并后的清单要有测试检查（见 `docs/TESTING.md` 的 T-MANIFEST）。
- 不声明 `GET_HISTORICAL_APP_OPS_STATS`: 在真实手机上试过，它授予不了。
- 不用 Shizuku，清单里没有它的声明: 不靠它也读得到需要的数据。

## 联网的主机

- App 只允许连接这些主机：`api.github.com`、`github.com`、`objects.githubusercontent.com`、`release-assets.githubusercontent.com`。只用于检查和下载更新。
- 代码里的白名单在 `:core` 的 `HostAllowlist`。这一节和它必须一致（检查 T-HOSTS）。
- 请求不带任何凭证: 没有 `Authorization` 头。请求头只有 `Accept`、`User-Agent`，发给 `api.github.com` 的再加一个接口版本。
- 没有任何统计、崩溃上报、广告、Google Play 服务、Firebase。
- App 在没有网络权限时必须能完整工作，只是查不了更新。

## 构建配置

- `debug`: `applicationIdSuffix = ".debug"`，用构建工具在 `.android-home/` 自动生成的临时调试密钥签名（不提交，构建脚本里不写任何口令），可以和正式版同时安装。
- `release`: 开启 R8 和资源压缩，带 Baseline Profile。只在 CI 里签名。本地构建的发布版不签名，只用来检查清单、大小和 R8。
- `benchmark`、`profile`: 只给性能基准用，不发布。`benchmark` 和 `release` 一样（量性能）；`profile` 不混淆（生成 Baseline Profile）。用临时调试密钥签名，包名带 `.benchmark` / `.profile`，清单里多一行允许 shell 采集性能数据（`app/src/benchmark/AndroidManifest.xml`）。
- Baseline Profile: `app/src/main/baseline-prof.txt`，是"启动、看应用列表、进详情页"用到的类和方法的清单，提交进仓库。构建发布版时编进安装包，装上以后系统按它提前编译。由 `:benchmark` 的 `BaselineProfileGenerator` 生成（`scripts/bench profile`），不手写。
- `:benchmark`: 一个单独的测试 App，从外面启动和操作被测的 App。靠 `ui/TestTags.kt` 里的固定名字找界面元素（名字在两边各写了一遍，`TestTagsTest` 核对它们一样）。只用 `scripts/bench` 运行。
- Android SDK 在仓库内的 `.android-sdk/`，由 `local.properties` 指定。
- `kotlin.compiler.execution.strategy=in-process`（减少仓库外的写入）。
- 所有 Gradle 调用走 `scripts/gw`。

## 参考代码

- 本项目的代码全部从头自己写。
- TelemetryCleaner（MIT，https://github.com/Eynnzerr/TelemetryCleaner）是最初的灵感来源，但**不使用它的代码和组件清单**。
- 如果将来用了别人的代码，要在 `NOTICE` 里注明来源和许可。
