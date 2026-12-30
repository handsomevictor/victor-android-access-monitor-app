package io.github.handsomevictor.accessmonitor.data.repo

import io.github.handsomevictor.accessmonitor.core.catalog.PermissionCatalog
import io.github.handsomevictor.accessmonitor.core.feed.FeedEntries
import io.github.handsomevictor.accessmonitor.core.feed.RecordedChange
import io.github.handsomevictor.accessmonitor.core.json.ChangeEventCodec
import io.github.handsomevictor.accessmonitor.core.json.EvidenceCodec
import io.github.handsomevictor.accessmonitor.core.json.JsonException
import io.github.handsomevictor.accessmonitor.core.list.AppList
import io.github.handsomevictor.accessmonitor.core.list.AppListItem
import io.github.handsomevictor.accessmonitor.core.model.AppComponents
import io.github.handsomevictor.accessmonitor.core.model.AppRecord
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.PermissionState
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.RuleId
import io.github.handsomevictor.accessmonitor.core.model.Severity
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.overview.UidTraffic
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.db.ChangeEventEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.TrustEntity
import io.github.handsomevictor.accessmonitor.data.gateway.ComponentGateway
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshOutcome
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshPipeline
import io.github.handsomevictor.accessmonitor.data.refresh.RefreshTrigger
import io.github.handsomevictor.accessmonitor.data.refresh.Rows
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 一个还装着的 App。 */
data class InstalledApp(
    val app: AppRecord,

    /** 本 App 第一次见到它的时间。 */
    val firstSeen: Long,

    /** 它开着的特殊权限。 */
    val specialAccess: Set<SpecialAccessType>,
)

/** 一个 App 的详情。卸载了的 App 也查得到（[removedAt] 不是 null），这时权限等当前状态是空的。 */
data class AppDetail(
    val app: AppRecord,
    val firstSeen: Long,
    val removedAt: Long?,
    val permissions: Map<String, PermissionState>,
    val specialAccess: Set<SpecialAccessType>,

    /** 权限名 → 我们最早看到它"未授予"的时间。只记关掉以后还访问才算异常的那些权限。 */
    val deniedSince: Map<String, Long>,
)

/** 动态页的一条变化。 */
data class FeedItem(val id: Long, val time: Long, val event: ChangeEvent)

/** 用户标过"我信任"的一项: 哪个 App 的哪条规则。 */
data class TrustedRule(
    val packageName: String,
    val rule: RuleId,

    /** 什么时候标的。 */
    val since: Long,

    /**
     * 这个 App 的基本信息。记录还在的（还装着，或者卸载不久）用记录里的；记录已经清掉的，
     * 用变化记录里最后一次记下的（卸载前的名称只能从那里找）；两处都没有时是 null，这时只有包名。
     */
    val app: AppRecord?,

    /** 这个 App 已经卸载了（记录还在的看记录，记录清掉了的也算）。 */
    val removed: Boolean = false,

    /** 本 App 还存着这个 App 的记录，它的详情页打得开。 */
    val recorded: Boolean = app != null,
)

/** 一条提示，和它的状态。 */
data class StoredFinding(
    val finding: Finding,
    val firstSeen: Long,

    /** 内容最后一次变化的时间。 */
    val lastSeen: Long,

    /** 用户标成了"我知道，不用提醒"。提示仍然列出来，只是不通知。 */
    val trusted: Boolean,
)

/**
 * 一个数据源最近读得怎么样。界面用它显示"读不到"和原因，不把读不到显示成"没有"。
 *
 * 数据源的名字见 `Sources`。从来没刷新过时，一个数据源都没有。
 */
data class SourceStatus(
    val source: String,
    val lastAttempt: Long,

    /** 最近一次读到的时间。从来没读到过时是 null。 */
    val lastOk: Long?,

    /** 最近这一段"每次都读到了"是从什么时候开始的。最近一次没读到时是 null。 */
    val okSince: Long?,

    /** 最近一次没读到的原因。最近一次读到了时是 null。 */
    val unavailable: Reading.Unavailable?,
)

/**
 * 界面唯一的数据入口。
 *
 * - 读: 全部是 Flow，数据来自数据库。数据库一变，新的结果自动发出来。界面先显示这里的缓存，再触发刷新。
 * - 行转模型、解析 JSON 都在 [dispatcher] 上做，不占主线程。
 * - 写: 只有两件事，触发刷新和改信任标记。
 */
class MonitorRepository(
    private val db: MonitorDatabase,
    private val pipeline: RefreshPipeline,
    private val components: ComponentGateway,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val state = db.stateDao()
    private val ops = db.opsDao()
    private val usage = db.usageDao()
    private val feed = db.feedDao()

    /** 还装着的 App，按包名排序。 */
    val apps: Flow<List<InstalledApp>> = combine(state.observeApps(), state.observeSpecialAccess()) { apps, special ->
        val access = special.groupBy { it.packageName }
        apps.filter { it.removedAt == null }.map { row ->
            InstalledApp(Rows.record(row), row.firstSeen, access[row.packageName].orEmpty().mapNotNullTo(LinkedHashSet()) { Rows.specialType(it.type) })
        }
    }.flowOn(dispatcher)

    /**
     * 应用列表的全部行，按包名排序（筛选和排序由 `AppList` 做）。
     *
     * - 提示概况不含用户标了"我信任"的。
     * - 后台流量是最近 [AppList.TRAFFIC_WINDOW_DAYS] 天（按 UTC 的天，含今天）的合计，窗口从开始订阅那一刻算。
     * - 流量、访问记录读不到时，这里只有上一次读到的值（可能没有）。界面要看 [sources] 说明读不到。
     */
    fun appList(): Flow<List<AppListItem>> = flow {
        val since = trafficWindowStart(clock())
        emitAll(
            combine(
                apps,
                findings,
                state.observeGranted(PermissionCatalog.NAMES.sorted()),
                ops.observeOpLast(),
                usage.observeBackgroundBytes(since),
            ) { apps, findings, granted, opRows, bytes ->
                val alerts = findings.filterNot { it.trusted }.map { it.finding }.groupBy { it.packageName }
                val permissions = granted.groupBy({ it.packageName }, { it.permission })
                val opsByApp = opRows.groupBy { it.packageName }
                val bytesByUid = bytes.associate { it.uid to it.bytes }
                val appsPerUid = apps.groupingBy { it.app.uid }.eachCount()
                apps.map { installed ->
                    val name = installed.app.packageName
                    AppList.item(
                        app = installed.app,
                        alerts = alerts[name].orEmpty(),
                        grantedPermissions = permissions[name].orEmpty(),
                        specialAccess = installed.specialAccess,
                        ops = opsByApp[name].orEmpty().associate { it.op to Rows.opAccess(it) },
                        backgroundBytes = bytesByUid[installed.app.uid],
                        sharedUid = (appsPerUid[installed.app.uid] ?: 0) > 1,
                    )
                }
            },
        )
    }.flowOn(dispatcher)

    /** 一个 App 的详情。数据库里没有这个包名时发出 null。 */
    fun app(packageName: String): Flow<AppDetail?> = combine(
        state.observeApp(packageName),
        state.observePermissionsOf(packageName),
        state.observeSpecialAccess(),
        state.observePermissionSeenOf(packageName),
    ) { app, permissions, special, seen ->
        if (app == null) return@combine null
        AppDetail(
            app = Rows.record(app),
            firstSeen = app.firstSeen,
            removedAt = app.removedAt,
            permissions = permissions.associate { it.permission to Rows.permission(it) },
            specialAccess = special.filter { it.packageName == packageName }.mapNotNullTo(LinkedHashSet()) { Rows.specialType(it.type) },
            deniedSince = seen.associate { it.permission to it.deniedSince },
        )
    }.flowOn(dispatcher)

    /** 一个 App 的提示，按规则编号排序。被信任的也在里面，带着标记。 */
    fun findingsOf(packageName: String): Flow<List<StoredFinding>> =
        findings.map { all -> all.filter { it.finding.packageName == packageName } }

    /**
     * 一个 App 声明的服务和开机自启接收器。不进数据库，每次现读（一次系统调用，在后台线程上）。
     * 网关抛异常也当成读不到，不往外抛。
     */
    suspend fun components(packageName: String): Reading<AppComponents> = withContext(dispatcher) {
        try {
            components.components(packageName)
        } catch (e: RuntimeException) {
            Reading.Unavailable(Reading.Reason.FAILED, e.javaClass.simpleName)
        }
    }

    /** 一个 App 各个敏感操作的最近访问情况，键是操作名。读不到访问记录时看 [sources]，这里只是上一次读到的值。 */
    fun ops(packageName: String): Flow<Map<String, OpAccess>> =
        ops.observeOpLastOf(packageName).map { rows -> rows.associate { it.op to Rows.opAccess(it) } }.flowOn(dispatcher)

    /** 一个 App 从 [since] 起的访问时间线，新的在前。 */
    fun timeline(packageName: String, since: Long): Flow<List<OpEvent>> =
        ops.observeEventsOf(packageName, since).map { rows -> rows.map(Rows::opEvent) }.flowOn(dispatcher)

    /** 一个 UID 从 [since] 起按天（UTC）的流量。共用 UID 的 App 分不开。 */
    fun traffic(uid: Int, since: Long): Flow<List<NetUsage>> =
        usage.observeNetOf(uid, since).map { rows -> rows.mapNotNull(Rows::net) }.flowOn(dispatcher)

    /**
     * 每个 UID 从 [since]（一个 UTC 天的零点）起的后台流量和全部流量，按 UID 排序。总览页的"后台流量前几名"用。
     * 读不到流量时这里只是上一次读到的值，界面要看 [sources]。
     */
    fun trafficByUid(since: Long): Flow<List<UidTraffic>> =
        usage.observeTraffic(since).map { rows -> rows.map { UidTraffic(it.uid, it.background, it.total) } }.flowOn(dispatcher)

    /** 流量的存档从哪一天（UTC 零点）开始有。一行都没有时是 null。统计范围比它早时，界面用它说明"更早的没有记录"。 */
    val trafficRecordedSince: Flow<Long?> = usage.observeEarliestNetDay()

    /** 一个 App 从 [since] 起按天的使用情况。 */
    fun usage(packageName: String, since: Long): Flow<List<UsageDay>> =
        usage.observeUsageOf(packageName, since).map { rows -> rows.map(Rows::usage) }.flowOn(dispatcher)

    /** 使用情况的存档最早的一段从什么时候开始。一行都没有时是 null。统计范围比它早时，界面用它说明"更早的没有记录"。 */
    val usageRecordedSince: Flow<Long?> = usage.observeEarliestUsage()

    /** 动态: 最近的 [limit] 条变化，新的在前。 */
    fun feed(limit: Int): Flow<List<FeedItem>> = feed.observeChanges(limit).map(::feedItems).flowOn(dispatcher)

    /** 一个 App 最近的 [limit] 条变化，新的在前。 */
    fun feedOf(packageName: String, limit: Int): Flow<List<FeedItem>> =
        feed.observeChangesOf(packageName, limit).map(::feedItems).flowOn(dispatcher)

    /** 全部提示，按包名和规则编号排序。被信任的也在里面，带着标记。 */
    val findings: Flow<List<StoredFinding>> = combine(feed.observeFindings(), feed.observeTrusts()) { findings, trusts ->
        val trusted = trusts.mapTo(HashSet()) { it.packageName to it.ruleId }
        findings.mapNotNull { row ->
            // 读不懂的行跳过（比如更新的版本写的、这个版本不认识的规则）。
            val rule = RuleId.entries.firstOrNull { it.name == row.ruleId } ?: return@mapNotNull null
            val severity = Severity.entries.firstOrNull { it.name == row.severity } ?: return@mapNotNull null
            val evidence = try {
                EvidenceCodec.decode(row.evidenceJson)
            } catch (_: JsonException) {
                return@mapNotNull null
            }
            StoredFinding(Finding(row.packageName, rule, severity, evidence), row.firstSeen, row.lastSeen, (row.packageName to row.ruleId) in trusted)
        }
    }.flowOn(dispatcher)

    /**
     * 用户标过"我信任"的全部项，按 App 名称排序（没有名称的按包名），同一个 App 的按规则编号。
     *
     * 这个版本不认识的规则跳过（比如更新的版本标的）: 它们在这个版本里本来就不起作用。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val trusts: Flow<List<TrustedRule>> = combine(feed.observeTrusts(), state.observeApps()) { trusts, apps ->
        trusts to apps.associateBy { it.packageName }
    }.flatMapLatest { (trusts, records) ->
        // 记录已经清掉的 App: 卸载前的名称只能从变化记录里找（和动态页是同一个做法）。都有记录时不去读变化记录。
        val former = if (trusts.any { it.packageName !in records }) {
            feed(FORMER_NAME_CHANGES).map { items -> FeedEntries.records(items.map { RecordedChange(it.id, it.time, it.event) }) }
        } else {
            flowOf(emptyMap())
        }
        former.map { names ->
            trusts.mapNotNull { row ->
                val rule = RuleId.entries.firstOrNull { it.name == row.ruleId } ?: return@mapNotNull null
                val record = records[row.packageName]
                TrustedRule(
                    packageName = row.packageName,
                    rule = rule,
                    since = row.createdAt,
                    app = record?.let(Rows::record) ?: names[row.packageName],
                    removed = record == null || record.removedAt != null,
                    recorded = record != null,
                )
            }.sortedWith(compareBy({ (it.app?.label ?: it.packageName).lowercase() }, { it.packageName }, { it.rule.ordinal }))
        }
    }.flowOn(dispatcher)

    /** 各数据源最近读得怎么样，键是数据源的名字。 */
    val sources: Flow<Map<String, SourceStatus>> = state.observeReadStates().map { rows ->
        rows.associate { row ->
            val unavailable = row.reason?.let { name ->
                Reading.Unavailable(Reading.Reason.entries.firstOrNull { it.name == name } ?: Reading.Reason.FAILED, row.detail)
            }
            row.source to SourceStatus(row.source, row.lastAttempt, row.lastOk, row.okSince, unavailable)
        }
    }.flowOn(dispatcher)

    /** 最近一次刷新的时间。从来没刷新过时是 null。 */
    val lastRefresh: Flow<Long?> = feed.observeLatestSnapshot().map { it?.time }

    /** 触发一次刷新。已经有一次在跑时返回 [RefreshOutcome.AlreadyRunning]。 */
    suspend fun refresh(trigger: RefreshTrigger): RefreshOutcome = pipeline.refresh(trigger)

    /**
     * App 进入前台时调用: 距上次刷新不到 [maxAgeMs] 就什么都不做（返回 null），否则刷新一次。
     * 从来没刷新过、或者上次刷新的时间在将来（改过系统时间），都算要刷新。
     */
    suspend fun refreshIfStale(maxAgeMs: Long = OPEN_REFRESH_AGE_MS): RefreshOutcome? {
        val last = withContext(dispatcher) { feed.latestSnapshot()?.time }
        val age = if (last == null) null else clock() - last
        if (age != null && age >= 0 && age < maxAgeMs) return null
        return refresh(RefreshTrigger.OPEN)
    }

    /** 标成（或取消）"我知道，不用提醒"。只影响通知，不改规则的计算结果。 */
    suspend fun setTrusted(packageName: String, rule: RuleId, trusted: Boolean) {
        withContext(dispatcher) {
            if (trusted) {
                feed.insertTrust(TrustEntity(packageName, rule.name, clock()))
            } else {
                feed.deleteTrust(packageName, rule.name)
            }
        }
    }

    companion object {
        /** 进入前台时，距上次刷新超过这么久才再刷新（见 docs/ARCHITECTURE.md）。 */
        const val OPEN_REFRESH_AGE_MS: Long = 15 * TimeBuckets.MINUTE

        /** 给信任列表找卸载前的名称时，往回看多少条变化记录。和动态页一次读的差不多。 */
        const val FORMER_NAME_CHANGES: Int = 500

        /** 流量窗口从哪一天（UTC 零点）开始: 含今天一共 [AppList.TRAFFIC_WINDOW_DAYS] 天。 */
        fun trafficWindowStart(now: Long): Long =
            Math.floorDiv(now, TimeBuckets.DAY) * TimeBuckets.DAY - (AppList.TRAFFIC_WINDOW_DAYS - 1) * TimeBuckets.DAY
    }

    private fun feedItems(rows: List<ChangeEventEntity>): List<FeedItem> = rows.mapNotNull { row ->
        try {
            FeedItem(row.id, row.time, ChangeEventCodec.decode(row.detailJson))
        } catch (_: JsonException) {
            // 读不懂的旧记录跳过，不让一条坏记录挡住整页。
            null
        }
    }
}
