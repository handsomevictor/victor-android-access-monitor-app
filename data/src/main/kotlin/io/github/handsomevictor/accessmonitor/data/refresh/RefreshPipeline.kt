package io.github.handsomevictor.accessmonitor.data.refresh

import io.github.handsomevictor.accessmonitor.core.catalog.OpCatalog
import io.github.handsomevictor.accessmonitor.core.diff.OpTimeline
import io.github.handsomevictor.accessmonitor.core.diff.SnapshotDiff
import io.github.handsomevictor.accessmonitor.core.json.ChangeEventCodec
import io.github.handsomevictor.accessmonitor.core.json.EvidenceCodec
import io.github.handsomevictor.accessmonitor.core.json.JsonException
import io.github.handsomevictor.accessmonitor.core.model.AppState
import io.github.handsomevictor.accessmonitor.core.model.ChangeEvent
import io.github.handsomevictor.accessmonitor.core.model.Finding
import io.github.handsomevictor.accessmonitor.core.model.NetUsage
import io.github.handsomevictor.accessmonitor.core.model.NetworkType
import io.github.handsomevictor.accessmonitor.core.model.OpAccess
import io.github.handsomevictor.accessmonitor.core.model.OpEvent
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.Snapshot
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.model.UsageDay
import io.github.handsomevictor.accessmonitor.core.rules.AppFacts
import io.github.handsomevictor.accessmonitor.core.rules.RuleEngine
import io.github.handsomevictor.accessmonitor.core.rules.RuleThresholds
import io.github.handsomevictor.accessmonitor.core.rules.TimedChange
import io.github.handsomevictor.accessmonitor.core.rules.UsageFacts
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.db.AppEntity
import io.github.handsomevictor.accessmonitor.data.db.ChangeEventEntity
import io.github.handsomevictor.accessmonitor.data.db.FindingEntity
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.db.NetDailyEntity
import io.github.handsomevictor.accessmonitor.data.db.OpLastEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionSeenEntity
import io.github.handsomevictor.accessmonitor.data.db.PermissionStateEntity
import io.github.handsomevictor.accessmonitor.data.db.ReadStateEntity
import io.github.handsomevictor.accessmonitor.data.db.SnapshotEntity
import io.github.handsomevictor.accessmonitor.data.db.SpecialAccessEntity
import io.github.handsomevictor.accessmonitor.data.db.UsageDailyEntity
import io.github.handsomevictor.accessmonitor.data.gateway.AppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.NetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.PackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.UsageGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** 是什么触发了这次刷新。[key] 存进 `snapshot` 表。 */
enum class RefreshTrigger(val key: String) {
    /** App 进入前台。 */
    OPEN("open"),

    /** 用户下拉刷新。 */
    MANUAL("manual"),

    /** 定时快照任务。 */
    SCHEDULED("scheduled"),
}

/** 数据源的名字: `read_state` 表的主键，界面用它显示"哪一项读不到、为什么"。 */
object Sources {
    const val PACKAGES: String = "packages"
    const val APP_OPS: String = "appops"
    const val NET: String = "net"
    const val USAGE: String = "usage"

    /** 不是数据源: 保留期清理借这张表记"上次是什么时候清的"。 */
    const val RETENTION: String = "retention"

    fun special(type: SpecialAccessType): String = "special:${type.name}"
}

/** 一次刷新做了什么。 */
data class RefreshResult(
    /** 这次刷新的时刻。 */
    val time: Long,

    /** 新增了几条变化记录。 */
    val changes: Int,

    /** 这次没读到的数据源和原因。读到了的不在里面。 */
    val unavailable: Map<String, Reading.Unavailable>,

    /**
     * 每张表写了几行（新增、修改、删除都算）。没写的表不在里面。
     * 不含每次刷新固定要记的两样: 一行 `snapshot`，和各数据源的读取情况（`read_state`）。
     */
    val written: Map<String, Int>,

    /** 新增的那几条变化记录本身。定时快照用它决定要不要发通知。 */
    val events: List<ChangeEvent> = emptyList(),

    /**
     * 这次刷新新出现的提示（刷新之前不存在的）。只是依据或级别变了的不算。
     * 第一次刷新（起点）时是空的: 那时所有提示都是"第一次看到"，不是新发生的事。
     */
    val newFindings: List<Finding> = emptyList(),
)

sealed interface RefreshOutcome {
    data class Done(val result: RefreshResult) : RefreshOutcome

    /** 已经有一次刷新在跑，这次什么都没做。 */
    data object AlreadyRunning : RefreshOutcome
}

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * 刷新流程: 读各个数据源，和数据库里上一次的状态比对，记下变化，重新计算提示。
 *
 * - 全部在 [dispatcher] 上跑（后台线程）。
 * - 同一时间只跑一个。已经有一个在跑时，新的调用直接返回 [RefreshOutcome.AlreadyRunning]。
 * - 先读、先算，最后在一个数据库事务里一次写完。事务开始前被取消的话，数据库一个字都不改。
 * - 某个数据源读不到（没授权、出错、网关抛异常）时，只跳过它，其余照常；原因记进 `read_state`。
 * - 没变化的行不重写: 界面订阅的表没被碰，就不会无故刷新。
 */
class RefreshPipeline(
    private val db: MonitorDatabase,
    private val packages: PackageGateway,
    private val special: SpecialAccessGateway,
    private val appOps: AppOpsGateway,
    private val net: NetStatsGateway,
    private val usage: UsageGateway,
    /** 规则。默认是 `:core` 的规则引擎；测试里换成"先记下收到的事实再照常算"的，用来核对每个 App 只拿到自己的数据。 */
    private val rules: (AppFacts) -> List<Finding> = RuleEngine()::evaluate,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val running = Mutex()

    /**
     * 最近一次跑完的刷新用了多少毫秒（从开始读到写完数据库）。这个进程里还没有跑完过一次时是 null。
     *
     * 只记在内存里，给诊断看（性能预算 PF-05、PF-06 就是量它）。没跑完（出错、被取消）的不记。
     */
    @Volatile
    var lastDurationMs: Long? = null
        private set

    suspend fun refresh(trigger: RefreshTrigger): RefreshOutcome {
        if (!running.tryLock()) return RefreshOutcome.AlreadyRunning
        try {
            val started = nanoTime()
            val result = withContext(dispatcher) {
                val context = coroutineContext
                Run(trigger, clock()) { context.ensureActive() }.execute()
            }
            lastDurationMs = (nanoTime() - started) / NANOS_PER_MILLI
            return RefreshOutcome.Done(result)
        } finally {
            running.unlock()
        }
    }

    /**
     * 做一件不能和刷新同时进行的事（导出、清除全部数据）。
     *
     * 有一次刷新在跑时先等它跑完。[block] 运行期间，新来的刷新直接返回 [RefreshOutcome.AlreadyRunning]:
     * 刷新是先读后写的，中间数据库被清掉的话，它会把清除之前的旧状态又写回去。
     */
    suspend fun <T> exclusive(block: suspend () -> T): T = running.withLock { block() }

    /** 一次刷新。[checkActive] 在每一步之间调用，刷新被取消时它会抛异常。 */
    private inner class Run(private val trigger: RefreshTrigger, private val now: Long, private val checkActive: () -> Unit) {
        private val state = db.stateDao()
        private val ops = db.opsDao()
        private val usageDao = db.usageDao()
        private val feed = db.feedDao()

        private val oldReads = state.readStates().associateBy { it.source }
        private val newReads = ArrayList<ReadStateEntity>()
        private val unavailable = LinkedHashMap<String, Reading.Unavailable>()
        private val written = LinkedHashMap<String, Int>()

        /** 等事务开始后再执行的写入，按加入的顺序。 */
        private val writes = ArrayList<() -> Unit>()

        /** 这次新出现的提示。 */
        private val newFindings = ArrayList<Finding>()

        fun execute(): RefreshResult {
            // ---- 上一次的状态
            val oldEntities = state.apps().associateBy { it.packageName }
            val oldPermissions = state.permissions().groupBy { it.packageName }
            val oldSpecial = state.specialAccess().groupBy { it.packageName }
            val oldStates = LinkedHashMap<String, AppState>()
            for (entity in oldEntities.values) {
                if (entity.removedAt != null) continue
                oldStates[entity.packageName] = AppState(
                    app = Rows.record(entity),
                    permissions = oldPermissions[entity.packageName].orEmpty().associate { it.permission to Rows.permission(it) },
                    specialAccess = oldSpecial[entity.packageName].orEmpty().mapNotNullTo(LinkedHashSet()) { Rows.specialType(it.type) },
                )
            }
            // 第一次读到已装的 App: 这是起点，不是变化。
            val baseline = oldReads[Sources.PACKAGES]?.lastOk == null

            // ---- 第 1 步: 已装的 App（S1）
            val packagesReading = guarded { packages.installedApps(oldStates.mapValues { it.value.app }) }.let {
                // 手机上不可能一个 App 都没有。读到空的按失败处理，否则所有 App 都会被记成"已卸载"。
                if (it is Reading.Ok && it.value.isEmpty()) Reading.Unavailable(Reading.Reason.FAILED, "empty") else it
            }
            note(Sources.PACKAGES, packagesReading)
            val fresh: Map<String, AppState>? = (packagesReading as? Reading.Ok)?.value?.associate { app ->
                app.packageName to keepSigners(app, oldStates[app.packageName])
            }
            checkActive()

            // ---- 第 2 步: 特殊权限和默认应用（S2）。没读到已装的 App 时，沿用上一次的 App 列表。
            val base = fresh ?: oldStates
            val specialReadings = guardedSpecial(base.values.toList())
            for (type in SpecialAccessType.entries) note(Sources.special(type), specialReadings.getValue(type))
            val current = LinkedHashMap<String, AppState>()
            for ((name, app) in base) {
                val before = oldStates[name]?.specialAccess.orEmpty()
                current[name] = app.copy(
                    specialAccess = SpecialAccessType.entries.filterTo(LinkedHashSet()) { type ->
                        // 这一种这次没读到: 沿用上一次的。
                        when (val reading = specialReadings.getValue(type)) {
                            is Reading.Ok -> name in reading.value
                            is Reading.Unavailable -> type in before
                        }
                    },
                )
            }
            checkActive()

            // ---- 比对出这次的变化。必须在算规则之前（规则要看到刚发现的变化）。
            val stateEvents = if (baseline) emptyList() else SnapshotDiff.diff(
                Snapshot(0, oldStates.values.map { forDiff(it, current[it.packageName], specialReadings) }),
                Snapshot(now, current.values.toList()),
            )

            // ---- 权限"未授予"是从什么时候看到的（R19 要用）
            val deniedSince = trackDenied(current, readPermissions = fresh != null)

            // ---- 第 3 步: 访问记录（S3）和时间线（S4）
            val opsReading = guarded { appOps.read() }
            note(Sources.APP_OPS, opsReading)
            val currentOps = (opsReading as? Reading.Ok)?.value
            val newOpEvents = LinkedHashMap<String, List<OpEvent>>()
            val backgroundEvents = ArrayList<ChangeEvent>()
            if (currentOps != null) trackOps(current.keys, currentOps, reportFirstBackground = !baseline, newOpEvents, backgroundEvents)
            checkActive()

            // ---- 第 4 步: 流量（S5）和使用情况（S6）
            val netRows = readNet()
            checkActive()
            val usageRows = readUsage()
            checkActive()

            // ---- 第 5 步: 重新计算提示。App 列表这次没读到时，权限状态可能是旧的，不拿旧状态下结论，提示保持原样。
            val events = stateEvents + backgroundEvents
            if (fresh != null) {
                val findings = evaluate(current, oldEntities, events, currentOps, newOpEvents, deniedSince, netRows, usageRows, specialReadings)
                diffFindings(findings, reportNew = !baseline)
            }

            // ---- 第 6 步: 一个事务里写完
            diffApps(oldEntities, oldStates, current, readPackages = fresh != null)
            checkActive()
            db.runInTransaction {
                for (write in writes) write()
                val snapshotId = feed.insertSnapshot(SnapshotEntity(time = now, trigger = trigger.key))
                if (events.isNotEmpty()) {
                    feed.insertChanges(
                        events.map {
                            ChangeEventEntity(
                                snapshotId = snapshotId,
                                time = now,
                                packageName = it.packageName,
                                type = ChangeEventCodec.type(it),
                                detailJson = ChangeEventCodec.encode(it),
                            )
                        },
                    )
                    count("change_event", events.size)
                }
                state.upsertReadStates(newReads)
            }
            return RefreshResult(now, events.size, unavailable, written, events, newFindings)
        }

        // ---------------------------------------------------------------- 读取情况

        /** 网关按约定不抛异常。真抛了也当成"读不到"，不让一个数据源拖垮整次刷新。 */
        private fun <T> guarded(read: () -> Reading<T>): Reading<T> = try {
            read()
        } catch (e: RuntimeException) {
            Reading.Unavailable(Reading.Reason.FAILED, e.javaClass.simpleName)
        }

        private fun guardedSpecial(apps: List<AppState>): Map<SpecialAccessType, Reading<Set<String>>> {
            val readings = try {
                special.read(apps)
            } catch (e: RuntimeException) {
                val failed = Reading.Unavailable(Reading.Reason.FAILED, e.javaClass.simpleName)
                return SpecialAccessType.entries.associateWith { failed }
            }
            return SpecialAccessType.entries.associateWith { readings[it] ?: Reading.Unavailable(Reading.Reason.FAILED, "missing") }
        }

        /** 记下一个数据源这次读到了没有。 */
        private fun note(source: String, reading: Reading<*>) {
            val old = oldReads[source]
            newReads += when (reading) {
                is Reading.Ok -> ReadStateEntity(
                    source = source,
                    lastAttempt = now,
                    lastOk = now,
                    // 上一次也读到了: 这一段连续读到的开头不变。否则从现在重新算。
                    okSince = old?.okSince?.takeIf { old.reason == null } ?: now,
                    reason = null,
                    detail = null,
                )
                is Reading.Unavailable -> {
                    unavailable[source] = reading
                    ReadStateEntity(source, now, old?.lastOk, okSince = null, reason = reading.reason.name, detail = reading.detail)
                }
            }
        }

        private fun okSince(source: String): Long? = newReads.firstOrNull { it.source == source }?.okSince

        private fun count(table: String, rows: Int) {
            if (rows > 0) written[table] = (written[table] ?: 0) + rows
        }

        // ---------------------------------------------------------------- App 和权限

        /** 这次没读到签名时沿用上一次的，不存成空: 否则"中间一次没读到"会把换签名漏掉。 */
        private fun keepSigners(app: AppState, old: AppState?): AppState =
            if (app.app.signingSha256.isEmpty() && old != null && old.app.signingSha256.isNotEmpty()) {
                app.copy(app = app.app.copy(signingSha256 = old.app.signingSha256))
            } else {
                app
            }

        /**
         * 拿去比对的"旧状态"。
         * 某一种特殊权限是第一次读到时，它现在的值就是起点，不算变化: 把旧状态里的这一种改成和现在一样。
         */
        private fun forDiff(old: AppState, new: AppState?, readings: Map<SpecialAccessType, Reading<Set<String>>>): AppState {
            if (new == null) return old
            val firstTime = SpecialAccessType.entries.filter { readings.getValue(it) is Reading.Ok && oldReads[Sources.special(it)]?.lastOk == null }
            if (firstTime.isEmpty()) return old
            return old.copy(specialAccess = old.specialAccess - firstTime.toSet() + new.specialAccess.filter { it in firstTime })
        }

        private fun trackDenied(current: Map<String, AppState>, readPermissions: Boolean): Map<String, Map<String, Long>> {
            val old = HashMap<String, HashMap<String, Long>>()
            for (row in state.permissionSeen()) old.getOrPut(row.packageName) { HashMap() }[row.permission] = row.deniedSince
            // 权限状态这次没读到: 不知道现在是不是还未授予，原样返回，也不改数据库。
            if (!readPermissions) return old
            val result = HashMap<String, Map<String, Long>>()
            val insert = ArrayList<PermissionSeenEntity>()
            val delete = ArrayList<Pair<String, String>>()
            for ((name, app) in current) {
                val before = old[name].orEmpty()
                val after = HashMap<String, Long>()
                for ((permission, permissionState) in app.permissions) {
                    if (permission in GATING_PERMISSIONS && !permissionState.granted) after[permission] = before[permission] ?: now
                }
                for (permission in after.keys - before.keys) insert += PermissionSeenEntity(name, permission, now)
                for (permission in before.keys - after.keys) delete += name to permission
                result[name] = after
            }
            if (insert.isNotEmpty() || delete.isNotEmpty()) {
                writes += {
                    if (insert.isNotEmpty()) state.insertPermissionSeen(insert)
                    for ((name, permission) in delete) state.deletePermissionSeen(name, permission)
                    count("permission_seen", insert.size + delete.size)
                }
            }
            return result
        }

        private fun diffApps(oldEntities: Map<String, AppEntity>, oldStates: Map<String, AppState>, current: Map<String, AppState>, readPackages: Boolean) {
            val apps = ArrayList<AppEntity>()
            val permissionUpserts = ArrayList<PermissionStateEntity>()
            val permissionDeletes = ArrayList<Pair<String, String>>()
            val specialInserts = ArrayList<SpecialAccessEntity>()
            val specialDeletes = ArrayList<Pair<String, String>>()
            val removed = if (readPackages) oldStates.keys - current.keys else emptySet()
            for ((name, app) in current) {
                val before = oldStates[name]
                if (readPackages) {
                    val oldEntity = oldEntities[name]
                    // 卸载后重装的 App，按新的一段观察算。
                    val entity = Rows.app(app.app, firstSeen = oldEntity?.takeIf { it.removedAt == null }?.firstSeen ?: now)
                    if (entity != oldEntity) apps += entity
                    val oldPermissions = before?.permissions.orEmpty()
                    for ((permission, permissionState) in app.permissions) {
                        if (oldPermissions[permission] != permissionState) permissionUpserts += Rows.permission(name, permission, permissionState)
                    }
                    for (permission in oldPermissions.keys - app.permissions.keys) permissionDeletes += name to permission
                }
                val oldSpecial = before?.specialAccess.orEmpty()
                for (type in app.specialAccess - oldSpecial) specialInserts += SpecialAccessEntity(name, type.name)
                for (type in oldSpecial - app.specialAccess) specialDeletes += name to type.name
            }
            writes += {
                if (apps.isNotEmpty()) state.upsertApps(apps)
                var removedRows = 0
                for (name in removed) {
                    removedRows += state.markRemoved(name, now)
                    // 当前状态跟着清掉。变化记录和时间线是历史，留着。
                    count("permission_state", state.deletePermissionsOf(name))
                    count("special_access", state.deleteSpecialAccessOf(name))
                    count("permission_seen", state.deletePermissionSeenOf(name))
                    count("op_last", ops.deleteOpLastOf(name))
                    count("trust", feed.deleteTrustsOf(name))
                }
                count("app", apps.size + removedRows)
                if (permissionUpserts.isNotEmpty()) state.upsertPermissions(permissionUpserts)
                for ((name, permission) in permissionDeletes) state.deletePermission(name, permission)
                count("permission_state", permissionUpserts.size + permissionDeletes.size)
                if (specialInserts.isNotEmpty()) state.insertSpecialAccess(specialInserts)
                for ((name, type) in specialDeletes) state.deleteSpecialAccess(name, type)
                count("special_access", specialInserts.size + specialDeletes.size)
            }
        }

        // ---------------------------------------------------------------- 访问记录

        private fun trackOps(
            packageNames: Set<String>,
            currentOps: Map<String, Map<String, OpAccess>>,
            reportFirstBackground: Boolean,
            newEvents: MutableMap<String, List<OpEvent>>,
            changes: MutableList<ChangeEvent>,
        ) {
            val old = HashMap<String, HashMap<String, OpAccess>>()
            for (row in ops.opLast()) old.getOrPut(row.packageName) { HashMap() }[row.op] = Rows.opAccess(row)
            // 第一次读到访问记录时没有可比的旧数据: 已有的后台访问不能报成"第一次"。
            val comparable = reportFirstBackground && oldReads[Sources.APP_OPS]?.lastOk != null
            val rows = ArrayList<OpLastEntity>()
            val events = ArrayList<OpEvent>()
            // 只管当前已装的 App。系统的记录里可能还有别的包名，不要。
            for (name in packageNames) {
                val before = old[name].orEmpty()
                val after = currentOps[name].orEmpty()
                for ((op, access) in after) {
                    if (before[op] != access) rows += Rows.opLast(name, op, access)
                }
                val inferred = OpTimeline.infer(name, before, after)
                if (inferred.isEmpty()) continue
                newEvents[name] = inferred
                events += inferred
                if (comparable && inferred.any { it.background }) {
                    val seenOps = before.filterValues { it.lastAccessBackground != null }.keys + ops.backgroundOpsOf(name)
                    changes += OpTimeline.firstBackgroundAccesses(seenOps.mapNotNullTo(HashSet(), OpCatalog::categoryOf), inferred)
                }
            }
            if (rows.isNotEmpty() || events.isNotEmpty()) {
                writes += {
                    if (rows.isNotEmpty()) ops.upsertOpLast(rows)
                    count("op_last", rows.size)
                    if (events.isNotEmpty()) count("op_event", ops.insertEvents(events.map(Rows::opEvent)).count { it != -1L })
                }
            }
        }

        // ---------------------------------------------------------------- 流量和使用情况

        /**
         * 读流量，按 UTC 的天存档，返回最近的全部存档（含这次读到的）。读不到时返回 null。
         *
         * 按 UTC 的天: 系统的流量桶是按 UTC 对齐的 2 小时一个，按 UTC 切天不用取整，换时区也不会重复计算。
         */
        private fun readNet(): List<NetDailyEntity>? {
            val today = Math.floorDiv(now, TimeBuckets.DAY) * TimeBuckets.DAY
            val earliest = today - (NET_BACKFILL_DAYS - 1) * TimeBuckets.DAY
            val lastOk = oldReads[Sources.NET]?.lastOk
            // 上次读到时那一天还没过完，所以从那一天开始重读。
            val from = if (lastOk == null) earliest else maxOf(earliest, Math.floorDiv(minOf(lastOk, now), TimeBuckets.DAY) * TimeBuckets.DAY)
            val fresh = LinkedHashMap<Triple<Int, Long, NetworkType>, LongArray>()
            var failure: Reading.Unavailable? = null
            for (index in 0 until NET_BACKFILL_DAYS) {
                val day = from + index * TimeBuckets.DAY
                if (day > today) break
                when (val reading = guarded { net.query(day, minOf(day + TimeBuckets.DAY, now)) }) {
                    is Reading.Unavailable -> failure = reading
                    is Reading.Ok -> for (usage in reading.value) {
                        val sums = fresh.getOrPut(Triple(usage.uid, day, usage.network)) { LongArray(4) }
                        sums[0] = saturatingAdd(sums[0], usage.rxForeground)
                        sums[1] = saturatingAdd(sums[1], usage.txForeground)
                        sums[2] = saturatingAdd(sums[2], usage.rxBackground)
                        sums[3] = saturatingAdd(sums[3], usage.txBackground)
                    }
                }
                if (failure != null) break
                checkActive()
            }
            note(Sources.NET, failure ?: Reading.Ok(Unit))
            if (failure != null) return null

            val stored = LinkedHashMap<Triple<Int, Long, String>, NetDailyEntity>()
            for (row in usageDao.netSince(minOf(from, now - FACT_WINDOW_DAYS * TimeBuckets.DAY))) stored[Triple(row.uid, row.day, row.network)] = row
            val changed = ArrayList<NetDailyEntity>()
            for ((key, sums) in fresh) {
                val row = NetDailyEntity(key.first, key.second, key.third.name, sums[0], sums[1], sums[2], sums[3])
                if (stored.put(Triple(row.uid, row.day, row.network), row) != row) changed += row
            }
            if (changed.isNotEmpty()) {
                writes += {
                    usageDao.upsertNet(changed)
                    count("net_daily", changed.size)
                }
            }
            return stored.values.toList()
        }

        /** 读使用情况，存档，返回全部存档（含这次读到的）。读不到时返回 null。 */
        private fun readUsage(): List<UsageDailyEntity>? {
            val lastOk = oldReads[Sources.USAGE]?.lastOk
            val earliest = now - USAGE_BACKFILL_DAYS * TimeBuckets.DAY
            // 上次读到之后，那几天的记录还会变（当天的时长在涨），所以往回多读两天。
            val from = if (lastOk == null) earliest else maxOf(earliest, minOf(lastOk, now) - USAGE_OVERLAP_DAYS * TimeBuckets.DAY)
            val reading = guarded { usage.daily(from, now) }
            note(Sources.USAGE, reading)
            val fresh = (reading as? Reading.Ok)?.value ?: return null

            val stored = LinkedHashMap<Pair<String, Long>, UsageDailyEntity>()
            for (row in usageDao.usageSince(Long.MIN_VALUE)) stored[row.packageName to row.startTime] = row
            val changed = ArrayList<UsageDailyEntity>()
            for (day in fresh) {
                val row = Rows.usage(day)
                if (stored.put(row.packageName to row.startTime, row) != row) changed += row
            }
            if (changed.isNotEmpty()) {
                writes += {
                    usageDao.upsertUsage(changed)
                    count("usage_daily", changed.size)
                }
            }
            return stored.values.toList()
        }

        // ---------------------------------------------------------------- 规则

        private fun evaluate(
            current: Map<String, AppState>,
            oldEntities: Map<String, AppEntity>,
            events: List<ChangeEvent>,
            currentOps: Map<String, Map<String, OpAccess>>?,
            newOpEvents: Map<String, List<OpEvent>>,
            deniedSince: Map<String, Map<String, Long>>,
            netRows: List<NetDailyEntity>?,
            usageRows: List<UsageDailyEntity>?,
            specialReadings: Map<SpecialAccessType, Reading<Set<String>>>,
        ): List<Finding> {
            val window = now - FACT_WINDOW_DAYS * TimeBuckets.DAY
            // 每个 App 只拿到自己的变化记录和访问记录。
            val changes = HashMap<String, ArrayList<TimedChange>>()
            for (row in feed.changesSince(window)) {
                val event = try {
                    ChangeEventCodec.decode(row.detailJson)
                } catch (_: JsonException) {
                    // 读不懂的旧记录跳过，不让它挡住整次刷新。
                    continue
                }
                changes.getOrPut(row.packageName) { ArrayList() } += TimedChange(row.time, event)
            }
            for (event in events) changes.getOrPut(event.packageName) { ArrayList() } += TimedChange(now, event)
            val opEvents = HashMap<String, ArrayList<OpEvent>>()
            for (row in ops.eventsSince(window)) opEvents.getOrPut(row.packageName) { ArrayList() } += Rows.opEvent(row)
            for ((name, inferred) in newOpEvents) opEvents.getOrPut(name) { ArrayList() } += inferred

            val netByUid = HashMap<Int, ArrayList<NetUsage>>()
            for (row in netRows.orEmpty()) {
                if (row.day >= window - TimeBuckets.DAY) Rows.net(row)?.let { netByUid.getOrPut(row.uid) { ArrayList() } += it }
            }
            val usageByPackage = HashMap<String, ArrayList<UsageDay>>()
            for (row in usageRows.orEmpty()) usageByPackage.getOrPut(row.packageName) { ArrayList() } += Rows.usage(row)
            val knownSince = usageRows?.let { rows -> UsageCoverage.knownSince(rows.map { it.startTime }, now) }
            val appsPerUid = current.values.groupingBy { it.app.uid }.eachCount()

            // R20 要知道谁是默认短信应用、谁是默认电话应用: 两项这次都读到才算知道，起点取两项里较晚的。
            val smsDefaults = RuleThresholds.SMS_SENDING_DEFAULTS
            val smsKnown = smsDefaults.all { specialReadings.getValue(it) is Reading.Ok }
            val smsSinces = smsDefaults.map { okSince(Sources.special(it)) }
            val smsSince = if (null in smsSinces) null else smsSinces.filterNotNull().maxOrNull()

            val findings = ArrayList<Finding>()
            for ((name, app) in current) {
                val days = usageByPackage[name].orEmpty()
                val firstSeen = oldEntities[name]?.takeIf { it.removedAt == null }?.firstSeen ?: now
                val facts = AppFacts(
                    state = app,
                    now = now,
                    recentChanges = changes[name].orEmpty(),
                    ops = currentOps?.let { it[name].orEmpty() },
                    opEvents = opEvents[name].orEmpty(),
                    deniedSince = effectiveDenied(deniedSince[name].orEmpty(), knownSince),
                    // 使用情况这次没读到，或者存档不连续到现在: 不知道，规则不下结论。
                    usage = knownSince?.let {
                        UsageFacts(
                            knownSince = it,
                            lastUsed = days.mapNotNull { day -> day.lastUsed }.maxOrNull(),
                            days = days,
                            net = netByUid[app.app.uid].orEmpty(),
                            uidShared = (appsPerUid[app.app.uid] ?: 0) > 1 || app.app.sharedUserId != null,
                        )
                    },
                    specialAccessKnown = smsKnown,
                    // 我们从什么时候起一直看着这个 App 是不是默认短信、电话应用: 不早于连续读到的开头，也不早于第一次见到它。
                    specialAccessSince = smsSince?.let { maxOf(it, firstSeen) },
                )
                findings += rules(facts)
            }
            return findings
        }

        /**
         * 交给规则的"未授予是从什么时候看到的"，不早于使用情况"已知"的开头。
         *
         * R19 要确认"从看到权限关掉到那次访问之间，用户没打开过这个 App"。使用情况的存档有缺口
         * （手机关机超过一天、本 App 很久没刷新、老的记录过了保留期被清掉）时，缺口之前有没有打开过已经查不到。
         * 权限从更早就一直关着，那么从缺口之后算起它也一直关着: 把起点挪到缺口之后，只看那以后的访问。
         * 不这样做的话，出现一次缺口，R19 对所有早就关掉的权限就永远不报了。
         */
        private fun effectiveDenied(deniedSince: Map<String, Long>, knownSince: Long?): Map<String, Long> =
            if (knownSince == null) deniedSince else deniedSince.mapValues { maxOf(it.value, knownSince) }

        private fun diffFindings(findings: List<Finding>, reportNew: Boolean) {
            val existing = feed.findings().associateBy { it.packageName to it.ruleId }
            val upserts = ArrayList<FindingEntity>()
            val keep = HashSet<Pair<String, String>>()
            for (finding in findings) {
                val key = finding.packageName to finding.rule.name
                keep += key
                val old = existing[key]
                if (old == null && reportNew) newFindings += finding
                val evidence = EvidenceCodec.encode(finding.evidence)
                if (old == null || old.severity != finding.severity.name || old.evidenceJson != evidence) {
                    upserts += FindingEntity(key.first, key.second, finding.severity.name, evidence, firstSeen = old?.firstSeen ?: now, lastSeen = now)
                }
            }
            val deletes = existing.keys - keep
            if (upserts.isNotEmpty() || deletes.isNotEmpty()) {
                writes += {
                    if (upserts.isNotEmpty()) feed.upsertFindings(upserts)
                    for ((name, rule) in deletes) feed.deleteFinding(name, rule)
                    count("finding", upserts.size + deletes.size)
                }
            }
        }

        private fun saturatingAdd(a: Long, b: Long): Long {
            val sum = a + b.coerceAtLeast(0)
            return if (sum < 0) Long.MAX_VALUE else sum
        }
    }

    companion object {
        /** 第一次读流量时往回读几天（含今天）。规则最长看 7 天，多读几天留作存档。之后每次只读上次之后的。 */
        const val NET_BACKFILL_DAYS: Int = 14

        /** 第一次读使用情况时往回读几天。系统自己通常只留一周左右的按天记录，有多少拿多少。 */
        const val USAGE_BACKFILL_DAYS: Int = 30

        /** 之后每次读使用情况时，往上次之前多读几天。 */
        const val USAGE_OVERLAP_DAYS: Int = 2

        /** 交给规则的变化记录、时间线和流量覆盖最近多少天。规则里最长的窗口是 30 天。 */
        const val FACT_WINDOW_DAYS: Int = 31

        /** 关掉以后还访问才算异常的那些权限（R19）。只给它们记"未授予是从什么时候看到的"。 */
        private val GATING_PERMISSIONS: Set<String> = OpCatalog.GATING_PERMISSIONS.values.flatten().toSet()
    }
}
