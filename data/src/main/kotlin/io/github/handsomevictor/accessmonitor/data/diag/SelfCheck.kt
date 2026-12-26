package io.github.handsomevictor.accessmonitor.data.diag

import io.github.handsomevictor.accessmonitor.core.json.Json
import io.github.handsomevictor.accessmonitor.core.json.JsonValue
import io.github.handsomevictor.accessmonitor.core.model.Reading
import io.github.handsomevictor.accessmonitor.core.model.SpecialAccessType
import io.github.handsomevictor.accessmonitor.core.time.TimeBuckets
import io.github.handsomevictor.accessmonitor.data.db.MonitorDatabase
import io.github.handsomevictor.accessmonitor.data.gateway.AppOpsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.GrantGateway
import io.github.handsomevictor.accessmonitor.data.gateway.Grants
import io.github.handsomevictor.accessmonitor.data.gateway.NetStatsGateway
import io.github.handsomevictor.accessmonitor.data.gateway.PackageGateway
import io.github.handsomevictor.accessmonitor.data.gateway.SpecialAccessGateway
import io.github.handsomevictor.accessmonitor.data.gateway.UsageGateway
import io.github.handsomevictor.accessmonitor.data.refresh.Sources

/** 一个数据源的检查结果。 */
data class CheckItem(
    /** 数据源的名字，和 `Sources` 里的一样。 */
    val source: String,

    /** 读不到的原因。读到了时是 null。 */
    val unavailable: Reading.Unavailable?,

    /** 这次调用花了多少毫秒。 */
    val millis: Long,

    /** 读到的东西有多少（只有数量，没有内容）。键的含义见 [SelfCheck]。第一项是最主要的那个数量。 */
    val numbers: Map<String, Long>,
) {
    val ok: Boolean get() = unavailable == null

    /** 最主要的那个数量（App 数、持有者数、记录数）。读不到时是 null。 */
    val count: Long? get() = numbers.values.firstOrNull()
}

/** 定时快照任务现在是怎么登记的。 */
data class JobStatus(
    val periodMs: Long,
    val requiresIdle: Boolean,
    val requiresBatteryNotLow: Boolean,
    val requiresCharging: Boolean,
    val persisted: Boolean,
)

/** 数据库里现在有多少东西。 */
data class StoreStatus(
    val apps: Int,
    val snapshots: Int,
    val lastSnapshotTime: Long?,
    val lastSnapshotTrigger: String?,
    val findings: Int,

    /** 最近一次跑完的刷新用了多少毫秒。App 这次启动以后还没有刷新过时是 null。 */
    val lastRefreshMs: Long? = null,
)

data class SelfCheckReport(
    val time: Long,
    val sdk: Int,
    val grants: Grants,
    val items: List<CheckItem>,

    /** null: 任务没有登记。 */
    val job: JobStatus?,
    val store: StoreStatus,
)

/**
 * 诊断: 对每个数据源做一次真实调用，报告读不读得到、读到多少、花了多久。
 *
 * 报告里**只有数量和时间，没有包名、App 名称或任何内容**，所以可以放心导出、贴给别人看。
 * 只读，不改数据库。阻塞函数，只能在后台线程调。
 */
class SelfCheck(
    private val packages: PackageGateway,
    private val special: SpecialAccessGateway,
    private val appOps: AppOpsGateway,
    private val net: NetStatsGateway,
    private val usage: UsageGateway,
    private val grants: GrantGateway,
    private val db: MonitorDatabase,
    private val job: () -> JobStatus?,
    private val sdk: Int,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nanoTime: () -> Long = System::nanoTime,

    /** 最近一次跑完的刷新用了多少毫秒（`RefreshPipeline.lastDurationMs`）。 */
    private val lastRefreshMs: () -> Long? = { null },
) {
    fun run(): SelfCheckReport {
        val now = clock()
        val items = ArrayList<CheckItem>()

        val (apps, packagesItem) = timed(Sources.PACKAGES, { packages.installedApps() }) { list ->
            mapOf(
                "apps" to list.size.toLong(),
                "system" to list.count { it.app.isSystem }.toLong(),
                "withLauncher" to list.count { it.app.hasLauncher }.toLong(),
                "withSigners" to list.count { it.app.signingSha256.isNotEmpty() }.toLong(),
                "withInstaller" to list.count { it.app.installer != null }.toLong(),
                "permissions" to list.sumOf { it.permissions.size }.toLong(),
            )
        }
        items += packagesItem

        // 特殊权限一次调用读全部种类，每一种各有各的结果。耗时记在第一种上，其余记 0。
        val start = nanoTime()
        val readings = guarded { Reading.Ok(special.read(apps.orEmpty())) }
        val specialMillis = (nanoTime() - start) / 1_000_000
        for ((index, type) in SpecialAccessType.entries.withIndex()) {
            val reading: Reading<Set<String>> = when (readings) {
                is Reading.Ok -> readings.value[type] ?: Reading.Unavailable(Reading.Reason.FAILED, "missing")
                is Reading.Unavailable -> readings
            }
            items += CheckItem(
                source = Sources.special(type),
                unavailable = reading as? Reading.Unavailable,
                millis = if (index == 0) specialMillis else 0,
                numbers = (reading as? Reading.Ok)?.let { mapOf("holders" to it.value.size.toLong()) }.orEmpty(),
            )
        }

        items += timed(Sources.APP_OPS, { appOps.read() }) { map ->
            val entries = map.values.flatMap { it.values }
            mapOf(
                "packages" to map.size.toLong(),
                "entries" to entries.size.toLong(),
                "withAccess" to entries.count { it.lastAccess != null }.toLong(),
                "withBackgroundAccess" to entries.count { it.lastAccessBackground != null }.toLong(),
                "withReject" to entries.count { it.lastReject != null }.toLong(),
                "running" to entries.count { it.running }.toLong(),
            )
        }.second

        items += timed(Sources.NET, { net.query(now - NET_DAYS * TimeBuckets.DAY, now) }) { rows ->
            mapOf(
                "rows" to rows.size.toLong(),
                "uids" to rows.map { it.uid }.distinct().size.toLong(),
                "bytes" to rows.fold(0L) { sum, row -> saturatingAdd(sum, row.total) },
            )
        }.second

        items += timed(Sources.USAGE, { usage.daily(now - USAGE_DAYS * TimeBuckets.DAY, now) }) { rows ->
            val starts = rows.map { it.startTime }.distinct()
            mapOf(
                "rows" to rows.size.toLong(),
                "packages" to rows.map { it.packageName }.distinct().size.toLong(),
                "withLastUsed" to rows.count { it.lastUsed != null }.toLong(),
                // 下面几项描述系统给的"每一段"长什么样，用来核对存档有没有缺口的判断。
                "distinctStarts" to starts.size.toLong(),
                "oldestStartHoursAgo" to (starts.minOrNull()?.let { (now - it) / TimeBuckets.HOUR } ?: -1),
                "newestStartHoursAgo" to (starts.maxOrNull()?.let { (now - it) / TimeBuckets.HOUR } ?: -1),
                "longestSpanHours" to (rows.maxOfOrNull { it.endTime - it.startTime } ?: 0) / TimeBuckets.HOUR,
                "shortestSpanMinutes" to (rows.minOfOrNull { it.endTime - it.startTime } ?: 0) / TimeBuckets.MINUTE,
            )
        }.second

        val feed = db.feedDao()
        val latest = feed.latestSnapshot()
        val store = StoreStatus(
            apps = db.stateDao().apps().count { it.removedAt == null },
            snapshots = feed.snapshotCount(),
            lastSnapshotTime = latest?.time,
            lastSnapshotTrigger = latest?.trigger,
            findings = feed.findings().size,
            lastRefreshMs = lastRefreshMs(),
        )
        return SelfCheckReport(now, sdk, grants.current(), items, job(), store)
    }

    private fun <T> timed(source: String, read: () -> Reading<T>, numbers: (T) -> Map<String, Long>): Pair<T?, CheckItem> {
        val start = nanoTime()
        val reading = guarded(read)
        val millis = (nanoTime() - start) / 1_000_000
        val value = (reading as? Reading.Ok)?.value
        return value to CheckItem(source, reading as? Reading.Unavailable, millis, value?.let(numbers).orEmpty())
    }

    private fun <T> guarded(read: () -> Reading<T>): Reading<T> = try {
        read()
    } catch (e: RuntimeException) {
        Reading.Unavailable(Reading.Reason.FAILED, e.javaClass.simpleName)
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        return if (sum < 0) Long.MAX_VALUE else sum
    }

    companion object {
        /** 报告存在 App 私有目录里的文件名。 */
        const val FILE_NAME: String = "selfcheck.json"

        /**
         * 诊断时看最近几天的流量。
         *
         * 系统按 2 小时一段存流量，并且过一阵才落盘。只看 24 小时的话，一台刚开机、昨天才有过流量的设备会是 0 行，
         * 分不清"读不到"和"这段时间确实没流量"。
         */
        const val NET_DAYS: Int = 7

        /** 诊断时看最近几天的使用情况。 */
        const val USAGE_DAYS: Int = 10

        /** 把报告写成 JSON。字段名是稳定的: 冒烟测试的脚本按名字读。 */
        fun toJson(report: SelfCheckReport): String {
            fun obj(vararg fields: Pair<String, JsonValue>) = JsonValue.Obj(linkedMapOf(*fields))
            fun num(value: Long) = JsonValue.Num(value)
            fun optional(value: Long?) = value?.let(::num) ?: JsonValue.Null
            fun text(value: String?) = value?.let { JsonValue.Str(it) } ?: JsonValue.Null
            val items = report.items.map { item ->
                obj(
                    "source" to JsonValue.Str(item.source),
                    "ok" to JsonValue.Bool(item.ok),
                    "reason" to text(item.unavailable?.reason?.name),
                    "detail" to text(item.unavailable?.detail),
                    "millis" to num(item.millis),
                    "numbers" to JsonValue.Obj(item.numbers.mapValuesTo(LinkedHashMap()) { num(it.value) }),
                )
            }
            val job = report.job?.let {
                obj(
                    "periodMs" to num(it.periodMs),
                    "requiresIdle" to JsonValue.Bool(it.requiresIdle),
                    "requiresBatteryNotLow" to JsonValue.Bool(it.requiresBatteryNotLow),
                    "requiresCharging" to JsonValue.Bool(it.requiresCharging),
                    "persisted" to JsonValue.Bool(it.persisted),
                )
            } ?: JsonValue.Null
            return Json.encode(
                obj(
                    "time" to num(report.time),
                    "sdk" to num(report.sdk.toLong()),
                    "grants" to obj(
                        "appOpsStats" to JsonValue.Bool(report.grants.appOpsStats),
                        "usageAccess" to JsonValue.Bool(report.grants.usageAccess),
                        "notifications" to JsonValue.Bool(report.grants.notifications),
                    ),
                    "items" to JsonValue.Arr(items),
                    "job" to job,
                    "store" to obj(
                        "apps" to num(report.store.apps.toLong()),
                        "snapshots" to num(report.store.snapshots.toLong()),
                        "lastSnapshotTime" to optional(report.store.lastSnapshotTime),
                        "lastSnapshotTrigger" to text(report.store.lastSnapshotTrigger),
                        "findings" to num(report.store.findings.toLong()),
                        "lastRefreshMs" to optional(report.store.lastRefreshMs),
                    ),
                ),
            )
        }
    }
}
